package de.glucobridge.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.LowEvent
import de.glucobridge.domain.LowHint
import de.glucobridge.domain.LowVerdict
import de.glucobridge.domain.Settings
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DAY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM. HH:mm")

private fun fmtDayTime(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DAY_TIME)

/** Kurzer Stand eines Tiefs fuer die Liste. */
private fun statusLabel(e: LowEvent): String = when (e.verdict) {
    LowVerdict.FALSE_ALARM -> "Fehlalarm"
    LowVerdict.REAL -> "Echt (bestätigt)"
    LowVerdict.OPEN -> when {
        e.ongoing -> "läuft noch"
        e.hint == LowHint.SERVER -> "Offen – vom Server korrigiert"
        e.hint == LowHint.SHAPE -> "Offen – Form spricht für Fehlalarm"
        else -> "Tief"
    }
}

/** Warum das Tief vermutlich (nicht) echt war - ein Satz. */
private fun reasonText(e: LowEvent, settings: Settings): String {
    val unit = settings.unit
    val measured = "Gemessen ${formatGlucose(e.minValue, unit)} ${unitLabel(unit)}."
    val corrected = e.correctedMin?.let { formatGlucose(it, unit) }
    return when (e.hint) {
        LowHint.SERVER -> "$measured Der Server hat die Werte nachträglich korrigiert" +
            (if (corrected != null) " – tiefster Wert danach $corrected." else ".")
        LowHint.SHAPE -> "$measured Der Wert ist eingebrochen und hat sich sofort erholt – typisch für Druck " +
            "auf dem Sensor. Der Server hat (noch) nicht korrigiert" +
            (if (corrected != null) "; ohne den Einbruch wären es etwa $corrected." else ".")
        LowHint.NONE -> "$measured Kein Hinweis auf eine Sensorstörung."
    }
}

/**
 * Rueckfrage auf dem Hauptbildschirm: ein Tief, das vermutlich ein Fehlalarm war. Die Korrektur gilt
 * vorlaeufig schon (sonst waeren Pfeil und Vorschau falsch); hier wird sie bestaetigt oder verworfen.
 */
@Composable
internal fun LowEventCard(
    event: LowEvent,
    settings: Settings,
    onVerdict: (LowVerdict) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "Tief um ${fmtTime(event.minTs)} – vermutlich Fehlalarm",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(2.dp))
            Text(reasonText(event, settings), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(6.dp))
            LowPreview(event, settings, Modifier.fillMaxWidth().height(96.dp))
            Spacer(Modifier.height(4.dp))
            Text(
                "Grau gestrichelt: gemessen · Linie: korrigiert. Die Korrektur gilt vorläufig – bitte bestätigen.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onVerdict(LowVerdict.FALSE_ALARM) }) { Text("Fehlalarm") }
                OutlinedButton(onClick = { onVerdict(LowVerdict.REAL) }) { Text("War echt") }
            }
        }
    }
}

/** Kleine Vorschau: gemessene Werte (grau gestrichelt, Tief-Werte rot) gegen den korrigierten Verlauf. */
@Composable
internal fun LowPreview(event: LowEvent, settings: Settings, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val onSurface = MaterialTheme.colorScheme.onSurface
    val lowColor = zoneColor(Zone.LOW)
    val unit = settings.unit
    Canvas(modifier) {
        val raw = event.raw
        val fixed = event.corrected
        if (raw.size < 2) return@Canvas
        val tA = raw.first().timestampEpochMillis
        val tB = raw.last().timestampEpochMillis
        if (tB <= tA) return@Canvas
        val textSize = 10.sp.toPx()
        val left = 4f
        val right = size.width - 4f
        val top = textSize + 6f
        val bottom = size.height - (textSize + 6f)
        if (bottom <= top) return@Canvas
        var minV = event.limit
        var maxV = event.limit
        for (r in raw) { minV = minOf(minV, r.valueMgDl); maxV = maxOf(maxV, r.valueMgDl) }
        for (r in fixed) { minV = minOf(minV, r.valueMgDl); maxV = maxOf(maxV, r.valueMgDl) }
        val lowEdge = minV - 5f
        val span = (maxV + 5f - lowEdge).coerceAtLeast(20f)
        fun x(t: Long): Float = left + (right - left) * (t - tA).toFloat() / (tB - tA).toFloat()
        fun y(v: Int): Float = top + (bottom - top) * (1f - (v - lowEdge) / span)
        fun path(list: List<GlucoseReading>): Path {
            val p = Path()
            var started = false
            for (r in list) {
                if (r.timestampEpochMillis < tA || r.timestampEpochMillis > tB) continue
                val px = x(r.timestampEpochMillis)
                val py = y(r.valueMgDl)
                if (started) p.lineTo(px, py) else p.moveTo(px, py)
                started = true
            }
            return p
        }
        // Tief-Grenze
        val ly = y(event.limit)
        drawLine(
            lowColor.copy(alpha = 0.7f), Offset(left, ly), Offset(right, ly), 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
        )
        // Gemessen: grau gestrichelt, Werte im Tief rot.
        drawPath(
            path(raw), muted,
            style = Stroke(width = 2f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 6f), 0f))
        )
        for (r in raw) {
            val low = r.valueMgDl <= event.limit
            drawCircle(if (low) lowColor else muted, if (low) 4f else 2.5f, Offset(x(r.timestampEpochMillis), y(r.valueMgDl)))
        }
        // Korrigiert: durchgezogen.
        if (fixed.size >= 2) {
            drawPath(path(fixed), accent, style = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val canvas = drawContext.canvas.nativeCanvas
        val paint = Paint().apply { isAntiAlias = true; this.textSize = textSize }
        // Tiefster gemessener Wert mit Zahl, Grenze rechts, Uhrzeiten unten.
        paint.color = lowColor.toArgb(); paint.textAlign = Paint.Align.CENTER; paint.isFakeBoldText = true
        val mx = x(event.minTs).coerceIn(left + 14f, right - 14f)
        canvas.drawText(formatGlucose(event.minValue, unit), mx, (y(event.minValue) + textSize + 5f).coerceAtMost(size.height - 2f), paint)
        paint.isFakeBoldText = false
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Grenze ${formatGlucose(event.limit, unit)}", right, ly - 4f, paint)
        paint.color = onSurface.copy(alpha = 0.7f).toArgb()
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(fmtTime(tA), left, textSize, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(fmtTime(tB), right, textSize, paint)
    }
}

/**
 * Tief-Ereignisse der letzten 14 Tage nachtraeglich bearbeiten: als Fehlalarm markieren (auch solche, die
 * der Server nicht erkannt hat), als echt bestaetigen oder eine Entscheidung zuruecknehmen.
 */
@Composable
internal fun LowEventsDialog(vm: GlucoseViewModel, settings: Settings, onDismiss: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val readingTs = (state as? GlucoseState.Content)?.reading?.timestampEpochMillis ?: 0L
    var version by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    val events by produceState<List<LowEvent>?>(null, version, readingTs, settings.alarmLowEnabled, settings.alarmLowMgDl) {
        value = runCatching { vm.lowEvents(14) }.getOrDefault(emptyList())
    }
    fun decide(e: LowEvent, verdict: LowVerdict) {
        scope.launch {
            vm.setLowVerdict(e, verdict).join()
            version++
        }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
        title = { Text("Tief-Ereignisse") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Letzte 14 Tage. Fehlalarm: die Werte werden für Verlauf, Kennzahlen, Pfeil, Vorschau und " +
                        "Lernen ersetzt. War echt: die Messwerte bleiben – auch wenn der Server sie geglättet hat. " +
                        "Der Export enthält immer die Messwerte.",
                    style = MaterialTheme.typography.bodySmall, color = muted
                )
                Spacer(Modifier.height(8.dp))
                val list = events
                when {
                    list == null -> Text("Lädt …", style = MaterialTheme.typography.bodyMedium)
                    list.isEmpty() -> Text("Keine Tiefs in diesem Zeitraum.", style = MaterialTheme.typography.bodyMedium)
                    else -> list.asReversed().forEach { e ->
                        val open = expanded == e.startTs
                        Column(Modifier.fillMaxWidth().clickable { expanded = if (open) null else e.startTs }.padding(vertical = 8.dp)) {
                            Row {
                                Text(
                                    "${fmtDayTime(e.minTs)}  ·  ${formatGlucose(e.minValue, settings.unit)}",
                                    style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    statusLabel(e), style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        e.verdict == LowVerdict.FALSE_ALARM -> muted
                                        e.verdict == LowVerdict.OPEN && e.hint != LowHint.NONE && !e.ongoing -> MaterialTheme.colorScheme.primary
                                        else -> zoneColor(Zone.LOW)
                                    }
                                )
                            }
                            if (open) {
                                Spacer(Modifier.height(4.dp))
                                Text(reasonText(e, settings), style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(6.dp))
                                LowPreview(e, settings, Modifier.fillMaxWidth().height(96.dp))
                                Text(
                                    "Grau gestrichelt: gemessen · Linie: so sähe es als Fehlalarm aus.",
                                    style = MaterialTheme.typography.bodySmall, color = muted
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (e.verdict != LowVerdict.FALSE_ALARM) {
                                        Button(onClick = { decide(e, LowVerdict.FALSE_ALARM) }, enabled = !e.ongoing) { Text("Fehlalarm") }
                                    }
                                    if (e.verdict != LowVerdict.REAL) {
                                        OutlinedButton(onClick = { decide(e, LowVerdict.REAL) }) { Text("War echt") }
                                    }
                                    if (e.verdict != LowVerdict.OPEN) {
                                        TextButton(onClick = { decide(e, LowVerdict.OPEN) }) { Text("Zurücksetzen") }
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    )
}
