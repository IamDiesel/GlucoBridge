package de.glucobridge.domain

import de.glucobridge.core.api.Session
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone
import kotlinx.coroutines.flow.StateFlow

/** Bevorzugte Datenquelle (FR-P7): ALE als Default, REST als Rueckfallebene. */
enum class DataSourceMode { ALE, REST, AUTO }

/** Uebertragung Handy->Uhr: PUSH = jeder neue Wert wird gepusht (immer aktuell);
 *  ON_DEMAND = die Uhr fragt nur beim Hinschauen an (Uhr-Akku sparen). */
enum class WearMode { PUSH, ON_DEMAND }

/** Verlauf an die Uhr: FULL = bei jedem Push komplett; RECENT = nur die letzten Minuten,
 *  komplett nur beim ersten Push und danach in groesseren Abstaenden (kleinere Payload). */
enum class WearHistoryMode { FULL, RECENT }

/** Zustellung an die Uhr: ALWAYS = jeder Push sofort; OUT_OF_RANGE = sofort nur ausserhalb des
 *  Zielbereichs / bei schnellem Trend, sonst darf das System buendeln (kann spuerbar verzoegern). */
enum class WearUrgency { ALWAYS, OUT_OF_RANGE }

/** Zielaktion fuer Power-Taste (Assistent), Pixel Quick Tap, App-Shortcuts & Quick-Settings-Kachel. */
enum class QuickLaunchAction(val label: String) {
    PICKER("Schnellauswahl-Menü"),
    PHOTO("Foto / Kamera"),
    BARCODE("Strichcode scannen"),
    MEAL("Mahlzeit eintragen"),
    FAVORITE("Gericht / Favorit wählen"),
    BOLUS("Bolus eintragen"),
    BASAL("Basal eintragen")
}

/** Darstellungsart fuer Basisinsulin im Glukose-Diagramm. */
enum class BasalChartMode(val label: String) {
    OFF("Aus"),
    ACTIVITY_RATE("Wirkrate (IE/h)"),
    MARKER_ONLY("Nur Marker"),
    REMAINING_DEPOT("Rest-Depot (IE)")
}

/** Auswahl des mathematischen Vorhersage-Modells. */
enum class ForecastAlgorithm(val label: String) {
    HYBRID("Hybrid (Ridge + k-NN)"),
    IMM_SLDS("IMM / SLDS (Zustandsraum)"),
    ENSEMBLE("Kombiniert (Hybrid + IMM)")
}

/** Nutzer-Einstellungen (FR-P1/P4/G4/G6). */
data class Settings(
    val pollIntervalMin: Int = 3,
    val target: TargetRange = TargetRange(),
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val dataSource: DataSourceMode = DataSourceMode.ALE,
    val staleThresholdMin: Int = 10,
    val backgroundEnabled: Boolean = false,
    val wearMode: WearMode = WearMode.PUSH,
    // Alle folgenden Optionen sind einzeln schaltbar, Default = bisheriges Verhalten.
    // ===== PULL: Abruf vom Server aufs Handy =====
    /** Intervall passt sich an: ruhig -> laenger, kritisch -> kuerzer (Basis = pollIntervalMin). */
    val adaptivePolling: Boolean = false,
    /** Verlauf nur gelegentlich vom Server holen statt bei jedem Abruf. */
    val sparseHistoryFetch: Boolean = false,
    /** Nachts (nightStartHour..nightEndHour) mit nightIntervalMin abrufen, solange unkritisch. */
    val nightMode: Boolean = false,
    val nightStartHour: Int = 23,
    val nightEndHour: Int = 6,
    val nightIntervalMin: Int = 15,
    // ===== PUSH: Handy -> Uhr (unabhaengig vom Abruf; siehe [PushPolicy]) =====
    /** Mindestabstand zwischen zwei Pushes; 0 = jeder neue Wert. */
    val wearPushIntervalMin: Int = 0,
    /** Push-Abstand passt sich an: ruhig -> laenger, kritisch -> sofort. */
    val wearAdaptive: Boolean = false,
    /** Nachts (wearNightStartHour..wearNightEndHour) nur alle wearNightIntervalMin pushen, solange unkritisch. */
    val wearNightMode: Boolean = false,
    val wearNightStartHour: Int = 23,
    val wearNightEndHour: Int = 6,
    val wearNightIntervalMin: Int = 15,
    /** Nur bei relevanter Aenderung an die Uhr pushen. */
    val wearSignificantOnly: Boolean = false,
    val wearHistoryMode: WearHistoryMode = WearHistoryMode.FULL,
    val wearUrgency: WearUrgency = WearUrgency.ALWAYS,
    /** Nicht pushen, solange keine Uhr verbunden ist. */
    val wearSkipWhenDisconnected: Boolean = false,
    // ===== ALARM (Handy-Benachrichtigung, optional auch auf der Uhr) =====
    val alarmLowHintEnabled: Boolean = false,
    val alarmLowHintMgDl: Int = 85,
    val alarmLowEnabled: Boolean = false,
    val alarmLowMgDl: Int = 70,
    val alarmHighEnabled: Boolean = false,
    val alarmHighMgDl: Int = 250,
    /** Alarm wiederholen, solange der Wert ausserhalb bleibt; 0 = nicht wiederholen. */
    val alarmRepeatMin: Int = 15,
    /** Wo alarmiert wird - unabhaengig schaltbar (auch nur Uhr oder nur Handy). */
    val alarmOnPhone: Boolean = true,
    val alarmOnWatch: Boolean = true,
    // ===== VERLAUF =====
    /** Gespeicherten Verlauf so viele Tage aufbewahren; 0 = alles behalten (bisheriges Verhalten). */
    val historyRetentionDays: Int = 0,
    // ===== TREND: eigener Pfeil, Vorschau, Extremlinie (siehe Trend.kt) =====
    val trendSource: TrendSource = TrendSource.COMPUTED,
    /** Einfacher Modus: feste Stufe; CUSTOM = die vier Grenzen darunter gelten. */
    val trendSensitivity: TrendSensitivity = TrendSensitivity.SENSITIVE,
    /** Einfacher Modus: Abfall-Grenzen 20 % niedriger als die Anstiegs-Grenzen. */
    val trendFallEarlier: Boolean = true,
    /** Erweiterter Modus: Grenzen in mg/dL pro Minute. */
    val trendRiseSlight: Float = 0.7f,
    val trendRiseStrong: Float = 2.0f,
    val trendFallSlight: Float = 0.55f,
    val trendFallStrong: Float = 1.6f,
    /** Vorschau (Faecher fuer 5/10/15 min) berechnen und auf dem Handy zeigen. */
    val forecastEnabled: Boolean = true,
    /** Verwendetes Vorhersage-Modell (Hybrid, IMM/SLDS oder Ensemble). */
    val forecastAlgorithm: ForecastAlgorithm = ForecastAlgorithm.HYBRID,
    /** Gewaehlter Vorhersage-Horizont in Minuten (15, 30 oder 60). */
    val forecastHorizonMinutes: Int = 15,
    /** Kontext (Bolus-IOB, KH, Sport/Puls von der Uhr) in die Vorschau einbeziehen. */
    val forecastContextEnabled: Boolean = true,
    /** Vorschau auch an die Uhr uebertragen (Uhr-App und Kachel). */
    val forecastOnWatch: Boolean = true,
    /** Breite des Faechers: 80 = 8 von 10 Faellen, 90 = 9 von 10. */
    val forecastCoverage: Int = 80,
    /** Extremlinie bei fallendem Pfeil zeigen. */
    val extremeEnabled: Boolean = true,
    val extremeMode: ExtremeMode = ExtremeMode.LEARNED,
    /** Gelernte Extremlinie: so selten (Promille aller Zeitpunkte) ging es noch schneller runter. */
    val extremeRarityPermille: Int = 5,
    /** Feste Extremlinie: Tempo in mg/dL pro Minute. */
    val extremeManualRate: Float = TrendConfig.EXTREME_RATE_DEFAULT,
    /** PULL: bei fallendem Pfeil und Tief-Grenze in Reichweite jede Minute abrufen (siehe PollPolicy.fastFallDue). */
    val fastPollOnFall: Boolean = true,
    // ===== SENSORSTOERUNGEN UND LUECKEN (siehe Sensor.kt) =====
    /** Live-Werte, denen der Server-Verlauf widerspricht, und kurze Einbrueche mit sofortiger Erholung bereinigen. */
    val sensorCleanup: Boolean = true,
    /** Alarm, wenn in riskanter Lage (fallend, Tief-Grenze in Reichweite) keine Werte mehr kommen. */
    val gapAlarmEnabled: Boolean = true,
    /** Systemfarben (Material You) statt festem Petrol-Schema verwenden (Android 12+). */
    val dynamicColor: Boolean = false,
    // ===== DIAGRAMM-MARKEN, SCHNELLEINGABE & ANDROID AUTO =====
    val chartShowMeals: Boolean = true,
    val chartShowBolus: Boolean = true,
    val chartShowBasal: Boolean = true,
    val chartBasalMode: BasalChartMode = BasalChartMode.ACTIVITY_RATE,
    val glucoseQuickFab: Boolean = true,
    val quickTriggerAction: QuickLaunchAction = QuickLaunchAction.PICKER,
    val quickTapLauncherEnabled: Boolean = false,
    val androidAutoAlerts: Boolean = true,
    val androidAutoMediaWidget: Boolean = false,
    val androidAutoStatusNotification: Boolean = true,
    // ===== WECKER & ERINNERUNGEN (Basisinsulin, SEA & Split-Bolus) =====
    val basalReminderEnabled: Boolean = false,
    val reminderOnPhone: Boolean = true,
    val reminderOnWatch: Boolean = true,
    val reminderUseAlarmSound: Boolean = false,
    val basalReminderSnoozeMin: Int = 15,
    val basalReminderRepeatMin: Int = 0,
    val bolusTimerSnoozeMin: Int = 15
)

/**
 * PULL: bestimmt das tatsaechliche Abrufintervall (Server -> Handy) aus Basis-Intervall,
 * adaptivem Modus und Nachtmodus. Hat nichts mit dem Push an die Uhr zu tun (siehe [PushPolicy]).
 * Grundsatz: in kritischen Lagen wird nie langsamer abgerufen als das eingestellte Intervall.
 */
object PollPolicy {
    const val NEAR_LIMIT_MG_DL = 15        // so nah an einer Zielgrenze gilt als kritisch
    const val CALM_MARGIN_MG_DL = 20       // Mindestabstand zu beiden Grenzen fuer "ruhig"
    const val CALM_MAX_DELTA_MG_DL = 10    // max. Schwankung im Ruhefenster
    // Laenger als zwei gestreckte Intervalle (2 x 15 min): sonst laege bei 15-min-Takt nur noch
    // EIN Wert im Fenster, "ruhig" wuerde verneint und das Intervall wuerde hin- und herspringen.
    const val CALM_WINDOW_MS = 35L * 60_000L
    const val CALM_FACTOR = 3              // ruhig: Basis x3 ...
    const val CALM_CAP_MIN = 15            // ... aber hoechstens 15 min (ausser Basis ist groesser)
    const val STALE_MARGIN_MIN = 3         // Puffer ueber dem laengsten Intervall fuer "veraltet"
    const val FAST_FALL_REACH_MIN = 20     // dichter Abruf, wenn die Tief-Grenze so schnell erreichbar ist

    /**
     * Ausserhalb/nahe am Rand des Zielbereichs oder schneller Trend. Ist das berechnete Tempo bekannt
     * ([ratePerMin], mg/dL pro Minute), zaehlt die feste Schwelle [TrendConfig.QUICK_RATE] - so aendern die
     * einstellbaren Anzeige-Grenzen des Pfeils nichts an Abruf und Push.
     */
    fun isCritical(s: Settings, r: GlucoseReading, ratePerMin: Double? = null): Boolean =
        s.target.zoneFor(r.valueMgDl) != Zone.IN_RANGE ||
            r.valueMgDl - s.target.lowMgDl < NEAR_LIMIT_MG_DL ||
            s.target.highMgDl - r.valueMgDl < NEAR_LIMIT_MG_DL ||
            if (ratePerMin != null) kotlin.math.abs(ratePerMin) >= TrendConfig.QUICK_RATE
            else r.trend == Trend.RISING_QUICK || r.trend == Trend.FALLING_QUICK

    /**
     * "Bei Abfall jede Minute abrufen": der berechnete Pfeil faellt UND die Tief-Grenze (Alarmgrenze,
     * sonst untere Zielgrenze) ist im Extremfall binnen [FAST_FALL_REACH_MIN] Minuten erreichbar. So laeuft
     * der dichte Abruf nur, wenn es darauf ankommt - nicht bei jedem Abfall aus grosser Hoehe.
     */
    fun fastFallDue(s: Settings, r: GlucoseReading, info: TrendInfo?): Boolean {
        if (!s.fastPollOnFall || info == null) return false
        if (info.computed != Trend.FALLING && info.computed != Trend.FALLING_QUICK) return false
        val limit = if (s.alarmLowEnabled) s.alarmLowMgDl else s.target.lowMgDl
        val fc = info.forecast
        if (fc != null && fc.extreme != null) {
            val minutes = fc.extremeMinutesTo(limit)
            return minutes != null && minutes <= FAST_FALL_REACH_MIN
        }
        // Ohne Extremlinie (Vorschau aus): mit dem Vorgabe-Tempo rechnen.
        return r.valueMgDl - limit <= TrendConfig.EXTREME_RATE_DEFAULT * FAST_FALL_REACH_MIN
    }

    /** Stabiler Trend, deutlich im Zielbereich und im Ruhefenster (35 min) kaum Bewegung. */
    fun isCalm(s: Settings, r: GlucoseReading, history: List<GlucoseReading>, nowMillis: Long): Boolean {
        if (r.trend != Trend.STABLE) return false
        if (r.valueMgDl - s.target.lowMgDl < CALM_MARGIN_MG_DL) return false
        if (s.target.highMgDl - r.valueMgDl < CALM_MARGIN_MG_DL) return false
        val recent = history.filter { it.timestampEpochMillis >= nowMillis - CALM_WINDOW_MS }
        if (recent.size < 2) return false
        return recent.all { kotlin.math.abs(it.valueMgDl - r.valueMgDl) <= CALM_MAX_DELTA_MG_DL }
    }

    /** Liegt die Stunde im Zeitfenster? (auch ueber Mitternacht, z. B. 23 -> 6) */
    fun inWindow(startHour: Int, endHour: Int, hourOfDay: Int): Boolean = when {
        startHour == endHour -> false
        startHour < endHour -> hourOfDay >= startHour && hourOfDay < endHour
        else -> hourOfDay >= startHour || hourOfDay < endHour
    }

    /** Laengstes Intervall, das mit diesen Einstellungen auftreten kann. */
    fun maxIntervalMin(s: Settings): Int {
        var m = s.pollIntervalMin
        if (s.adaptivePolling) m = maxOf(m, minOf(s.pollIntervalMin * CALM_FACTOR, CALM_CAP_MIN))
        if (s.nightMode) m = maxOf(m, s.nightIntervalMin)
        return m
    }

    /**
     * Ab wann ein Wert als veraltet gilt: die eingestellte Schwelle, mindestens aber das laengste
     * moegliche Intervall plus Puffer - sonst wuerde jeder Wert zwischen zwei Abrufen "veralten".
     */
    fun staleThresholdMs(s: Settings): Long =
        maxOf(s.staleThresholdMin, maxIntervalMin(s) + STALE_MARGIN_MIN) * 60_000L

    fun effectiveIntervalMin(
        s: Settings,
        reading: GlucoseReading?,
        history: List<GlucoseReading>,
        nowMillis: Long,
        hourOfDay: Int,
        ratePerMin: Double? = null,
        fastFall: Boolean = false,
        gapRisk: Boolean = false
    ): Int {
        val base = s.pollIntervalMin
        // Keine neuen Werte in riskanter Lage (siehe [GapPolicy.fastPollDue]): jede Minute nachfragen.
        if (gapRisk) return 1
        // Ohne (aktuellen) Wert kein verlaessliches Bild -> beim eingestellten Intervall bleiben.
        if (reading == null || reading.isStale(nowMillis, staleThresholdMs(s))) return base
        // Abfall mit Tief-Grenze in Reichweite (siehe [fastFallDue]): jede Minute abrufen.
        if (fastFall) return 1
        if (isCritical(s, reading, ratePerMin)) return if (s.adaptivePolling) maxOf(1, base / 2) else base
        var result = base
        if (s.adaptivePolling && isCalm(s, reading, history, nowMillis)) {
            result = maxOf(base, minOf(base * CALM_FACTOR, CALM_CAP_MIN))
        }
        if (s.nightMode && inWindow(s.nightStartHour, s.nightEndHour, hourOfDay)) {
            result = maxOf(result, s.nightIntervalMin)
        }
        return result
    }
}

/**
 * PUSH: bestimmt den Mindestabstand zwischen zwei Pushes vom Handy an die Uhr. Aendert nichts am
 * Abruf vom Server - das Handy hat weiter den aktuellen Wert, nur die Uhr wird seltener versorgt.
 * In kritischen Lagen (und bei Unterzucker ohnehin) wird jeder neue Wert sofort gepusht.
 */
object PushPolicy {
    const val SIGNIFICANT_MAX_SILENCE_MIN = 10   // "nur relevante Aenderungen": spaetestens dann senden

    /** Laengster Push-Abstand, der mit diesen Einstellungen auftreten kann. */
    fun maxGapMin(s: Settings): Int {
        var g = s.wearPushIntervalMin
        if (s.wearAdaptive) {
            val base = maxOf(s.wearPushIntervalMin, s.pollIntervalMin)
            g = maxOf(g, minOf(base * PollPolicy.CALM_FACTOR, PollPolicy.CALM_CAP_MIN))
        }
        if (s.wearNightMode) g = maxOf(g, s.wearNightIntervalMin)
        if (s.wearSignificantOnly) g = maxOf(g, SIGNIFICANT_MAX_SILENCE_MIN)
        return g
    }

    /** Ab wann die Uhr einen Wert als veraltet kennzeichnet: laengster Abruf- plus Push-Abstand plus Puffer. */
    fun watchStaleThresholdMs(s: Settings): Long = maxOf(
        PollPolicy.staleThresholdMs(s),
        (PollPolicy.maxIntervalMin(s) + maxGapMin(s) + PollPolicy.STALE_MARGIN_MIN) * 60_000L
    )

    fun minGapMin(
        s: Settings,
        reading: GlucoseReading,
        history: List<GlucoseReading>,
        nowMillis: Long,
        hourOfDay: Int,
        ratePerMin: Double? = null
    ): Int {
        if (PollPolicy.isCritical(s, reading, ratePerMin)) return 0
        var gap = s.wearPushIntervalMin
        if (s.wearAdaptive && PollPolicy.isCalm(s, reading, history, nowMillis)) {
            // Basis ist das Push-Intervall; steht es auf "jeder neue Wert", zaehlt der Abruftakt.
            val base = maxOf(s.wearPushIntervalMin, s.pollIntervalMin)
            gap = maxOf(gap, minOf(base * PollPolicy.CALM_FACTOR, PollPolicy.CALM_CAP_MIN))
        }
        if (s.wearNightMode && PollPolicy.inWindow(s.wearNightStartHour, s.wearNightEndHour, hourOfDay)) {
            gap = maxOf(gap, s.wearNightIntervalMin)
        }
        return gap
    }
}

/** Erlaubte Polling-Stufen: 1..15 in 1er-, 15..60 in 5er-Schritten (FR-P1). */
object PollInterval {
    val allowed: List<Int> = (1..15).toList() + (20..60 step 5).toList()
    fun sanitize(value: Int): Int = allowed.minByOrNull { kotlin.math.abs(it - value) } ?: 5
}

/** Persistente Sitzung — In-Memory (M0), verschluesselt (M1). Genau EIN aktiver Account (FR-A7/A8). */
interface SessionStore {
    suspend fun load(): Session?
    suspend fun save(session: Session)
    suspend fun clear()
}

/** Persistenter Verlauf (FR-G5). Genau EIN aktiver Account -> clear() beim Logout. */
interface HistoryStore {
    suspend fun upsertAll(readings: List<GlucoseReading>)
    suspend fun since(sinceEpochMillis: Long): List<GlucoseReading>
    suspend fun between(fromEpochMillis: Long, toEpochMillis: Long): List<GlucoseReading>
    suspend fun countBetween(fromEpochMillis: Long, toEpochMillis: Long): Int
    /** Aeltester gespeicherter Zeitstempel, null wenn leer. */
    suspend fun oldestTimestamp(): Long?
    /** Aufbewahrung: alles vor dem Stichtag entfernen. */
    suspend fun deleteOlderThan(cutoffEpochMillis: Long)
    suspend fun clear()
}

/** Persistente Nutzer-Einstellungen (FR-P). */
interface SettingsStore {
    suspend fun load(): Settings
    suspend fun save(settings: Settings)
}

/** UI-naher Zustand des Glukose-Stroms (FR-S1). */
sealed interface GlucoseState {
    data object LoggedOut : GlucoseState
    data object Loading : GlucoseState
    /**
     * [reading] ist immer der gemessene Wert. [history] ist bereinigt (siehe [SensorCleanup]).
     * [trend]: berechnetes Tempo, Pfeil und Vorschau zum aktuellen Wert (null = zu wenige Live-Werte).
     * [sensor]: Luecke, Auffaelligkeiten und offene Rueckfragen zu Tiefs.
     */
    data class Content(
        val reading: GlucoseReading,
        val history: List<GlucoseReading> = emptyList(),
        val trend: TrendInfo? = null,
        val sensor: SensorInfo = SensorInfo()
    ) : GlucoseState
    /**
     * duringLogin = der Login selbst schlug fehl (-> Login-Formular); sonst ein Abruffehler.
     * [last] = letzter gueltiger Stand (mit Luecken-Vermerk), damit Anzeige und Alarm weiterrechnen koennen.
     */
    data class Error(
        val message: String,
        val duringLogin: Boolean = false,
        val last: Content? = null
    ) : GlucoseState
}

/** Zentrale, quellenunabhaengige Fassade fuer die Praesentation. */
interface GlucoseRepository {
    val state: StateFlow<GlucoseState>
    val settings: StateFlow<Settings>
    val aleAvailable: Boolean
    /** true, wenn die Sitzung serverseitig verworfen wurde (nicht bei manuellem Logout). */
    val sessionLost: StateFlow<Boolean>
    suspend fun login(email: String, password: String)
    suspend fun logout()
    suspend fun refreshNow()
    /**
     * Automatischer Takt (Poll-Schleife + Hintergrund-Alarm): holt nur, wenn seit dem letzten
     * Abruf ein Intervall vergangen ist. Rueckgabe: Millisekunden bis zum naechsten faelligen Abruf.
     */
    suspend fun pollIfDue(): Long
    /** Gespeicherter Verlauf ab einem Zeitpunkt (fuer Ansichten ueber die 24 h des Zustands hinaus). */
    suspend fun historySince(sinceEpochMillis: Long): List<GlucoseReading>
    /** Gespeicherter Verlauf in einem Zeitfenster [fromEpochMillis, toEpochMillis]. */
    suspend fun historyBetween(fromEpochMillis: Long, toEpochMillis: Long): List<GlucoseReading> =
        historySince(fromEpochMillis).filter { it.timestampEpochMillis <= toEpochMillis }
    /** Gespeicherten Verlauf loeschen (Sitzung und Einstellungen bleiben). */
    suspend fun clearHistory()
    fun updateSettings(transform: (Settings) -> Settings)
    /** Reiter "Trend": was haetten diese Pfeil-Grenzen in den letzten [days] Tagen bewirkt? */
    suspend fun trendPreview(thresholds: TrendThresholds, days: Int = 14): TrendPreview? = null
    /** Reiter "Trend": Stand des gelernten Modells, aktuelle Extremlinie, Selbstkontrolle des Faechers. */
    suspend fun trendModelStatus(): TrendModelStatus? = null
    /** Tief-Ereignisse der letzten [days] Tage (aus den gemessenen Werten), aelteste zuerst. */
    suspend fun lowEvents(days: Int = 14): List<LowEvent> = emptyList()
    /** Entscheidung zu einem Tief: Fehlalarm / war echt; OPEN nimmt die Entscheidung zurueck. */
    suspend fun setLowVerdict(startTs: Long, endTs: Long, verdict: LowVerdict) {}
    /** Exportiert alle lokal gespeicherten Glukosewerte und Tief-Bewertungen fuer das Voll-Backup. */
    suspend fun exportHistoryBackup(): Pair<List<GlucoseReading>, List<LowDecision>> =
        emptyList<GlucoseReading>() to emptyList()
    /** Stellt Glukosewerte und Tief-Bewertungen aus einem Voll-Backup ohne Dubletten wieder her. */
    suspend fun restoreHistoryBackup(
        readings: List<GlucoseReading>,
        lowDecisions: List<LowDecision>
    ): Pair<Int, Int> = 0 to 0
}

/** NO_DATA: in riskanter Lage kommen keine Werte mehr (siehe [GapPolicy]). */
enum class AlarmKind { LOW, LOW_HINT, HIGH, NO_DATA }

/** ALARM: wann ein Unter-/Ueberzucker-Alarm ausgeloest wird (reine Logik, ohne Android). */
object AlarmPolicy {
    /** Welcher Alarm gilt fuer diesen Wert? Veraltete Werte loesen nie aus. */
    fun kindFor(s: Settings, r: GlucoseReading, nowMillis: Long): AlarmKind? {
        if (r.isStale(nowMillis, PollPolicy.staleThresholdMs(s))) return null
        return when {
            s.alarmLowEnabled && r.valueMgDl <= s.alarmLowMgDl -> AlarmKind.LOW
            s.alarmLowHintEnabled && r.valueMgDl <= s.alarmLowHintMgDl -> AlarmKind.LOW_HINT
            s.alarmHighEnabled && r.valueMgDl >= s.alarmHighMgDl -> AlarmKind.HIGH
            else -> null
        }
    }

    /**
     * Alarm "keine Werte": hat Vorrang, sobald in riskanter Lage seit 5 Minuten nichts mehr kommt - auch
     * wenn der letzte Wert inzwischen als veraltet gilt und [kindFor] deshalb schweigt.
     */
    fun gapKind(s: Settings, r: GlucoseReading, info: TrendInfo?, gap: SensorGap?, nowMillis: Long): AlarmKind? =
        if (GapPolicy.alarmDue(s, r, info, gap, nowMillis)) AlarmKind.NO_DATA else null

    /** Hoerbar ausloesen? Neu aufgetreten, Eskalation (Hinweis -> Warnung) oder Wiederholzeit abgelaufen. */
    fun shouldFire(
        s: Settings, kind: AlarmKind, activeKind: AlarmKind?,
        lastFiredAtMillis: Long, snoozed: Boolean, nowMillis: Long
    ): Boolean {
        val isDeescalation = (activeKind == AlarmKind.LOW || activeKind == AlarmKind.NO_DATA) && kind == AlarmKind.LOW_HINT
        if (kind != activeKind && !isDeescalation) return true
        if (snoozed) return false
        return s.alarmRepeatMin > 0 && nowMillis - lastFiredAtMillis >= s.alarmRepeatMin * 60_000L
    }
}
