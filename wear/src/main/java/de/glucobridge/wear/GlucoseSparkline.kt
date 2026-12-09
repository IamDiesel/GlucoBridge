package de.glucobridge.wear

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import kotlin.math.abs

// Farben der Kurve: ruhiger Akzent im Zielbereich, Zonenfarben nur dort, wo die Kurve ihn verlaesst.
private val HighColor = Color(0xFFFFCA28)
private val LowColor = Color(0xFFEF5350)
private val LabelColor = Color(0xFFE8EAED)
private val GuideColor = Color(0x66FFFFFF)
private val AxisTimeColor = Color(0xFFBDBDBD)
private val FanColor = Color(0xFFBFD7FF)   // Schlauch der Vorschau: heller als die Kurve, damit er sich abhebt

private const val MAX_LINE_POINTS = 48   // so viele Abschnitte hat die geglaettete Linie hoechstens

/**
 * Verlaufskurve fuer die Uhr im Stil der Gesundheits-Diagramme: ruhige, geglaettete Linie mit
 * Farbverlauf darunter, dezenter Zielbereich mit gestrichelten Grenzen, und die interessanten
 * Punkte (Hoechst-, Tiefst- und aktueller Wert) sind automatisch mit Punkt und Zahl markiert.
 *
 * `values`/`times` chronologisch (alt -> neu). Die x-Achse ist die ZEIT (nicht der Index), damit
 * ungleich dichte Messpunkte die Kurve nicht verzerren. Tippen/Ziehen setzt einen Cursor; die
 * Krone bewegt ihn (das steuert der Aufrufer ueber cursorIndex). Die LINIE ist gemittelt, Zahlen
 * und Cursor zeigen die echten Werte. Mit Vorschau sind auch deren drei Punkte anwaehlbar:
 * cursorIndex = values.size + 0/1/2 fuer 5/10/15 Minuten.
 */
@Composable
fun GlucoseSparkline(
    values: IntArray,
    times: LongArray,
    targetLow: Int,
    targetHigh: Int,
    lineColor: Color,
    valueLabel: (Int) -> String,
    cursorIndex: Int?,
    alarmLow: Int? = null,
    alarmHigh: Int? = null,
    forecast: WatchForecast? = null,
    onCursor: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    if (values.size < 2) return
    val n = values.size
    val frac = remember(values, times) { timeFractions(n, times) }
    val smooth = remember(values, times) { smoothSeries(values, frac, MAX_LINE_POINTS) }
    // Vorschau nur, wenn sie zum letzten gezeichneten Wert gehoert; dann endet der Verlauf vor dem
    // rechten Rand und der Rest gehoert den naechsten 15 Minuten.
    val fc = forecastFor(forecast, times, n)
    // Uhrzeiten fuer den linken und rechten Rand der x-Achse. Rechts endet die Achse mit Vorschau
    // am gewaehlten Horizont nach dem aktuellen Wert, sonst beim aktuellen Wert.
    val axisTimes = remember(times, fc?.anchorTs, fc?.horizonMinutes) {
        if (times.size == n && times[0] > 0L) {
            val end = if (fc != null) fc.anchorTs + fc.horizonMinutes * 60_000L else times[n - 1]
            clockOf(times[0]) to clockOf(end)
        } else null
    }
    val histFrac = historyFraction(times, n, fc)

    Canvas(
        // Diese Flaeche von der System-Zurueck-Geste ausnehmen: waagerechtes Ziehen bewegt hier den
        // Cursor und soll die App nicht schliessen.
        modifier = modifier.systemGestureExclusion().pointerInput(values, times, histFrac, fc?.horizonMinutes, fc?.minutes?.size) {
            awaitEachGesture {
                fun idx(px: Float): Int {
                    val wpx = size.width.toFloat()
                    if (wpx <= 0f) return 0
                    val f = (px / wpx).coerceIn(0f, 1f)
                    var best = 0
                    var bestDist = Float.MAX_VALUE
                    for (i in 0 until n) {
                        val d = abs(frac[i] * histFrac - f)
                        if (d < bestDist) { bestDist = d; best = i }
                    }
                    // Rechts vom aktuellen Wert: die Punkte der Vorschau.
                    if (fc != null) {
                        for (k in fc.minutes.indices) {
                            val d = abs(histFrac + (1f - histFrac) * fc.minutes[k] / fc.futureSpanMin - f)
                            if (d < bestDist) { bestDist = d; best = n + k }
                        }
                    }
                    return best
                }
                val down = awaitFirstDown()
                // Ereignisse verbrauchen: sonst wertet das System das waagerechte Ziehen gleichzeitig
                // als "App wegwischen" und schliesst die App mitten im Ablesen.
                down.consume()
                onCursor(idx(down.position.x))
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.pressed } ?: break
                    c.consume()
                    onCursor(idx(c.position.x))
                }
            }
        }
    ) {
        val w = size.width
        val h = size.height
        val labelPaint = Paint().apply {
            isAntiAlias = true
            color = LabelColor.toArgb()
            textSize = 10.sp.toPx()
            textAlign = Paint.Align.CENTER
        }
        val labelH = labelPaint.textSize
        // Oben und unten Platz fuer die Zahlen an Hoechst- und Tiefstwert.
        val padX = 8f
        val padTop = labelH + 8f
        val padBottom = labelH + 8f
        val plotW = (w - 2 * padX).coerceAtLeast(1f)
        val plotH = (h - padTop - padBottom).coerceAtLeast(1f)

        var lo = minOf(values.min(), targetLow)
        var hi = maxOf(values.max(), targetHigh)
        if (fc != null) {
            lo = minOf(lo, fc.lo.min(), fc.extreme?.min() ?: lo)
            hi = maxOf(hi, fc.hi.max())
        }
        if (hi - lo < 20) { val mid = (hi + lo) / 2; lo = mid - 10; hi = mid + 10 }
        val range = (hi - lo).toFloat().coerceAtLeast(1f)
        fun y(v: Float): Float = padTop + plotH * (1f - (v - lo) / range)
        fun x(f: Float): Float = padX + plotW * histFrac * f
        fun xFuture(minutes: Int): Float = padX + plotW * (histFrac + (1f - histFrac) * minutes / (fc?.futureSpanMin ?: FC_FUTURE_MIN))

        // Zielbereich: sehr dezente Flaeche, Grenzen gestrichelt.
        val bandTop = y(targetHigh.toFloat())
        val bandBottom = y(targetLow.toFloat())
        drawRect(
            color = Color(0x1F66BB6A),
            topLeft = Offset(padX, bandTop),
            size = Size(plotW, (bandBottom - bandTop).coerceAtLeast(0f))
        )
        val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 7f), 0f)
        drawLine(GuideColor, Offset(padX, bandTop), Offset(padX + plotW, bandTop), strokeWidth = 1f, pathEffect = dash)
        drawLine(GuideColor, Offset(padX, bandBottom), Offset(padX + plotW, bandBottom), strokeWidth = 1f, pathEffect = dash)

        // Alarmgrenzen (falls aktiv und im dargestellten Bereich): kraeftiger gestrichelt, in Alarmfarbe.
        val alarmDash = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
        listOf(alarmLow to LowColor, alarmHigh to HighColor).forEach { (limit, c) ->
            if (limit != null) {
                val ly = y(limit.toFloat())
                if (ly in padTop..(padTop + plotH)) {
                    drawLine(c.copy(alpha = 0.8f), Offset(padX, ly), Offset(padX + plotW, ly), strokeWidth = 1.5f, pathEffect = alarmDash)
                }
            }
        }

        // Geglaettete Linie als monotone Kurve.
        val m = smooth.size
        val px = FloatArray(m) { x(smooth.pos[it]) }
        val py = FloatArray(m) { y(smooth.value[it]) }
        val slope = monotoneSlopes(px, py)
        val line = Path().apply {
            moveTo(px[0], py[0])
            for (i in 1 until m) {
                val dx = px[i] - px[i - 1]
                cubicTo(
                    px[i - 1] + dx / 3f, py[i - 1] + slope[i - 1] * dx / 3f,
                    px[i] - dx / 3f, py[i] - slope[i] * dx / 3f,
                    px[i], py[i]
                )
            }
        }
        // Farbverlauf unter der Kurve.
        val area = Path().apply {
            addPath(line)
            lineTo(px[m - 1], padTop + plotH)
            lineTo(px[0], padTop + plotH)
            close()
        }
        drawPath(
            area,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.30f), lineColor.copy(alpha = 0f)),
                startY = padTop,
                endY = padTop + plotH
            )
        )
        // Linie dreimal mit Beschnitt zeichnen: ueber dem Ziel gelb, im Ziel Akzent, darunter rot.
        val stroke = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        clipRect(0f, 0f, w, bandTop) { drawPath(line, color = HighColor, style = stroke) }
        clipRect(0f, bandTop, w, bandBottom) { drawPath(line, color = lineColor, style = stroke) }
        clipRect(0f, bandBottom, w, h) { drawPath(line, color = LowColor, style = stroke) }

        fun colorOf(v: Float): Color = when {
            v > targetHigh -> HighColor
            v < targetLow -> LowColor
            else -> lineColor
        }
        fun dot(cx: Float, cy: Float, value: Float, radius: Float) {
            drawCircle(Color.Black, radius = radius + 2f, center = Offset(cx, cy))   // dunkler Rand hebt den Punkt ab
            drawCircle(colorOf(value), radius = radius, center = Offset(cx, cy))
        }
        fun label(cx: Float, cy: Float, text: String, above: Boolean) {
            val half = labelPaint.measureText(text) / 2f
            val tx = cx.coerceIn(half + 1f, w - half - 1f)                           // nicht ueber den Rand hinaus
            val ty = if (above) cy - 8f else cy + 8f + labelH * 0.8f
            drawContext.canvas.nativeCanvas.drawText(text, tx, ty, labelPaint)
        }

        // Interessante Punkte: Hoechst- und Tiefstwert. Der Punkt sitzt auf der Linie, die Zahl ist
        // der echte gemessene Extremwert.
        var sMax = 0
        var sMin = 0
        for (i in 1 until m) {
            if (smooth.value[i] > smooth.value[sMax]) sMax = i
            if (smooth.value[i] < smooth.value[sMin]) sMin = i
        }
        val trueMax = values.max()
        val trueMin = values.min()
        if (trueMax != trueMin) {
            // Der aktuelle Wert steht schon gross darueber -> dort keine zweite Zahl.
            if (sMax != m - 1) { dot(px[sMax], py[sMax], smooth.value[sMax], 3.5f); label(px[sMax], py[sMax], valueLabel(trueMax), above = true) }
            if (sMin != m - 1) { dot(px[sMin], py[sMin], smooth.value[sMin], 3.5f); label(px[sMin], py[sMin], valueLabel(trueMin), above = false) }
        }
        // Vorschau: Schlauch mit sichtbaren Raendern, wahrscheinlicher Verlauf gestrichelt mit Punkten
        // ueber alle Stuetzstellen und Zahl am Ende, Extremlinie (nur bei fallendem Pfeil) gepunktet in Rot.
        if (fc != null && fc.minutes.isNotEmpty()) {
            val ax = px[m - 1]
            val ay = py[m - 1]
            val count = fc.minutes.size
            val lastK = count - 1
            val fxs = FloatArray(count) { xFuture(fc.minutes[it]) }
            val hiEdge = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.hi[k].toFloat()))
            }
            val loEdge = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.lo[k].toFloat()))
            }
            val fan = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.hi[k].toFloat()))
                for (k in lastK downTo 0) lineTo(fxs[k], y(fc.lo[k].toFloat()))
                close()
            }
            drawPath(fan, color = FanColor.copy(alpha = 0.34f))
            val edge = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(hiEdge, color = FanColor.copy(alpha = 0.9f), style = edge)
            drawPath(loEdge, color = FanColor.copy(alpha = 0.9f), style = edge)
            val ex = fc.extreme
            if (ex != null && ex.size == count) {
                val exLine = Path().apply {
                    moveTo(ax, ay)
                    for (k in 0 until count) lineTo(fxs[k], y(ex[k].toFloat()))
                }
                drawPath(
                    exLine, color = LowColor,
                    style = Stroke(width = 2.2f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 5f), 0f))
                )
            }
            val midLine = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.mid[k].toFloat()))
            }
            drawPath(
                midLine, color = Color.White,
                style = Stroke(width = 2.5f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f))
            )
            for (k in 0 until count) {
                val center = Offset(fxs[k], y(fc.mid[k].toFloat()))
                drawCircle(Color.Black, radius = 4.2f, center = center)
                drawCircle(Color.White, radius = 2.8f, center = center)
            }
            // Zahl am Ende der Vorschau (wie bei Hoechst- und Tiefstwert).
            label(fxs[lastK], y(fc.mid[lastK].toFloat()), valueLabel(fc.mid[lastK]), above = fc.mid[lastK] >= values[n - 1])
        }
        // ... und der aktuelle Wert mit Hof.
        val lastValue = values[n - 1].toFloat()
        drawCircle(colorOf(lastValue).copy(alpha = 0.28f), radius = 10f, center = Offset(px[m - 1], py[m - 1]))
        dot(px[m - 1], py[m - 1], lastValue, 4.5f)

        // x-Achse: Startzeit links, Endzeit rechts - klein und zurueckhaltend im Streifen unter der Kurve.
        // Steht dort schon die Zahl des Tiefstwerts, entfaellt die Uhrzeit auf dieser Seite.
        if (axisTimes != null) {
            val timePaint = Paint().apply {
                isAntiAlias = true
                color = AxisTimeColor.toArgb()
                textSize = 9.sp.toPx()
            }
            val baseline = h - 2f
            val stripTop = baseline - timePaint.textSize
            var blockedFrom = Float.NaN
            var blockedTo = Float.NaN
            if (trueMax != trueMin && sMin != m - 1 && py[sMin] + 8f + labelH * 0.8f > stripTop) {
                val half = labelPaint.measureText(valueLabel(trueMin)) / 2f
                val tx = px[sMin].coerceIn(half + 1f, w - half - 1f)
                blockedFrom = tx - half - 4f
                blockedTo = tx + half + 4f
            }
            fun free(from: Float, to: Float): Boolean = blockedFrom.isNaN() || to < blockedFrom || from > blockedTo
            val startW = timePaint.measureText(axisTimes.first)
            if (free(padX, padX + startW)) {
                timePaint.textAlign = Paint.Align.LEFT
                drawContext.canvas.nativeCanvas.drawText(axisTimes.first, padX, baseline, timePaint)
            }
            val endW = timePaint.measureText(axisTimes.second)
            if (free(w - padX - endW, w - padX)) {
                timePaint.textAlign = Paint.Align.RIGHT
                drawContext.canvas.nativeCanvas.drawText(axisTimes.second, w - padX, baseline, timePaint)
            }
        }

        // Cursor: auf einem Messwert oder auf einem Punkt der Vorschau.
        if (cursorIndex != null) {
            var cx = Float.NaN
            var cy = 0f
            if (cursorIndex in values.indices) {
                cx = x(frac[cursorIndex])
                cy = y(values[cursorIndex].toFloat())
            } else if (fc != null && cursorIndex - n in fc.minutes.indices) {
                val k = cursorIndex - n
                cx = xFuture(fc.minutes[k])
                cy = y(fc.mid[k].toFloat())
            }
            if (!cx.isNaN()) {
                drawLine(Color(0xFFB0BEC5), Offset(cx, padTop), Offset(cx, padTop + plotH), strokeWidth = 1.5f)
                drawCircle(Color.Black, radius = 6.5f, center = Offset(cx, cy))
                drawCircle(Color.White, radius = 4.5f, center = Offset(cx, cy))
            }
        }
    }
}

private fun clockOf(ts: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))
