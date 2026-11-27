package de.glucobridge.wear

import kotlin.math.sqrt

/**
 * Geglaettete Reihe fuer die Anzeige: Position 0..1 auf der Zeitachse und Mittelwert je Abschnitt.
 * Minuetliche Rohwerte schwanken um 1-2 mg/dL; als dicke Linie auf dem kleinen Display wirkt das
 * wie Zittern. Deshalb wird fuer die LINIE je Abschnitt gemittelt - die Zahlen an den markierten
 * Punkten und der Cursor nutzen weiter die echten Werte.
 */
internal class SmoothSeries(val pos: FloatArray, val value: FloatArray) {
    val size: Int get() = pos.size
}

/** Position 0..1 jedes Werts auf der Zeitachse (ohne brauchbare Zeitstempel: nach Reihenfolge). */
internal fun timeFractions(n: Int, times: LongArray): FloatArray {
    val byTime = times.size == n && n >= 2 && times[n - 1] > times[0]
    return FloatArray(n) { i ->
        when {
            n < 2 -> 0f
            byTime -> (times[i] - times[0]).toFloat() / (times[n - 1] - times[0]).toFloat()
            else -> i.toFloat() / (n - 1)
        }
    }
}

internal fun smoothSeries(values: IntArray, frac: FloatArray, maxPoints: Int): SmoothSeries {
    val n = values.size
    if (n <= maxPoints || maxPoints < 2) {
        return SmoothSeries(frac.copyOf(), FloatArray(n) { values[it].toFloat() })
    }
    val sum = FloatArray(maxPoints)
    val posSum = FloatArray(maxPoints)
    val count = IntArray(maxPoints)
    for (i in 0 until n) {
        val b = (frac[i] * maxPoints).toInt().coerceIn(0, maxPoints - 1)
        sum[b] += values[i].toFloat()
        posSum[b] += frac[i]
        count[b]++
    }
    val used = count.count { it > 0 }
    val pos = FloatArray(used)
    val value = FloatArray(used)
    var k = 0
    for (b in 0 until maxPoints) {
        if (count[b] == 0) continue
        pos[k] = posSum[b] / count[b]
        value[k] = sum[b] / count[b]
        k++
    }
    // Das Ende der Kurve ist der aktuelle Wert - der muss exakt stimmen (er steht gross darueber).
    if (used > 0) { pos[used - 1] = 1f; value[used - 1] = values[n - 1].toFloat() }
    return SmoothSeries(pos, value)
}

/**
 * Steigung je Punkt fuer eine monotone kubische Kurve (Fritsch-Carlson): glatt, aber ohne
 * Ueberschwingen und ohne die kleinen "Treppen", die waagerechte Tangenten an jedem Punkt erzeugen.
 * Fuer das Segment i-1 -> i gilt dann (dx = x[i] - x[i-1]):
 *   cubicTo(x[i-1] + dx/3, y[i-1] + m[i-1]*dx/3,  x[i] - dx/3, y[i] - m[i]*dx/3,  x[i], y[i])
 */
internal fun monotoneSlopes(x: FloatArray, y: FloatArray): FloatArray {
    val n = x.size
    val m = FloatArray(n)
    if (n < 2) return m
    val d = FloatArray(n - 1) { i ->
        val dx = x[i + 1] - x[i]
        if (dx <= 0f) 0f else (y[i + 1] - y[i]) / dx
    }
    m[0] = d[0]
    m[n - 1] = d[n - 2]
    for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) / 2f
    for (i in 0 until n - 1) {
        if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; continue }
        val a = m[i] / d[i]
        val b = m[i + 1] / d[i]
        val s = a * a + b * b
        if (s > 9f) {
            val t = 3f / sqrt(s)
            m[i] = t * a * d[i]
            m[i + 1] = t * b * d[i]
        }
    }
    return m
}
