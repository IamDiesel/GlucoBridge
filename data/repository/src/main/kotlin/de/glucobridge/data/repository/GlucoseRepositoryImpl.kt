package de.glucobridge.data.repository

import de.glucobridge.core.api.GlucoseSource
import de.glucobridge.core.api.Session
import de.glucobridge.core.api.SourceException
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.DataSourceMode
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.HistoryStore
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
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

    init {
        scope.launch {
            _settings.value = runCatching { settingsStore.load() }.getOrDefault(Settings())
            if (sessionStore.load() != null) {          // FR-A3: Auto-Restore
                _state.value = GlucoseState.Loading
                startPolling()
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
            expiredStrikes = 0
            consecutiveFailures = 0
            _sessionLost.value = false
            _state.value = GlucoseState.LoggedOut
        }
    }

    override suspend fun refreshNow() { fetchOnce(onlyIfDue = false) }

    override suspend fun pollIfDue(): Long = fetchOnce(onlyIfDue = true)

    override suspend fun historySince(sinceEpochMillis: Long): List<GlucoseReading> =
        historyStore.since(sinceEpochMillis)

    override suspend fun clearHistory() {
        // Unter dem Abruf-Lock, damit ein laufender Abruf nicht gleichzeitig hineinschreibt.
        fetchMutex.withLock {
            runCatching { historyStore.clear() }
            trendEngine.reset()       // Gelerntes haengt am Verlauf -> mit loeschen
            lastHistoryFetchAt = 0L   // naechster Abruf holt den Server-Verlauf wieder
            (_state.value as? GlucoseState.Content)?.let {
                _state.value = GlucoseState.Content(it.reading, listOf(it.reading))
            }
        }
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
        // Geaenderte Trend-Einstellung -> Pfeil und Vorschau sofort neu berechnen (ohne neuen Abruf).
        if (trendKey(prev) != trendKey(next)) {
            scope.launch {
                fetchMutex.withLock {
                    val content = _state.value as? GlucoseState.Content ?: return@withLock
                    val raw = lastRawReading?.takeIf {
                        it.timestampEpochMillis == content.reading.timestampEpochMillis
                    } ?: return@withLock
                    _state.value = withTrend(raw, content.history, System.currentTimeMillis())
                }
            }
        }
        // Kuerzere Aufbewahrung gilt sofort, nicht erst beim naechsten Abruf.
        if (prev.historyRetentionDays != next.historyRetentionDays && next.historyRetentionDays > 0) {
            scope.launch { fetchMutex.withLock { pruneIfDue(System.currentTimeMillis(), force = true) } }
        }
    }

    private fun trendKey(s: Settings): String = listOf(
        s.trendSource, s.trendSensitivity, s.trendFallEarlier, s.trendRiseSlight, s.trendRiseStrong,
        s.trendFallSlight, s.trendFallStrong, s.forecastEnabled, s.forecastCoverage, s.extremeEnabled,
        s.extremeMode, s.extremeRarityPermille, s.extremeManualRate
    ).joinToString("|")

    /** Gelerntes Modell bei Bedarf (erstmals, danach alle 6 h) aus dem gespeicherten Verlauf aufbauen. */
    private suspend fun ensureTrendModel(now: Long) {
        if (!trendEngine.modelDue(now)) return
        runCatching { trendEngine.rebuild(historyStore.since(now - TrendEngine.LEARN_WINDOW_MS), now) }
    }

    /**
     * Zustand mit berechnetem Pfeil und Vorschau. Angezeigt wird je nach Einstellung der berechnete
     * oder der Sensor-Pfeil; ohne genug Live-Werte gibt es keinen berechneten Pfeil (UNKNOWN).
     */
    private suspend fun withTrend(raw: GlucoseReading, history: List<GlucoseReading>, now: Long): GlucoseState.Content {
        val s = _settings.value
        val info: TrendInfo? = runCatching {
            if (s.forecastEnabled) ensureTrendModel(now)
            val recent = historyStore.since(raw.timestampEpochMillis - TrendEngine.RECENT_WINDOW_MS)
            trendEngine.evaluate(recent, raw, s)
        }.getOrNull()
        val shown = if (s.trendSource == TrendSource.COMPUTED) raw.copy(trend = info?.computed ?: Trend.UNKNOWN) else raw
        return GlucoseState.Content(shown, history, info)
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
            val check = trendEngine.selfCheck(s.forecastCoverage, now - SELF_CHECK_DAYS * DAY_MS)
            TrendModelStatus(
                samples = trendEngine.modelSize,
                learned = trendEngine.modelLearned,
                extremeDeltas = trendEngine.extremeDeltas(s),
                extremeLearned = trendEngine.extremeLearned(s),
                insidePct = check?.first,
                checked = check?.second ?: 0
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
        return PollPolicy.effectiveIntervalMin(
            _settings.value, content?.reading, content?.history.orEmpty(), now, hour,
            content?.trend?.ratePerMin,
            fastFall = content != null && PollPolicy.fastFallDue(_settings.value, content.reading, content.trend)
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
            val wantHistory = !_settings.value.sparseHistoryFetch ||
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
            _state.value = withTrend(reading, history, now)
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
                        "Sitzung abgelehnt – neuer Versuch ($expiredStrikes/$MAX_EXPIRED_STRIKES)"
                    )
                }
            } else {
                // Netz-/Serverfehler: nicht das volle Intervall abwarten, sondern bald erneut versuchen.
                consecutiveFailures++
                _state.value = GlucoseState.Error(t.message ?: "Abruf fehlgeschlagen")
            }
        }
        waitAfterFetchMs()
    }

    private companion object {
        const val DISPLAY_WINDOW_MS = 24L * 60 * 60 * 1000   // Anzeige-Fenster fuer den Verlauf
        const val DAY_MS = 24L * 60 * 60 * 1000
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
