package de.glucobridge.wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import java.io.ByteArrayOutputStream

/**
 * Zeichnet die Kurve fuer die Kachel als Bild. Kacheln koennen keine freien Formen zeichnen,
 * deshalb wird die Kurve hier gerendert und der Kachel als PNG mitgegeben. Gleicher Stil wie in der
 * Uhr-App: ruhige, geglaettete Linie mit Farbverlauf, Farbe ausserhalb des Zielbereichs, und
 * Hoechst- und Tiefstwert sind mit Punkt und Zahl markiert.
 */
object SparkBitmap {
    private const val ACCENT = 0xFF8AB4F8.toInt()
    private const val HIGH = 0xFFFFCA28.toInt()
    private const val LOW = 0xFFEF5350.toInt()
    private const val LABEL = 0xFFE8EAED.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val FAN_FILL = 0x57BFD7FF              // Schlauch der Vorschau: hell, gut sichtbar
    private const val FAN_EDGE = 0xE6BFD7FF.toInt()
    private const val MAX_LINE_POINTS = 44

    /**
     * PNG-Bytes der Kurve; bei weniger als zwei Werten ein leeres (durchsichtiges) Bild.
     * @param density Pixel je dp (fuer Linienstaerke und Schrift), @param label formatiert eine Zahl.
     */
    fun png(
        values: IntArray, times: LongArray, targetLow: Int, targetHigh: Int,
        widthPx: Int, heightPx: Int, density: Float, forecast: WatchForecast? = null,
        label: (Int) -> String
    ): ByteArray {
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (values.size >= 2) {
            runCatching {
                draw(Canvas(bmp), values, times, targetLow, targetHigh, w.toFloat(), h.toFloat(), density, forecast, label)
            }
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun draw(
        c: Canvas, values: IntArray, times: LongArray, targetLow: Int, targetHigh: Int,
        w: Float, h: Float, density: Float, forecast: WatchForecast?, label: (Int) -> String
    ) {
        val n = values.size
        // Vorschau nur, wenn sie zum letzten gezeichneten Wert gehoert.
        val fc = forecastFor(forecast, times, n)
        val histFrac = historyFraction(times, n, fc)
        val frac = timeFractions(n, times)
        val smooth = smoothSeries(values, frac, MAX_LINE_POINTS)
        val m = smooth.size

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = LABEL; textSize = 10.5f * density; textAlign = Paint.Align.CENTER
        }
        val labelH = text.textSize
        val padX = 6f * density
        val padTop = labelH + 4f * density
        val padBottom = labelH + 4f * density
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

        // Zielbereich: nur gestrichelte Grenzen.
        val bandTop = y(targetHigh.toFloat())
        val bandBottom = y(targetLow.toFloat())
        val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55FFFFFF; style = Paint.Style.STROKE; strokeWidth = 0.75f * density
            pathEffect = DashPathEffect(floatArrayOf(3f * density, 4f * density), 0f)
        }
        c.drawLine(padX, bandTop, w - padX, bandTop, guide)
        c.drawLine(padX, bandBottom, w - padX, bandBottom, guide)

        // Geglaettete Linie als monotone Kurve (kein Zittern, kein Ueberschwingen).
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
        val area = Path(line).apply { lineTo(px[m - 1], padTop + plotH); lineTo(px[0], padTop + plotH); close() }
        c.drawPath(area, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(0f, padTop, 0f, padTop + plotH, 0x408AB4F8, 0x008AB4F8, Shader.TileMode.CLAMP)
        })

        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.75f * density
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        fun zone(top: Float, bottom: Float, color: Int) {
            if (bottom <= top) return
            c.save()
            c.clipRect(0f, top, w, bottom)
            stroke.color = color
            c.drawPath(line, stroke)
            c.restore()
        }
        zone(0f, bandTop, HIGH)
        zone(bandTop, bandBottom, ACCENT)
        zone(bandBottom, h, LOW)

        // Vorschau (klein): Schlauch mit Raendern, wahrscheinlicher Verlauf gestrichelt mit Endpunkt und
        // Zahl, Extremlinie gepunktet in Rot.
        if (fc != null && fc.minutes.isNotEmpty()) {
            val ax = px[m - 1]
            val ay = py[m - 1]
            val count = fc.minutes.size
            val lastK = count - 1
            val fxs = FloatArray(count) { xFuture(fc.minutes[it]) }
            val fan = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.hi[k].toFloat()))
                for (k in lastK downTo 0) lineTo(fxs[k], y(fc.lo[k].toFloat()))
                close()
            }
            c.drawPath(fan, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = FAN_FILL })
            val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 0.9f * density
                strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = FAN_EDGE
            }
            val hiEdge = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.hi[k].toFloat()))
            }
            val loEdge = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.lo[k].toFloat()))
            }
            c.drawPath(hiEdge, thin)
            c.drawPath(loEdge, thin)
            val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
            }
            val ex = fc.extreme
            if (ex != null && ex.size == count) {
                val exLine = Path().apply {
                    moveTo(ax, ay)
                    for (k in 0 until count) lineTo(fxs[k], y(ex[k].toFloat()))
                }
                dashed.color = LOW
                dashed.strokeWidth = 1.2f * density
                dashed.pathEffect = DashPathEffect(floatArrayOf(1f * density, 2.5f * density), 0f)
                c.drawPath(exLine, dashed)
            }
            val midLine = Path().apply {
                moveTo(ax, ay)
                for (k in 0 until count) lineTo(fxs[k], y(fc.mid[k].toFloat()))
            }
            dashed.color = WHITE
            dashed.strokeWidth = 1.5f * density
            dashed.pathEffect = DashPathEffect(floatArrayOf(3f * density, 2.5f * density), 0f)
            c.drawPath(midLine, dashed)
            val endX = fxs[lastK]
            val endY = y(fc.mid[lastK].toFloat())
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            dotPaint.color = 0xFF000000.toInt(); c.drawCircle(endX, endY, 2.6f * density, dotPaint)
            dotPaint.color = WHITE; c.drawCircle(endX, endY, 1.7f * density, dotPaint)
            // Zahl am Ende der Vorschau (wie bei Hoechst- und Tiefstwert).
            val endText = label(fc.mid[lastK])
            val half = text.measureText(endText) / 2f
            val tx = endX.coerceIn(half + 1f, w - half - 1f)
            val ty = if (fc.mid[lastK] >= values[n - 1]) endY - 4f * density else endY + 4f * density + labelH * 0.8f
            c.drawText(endText, tx, ty, text)
        }

        fun colorOf(v: Float): Int = when {
            v > targetHigh -> HIGH
            v < targetLow -> LOW
            else -> ACCENT
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        fun dot(cx: Float, cy: Float, value: Float, radius: Float) {
            fill.color = 0xFF000000.toInt(); c.drawCircle(cx, cy, radius + density, fill)
            fill.color = colorOf(value); c.drawCircle(cx, cy, radius, fill)
        }
        fun mark(i: Int, value: Int, above: Boolean) {
            dot(px[i], py[i], smooth.value[i], 2f * density)
            val s = label(value)
            val half = text.measureText(s) / 2f
            val tx = px[i].coerceIn(half + 1f, w - half - 1f)
            val ty = if (above) py[i] - 4f * density else py[i] + 4f * density + labelH * 0.8f
            c.drawText(s, tx, ty, text)
        }

        // Interessante Punkte: Hoechst- und Tiefstwert mit Punkt und echter Zahl.
        var sMax = 0
        var sMin = 0
        for (i in 1 until m) {
            if (smooth.value[i] > smooth.value[sMax]) sMax = i
            if (smooth.value[i] < smooth.value[sMin]) sMin = i
        }
        val trueMax = values.max()
        val trueMin = values.min()
        if (trueMax != trueMin) {
            if (sMax != m - 1) mark(sMax, trueMax, above = true)
            if (sMin != m - 1) mark(sMin, trueMin, above = false)
        }
        // Aktueller Wert: Punkt mit Hof (die Zahl steht gross darueber).
        val last = values[n - 1].toFloat()
        fill.color = (colorOf(last) and 0x00FFFFFF) or 0x47000000
        c.drawCircle(px[m - 1], py[m - 1], 5.5f * density, fill)
        dot(px[m - 1], py[m - 1], last, 2.75f * density)
    }
}
