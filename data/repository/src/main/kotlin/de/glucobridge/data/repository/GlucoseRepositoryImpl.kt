package de.glucobridge.data.repository

import de.glucobridge.core.api.GlucoseSource
import de.glucobridge.core.api.Session
import de.glucobridge.core.api.SourceException
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.DataSourceMode
import de.glucobridge.domain.GapPolicy
import de.glucobridge.domain.LowDecision
import de.glucobridge.domain.LowDecisionStore
import de.glucobridge.domain.LowEvent
import de.glucobridge.domain.LowEvents
import de.glucobridge.domain.LowHint
import de.glucobridge.domain.LowVerdict
import de.glucobridge.domain.MemoryLowDecisionStore
import de.glucobridge.domain.SensorCleanup
import de.glucobridge.domain.SensorGap
import de.glucobridge.domain.SensorInfo
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.HistoryStore
import de.glucobridge.domain.Journal
import de.glucobridge.domain.LiveWatchSignal
import de.glucobridge.domain.PollInterval
import de.glucobridge.domain.PollPolicy
import de.glucobridge.domain.SessionStore
import de.glucobridge.domain.SettingsStore
import de.glucobridge.domain.Settings
import de.glucobridge.domain.TrendEngine
import de.glucobridge.domain.TrendInfo
import de.glucobridge.domain.TrendModelStatus
import de.glucobridge.domain.TrendPreview
import de.glucobridge.domain.TrendSource
import de.glucobridge.domain.TrendThresholds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Waehlt die Datenquelle gemaess Settings (FR-P7): Default ALE, Fallback REST.
 * Build-Praesenz => Verfuegbarkeit, Setting => Praeferenz, hier => Fallback.
 */
class SourceSelector(
    private val ale: GlucoseSource?,   // null, wenn IP-Zone nicht gebaut
    private val rest: GlucoseSource
) {
    val aleAvailable: Boolean get() = ale != null
    val restSource: GlucoseSource get() = rest
    fun select(mode: DataSourceMode): GlucoseSource = when (mode) {
        DataSourceMode.REST -> rest
        DataSourceMode.ALE, DataSourceMode.AUTO -> ale ?: rest
    }
    /** Quelle passend zur bestehenden Session: opaque (kp) gesetzt => ALE, sonst REST. */
    fun forSession(session: Session): GlucoseSource =
        if (session.opaque != null && ale != null) ale else rest
}

class GlucoseRepositoryImpl(
    private val selector: SourceSelector,
    private val sessionStore: SessionStore,
    private val historyStore: HistoryStore,
    private val settingsStore: SettingsStore,
    private val decisionStore: LowDecisionStore = MemoryLowDecisionStore(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val journalFlow: StateFlow<Journal?>? = null,
    private val liveWatchProvider: () -> LiveWatchSignal? = { null }
) : GlucoseRepository {

    private val _state = MutableStateFlow<GlucoseState>(GlucoseState.LoggedOut)
    override val state: StateFlow<GlucoseState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(Settings())
    override val settings: StateFlow<Settings> = _settings.asStateFlow()

    override val aleAvailable: Boolean get() = selector.aleAvailable

    private val _sessionLost = MutableStateFlow(false)
    override val sessionLost: StateFlow<Boolean> = _sessionLost.asStateFlow()

    private var pollJob: Job? = null

    // Serialisiert alle Abrufe (Schleife, Alarm, Uhr-Anfrage, manuell) -> nie zwei parallel.
    private val fetchMutex = Mutex()
    @Volatile private var lastFetchAt = 0L
    private var expiredStrikes = 0
    private var lastStrikeAt = 0L
    private var lastHistoryFetchAt = 0L
    private var consecutiveFailures = 0
    private var lastPruneAt = 0L
    // Weckt die Poll-Schleife, wenn eine Abruf-Einstellung geaendert wurde.
    private val pullSettingsChanged = Channel<Unit>(Channel.CONFLATED)
    // Eigener Trendpfeil + Vorschau (lernt aus dem gespeicherten Verlauf). Nur unter fetchMutex auswerten.
    private val trendEngine = TrendEngine()
    // Letzter Messwert, wie ihn die Quelle geliefert hat (mit Sensor-Pfeil) - fuer die Neuberechnung
    // nach geaenderten Trend-Einstellungen ohne neuen Abruf.
    private var lastRawReading: GlucoseReading? = null
    // Letzter gueltiger Stand - bleibt bei Abruffehlern erhalten (Luecken-Anzeige und -Alarm rechnen damit).
    @Volatile private var lastContent: GlucoseState.Content? = null
    // Entscheidungen des Nutzers zu Tiefs (Fehlalarm / war echt). Nur unter fetchMutex aendern.
    @Volatile private var decisions: List<LowDecision> = emptyList()
    private val rebuilding = AtomicBoolean(false)

    init {
        scope.launch {
            _settings.value = runCatching { settingsStore.load() }.getOrDefault(Settings())
            decisions = runCatching { decisionStore.load() }.getOrDefault(emptyList())
            if (sessionStore.load() != null) {          // FR-A3: Auto-Restore
                _state.value = GlucoseState.Loading
                startPolling()
            }
        }
        if (journalFlow != null) {
            scope.launch {
                journalFlow
                    .map { j -> if (j == null) null else Triple(j.doses, j.meals, j.activities) }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect {
                        delay(400L)
                        fetchMutex.withLock { recompute(System.currentTimeMillis()) }
                    }
            }
        }
    }

    override suspend fun login(email: String, password: String) {
        _state.value = GlucoseState.Loading
        try {
            val preferred = selector.select(_settings.value.dataSource)
            val session = try {
                preferred.login(email, password)
            } catch (t: Throwable) {
                // FR-P7: ALE fehlgeschlagen -> automatischer REST-Fallback (eigener Login)
                if (preferred !== selector.restSource) selector.restSource.login(email, password) else throw t
            }
            sessionStore.save(session)
            expiredStrikes = 0
            consecutiveFailures = 0
            lastHistoryFetchAt = 0L
            _sessionLost.value = false
            startPolling()
        } catch (t: Throwable) {
            _state.value = GlucoseState.Error(t.message ?: "Login fehlgeschlagen", duringLogin = true)
        }
    }

    override suspend fun logout() {
        pollJob?.cancel(); pollJob = null
        // Unter dem Abruf-Lock: ein gerade laufender Abruf (Schleife, Alarm, Uhr-Anfrage) laeuft erst
        // zu Ende und kann den Zustand danach nicht mehr mit Daten ueberschreiben.
        fetchMutex.withLock {
            sessionStore.clear()
            runCatching { historyStore.clear() }   // Verlauf ist accountgebunden -> beim Wechsel leeren (FR-A4)
            trendEngine.reset()
            lastRawReading = null
            lastContent = null
            decisions = emptyList()
            runCatching { decisionStore.save(emptyList()) }
            expiredStrikes = 0
            consecutiveFailures = 0
            _sessionLost.value = false
            _state.value = GlucoseState.LoggedOut
        }
    }

    override suspend fun refreshNow() { fetchOnce(onlyIfDue = false) }

    override suspend fun pollIfDue(): Long = fetchOnce(onlyIfDue = true)

    /** Bereinigt wie der laufende Zustand (siehe [SensorCleanup]); der Export liest weiter die Messwerte. */
    override suspend fun historySince(sinceEpochMillis: Long): List<GlucoseReading> =
        withContext(Dispatchers.Default) {
            cleaned(historyStore.since(sinceEpochMillis), System.currentTimeMillis() - SensorCleanup.RECENT_MS).readings
        }

    override suspend fun historyBetween(fromEpochMillis: Long, toEpochMillis: Long): List<GlucoseReading> =
        withContext(Dispatchers.Default) {
            val pad = 15L * 60_000L
            val raw = historyStore.between((fromEpochMillis - pad).coerceAtLeast(0L), toEpochMillis + pad)
            cleaned(raw, System.currentTimeMillis() - SensorCleanup.RECENT_MS).readings
                .filter { it.timestampEpochMillis in fromEpochMillis..toEpochMillis }
        }

    private fun cleaned(raw: List<GlucoseReading>, recentFrom: Long): SensorCleanup.Result =
        SensorCleanup.clean(raw, decisions, recentFrom, auto = _settings.value.sensorCleanup)

    override suspend fun lowEvents(days: Int): List<LowEvent> = withContext(Dispatchers.Default) {
        runCatching {
            val since = System.currentTimeMillis() - days * DAY_MS
            // Etwas Vorlauf, damit auch das erste Ereignis seine Schulter und Vorschau bekommt.
            val all = historyStore.since(since - 60L * 60_000L)
            LowEvents.find(all, decisions, LowEvents.limitFor(_settings.value), since)
        }.getOrDefault(emptyList())
    }

    override suspend fun setLowVerdict(startTs: Long, endTs: Long, verdict: LowVerdict) {
        fetchMutex.withLock {
            val now = System.currentTimeMillis()
            val kept = decisions.filter {
                !(it.startTs <= endTs && it.endTs >= startTs) && now - it.endTs < DECISION_KEEP_MS
            }
            decisions = if (verdict == LowVerdict.OPEN) kept else kept + LowDecision(startTs, endTs, verdict)
            runCatching { decisionStore.save(decisions) }
            recompute(now)
        }
    }

    /** Zustand ohne neuen Abruf neu aufbauen (geaenderte Einstellung oder Entscheidung). Nur unter fetchMutex. */
    private suspend fun recompute(now: Long) {
        val content = lastContent ?: return
        val raw = lastRawReading?.takeIf { it.timestampEpochMillis == content.reading.timestampEpochMillis }
            ?: return
        val history = runCatching { historyStore.since(now - DISPLAY_WINDOW_MS) }.getOrNull() ?: return
        // Die Luecke bleibt, wie der letzte Abrufversuch sie festgestellt hat - hier wurde nicht abgerufen.
        val next = buildContent(raw, history, now, content.sensor.gap)
        lastContent = next
        if (_state.value is GlucoseState.Content) _state.value = next
    }

    override suspend fun clearHistory() {
        // Unter dem Abruf-Lock, damit ein laufender Abruf nicht gleichzeitig hineinschreibt.
        fetchMutex.withLock {
            runCatching { historyStore.clear() }
            trendEngine.reset()       // Gelerntes haengt am Verlauf -> mit loeschen
            lastHistoryFetchAt = 0L   // naechster Abruf holt den Server-Verlauf wieder
            (_state.value as? GlucoseState.Content)?.let {
                val next = GlucoseState.Content(it.reading, listOf(it.reading))
                lastContent = next
                _state.value = next
            }
        }
    }

    override suspend fun exportHistoryBackup(): Pair<List<GlucoseReading>, List<LowDecision>> =
        fetchMutex.withLock {
            val all = runCatching { historyStore.between(0L, Long.MAX_VALUE) }.getOrDefault(emptyList())
            val dec = runCatching { decisionStore.load() }.getOrDefault(decisions)
            all to dec
        }

    override suspend fun restoreHistoryBackup(
        readings: List<GlucoseReading>,
        lowDecisions: List<LowDecision>
    ): Pair<Int, Int> = fetchMutex.withLock {
        val now = System.currentTimeMillis()
        val addedReadings = if (readings.isNotEmpty()) {
            val retDays = _settings.value.historyRetentionDays
            if (retDays > 0) {
                val oldest = readings.minOf { it.timestampEpochMillis }
                if (oldest < now - retDays * DAY_MS) {
                    val widened = _settings.value.copy(historyRetentionDays = 0)
                    _settings.value = widened
                    runCatching { settingsStore.save(widened) }
                }
            }
            val before = runCatching { historyStore.countBetween(0L, Long.MAX_VALUE) }.getOrDefault(0)
            readings.chunked(2_000).forEach { chunk ->
                historyStore.upsertAll(chunk)
            }
            val after = runCatching { historyStore.countBetween(0L, Long.MAX_VALUE) }.getOrDefault(before)
            (after - before).coerceAtLeast(0)
        } else 0

        var addedDecisions = 0
        if (lowDecisions.isNotEmpty()) {
            val merged = decisions.toMutableList()
            for (inc in lowDecisions) {
                if (inc.verdict == LowVerdict.OPEN) continue
                val overlaps = merged.any { old -> old.startTs <= inc.endTs && old.endTs >= inc.startTs }
                if (!overlaps) {
                    merged += inc
                    addedDecisions++
                }
            }
            if (addedDecisions > 0) {
                decisions = merged
                runCatching { decisionStore.save(merged) }
            }
        }

        if (addedReadings > 0 || addedDecisions > 0) {
            trendEngine.reset()
            recompute(now)
        }
        addedReadings to addedDecisions
    }

    /** Aufbewahrung durchsetzen: hoechstens stuendlich (oder sofort bei geaenderter Einstellung). */
    private suspend fun pruneIfDue(now: Long, force: Boolean = false) {
        val days = _settings.value.historyRetentionDays
        if (days <= 0) return                                   // 0 = alles behalten
        if (!force && now - lastPruneAt in 0 until PRUNE_EVERY_MS) return
        lastPruneAt = now
        runCatching { historyStore.deleteOlderThan(now - days * DAY_MS) }
    }

    override fun updateSettings(transform: (Settings) -> Settings) {
        val prev = _settings.value
        val next = transform(prev).let { it.copy(pollIntervalMin = PollInterval.sanitize(it.pollIntervalMin)) }
        _settings.value = next
        scope.launch { runCatching { settingsStore.save(next) } }
        // Geaenderte Abruf-Einstellung -> Schleife wecken, damit das neue Intervall sofort gilt
        // (frueher lief erst die alte Wartezeit ab). Kein API-Hammering beim Sliden: die Schleife
        // wartet, bis der Regler zur Ruhe kommt, und ruft nur ab, wenn nach dem NEUEN Intervall faellig.
        val pullChanged = prev.pollIntervalMin != next.pollIntervalMin ||
            prev.adaptivePolling != next.adaptivePolling ||
            prev.nightMode != next.nightMode ||
            prev.nightStartHour != next.nightStartHour ||
            prev.nightEndHour != next.nightEndHour ||
            prev.nightIntervalMin != next.nightIntervalMin ||
            prev.fastPollOnFall != next.fastPollOnFall
        if (pullChanged) pullSettingsChanged.trySend(Unit)
        // Geaenderte Trend- oder Bereinigungs-Einstellung -> Zustand sofort neu berechnen (ohne neuen Abruf).
        if (trendKey(prev) != trendKey(next)) {
            scope.launch { fetchMutex.withLock { recompute(System.currentTimeMillis()) } }
        }
        // Kuerzere Aufbewahrung gilt sofort, nicht erst beim naechsten Abruf.
        if (prev.historyRetentionDays != next.historyRetentionDays && next.historyRetentionDays > 0) {
            scope.launch { fetchMutex.withLock { pruneIfDue(System.currentTimeMillis(), force = true) } }
        }
    }

    private fun trendKey(s: Settings): String = listOf(
        s.trendSource, s.trendSensitivity, s.trendFallEarlier, s.trendRiseSlight, s.trendRiseStrong,
        s.trendFallSlight, s.trendFallStrong, s.forecastEnabled, s.forecastAlgorithm, s.forecastHorizonMinutes,
        s.forecastContextEnabled, s.forecastCoverage, s.extremeEnabled, s.extremeMode,
        s.extremeRarityPermille, s.extremeManualRate, s.sensorCleanup, s.alarmLowEnabled,
        s.alarmLowMgDl, s.target.lowMgDl
    ).joinToString("|")

    /** Gelerntes Modell synchron aufbauen (z. B. beim Kaltstart oder fuer trendModelStatus). */
    private suspend fun ensureTrendModel(now: Long) {
        if (!trendEngine.modelDue(now)) return
        // Gelernt wird aus den bereinigten Werten: Sensorstoerungen sind kein Stoffwechsel.
        runCatching {
            val cleanedReadings = cleaned(historyStore.since(now - TrendEngine.LEARN_WINDOW_MS), Long.MAX_VALUE).readings
            trendEngine.rebuild(cleanedReadings, now, journalFlow?.value)
        }
    }

    /** 6-h-Rebuild asynchron ausserhalb von fetchMutex anstossen, damit Live-Abrufe nicht warten. */
    private suspend fun triggerRebuildIfDue(now: Long) {
        if (!trendEngine.modelDue(now)) return
        if (trendEngine.modelSize == 0 && !rebuilding.get()) {
            ensureTrendModel(now)
            return
        }
        if (rebuilding.compareAndSet(false, true)) {
            scope.launch(Dispatchers.Default) {
                try {
                    runCatching {
                        val cleanedReadings = cleaned(historyStore.since(now - TrendEngine.LEARN_WINDOW_MS), Long.MAX_VALUE).readings
                        trendEngine.rebuild(cleanedReadings, now, journalFlow?.value)
                    }
                    fetchMutex.withLock { recompute(System.currentTimeMillis()) }
                } finally {
                    rebuilding.set(false)
                }
            }
        }
    }

    /**
     * Zustand mit berechnetem Pfeil und Vorschau. Angezeigt wird je nach Einstellung der berechnete
     * oder der Sensor-Pfeil; ohne genug Live-Werte gibt es keinen berechneten Pfeil (UNKNOWN).
     */
    private suspend fun withTrend(
        raw: GlucoseReading, history: List<GlucoseReading>, sensor: SensorInfo, now: Long
    ): GlucoseState.Content {
        val s = _settings.value
        val info: TrendInfo? = runCatching {
            if (s.forecastEnabled) triggerRebuildIfDue(now)
            // Aus den bereinigten Werten: ein widerlegter Einbruch darf Pfeil und Vorschau nicht verbiegen.
            val from = raw.timestampEpochMillis - TrendEngine.RECENT_WINDOW_MS
            trendEngine.evaluate(
                history.filter { it.timestampEpochMillis >= from },
                raw,
                s,
                journal = journalFlow?.value,
                liveWatch = liveWatchProvider()
            )
        }.getOrNull()
        val shown = if (s.trendSource == TrendSource.COMPUTED) raw.copy(trend = info?.computed ?: Trend.UNKNOWN) else raw
        return GlucoseState.Content(shown, history, info, sensor)
    }

    /**
     * Zustand aus dem gemessenen Wert und dem gespeicherten (rohen) Verlauf: bereinigen, Auffaelligkeiten und
     * offene Rueckfragen bestimmen, dann Pfeil und Vorschau rechnen.
     */
    private suspend fun buildContent(
        raw: GlucoseReading, rawHistory: List<GlucoseReading>, now: Long, gap: SensorGap?
    ): GlucoseState.Content {
        val s = _settings.value
        val recentFrom = raw.timestampEpochMillis - SensorCleanup.RECENT_MS
        val result = runCatching { cleaned(rawHistory, recentFrom) }.getOrNull()
        val sensor = runCatching {
            val (ts, v) = TrendEngine.liveArrays(rawHistory.filter { it.timestampEpochMillis >= recentFrom }, raw)
            val events = LowEvents.find(rawHistory, decisions, LowEvents.limitFor(s), now - OPEN_EVENT_WINDOW_MS)
            SensorInfo(
                gap = gap,
                suddenDrop = SensorCleanup.suddenDrop(ts, v),
                bridgedDip = result?.bridgedDip?.takeIf {
                    raw.timestampEpochMillis - it.timestampEpochMillis <= SensorCleanup.DIP_MAX_MS
                },
                replaced = result?.replaced.orEmpty().filter { it.timestampEpochMillis >= recentFrom },
                openEvents = events.filter {
                    it.hint != LowHint.NONE && it.verdict == LowVerdict.OPEN && !it.ongoing
                }.takeLast(MAX_OPEN_EVENTS)
            )
        }.getOrDefault(SensorInfo(gap = gap))
        return withTrend(raw, result?.readings ?: rawHistory, sensor, now)
    }

    override suspend fun trendPreview(thresholds: TrendThresholds, days: Int): TrendPreview? =
        withContext(Dispatchers.Default) {
            runCatching {
                val all = historyStore.since(System.currentTimeMillis() - days * DAY_MS)
                val (ts, v) = TrendEngine.liveArrays(all, null)
                TrendPreview.compute(ts, v, thresholds)
            }.getOrNull()
        }

    override suspend fun trendModelStatus(): TrendModelStatus? = withContext(Dispatchers.Default) {
        runCatching {
            val now = System.currentTimeMillis()
            fetchMutex.withLock { ensureTrendModel(now) }
            val s = _settings.value
            val check = trendEngine.selfCheck(
                s.forecastCoverage,
                now - SELF_CHECK_DAYS * DAY_MS,
                s.forecastAlgorithm,
                s.forecastHorizonMinutes
            )
            TrendModelStatus(
                samples = trendEngine.modelSize,
                learned = trendEngine.modelLearned,
                extremeDeltas = trendEngine.extremeDeltas(s),
                extremeLearned = trendEngine.extremeLearned(s),
                insidePct = check?.first,
                checked = check?.second ?: 0,
                autoFitNote = trendEngine.autoFitNote(s.forecastAlgorithm)
            )
        }.getOrNull()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var first = true
            while (isActive) {
                // Erster Durchlauf immer (Login/Restore), danach nur wenn faellig: der Hintergrund-Alarm
                // kann denselben Takt bereits bedient haben.
                val waitMs = fetchOnce(onlyIfDue = !first)
                first = false
                // Bis zum naechsten faelligen Abruf warten - oder bis eine Abruf-Einstellung sich aendert.
                withTimeoutOrNull(waitMs) {
                    pullSettingsChanged.receive()
                    do { delay(SETTINGS_SETTLE_MS) } while (pullSettingsChanged.tryReceive().isSuccess)
                }
            }
        }
    }

    /** Tatsaechliches Intervall: Basis-Einstellung, ggf. adaptiv/Nachtmodus (siehe [PollPolicy]). */
    private fun intervalMs(): Long {
        val content = _state.value as? GlucoseState.Content
        val now = System.currentTimeMillis()
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        // Luecke in riskanter Lage: auch nach Abruffehlern gilt der letzte gueltige Stand.
        val last = lastContent
        return PollPolicy.effectiveIntervalMin(
            _settings.value, content?.reading, content?.history.orEmpty(), now, hour,
            content?.trend?.ratePerMin,
            fastFall = content != null && PollPolicy.fastFallDue(_settings.value, content.reading, content.trend),
            gapRisk = last != null &&
                GapPolicy.fastPollDue(_settings.value, last.reading, last.trend, last.sensor.gap, now)
        ) * 60_000L
    }

    /** Wartezeit nach dem letzten Abruf: das Intervall, nach Fehlern ein kurzer, wachsender Retry. */
    private fun waitAfterFetchMs(): Long {
        val interval = intervalMs()
        if (consecutiveFailures <= 0) return interval
        val retry = RETRY_BASE_MS shl (consecutiveFailures - 1).coerceAtMost(6)
        return minOf(interval, retry)
    }

    /** @return Millisekunden bis zum naechsten faelligen automatischen Abruf. */
    private suspend fun fetchOnce(onlyIfDue: Boolean): Long = fetchMutex.withLock {
        val now = System.currentTimeMillis()
        if (onlyIfDue) {
            val since = now - lastFetchAt
            val wait = waitAfterFetchMs()
            if (since in 0 until (wait - DUE_SLACK_MS)) return@withLock (wait - since).coerceAtLeast(1_000L)
        }
        lastFetchAt = now
        val session: Session = sessionStore.load() ?: run {
            _state.value = GlucoseState.LoggedOut; return@withLock intervalMs()
        }
        try {
            val source = selector.forSession(session)
            val reading = source.latest(session)
            // Akkusparen: Verlauf (2 weitere Anfragen) nur gelegentlich holen; die DB sammelt die
            // Einzelwerte ohnehin, der seltene Verlaufsabruf fuellt Luecken wieder auf.
            // Nach einer Luecke und bei Auffaelligkeiten (schneller Abfall, uebergangener Einbruch, offene
            // Rueckfrage) sofort: dann liefert der Server die fehlenden bzw. korrigierten Werte nach.
            val before = lastContent
            val afterGap = before != null && reading.timestampEpochMillis > before.reading.timestampEpochMillis &&
                reading.timestampEpochMillis - before.reading.timestampEpochMillis >= GapPolicy.NOTICE_MS
            val noteworthy = before != null && (before.sensor.suddenDrop != null ||
                before.sensor.bridgedDip != null || before.sensor.openEvents.isNotEmpty())
            val wantHistory = !_settings.value.sparseHistoryFetch || afterGap || noteworthy ||
                now - lastHistoryFetchAt !in 0 until HISTORY_REFRESH_MS
            val fresh = if (wantHistory) {
                runCatching { source.history(session, 12) }
                    .onSuccess { lastHistoryFetchAt = now }
                    .getOrDefault(emptyList())
            } else emptyList()
            // FR-G5: frische Werte + aktuellen Messwert persistieren, Verlauf aus der DB mergen
            // Live-Werte tragen in der DB immer einen Trend != UNKNOWN: daran unterscheidet die
            // Trend-Logik sie von den (geglaetteten) Verlaufspunkten des Servers.
            val stored = if (reading.trend == Trend.UNKNOWN) reading.copy(trend = Trend.STABLE) else reading
            val history = runCatching {
                historyStore.upsertAll(fresh + stored)
                pruneIfDue(now)
                historyStore.since(System.currentTimeMillis() - DISPLAY_WINDOW_MS)
            }.getOrElse { if (fresh.isEmpty()) listOf(reading) else fresh }
            expiredStrikes = 0
            consecutiveFailures = 0
            _sessionLost.value = false
            lastRawReading = reading
            // Abruf hat geklappt: ist der Wert trotzdem alt, meldet der Sensor gerade nichts.
            val next = buildContent(reading, history, now, GapPolicy.gapOf(reading, now, serverReachable = true))
            lastContent = next
            _state.value = next
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (t is SourceException.SessionExpired) {
                // Ein einzelnes 401/403 kann transient sein -> erst nach mehreren, zeitlich getrennten
                // Fehlversuchen die Session verwerfen (FR-A4), dann sichtbar melden (sessionLost).
                if (now - lastStrikeAt >= STRIKE_MIN_GAP_MS || expiredStrikes == 0) {
                    expiredStrikes++
                    lastStrikeAt = now
                }
                if (expiredStrikes >= MAX_EXPIRED_STRIKES) {
                    expiredStrikes = 0
                    sessionStore.clear()
                    _sessionLost.value = true
                    _state.value = GlucoseState.LoggedOut
                    pollJob?.cancel(); pollJob = null
                } else {
                    _state.value = GlucoseState.Error(
                        "Sitzung abgelehnt – neuer Versuch ($expiredStrikes/$MAX_EXPIRED_STRIKES)",
                        last = lastWithGap(now)
                    )
                }
            } else {
                // Netz-/Serverfehler: nicht das volle Intervall abwarten, sondern bald erneut versuchen.
                consecutiveFailures++
                _state.value = GlucoseState.Error(t.message ?: "Abruf fehlgeschlagen", last = lastWithGap(now))
            }
        }
        waitAfterFetchMs()
    }

    /** Letzter gueltiger Stand mit Luecken-Vermerk "Server nicht erreichbar" (fuer Anzeige und Alarm). */
    private fun lastWithGap(now: Long): GlucoseState.Content? {
        val c = lastContent ?: return null
        val next = c.copy(sensor = c.sensor.copy(gap = GapPolicy.gapOf(c.reading, now, serverReachable = false)))
        lastContent = next
        return next
    }

    private companion object {
        const val DISPLAY_WINDOW_MS = 24L * 60 * 60 * 1000   // Anzeige-Fenster fuer den Verlauf
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val OPEN_EVENT_WINDOW_MS = 24L * 60 * 60 * 1000   // Rueckfragen zu Tiefs nur fuer den letzten Tag
        const val MAX_OPEN_EVENTS = 3
        const val DECISION_KEEP_MS = 100L * 24 * 60 * 60 * 1000 // Entscheidungen so lange aufbewahren wie gelernt wird
        const val SELF_CHECK_DAYS = 14L                // Selbstkontrolle des Faechers ueber diesen Zeitraum
        const val PRUNE_EVERY_MS = 60L * 60_000L       // Aufbewahrung hoechstens stuendlich pruefen
        const val HISTORY_REFRESH_MS = 30L * 60_000L   // sparsamer Modus: Verlauf alle 30 min
        const val RETRY_BASE_MS = 45_000L         // erster Wiederholversuch nach Fehler, dann verdoppelnd
        const val SETTINGS_SETTLE_MS = 1_500L     // Regler zur Ruhe kommen lassen
        const val DUE_SLACK_MS = 15_000L          // Toleranz, damit Schleife und Alarm sich nicht doppeln
        const val MAX_EXPIRED_STRIKES = 3         // so viele SessionExpired in Folge bis zum Logout
        const val STRIKE_MIN_GAP_MS = 30_000L     // Fehlversuche muessen zeitlich getrennt sein
    }
}
