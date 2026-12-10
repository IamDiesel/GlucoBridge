package de.glucobridge.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.Forecast
import de.glucobridge.domain.Settings
import de.glucobridge.domain.TrendConfig
import kotlin.math.abs
import kotlin.math.ceil

private val PANEL_LEFT = 40.dp
private val PANEL_RIGHT = 48.dp

/**
 * Eigener Ausschnitt fuer die Vorschau (Hochformat): die Live-Werte der letzten 30–60 Minuten, auf denen
 * die Schaetzung beruht, und der Faecher fuer die gewaehlte Vorhersagedauer (15 / 30 / 60 min) mit beschrifteten Punkten.
 * Tippen oder Ziehen setzt einen Cursor - auf die gemessenen Werte ebenso wie auf die Vorschau-Punkte.
 */
@Composable
internal fun ForecastPanel(
    history: List<GlucoseReading>,
    fc: Forecast,
    settings: Settings,
    modifier: Modifier = Modifier,
    replaced: List<GlucoseReading> = emptyList(),
    nowMs: Long? = null
) {
    val unit = settings.unit
    val horizon = fc.horizonMinutes
    val mins = fc.stepMinutes
    val sMid = fc.stepMid
    val sLo = fc.stepLo
    val sHi = fc.stepHi
    val sEx = fc.stepExtreme
    val pastMin = when {
        horizon >= 45 -> 60L
        horizon >= 22 -> 40L
        else -> 30L
    }
    val futureMin = when {
        horizon >= 45 -> 66L
        horizon >= 22 -> 34L
        else -> 17L
    }
    val tStart = fc.anchorTs - pastMin * 60_000L
    val tEnd = fc.anchorTs + futureMin * 60_000L
    // Live-Werte (Trend != UNKNOWN) des Fensters, aufsteigend; der letzte ist der aktuelle Wert.
    val live = remember(history, fc.anchorTs, pastMin) {
        history.filter {
            it.trend != Trend.UNKNOWN && it.timestampEpochMillis >= tStart && it.timestampEpochMillis <= fc.anchorTs
        }.sortedBy { it.timestampEpochMillis }
    }
    // Alle anwaehlbaren Punkte: erst die gemessenen, dann die der Vorschau.
    val pointTimes = remember(live, fc.anchorTs, mins) {
        LongArray(live.size + mins.size) { i ->
            if (i < live.size) live[i].timestampEpochMillis else fc.anchorTs + mins[i - live.size] * 60_000L
        }
    }
    var sel by remember(fc.anchorTs, horizon) { mutableStateOf<Int?>(null) }
    // Gemessene, aber ersetzte Werte im Ausschnitt.
    val ghosts = remember(replaced, fc.anchorTs, pastMin) {
        replaced.filter { it.timestampEpochMillis >= tStart && it.timestampEpochMillis < fc.anchorTs }
    }
    val errorColor = MaterialTheme.colorScheme.error

    val accent = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val surface = MaterialTheme.colorScheme.surface
    val gridColor = onSurface.copy(alpha = 0.12f)
    val lowColor = zoneColor(Zone.LOW)
    val alarmLow = if (settings.alarmLowEnabled) settings.alarmLowMgDl else null

    val s = sel
    val info = when {
        s == null -> "Tippen oder ziehen, um Werte abzulesen"
        s < live.size ->
            "${fmtTime(live[s].timestampEpochMillis)} · gemessen ${formatGlucose(live[s].valueMgDl, unit)} ${unitLabel(unit)}"
        else -> {
            val k = (s - live.size).coerceIn(0, mins.size - 1)
            "in ${mins[k]} min: wahrscheinlich ${formatGlucose(sMid[k], unit)}, üblich " +
                "${formatGlucose(sLo[k], unit)}–${formatGlucose(sHi[k], unit)}" +
                (if (sEx != null && k in sEx.indices) ", extrem ${formatGlucose(sEx[k], unit)}" else "")
        }
    }

    Column(modifier) {
        Column(Modifier.fillMaxWidth().heightIn(min = 42.dp)) {
            if (s == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Vorschau ($horizon min)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("Tippen/Ziehen = Werte", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            } else {
                Text("Vorschau ($horizon min)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(info, style = MaterialTheme.typography.bodySmall, color = onSurface, maxLines = 2)
            }
        }
        Spacer(Modifier.height(2.dp))
        Canvas(
            modifier = Modifier.fillMaxWidth().height(158.dp)
                .pointerInput(pointTimes) {
                    detectTapGestures { pos ->
                        val hit = nearestPoint(pos.x, size.width.toFloat(), PANEL_LEFT.toPx(), PANEL_RIGHT.toPx(), pointTimes, tStart, tEnd)
                        sel = if (hit == sel) null else hit
                    }
                }
                .pointerInput(pointTimes) {
                    detectHorizontalDragGestures { change, _ ->
                        sel = nearestPoint(change.position.x, size.width.toFloat(), PANEL_LEFT.toPx(), PANEL_RIGHT.toPx(), pointTimes, tStart, tEnd)
                        change.consume()
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val left = PANEL_LEFT.toPx()
            val right = PANEL_RIGHT.toPx()
            val axisText = 10.sp.toPx()
            val valueText = 12.sp.toPx()
            val top = valueText + 12f                 // Platz fuer die Zahlen ueber den Punkten
            val bottom = h - (axisText + 10f)
            val plotW = w - left - right
            val plotH = bottom - top
            if (plotW <= 0f || plotH <= 0f) return@Canvas

            // Wertebereich: gemessene Werte, Faecher und Extremlinie.
            var minV = minOf(fc.anchorValue, sLo.min(), sEx?.min() ?: Int.MAX_VALUE)
            var maxV = maxOf(fc.anchorValue, sHi.max())
            for (r in live) {
                minV = minOf(minV, r.valueMgDl)
                maxV = maxOf(maxV, r.valueMgDl)
            }
            for (r in ghosts) {
                minV = minOf(minV, r.valueMgDl)
                maxV = maxOf(maxV, r.valueMgDl)
            }
            if (maxV - minV < 30) {
                val middle = (maxV + minV) / 2
                minV = middle - 15
                maxV = middle + 15
            }
            val lowEdge = minV - 6f
            val span = (maxV + 6f) - lowEdge
            fun y(v: Float): Float = top + plotH * (1f - (v - lowEdge) / span)
            fun x(t: Long): Float = left + plotW * (t - tStart).toFloat() / (tEnd - tStart).toFloat()

            val yLabel = Paint().apply {
                isAntiAlias = true; color = muted.toArgb(); textSize = axisText; textAlign = Paint.Align.RIGHT
            }
            val xLabel = Paint().apply {
                isAntiAlias = true; color = muted.toArgb(); textSize = axisText; textAlign = Paint.Align.CENTER
            }
            val valuePaint = Paint().apply {
                isAntiAlias = true; color = onSurface.toArgb(); textSize = valueText
                textAlign = Paint.Align.CENTER; isFakeBoldText = true
            }
            val sidePaint = Paint().apply {
                isAntiAlias = true; textSize = 11.sp.toPx(); textAlign = Paint.Align.LEFT
            }
            val canvas = drawContext.canvas.nativeCanvas

            // Waagrechte Hilfslinien mit Werten.
            val step = when {
                span < 45f -> 10
                span < 90f -> 20
                else -> 50
            }
            var tick = (ceil(lowEdge / step) * step).toInt()
            while (tick <= lowEdge + span) {
                val ty = y(tick.toFloat())
                drawLine(gridColor, Offset(left, ty), Offset(left + plotW, ty), 1f)
                canvas.drawText(formatGlucose(tick, unit), left - 6f, ty + axisText * 0.35f, yLabel)
                tick += step
            }
            // Zielbereich und Tief-Alarm, soweit im Ausschnitt.
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)
            for (limit in listOf(settings.target.lowMgDl, settings.target.highMgDl)) {
                val ly = y(limit.toFloat())
                if (ly in top..bottom) {
                    drawLine(onSurface.copy(alpha = 0.3f), Offset(left, ly), Offset(left + plotW, ly), 1.5f, pathEffect = dash)
                }
            }
            if (alarmLow != null) {
                val ly = y(alarmLow.toFloat())
                if (ly in top..bottom) {
                    drawLine(
                        lowColor, Offset(left, ly), Offset(left + plotW, ly), 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                    )
                }
            }

            // Zeitachse: Minuten relativ zu jetzt.
            val ax = x(fc.anchorTs)
            val ay = y(fc.anchorValue.toFloat())
            drawLine(gridColor.copy(alpha = 0.35f), Offset(ax, top), Offset(ax, bottom), 1.5f)
            drawLine(gridColor, Offset(left, bottom), Offset(left + plotW, bottom), 1.5f)
            val axisTicks = when {
                horizon >= 45 -> listOf(-60, -30, 0, 15, 30, 45, 60)
                horizon >= 22 -> listOf(-40, -20, 0, 10, 20, 30)
                else -> listOf(-30, -20, -10, 0, 5, 10, 15)
            }
            for (m in axisTicks) {
                val tx = x(fc.anchorTs + m * 60_000L)
                val text = when {
                    m == 0 -> if (nowMs == null) "jetzt" else "letzter"
                    m > 0 -> "+$m"
                    else -> "$m"
                }
                canvas.drawText(text, tx, bottom + axisText + 4f, xLabel)
            }

            // Ersetzte Messwerte (Sensorstoerung): hohle Punkte, damit sichtbar bleibt, was gemessen wurde.
            for (r in ghosts) {
                drawCircle(
                    muted, 5f, Offset(x(r.timestampEpochMillis), y(r.valueMgDl.toFloat())),
                    style = Stroke(width = 1.8f)
                )
            }
            // Luecke: wo "jetzt" im Faecher liegt.
            if (nowMs != null && nowMs > fc.anchorTs && nowMs <= tEnd) {
                val nx = x(nowMs)
                drawLine(
                    errorColor, Offset(nx, top), Offset(nx, bottom), 2.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                )
                xLabel.color = errorColor.toArgb()
                canvas.drawText("jetzt", nx, top - 4f, xLabel)
                xLabel.color = muted.toArgb()
            }

            // Gemessene Werte: Linie mit Punkten.
            if (live.size >= 2) {
                val line = Path().apply {
                    moveTo(x(live[0].timestampEpochMillis), y(live[0].valueMgDl.toFloat()))
                    for (i in 1 until live.size) lineTo(x(live[i].timestampEpochMillis), y(live[i].valueMgDl.toFloat()))
                }
                drawPath(line, accent, style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            for (r in live) {
                val c = Offset(x(r.timestampEpochMillis), y(r.valueMgDl.toFloat()))
                drawCircle(surface, 5.5f, c)
                drawCircle(accent, 3.6f, c)
            }

            // Faecher: Flaeche mit sichtbaren Raendern.
            val fx = FloatArray(mins.size) { x(fc.anchorTs + mins[it] * 60_000L) }
            val fan = Path().apply {
                moveTo(ax, ay)
                for (k in mins.indices) lineTo(fx[k], y(sHi[k].toFloat()))
                for (k in mins.indices.reversed()) lineTo(fx[k], y(sLo[k].toFloat()))
                close()
            }
            drawPath(fan, accent.copy(alpha = 0.20f))
            val edge = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val hiEdge = Path().apply {
                moveTo(ax, ay)
                for (k in mins.indices) lineTo(fx[k], y(sHi[k].toFloat()))
            }
            val loEdge = Path().apply {
                moveTo(ax, ay)
                for (k in mins.indices) lineTo(fx[k], y(sLo[k].toFloat()))
            }
            drawPath(hiEdge, accent.copy(alpha = 0.6f), style = edge)
            drawPath(loEdge, accent.copy(alpha = 0.6f), style = edge)
            // Extremlinie (nur bei fallendem Pfeil / Sport+IOB).
            if (sEx != null && sEx.size == mins.size) {
                val exPath = Path().apply {
                    moveTo(ax, ay)
                    for (k in mins.indices) lineTo(fx[k], y(sEx[k].toFloat()))
                }
                drawPath(
                    exPath, lowColor,
                    style = Stroke(width = 3f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 9f), 0f))
                )
                for (k in mins.indices) drawCircle(lowColor, 3.5f, Offset(fx[k], y(sEx[k].toFloat())))
            }
            // Wahrscheinlicher Verlauf: gestrichelt, Punkte mit Zahl.
            val mid = Path().apply {
                moveTo(ax, ay)
                for (k in mins.indices) lineTo(fx[k], y(sMid[k].toFloat()))
            }
            drawPath(
                mid, onSurface,
                style = Stroke(width = 3.5f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f), 0f))
            )
            val inlineLabels = when {
                horizon >= 45 -> setOf(15, 30)
                horizon >= 22 -> setOf(15)
                else -> setOf(5, 10)
            }
            for (k in mins.indices) {
                val c = Offset(fx[k], y(sMid[k].toFloat()))
                drawCircle(surface, 8f, c)
                drawCircle(onSurface, 5.5f, c)
                if (mins[k] in inlineLabels && k < mins.size - 1) {
                    canvas.drawText(formatGlucose(sMid[k], unit), c.x, c.y - 12f, valuePaint)
                }
            }
            // Aktueller Wert: Punkt mit Hof und Zahl.
            drawCircle(accent.copy(alpha = 0.25f), 16f, Offset(ax, ay))
            drawCircle(surface, 9f, Offset(ax, ay))
            drawCircle(accent, 6.5f, Offset(ax, ay))
            canvas.drawText(formatGlucose(fc.anchorValue, unit), ax, ay - 14f, valuePaint)

            // Rechts neben den End-Punkten: oberer Rand, Mitte, unterer Rand, Extremwert.
            val last = mins.size - 1
            val labels = ArrayList<Triple<Float, String, Int>>()
            labels.add(Triple(y(sHi[last].toFloat()), formatGlucose(sHi[last], unit), muted.toArgb()))
            labels.add(Triple(y(sMid[last].toFloat()), formatGlucose(sMid[last], unit), onSurface.toArgb()))
            labels.add(Triple(y(sLo[last].toFloat()), formatGlucose(sLo[last], unit), muted.toArgb()))
            if (sEx != null && sEx.size == mins.size) {
                labels.add(Triple(y(sEx[last].toFloat()), formatGlucose(sEx[last], unit), lowColor.toArgb()))
            }
            labels.sortBy { it.first }
            val gap = sidePaint.textSize + 3f
            val ys = FloatArray(labels.size) { labels[it].first }
            for (i in 1 until ys.size) if (ys[i] - ys[i - 1] < gap) ys[i] = ys[i - 1] + gap
            val overflow = if (ys.isEmpty()) 0f else (ys[ys.size - 1] - bottom).coerceAtLeast(0f)
            for (i in ys.indices) {
                sidePaint.color = labels[i].third
                sidePaint.isFakeBoldText = labels[i].third == onSurface.toArgb()
                canvas.drawText(labels[i].second, fx[last] + 10f, ys[i] - overflow + sidePaint.textSize * 0.35f, sidePaint)
            }

            // Cursor: senkrechte Linie und Ring um den gewaehlten Punkt.
            if (s != null && s in pointTimes.indices) {
                val cx = x(pointTimes[s])
                val cy = if (s < live.size) y(live[s].valueMgDl.toFloat())
                else y(sMid[(s - live.size).coerceIn(0, last)].toFloat())
                drawLine(onSurface.copy(alpha = 0.5f), Offset(cx, top), Offset(cx, bottom), 1.5f)
                drawCircle(onSurface, 11f, Offset(cx, cy), style = Stroke(width = 2.5f))
            }
        }
        val lowLimit = if (settings.alarmLowEnabled) settings.alarmLowMgDl else settings.target.lowMgDl
        val m30 = fc.mid30
        val l30 = fc.lo30
        val m60 = fc.mid60
        val l60 = fc.lo60
        val horizonParts = buildList {
            add("15 min: ${formatGlucose(fc.mid[2], unit)} (${formatGlucose(fc.lo[2], unit)}–${formatGlucose(fc.hi[2], unit)})")
            if (m30 != null) {
                val tail30 = if (l30 != null && l30 < m30) " (ab ${formatGlucose(l30, unit)})" else ""
                add("30 min: ${formatGlucose(m30, unit)}$tail30")
            }
            if (m60 != null) {
                val tail60 = if (l60 != null && l60 < m60) " (ab ${formatGlucose(l60, unit)})" else ""
                add("60 min: ${formatGlucose(m60, unit)}$tail60")
            }
        }
        val anyLowWarn = (l30 != null && l30 <= lowLimit) || (l60 != null && l60 <= lowLimit)
        Text(
            horizonParts.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = if (anyLowWarn) lowColor else muted
        )
        fc.contextNote?.let { note ->
            Text("Kontext: $note", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        fc.regimeSummary?.let { summary ->
            Text(summary, style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (ghosts.isNotEmpty()) {
            Text(
                "Hohle Punkte: gemessen, aber als Sensorstörung ersetzt.",
                style = MaterialTheme.typography.bodySmall, color = muted
            )
        }
    }
}

/** Naechstgelegener anwaehlbarer Punkt zur Beruehrung (nach x); null, wenn es keinen gibt. */
private fun nearestPoint(
    touchX: Float, width: Float, left: Float, right: Float, times: LongArray, tStart: Long, tEnd: Long
): Int? {
    val plotW = width - left - right
    if (plotW <= 0f || times.isEmpty() || tEnd <= tStart) return null
    var best = 0
    var bestDist = Float.MAX_VALUE
    for (i in times.indices) {
        val px = left + plotW * (times[i] - tStart).toFloat() / (tEnd - tStart).toFloat()
        val d = abs(px - touchX)
        if (d < bestDist) { bestDist = d; best = i }
    }
    return best
}
