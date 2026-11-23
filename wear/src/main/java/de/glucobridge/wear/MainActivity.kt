package de.glucobridge.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val staleMs: Long = GlucoseStore.DEFAULT_STALE_MS
)

class MainActivity : ComponentActivity(), DataClient.OnDataChangedListener {

    private var glucose by mutableStateOf<GlucoseData?>(null)
    // Letzter Alarm (warum die Uhr vibriert hat) + Hinweis, falls die Uhr ihn nicht anzeigen darf.
    private var alarm by mutableStateOf<WatchAlarm.Info?>(null)
    private var notificationsOff by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Kaltstart: sofort den gecachten Wert + 6h-Verlauf zeigen (nur neue Werte kommen per Push).
        runCatching {
            val cs = GlucoseStore(this)
            if (cs.has()) {
                val (mts, mvl) = GlucoseHistoryStore(this).load()
                glucose = GlucoseData(cs.value, cs.trend, cs.ts, cs.low, cs.high, cs.unit, mts, mvl, cs.staleMs)
            }
        }
        // Fuer die Alarm-Benachrichtigung der Uhr (die Vibration kommt auch ohne diese Erlaubnis).
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1) }
        }
        setContent { WearApp(glucose, alarm, notificationsOff) }
    }

    override fun onResume() {
        super.onResume()
        alarm = runCatching { WatchAlarm.last(this) }.getOrNull()
        notificationsOff = runCatching {
            !getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        }.getOrDefault(false)
        val dc = Wearable.getDataClient(this)
        dc.addListener(this)
        dc.dataItems.addOnSuccessListener { buffer ->
            for (item in buffer) {
                if (item.uri.path == PATH) onData(DataMapItem.fromDataItem(item).dataMap)
            }
            buffer.release()
        }
        // On-Demand: beim Oeffnen der App einen frischen Wert anfordern (no-op im Push-Modus).
        WearRequester.requestIfOnDemand(this)
    }

    override fun onPause() {
        super.onPause()
        Wearable.getDataClient(this).removeListener(this)
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type == DataEvent.TYPE_CHANGED && e.dataItem.uri.path == PATH) {
                onData(DataMapItem.fromDataItem(e.dataItem).dataMap)
            }
        }
    }

    private fun onData(m: DataMap) {
        val raw = parse(m)
        // Verlauf in den 6h-Cache einmischen und daraus den anzuzeigenden Verlauf lesen.
        val histStore = GlucoseHistoryStore(this)
        runCatching { histStore.merge(raw.histTs, raw.histVal) }
        val (mts, mvl) = runCatching { histStore.load() }.getOrDefault(raw.histTs to raw.histVal)
        glucose = GlucoseData(raw.value, raw.trend, raw.ts, raw.targetLow, raw.targetHigh, raw.unit, mts, mvl, raw.staleMs)
        // Cache immer frisch halten (Tile/Complication lesen daraus) + Refresh anstossen.
        val mode = m.getString("mode") ?: "PUSH"
        runCatching { GlucoseStore(this).save(raw.value, raw.trend, raw.ts, raw.targetLow, raw.targetHigh, raw.unit, mode, raw.staleMs) }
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
        staleMs = m.getLong("staleMs", GlucoseStore.DEFAULT_STALE_MS)
    )
}

@Composable
private fun WearApp(data: GlucoseData?, alarm: WatchAlarm.Info? = null, notificationsOff: Boolean = false) {
    MaterialTheme {
        Scaffold(timeText = { TimeText() }) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (data == null) {
                    Text("Warte auf Daten…", color = Color.White, fontSize = 15.sp)
                } else {
                    val zone = TargetRange(data.targetLow, data.targetHigh).zoneFor(data.value)
                    val hasHistory = data.histVal.size >= 2
                    // Veralteten Wert nie wie einen aktuellen zeigen: grau + Hinweis.
                    val stale = data.ts > 0L && System.currentTimeMillis() - data.ts > data.staleMs
                    val valueColor = if (stale) Color(0xFF9E9E9E) else zoneColor(zone)
                    var cursorIndex by remember(data) { mutableStateOf<Int?>(null) }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = if (stale) formatVal(data.value, data.unit)
                            else "${formatVal(data.value, data.unit)} ${arrow(data.trend)}",
                            color = valueColor,
                            fontSize = if (hasHistory) 38.sp else 44.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (stale) "veraltet · ${age(data.ts)}" else "${unitLabel(data.unit)} · ${age(data.ts)}",
                            color = if (stale) Color(0xFFFFCA28) else Color.White,
                            fontSize = 13.sp
                        )
                        if (alarm != null) {
                            Text(
                                text = "Alarm ${hhmm(alarm.at)} · ${if (alarm.isLow) "Unterzucker" else "Überzucker"}",
                                color = if (alarm.isLow) Color(0xFFEF5350) else Color(0xFFFFCA28),
                                fontSize = 12.sp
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
                                values = data.histVal,
                                targetLow = data.targetLow,
                                targetHigh = data.targetHigh,
                                lineColor = zoneColor(zone),
                                cursorIndex = cursorIndex,
                                onCursor = { cursorIndex = it },
                                modifier = Modifier.fillMaxWidth().height(72.dp)
                            )
                            Spacer(Modifier.height(2.dp))
                            val ci = cursorIndex
                            if (ci != null && ci in data.histVal.indices) {
                                Text(
                                    text = "${hhmm(data.histTs.getOrElse(ci) { 0L })} · " +
                                        formatVal(data.histVal[ci], data.unit),
                                    color = Color.White,
                                    fontSize = 13.sp
                                )
                            } else {
                                Text(
                                    text = "↓${formatVal(data.histVal.min(), data.unit)}  " +
                                        "↑${formatVal(data.histVal.max(), data.unit)}  " +
                                        "Ø${formatVal(data.histVal.average().toInt(), data.unit)}",
                                    color = Color(0xFFBDBDBD),
                                    fontSize = 12.sp
                                )
                            }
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

private fun age(ts: Long): String {
    val m = (System.currentTimeMillis() - ts) / 60_000L
    return when {
        m < 1 -> "gerade eben"
        m == 1L -> "vor 1 min"
        m < 60 -> "vor $m min"
        else -> "vor ${m / 60} h"
    }
}
