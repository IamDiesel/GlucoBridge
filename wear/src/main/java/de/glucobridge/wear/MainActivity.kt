package de.glucobridge.wear

import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import androidx.wear.tiles.TileService
import de.glucobridge.wear.tile.GlucoseTileService
import de.glucobridge.wear.complication.requestComplicationUpdates
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone

private const val PATH = "/glucose"

class GlucoseData(
    val value: Int, val trend: String, val ts: Long,
    val targetLow: Int, val targetHigh: Int, val unit: String,
    val histTs: LongArray = LongArray(0), val histVal: IntArray = IntArray(0),
    val staleMs: Long = GlucoseStore.DEFAULT_STALE_MS,
    val alarmLow: Int = 0, val alarmHigh: Int = 0,     // 0 = Alarm aus
    val forecast: WatchForecast? = null
)

class MainActivity : ComponentActivity(), DataClient.OnDataChangedListener {

    private var glucose by mutableStateOf<GlucoseData?>(null)
    // Letzter Alarm (warum die Uhr vibriert hat) + Hinweis, falls die Uhr ihn nicht anzeigen darf.
    private var alarm by mutableStateOf<WatchAlarm.Info?>(null)
    private var bolusTimers by mutableStateOf<List<WatchTimerItem>>(emptyList())
    private var nextBasal by mutableStateOf<WatchTimerItem?>(null)
    private var notificationsOff by mutableStateOf(false)
    // Aktuelle Zeit als Zustand: laesst "vor X min" und "veraltet" weiterlaufen, solange die App offen ist.
    private var nowMs by mutableStateOf(System.currentTimeMillis())
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            nowMs = System.currentTimeMillis()
            ticker.postDelayed(this, 15_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Kaltstart: sofort den gecachten Wert + 6h-Verlauf zeigen (nur neue Werte kommen per Push).
        runCatching {
            val cs = GlucoseStore(this)
            if (cs.has()) {
                val (mts, mvl) = GlucoseHistoryStore(this).load()
                glucose = GlucoseData(
                    cs.value, cs.trend, cs.ts, cs.low, cs.high, cs.unit, mts, mvl, cs.staleMs,
                    alarmLow = cs.alarmLow, alarmHigh = cs.alarmHigh, forecast = cs.forecast()
                )
            }
        }
        // Erlaubnisse nacheinander erfragen: Benachrichtigung (fuer den Uhr-Alarm; die Vibration kommt
        // auch ohne), dann koerperliche Aktivitaet, Puls und Puls im Hintergrund (Bewegung ans Handy melden).
        requestNextPermission()
        // Zurueckwischen soll sich immer gleich verhalten. Vom App-Menue gestartet legt das System die
        // App beim Zurueckwischen nur in den Hintergrund; von der Kachel gestartet hat es sie dagegen
        // BEENDET - und genau nach diesem Weg blieb die Kachel schwarz. Deshalb hier immer: in den
        // Hintergrund legen statt beenden.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!moveTaskToBack(true)) finish()
            }
        })
        setContent {
            WearApp(
                data = glucose,
                alarm = alarm,
                timers = bolusTimers,
                nextBasal = nextBasal,
                notificationsOff = notificationsOff,
                nowMs = nowMs,
                onOpenTimer = { id ->
                    startActivity(
                        android.content.Intent(this@MainActivity, BolusTimerActivity::class.java)
                            .putExtra(WatchBolusTimer.EXTRA_TIMER_ID, id)
                    )
                },
                onOpenEntry = {
                    startActivity(
                        android.content.Intent(this@MainActivity, WatchEntryActivity::class.java)
                            .putExtra(WatchEntryActivity.EXTRA_MODE, WatchEntryActivity.MODE_MENU)
                    )
                }
            )
        }
    }

    // In diesem App-Start schon erfragte Erlaubnisse - jede hoechstens einmal.
    private val askedPermissions = HashSet<String>()

    private fun requestNextPermission() {
        val notifications = android.Manifest.permission.POST_NOTIFICATIONS
        val next = if (android.os.Build.VERSION.SDK_INT >= 33 && notifications !in askedPermissions &&
            checkSelfPermission(notifications) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifications else ActivityMonitor.nextMissingPermission(this, askedPermissions)
        if (next == null) return
        askedPermissions.add(next)
        runCatching { requestPermissions(arrayOf(next), 1) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Mit jeder neuen Erlaubnis die Anmeldung erneuern, dann die naechste erfragen.
        runCatching { ActivityMonitor.ensureRegistered(this, force = true) }
        requestNextPermission()
    }

    override fun onResume() {
        super.onResume()
        ticker.removeCallbacks(tick)
        tick.run()
        runCatching { ActivityMonitor.ensureRegistered(this) }
        alarm = runCatching { WatchAlarm.last(this) }.getOrNull()
        bolusTimers = runCatching { WatchBolusTimer.loadTimers(this) }.getOrDefault(emptyList())
        nextBasal = runCatching { WatchBolusTimer.loadNextBasal(this) }.getOrNull()
        notificationsOff = runCatching {
            !getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        }.getOrDefault(false)
        val dc = Wearable.getDataClient(this)
        dc.addListener(this)
        dc.dataItems.addOnSuccessListener { buffer ->
            for (item in buffer) {
                when (item.uri.path) {
                    PATH -> onData(DataMapItem.fromDataItem(item).dataMap)
                    WatchBolusTimer.PATH_TIMERS -> {
                        val dm = DataMapItem.fromDataItem(item).dataMap
                        WatchBolusTimer.saveTimers(this, dm)
                        bolusTimers = WatchBolusTimer.loadTimers(this)
                        nextBasal = WatchBolusTimer.loadNextBasal(this)
                    }
                    WatchEntryStore.PATH_CATALOG -> {
                        WatchEntryStore.saveCatalog(this, DataMapItem.fromDataItem(item).dataMap)
                    }
                    WatchEntryStore.PATH_DRAFT_SYNC -> {
                        WatchEntryStore.handleRemoteDraftDataMap(this, DataMapItem.fromDataItem(item).dataMap)
                    }
                }
            }
            buffer.release()
        }
        // On-Demand: beim Oeffnen der App einen frischen Wert anfordern (no-op im Push-Modus).
        WearRequester.requestIfOnDemand(this)
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacks(tick)   // im Hintergrund nicht weiterticken (Akku)
        Wearable.getDataClient(this).removeListener(this)
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED) continue
            when (e.dataItem.uri.path) {
                PATH -> onData(DataMapItem.fromDataItem(e.dataItem).dataMap)
                WatchBolusTimer.PATH_TIMERS -> {
                    WatchBolusTimer.saveTimers(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                    bolusTimers = WatchBolusTimer.loadTimers(this)
                    nextBasal = WatchBolusTimer.loadNextBasal(this)
                }
                WatchEntryStore.PATH_CATALOG -> {
                    WatchEntryStore.saveCatalog(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                }
                WatchEntryStore.PATH_DRAFT_SYNC -> {
                    WatchEntryStore.handleRemoteDraftDataMap(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                }
            }
        }
    }

    private fun onData(m: DataMap) {
        val raw = parse(m)
        // Verlauf in den 6h-Cache einmischen und daraus den anzuzeigenden Verlauf lesen.
        val histStore = GlucoseHistoryStore(this)
        runCatching { histStore.merge(raw.histTs, raw.histVal) }
        val (mts, mvl) = runCatching { histStore.load() }.getOrDefault(raw.histTs to raw.histVal)
        glucose = GlucoseData(
            raw.value, raw.trend, raw.ts, raw.targetLow, raw.targetHigh, raw.unit, mts, mvl, raw.staleMs,
            alarmLow = raw.alarmLow, alarmHigh = raw.alarmHigh, forecast = raw.forecast
        )
        runCatching { GlucoseStore(this).saveAlarmLimits(raw.alarmLow, raw.alarmHigh) }
        // Cache immer frisch halten (Tile/Complication lesen daraus) + Refresh anstossen.
        val mode = m.getString("mode") ?: "PUSH"
        runCatching { GlucoseStore(this).save(raw.value, raw.trend, raw.ts, raw.targetLow, raw.targetHigh, raw.unit, mode, raw.staleMs) }
        runCatching {
            GlucoseStore(this).saveForecast(
                fan = m.getLongArray("fcFan"),
                extreme = m.getLongArray("fcExtreme"),
                stepMinutes = m.getLongArray("fcMinutes"),
                stepFan = m.getLongArray("fcStepFan"),
                stepExtreme = m.getLongArray("fcStepExtreme")
            )
        }
        runCatching { TileService.getUpdater(this).requestUpdate(GlucoseTileService::class.java) }
        requestComplicationUpdates(this)
    }

    private fun parse(m: DataMap): GlucoseData = GlucoseData(
        value = m.getInt("value"),
        trend = m.getString("trend") ?: "UNKNOWN",
        ts = m.getLong("ts"),
        targetLow = m.getInt("targetLow", 70),
        targetHigh = m.getInt("targetHigh", 180),
        unit = m.getString("unit") ?: "MG_DL",
        histTs = m.getLongArray("histTs") ?: LongArray(0),
        histVal = m.getLongArray("histVal")?.let { a -> IntArray(a.size) { a[it].toInt() } } ?: IntArray(0),
        staleMs = m.getLong("staleMs", GlucoseStore.DEFAULT_STALE_MS),
        alarmLow = m.getInt("alarmLow", 0),
        alarmHigh = m.getInt("alarmHigh", 0),
        forecast = WatchForecast.of(
            ts = m.getLong("ts"),
            value = m.getInt("value"),
            minutes = m.getLongArray("fcMinutes"),
            stepFan = m.getLongArray("fcStepFan"),
            stepExtreme = m.getLongArray("fcStepExtreme"),
            legacyFan = m.getLongArray("fcFan"),
            legacyExtreme = m.getLongArray("fcExtreme")
        )
    )
}

private const val ROTARY_PX_PER_STEP = 30f
private const val CURSOR_STOP_MS = 450L   // so lange haelt der Cursor am aktuellen Wert, bevor die Vorschau beginnt

/** Ausschnitt der letzten `hours` Stunden (bezogen auf den neuesten Wert); zu wenig Daten -> alles. */
private fun lastHours(ts: LongArray, values: IntArray, hours: Int): Pair<LongArray, IntArray> {
    if (ts.size != values.size || ts.size < 2) return ts to values
    val cutoff = ts.last() - hours * 3_600_000L
    val from = ts.indexOfFirst { it >= cutoff }.coerceAtLeast(0)
    if (ts.size - from < 2) return ts to values
    return ts.copyOfRange(from, ts.size) to values.copyOfRange(from, values.size)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WearApp(
    data: GlucoseData?, alarm: WatchAlarm.Info? = null, timers: List<WatchTimerItem> = emptyList(),
    nextBasal: WatchTimerItem? = null,
    notificationsOff: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
    onOpenTimer: (String) -> Unit = {},
    onOpenEntry: () -> Unit = {}
) {
    // Angezeigter Zeitraum (Tipp auf die Zeile unter der Kurve schaltet um) und Cursor.
    var rangeHours by remember { mutableStateOf(6) }
    val visible = remember(data, rangeHours) {
        if (data == null) LongArray(0) to IntArray(0) else lastHours(data.histTs, data.histVal, rangeHours)
    }
    val visTs = visible.first
    val visVal = visible.second
    var cursorIndex by remember(data, rangeHours) { mutableStateOf<Int?>(null) }

    // Krone: bewegt den Cursor durch den Verlauf. Dafuer braucht die Flaeche den Fokus.
    val focusRequester = remember { FocusRequester() }
    val rotaryRest = remember { floatArrayOf(0f) }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    // Vorschau nur zu einem frischen Wert, der auch der letzte Punkt der Kurve ist. Der Cursor kann
    // dann ueber den aktuellen Wert hinaus auf ihre drei Punkte (5/10/15 min).
    val staleNow = data != null && data.ts > 0L && nowMs - data.ts > data.staleMs
    val fcActive = if (data == null || staleNow) null
    else forecastFor(data.forecast, visTs, visVal.size)?.takeIf { nowMs - it.anchorTs < FC_MAX_AGE_MS }
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val stopUntil = remember { longArrayOf(0L) }

    MaterialTheme {
        Scaffold(timeText = { TimeText() }) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black)
                    .onRotaryScrollEvent { ev ->
                        val n = visVal.size
                        if (n < 2) return@onRotaryScrollEvent false
                        rotaryRest[0] += ev.verticalScrollPixels
                        val steps = (rotaryRest[0] / ROTARY_PX_PER_STEP).toInt()
                        if (steps != 0) {
                            rotaryRest[0] -= steps * ROTARY_PX_PER_STEP
                            val last = n - 1
                            val maxIdx = if (fcActive != null) last + fcActive.minutes.size else last
                            val current = cursorIndex
                            val cur = (current ?: last).coerceIn(0, maxIdx)
                            val uptime = android.os.SystemClock.uptimeMillis()
                            if (fcActive != null && current == null && steps > 0) {
                                // Erster Dreh nach vorn: Cursor auf den aktuellen Wert setzen und kurz halten.
                                cursorIndex = last
                                stopUntil[0] = uptime + CURSOR_STOP_MS
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            } else if (cur == last && uptime < stopUntil[0]) {
                                // Kurzer Halt am aktuellen Wert: Weiterdrehen wird einen Moment lang verschluckt,
                                // damit klar ist, dass danach die Vorschau beginnt.
                            } else {
                                val stride = maxOf(1, n / 60)      // viele Punkte -> groessere Schritte
                                var next = if (cur > last || (cur == last && steps > 0)) {
                                    cur + (if (steps > 0) 1 else -1)   // Vorschau: Punkt fuer Punkt
                                } else cur + steps * stride
                                // Uebergang Verlauf <-> Vorschau: am aktuellen Wert anhalten.
                                if ((cur < last && next >= last) || (cur > last && next <= last)) {
                                    next = last
                                    if (fcActive != null) {
                                        stopUntil[0] = uptime + CURSOR_STOP_MS
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                }
                                val clampedNext = next.coerceIn(0, maxIdx)
                                cursorIndex = clampedNext
                                // Deutlich schwaecherer Tick auf Vorhersagewerten; Realwerte bleiben unveraendert still.
                                if (clampedNext > last && clampedNext != cur) {
                                    val tick = if (Build.VERSION.SDK_INT >= 34) {
                                        HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                                    } else {
                                        HapticFeedbackConstants.CLOCK_TICK
                                    }
                                    view.performHapticFeedback(tick)
                                }
                            }
                        }
                        true
                    }
                    .focusRequester(focusRequester)
                    .focusable(),
                contentAlignment = Alignment.Center
            ) {
                if (data == null) {
                    Text("Warte auf Daten…", color = Color.White, fontSize = 15.sp)
                } else {
                    val zone = TargetRange(data.targetLow, data.targetHigh).zoneFor(data.value)
                    val hasHistory = visVal.size >= 2
                    // Veralteten Wert nie wie einen aktuellen zeigen: grau + Hinweis.
                    val stale = data.ts > 0L && nowMs - data.ts > data.staleMs
                    val valueColor = if (stale) Color(0xFF9E9E9E) else zoneColor(zone)
                    // Vorschau nur zu einem frischen Wert zeigen.
                    val fcShown = fcActive
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    ) {
                        Box(Modifier.fillMaxWidth()) {
                            Text(
                                text = if (stale) formatVal(data.value, data.unit)
                                else "${formatVal(data.value, data.unit)} ${arrow(data.trend)}",
                                color = valueColor,
                                fontSize = if (hasHistory) 38.sp else 44.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.Center)
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .size(40.dp)
                                    .background(Color(0xFF1E3A5F), CircleShape)
                                    .border(BorderStroke(1.2.dp, Color(0xFF64B5F6)), CircleShape)
                                    .clickable(onClick = onOpenEntry)
                            ) {
                                Text("+", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text(
                            text = if (stale) "veraltet · ${age(data.ts, nowMs)}" else "${unitLabel(data.unit)} · ${age(data.ts, nowMs)}",
                            color = if (stale) Color(0xFFFFCA28) else Color.White,
                            fontSize = 13.sp
                        )
                        // Keine neuen Werte: mit der Vorschau ueberbruecken, solange sie reicht (15 min).
                        val gapMin = if (data.ts > 0L) (nowMs - data.ts) / 60_000.0 else 0.0
                        // Nur solange das Handy "keine Werte" gemeldet hat: das blosse Alter genuegt nicht,
                        // zwischen zwei Pushes altert jeder Wert.
                        val gapAlarm = alarm != null && alarm.title.startsWith(GAP_ALARM_TITLE)
                        val bridge = data.forecast?.takeIf { gapAlarm && it.anchorTs == data.ts && gapMin >= GAP_NOTICE_MIN }
                        val bridgeLo = bridge?.at(bridge.lo, gapMin)
                        val bridgeHi = bridge?.at(bridge.hi, gapMin)
                        if (bridge != null && bridgeLo != null && bridgeHi != null) {
                            val worst = bridge.extreme?.let { bridge.at(it, gapMin) }
                            Text(
                                text = "geschätzt ${formatVal(bridgeLo, data.unit)}–${formatVal(bridgeHi, data.unit)}" +
                                    (if (worst != null) " · extrem ${formatVal(worst, data.unit)}" else ""),
                                color = Color(0xFFFFCA28),
                                fontSize = 12.sp
                            )
                        }
                        if (alarm != null) {
                            // Art des Alarms aus dem Titel ("Unterzucker: …", "Keine Werte seit … min").
                            val what = alarm.title.substringBefore(':').ifBlank { if (alarm.isLow) "Unterzucker" else "Überzucker" }
                            Text(
                                text = "Alarm ${hhmm(alarm.at)} · $what",
                                color = if (alarm.isLow) Color(0xFFEF5350) else Color(0xFFFFCA28),
                                fontSize = 12.sp
                            )
                        }
                        val nextTimer = timers.firstOrNull() ?: nextBasal
                        if (nextTimer != null) {
                            val remMin = ((nextTimer.plannedTime - nowMs) / 60_000L).toInt()
                            val due = remMin <= 0
                            val remText = when {
                                remMin >= 60 -> "${remMin / 60} h ${remMin % 60} min"
                                else -> "$remMin min"
                            }
                            val timerLabel = when (nextTimer.kind) {
                                "SEA_EAT" -> if (due) "⏱ Jetzt essen!" else "⏱ Essen in $remText"
                                "BASAL" -> {
                                    val uStr = if (nextTimer.units % 1.0 == 0.0) String.format("%.0f", nextTimer.units) else String.format("%.1f", nextTimer.units)
                                    if (due) "🕒 Basal $uStr IE fällig!" else "🕒 Basal $uStr IE (${hhmm(nextTimer.plannedTime)})"
                                }
                                else -> {
                                    val uStr = if (nextTimer.units % 1.0 == 0.0) String.format("%.0f", nextTimer.units) else String.format("%.1f", nextTimer.units)
                                    if (due) "💉 $uStr IE fällig!" else "💉 $uStr IE in $remText"
                                }
                            }
                            Text(
                                text = timerLabel,
                                color = if (due) Color(0xFFFFCA28) else Color(0xFF8AB4F8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clickable { onOpenTimer(nextTimer.id) }
                                    .padding(horizontal = 8.dp, vertical = 1.dp)
                            )
                        }
                        if (notificationsOff) {
                            Text(
                                text = "Benachrichtigungen aus: Alarm ohne Anzeige",
                                color = Color(0xFFBDBDBD),
                                fontSize = 10.sp
                            )
                        }
                        if (hasHistory) {
                            Spacer(Modifier.height(6.dp))
                            GlucoseSparkline(
                                values = visVal,
                                times = visTs,
                                targetLow = data.targetLow,
                                targetHigh = data.targetHigh,
                                // Ruhiger Akzent im Zielbereich; ausserhalb faerbt die Kurve sich selbst.
                                lineColor = if (stale) Color(0xFF9E9E9E) else Color(0xFF8AB4F8),
                                valueLabel = { formatVal(it, data.unit) },
                                cursorIndex = cursorIndex,
                                alarmLow = data.alarmLow.takeIf { it > 0 },
                                alarmHigh = data.alarmHigh.takeIf { it > 0 },
                                forecast = fcShown,
                                onCursor = { cursorIndex = it },
                                // Etwas schmaler als der Bildschirm: die Ecken der Kurve laegen sonst im Rund.
                                modifier = Modifier.fillMaxWidth(0.9f).height(78.dp)
                            )
                            // Eine einzige, mittig gesetzte Zeile: am unteren Rand ist das runde Display
                            // schmal, Texte am linken/rechten Rand wuerden abgeschnitten.
                            // Tippen: Cursor ausblenden, sonst Zeitraum 6 h -> 3 h -> 1 h.
                            val ci = cursorIndex
                            Text(
                                text = if (ci != null && ci in visVal.indices) {
                                    "${hhmm(visTs.getOrElse(ci) { 0L })} · ${formatVal(visVal[ci], data.unit)}"
                                } else if (ci != null && fcShown != null && ci - visVal.size in fcShown.minutes.indices) {
                                    // Cursor auf einem Punkt der Vorschau.
                                    val k = ci - visVal.size
                                    "in ${fcShown.minutes[k]} min · ${formatVal(fcShown.mid[k], data.unit)} " +
                                        "(${formatVal(fcShown.lo[k], data.unit)}–${formatVal(fcShown.hi[k], data.unit)})"
                                } else if (fcShown != null && fcShown.minutes.isNotEmpty()) {
                                    // Vorschau statt Durchschnitt; mit Extremlinie ohne Zeitraum (Platz).
                                    val lastK = fcShown.minutes.lastIndex
                                    val hMin = fcShown.minutes[lastK]
                                    val midEnd = formatVal(fcShown.mid[lastK], data.unit)
                                    val ex = fcShown.extreme
                                    if (ex != null && lastK in ex.indices) "$hMin min: $midEnd · extrem ${formatVal(ex[lastK], data.unit)}"
                                    else "${spanLabel(visTs)} · $hMin min: $midEnd"
                                } else {
                                    "${spanLabel(visTs)} · Ø ${formatVal(visVal.average().toInt(), data.unit)}"
                                },
                                color = if (ci != null) Color.White else Color(0xFFBDBDBD),
                                fontSize = 12.sp,
                                modifier = Modifier.clickable {
                                    if (cursorIndex != null) cursorIndex = null
                                    else rangeHours = when (rangeHours) { 6 -> 3; 3 -> 1; else -> 6 }
                                }.padding(horizontal = 10.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun hhmm(ts: Long): String =
    if (ts <= 0L) "" else java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))

private fun formatVal(mgdl: Int, unit: String): String =
    if (unit == GlucoseUnit.MMOL_L.name) String.format("%.1f", mgdl / 18.0182) else mgdl.toString()

private fun unitLabel(unit: String): String =
    if (unit == GlucoseUnit.MMOL_L.name) "mmol/L" else "mg/dL"

private fun arrow(trend: String): String = when (runCatching { Trend.valueOf(trend) }.getOrDefault(Trend.UNKNOWN)) {
    Trend.RISING_QUICK -> "↑"
    Trend.RISING -> "↗"
    Trend.STABLE -> "→"
    Trend.FALLING -> "↘"
    Trend.FALLING_QUICK -> "↓"
    Trend.UNKNOWN -> ""
}

private fun zoneColor(zone: Zone): Color = when (zone) {
    Zone.LOW -> Color(0xFFEF5350)
    Zone.HIGH -> Color(0xFFFFCA28)
    Zone.IN_RANGE -> Color(0xFF66BB6A)
}

/** Dargestellter Zeitraum, z. B. "6 h" oder "40 min". */
private fun spanLabel(ts: LongArray): String {
    if (ts.size < 2) return ""
    val min = ((ts.last() - ts.first()) / 60_000L).coerceAtLeast(0L)
    return if (min < 90) "$min min" else "${(min + 30) / 60} h"
}

private fun age(ts: Long, now: Long = System.currentTimeMillis()): String {
    val m = (now - ts) / 60_000L
    return when {
        m < 1 -> "gerade eben"
        m == 1L -> "vor 1 min"
        m < 60 -> "vor $m min"
        else -> "vor ${m / 60} h"
    }
}
