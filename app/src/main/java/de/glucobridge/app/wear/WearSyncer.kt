package de.glucobridge.app.wear

import android.content.Context
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.PollPolicy
import de.glucobridge.domain.PushPolicy
import de.glucobridge.domain.Settings
import de.glucobridge.domain.TrendConfig
import de.glucobridge.domain.WearHistoryMode
import de.glucobridge.domain.WearMode
import de.glucobridge.domain.WearUrgency
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Schiebt den jeweils aktuellen Messwert per Data Layer an die Uhr (Pfad /glucose). */
class WearSyncer(
    context: Context,
    private val repo: GlucoseRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val appContext = context.applicationContext
    private val dataClient = Wearable.getDataClient(appContext)
    private val nodeClient = Wearable.getNodeClient(appContext)

    // Stand des letzten tatsaechlich abgeschickten Pushs (Basis fuer "relevante Aenderung").
    @Volatile private var lastPushed: GlucoseReading? = null
    @Volatile private var lastPushedZone: Zone? = null
    @Volatile private var lastPushAt = 0L
    @Volatile private var lastFullHistoryAt = 0L

    init {
        scope.launch {
            var lastValueKey = ""
            var lastConfigKey = ""
            var lastMode: WearMode? = null
            combine(repo.state, repo.settings) { st, se -> st to se }.collect { (st, se) ->
                val content = st as? GlucoseState.Content ?: return@collect
                val r = content.reading
                // Pfeil gehoert dazu: aendert er sich durch neue Trend-Einstellungen, soll die Uhr ihn bekommen.
                val valueKey = "${r.valueMgDl}|${r.timestampEpochMillis}|${r.trend.name}"
                // Auch die Vorschau-Schalter gehoeren dazu: ein-/ausschalten soll sofort auf der Uhr ankommen.
                val configKey = "${se.target.lowMgDl}|${se.target.highMgDl}|${se.unit.name}|" +
                    "${alarmLowFor(se)}|${alarmHighFor(se)}|${se.forecastEnabled && se.forecastOnWatch}|" +
                    "${se.extremeEnabled}|${se.trendSource.name}|${se.forecastAlgorithm.name}|${se.forecastHorizonMinutes}"
                val modeChanged = se.wearMode != lastMode
                lastMode = se.wearMode
                val isLow = r.valueMgDl < se.target.lowMgDl
                // PUSH: bei jeder echten Aenderung (optional nur bei relevanter). Unterzucker: IMMER sofort.
                // ON_DEMAND: nur beim Moduswechsel spiegeln, sonst auf Uhr-Anfrage warten (aber Low trotzdem).
                val shouldPush = when {
                    modeChanged -> true
                    isLow -> true
                    se.wearMode != WearMode.PUSH -> false
                    configKey != lastConfigKey -> true
                    valueKey == lastValueKey -> false
                    // Kritisch (ausserhalb, nahe an einer Grenze, schneller Trend): jeder neue Wert sofort,
                    // unabhaengig von Push-Intervall und "nur relevante Aenderungen".
                    PollPolicy.isCritical(se, r, content.trend?.ratePerMin) -> true
                    !pushGapElapsed(content, se) -> false
                    se.wearSignificantOnly -> isSignificant(r, se)
                    else -> true
                }
                if (shouldPush) {
                    lastValueKey = valueKey
                    lastConfigKey = configKey
                    push(content, se, forceUrgent = modeChanged)
                }
            }
        }
    }

    /** Aktuellen Wert + Verlauf sofort an die Uhr senden (Antwort auf eine On-Demand-Anfrage). */
    fun pushCurrent() {
        val content = repo.state.value as? GlucoseState.Content ?: return
        // Die Uhr hat gerade angefragt -> sie ist verbunden und wartet: immer sofort zustellen.
        put(content, repo.settings.value, forceUrgent = true)
    }

    /** Push-Intervall / adaptiver Abstand / Nachtmodus der Uhr: ist der Mindestabstand vorbei? */
    private fun pushGapElapsed(content: GlucoseState.Content, se: Settings): Boolean {
        val now = System.currentTimeMillis()
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val gapMs = PushPolicy.minGapMin(
            se, content.reading, content.history, now, hour, content.trend?.ratePerMin
        ) * 60_000L
        if (gapMs <= 0L) return true
        return now - lastPushAt !in 0 until (gapMs - GAP_SLACK_MS)
    }

    private fun alarmLowFor(se: Settings): Int = if (se.alarmLowEnabled) se.alarmLowMgDl else 0
    private fun alarmHighFor(se: Settings): Int = if (se.alarmHighEnabled) se.alarmHighMgDl else 0

    /** Relevante Aenderung gegenueber dem zuletzt gesendeten Stand? */
    private fun isSignificant(r: GlucoseReading, se: Settings): Boolean {
        val prev = lastPushed ?: return true
        return abs(r.valueMgDl - prev.valueMgDl) >= SIGNIFICANT_DELTA_MG_DL ||
            r.trend != prev.trend ||
            se.target.zoneFor(r.valueMgDl) != lastPushedZone ||
            System.currentTimeMillis() - lastPushAt >= PushPolicy.SIGNIFICANT_MAX_SILENCE_MIN * 60_000L
    }

    private fun push(content: GlucoseState.Content, se: Settings, forceUrgent: Boolean) {
        if (!se.wearSkipWhenDisconnected) { put(content, se, forceUrgent); return }
        // Akkusparen: ohne verbundene Uhr gar nicht erst senden.
        runCatching {
            nodeClient.connectedNodes
                .addOnSuccessListener { nodes ->
                    if (nodes.isNotEmpty()) put(content, se, forceUrgent)
                    else lastFullHistoryAt = 0L   // nach der Pause wieder den kompletten Verlauf schicken
                }
                .addOnFailureListener { put(content, se, forceUrgent) }   // im Zweifel senden
        }.onFailure { put(content, se, forceUrgent) }
    }

    private fun put(content: GlucoseState.Content, se: Settings, forceUrgent: Boolean) {
        val r = content.reading
        val now = System.currentTimeMillis()
        val zone = se.target.zoneFor(r.valueMgDl)
        // Verlaufsfenster fuer die Uhr (chronologisch, gedeckelt). Die Uhr mischt jeden Push in ihren
        // eigenen 6-h-Cache ein, deshalb genuegt im Modus RECENT meist ein kurzes Fenster.
        val sorted = content.history.sortedBy { it.timestampEpochMillis }
        val full = se.wearHistoryMode == WearHistoryMode.FULL || now - lastFullHistoryAt !in 0 until FULL_RESYNC_MS
        val hist = (if (full) sorted else sorted.filter { it.timestampEpochMillis >= now - RECENT_WINDOW_MS })
            .takeLast(MAX_HISTORY_POINTS)
        val rate = content.trend?.ratePerMin
        val urgent = forceUrgent || se.wearUrgency == WearUrgency.ALWAYS || zone != Zone.IN_RANGE ||
            if (rate != null) abs(rate) >= TrendConfig.QUICK_RATE
            else r.trend == Trend.RISING_QUICK || r.trend == Trend.FALLING_QUICK
        // Vorschau fuer die Uhr: je 3 Basiswerte (5/10/15 min) fuer Abwaertskompatibilitaet plus
        // vollstaendige variable Stuetzstellen (15/30/60 min). Leere Arrays = keine Vorschau.
        val fc = content.trend?.forecast?.takeIf { se.forecastOnWatch }
        val fcFan = if (fc == null) IntArray(0) else (fc.mid + fc.lo + fc.hi).toIntArray()
        val fcExtreme = fc?.extreme?.toIntArray() ?: IntArray(0)
        val fcMinutes = fc?.stepMinutes?.toIntArray() ?: IntArray(0)
        val fcStepFan = if (fc == null) IntArray(0) else (fc.stepMid + fc.stepLo + fc.stepHi).toIntArray()
        val fcStepExtreme = fc?.stepExtreme?.toIntArray() ?: IntArray(0)
        runCatching {
            val req = PutDataMapRequest.create(PATH).apply {
                dataMap.putInt("value", r.valueMgDl)
                dataMap.putString("trend", r.trend.name)
                dataMap.putLong("ts", r.timestampEpochMillis)
                dataMap.putInt("targetLow", se.target.lowMgDl)
                dataMap.putInt("targetHigh", se.target.highMgDl)
                dataMap.putString("unit", se.unit.name)
                dataMap.putString("mode", se.wearMode.name)
                // Ab diesem Alter kennzeichnet die Uhr den Wert als veraltet.
                dataMap.putLong("staleMs", PushPolicy.watchStaleThresholdMs(se))
                // Alarmgrenzen fuer die Linien im Verlauf der Uhr (0 = Alarm aus).
                dataMap.putInt("alarmLow", alarmLowFor(se))
                dataMap.putInt("alarmHigh", alarmHighFor(se))
                // Berechnetes Tempo (mg/dL pro Minute; NaN = unbekannt) und Vorschau.
                dataMap.putFloat("rate", rate?.toFloat() ?: Float.NaN)
                dataMap.putBoolean("rateWeak", content.trend?.weak == true)
                dataMap.putLongArray("fcFan", LongArray(fcFan.size) { fcFan[it].toLong() })
                dataMap.putLongArray("fcExtreme", LongArray(fcExtreme.size) { fcExtreme[it].toLong() })
                dataMap.putLongArray("fcMinutes", LongArray(fcMinutes.size) { fcMinutes[it].toLong() })
                dataMap.putLongArray("fcStepFan", LongArray(fcStepFan.size) { fcStepFan[it].toLong() })
                dataMap.putLongArray("fcStepExtreme", LongArray(fcStepExtreme.size) { fcStepExtreme[it].toLong() })
                // Nonce -> Bytes aendern sich immer, onDataChanged feuert auch bei gleichem Wert (Cache-Antwort).
                dataMap.putLong("pushedAt", now)
                dataMap.putLongArray("histTs", LongArray(hist.size) { hist[it].timestampEpochMillis })
                dataMap.putLongArray("histVal", LongArray(hist.size) { hist[it].valueMgDl.toLong() })
            }.asPutDataRequest()
            // Nicht dringende Items darf das System buendeln (spart Funk, kann aber verzoegern).
            if (urgent) req.setUrgent()
            dataClient.putDataItem(req)
            lastPushed = r
            lastPushedZone = zone
            lastPushAt = now
            if (full) lastFullHistoryAt = now
        }
    }

    companion object {
        const val PATH = "/glucose"
        private const val MAX_HISTORY_POINTS = 240
        private const val GAP_SLACK_MS = 15_000L            // Toleranz gegen Takt-Jitter des Abrufs
        private const val SIGNIFICANT_DELTA_MG_DL = 5       // ab dieser Differenz gilt ein Wert als "neu"
        private const val RECENT_WINDOW_MS = 30L * 60_000L  // Modus RECENT: nur die letzten 30 min
        private const val FULL_RESYNC_MS = 60L * 60_000L    // Modus RECENT: kompletter Verlauf stuendlich
    }
}
