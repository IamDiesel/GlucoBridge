package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Woher der angezeigte Trendpfeil kommt: selbst berechnet (Standard) oder unveraendert vom Sensor. */
enum class TrendSource { COMPUTED, SENSOR }

/** Einfacher Modus: vier feste Stufen; CUSTOM = die vier Grenzen einzeln (erweiterter Modus). */
enum class TrendSensitivity { CALM, LIBRE, SENSITIVE, VERY_SENSITIVE, CUSTOM }

/** Extremlinie: aus dem eigenen Verlauf gelernt oder als festes Tempo vorgegeben. */
enum class ExtremeMode { LEARNED, MANUAL }

/** Stufen-Grenzen in mg/dL pro Minute (alle positiv; "fall" gilt fuer die Abwaertsrichtung). */
data class TrendThresholds(
    val riseSlight: Double,
    val riseStrong: Double,
    val fallSlight: Double,
    val fallStrong: Double
)

/** Grenzen, Voreinstellungen und feste Konstanten rund um Pfeil und Vorschau. */
object TrendConfig {
    /** "Abfaelle frueher anzeigen": Abfall-Grenzen auf 80 % der Anstiegs-Grenzen (Abfaelle sind langsamer). */
    const val FALL_EARLIER_FACTOR = 0.8
    const val SLIGHT_MIN = 0.4
    const val SLIGHT_MAX = 1.5
    const val STRONG_MIN = 1.2
    const val STRONG_MAX = 3.5
    const val MIN_GAP = 0.5
    /** Fest (unabhaengig von den Anzeige-Grenzen): ab diesem Tempo gilt der Trend fuer Abruf/Push als schnell. */
    const val QUICK_RATE = 2.0
    val FORECAST_MINUTES: List<Int> = listOf(5, 10, 15)
    /** Waehlbare Seltenheit der gelernten Extremlinie in Promille aller Zeitpunkte (1 %, 0,5 %, 0,2 %). */
    val EXTREME_RARITIES: List<Int> = listOf(10, 5, 2)
    const val EXTREME_RATE_MIN = 2.0f
    const val EXTREME_RATE_MAX = 5.0f
    const val EXTREME_RATE_DEFAULT = 3.3f

    /** (schraeg ab, senkrecht ab) der festen Stufen; null bei CUSTOM. */
    fun preset(level: TrendSensitivity): Pair<Double, Double>? = when (level) {
        TrendSensitivity.CALM -> 1.3 to 2.5
        TrendSensitivity.LIBRE -> 1.0 to 2.0
        TrendSensitivity.SENSITIVE -> 0.7 to 2.0
        TrendSensitivity.VERY_SENSITIVE -> 0.5 to 1.5
        TrendSensitivity.CUSTOM -> null
    }

    /** In die erlaubten Bereiche bringen; "senkrecht" liegt immer mindestens [MIN_GAP] ueber "schraeg". */
    fun sanitize(slight: Double, strong: Double): Pair<Double, Double> {
        val a = round2(slight.coerceIn(SLIGHT_MIN, SLIGHT_MAX))
        val b = round2(strong.coerceIn(maxOf(STRONG_MIN, a + MIN_GAP), STRONG_MAX))
        return a to b
    }

    fun thresholds(s: Settings): TrendThresholds {
        val p = preset(s.trendSensitivity)
        if (p == null) {
            val rise = sanitize(s.trendRiseSlight.toDouble(), s.trendRiseStrong.toDouble())
            val fall = sanitize(s.trendFallSlight.toDouble(), s.trendFallStrong.toDouble())
            return TrendThresholds(rise.first, rise.second, fall.first, fall.second)
        }
        val fall = if (s.trendFallEarlier) {
            sanitize(p.first * FALL_EARLIER_FACTOR, p.second * FALL_EARLIER_FACTOR)
        } else p
        return TrendThresholds(p.first, p.second, fall.first, fall.second)
    }

    private fun round2(x: Double): Double = (x * 100.0).roundToInt() / 100.0
}

/** Ergebnis der Steigungs-Schaetzung fuer einen Zeitpunkt. */
class TrendEstimate(
    /** Aktuelles Tempo in mg/dL pro Minute (negativ = fallend). */
    val ratePerMin: Double,
    /** Geglaetteter Wert zum Zeitpunkt des letzten Messwerts (Ausgleichsgerade). */
    val fitted: Double,
    val count: Int,
    val lastValue: Int,
    val lastTs: Long
) {
    /** Wenige Werte im Fenster -> Pfeil blass darstellen. */
    val weak: Boolean get() = count < TrendEstimator.SOLID_POINTS
}

/**
 * Steigung ueber die Live-Werte der letzten 20 Minuten; neuere Werte zaehlen staerker
 * (Gewicht exp(-Alter/10 min)). Noetig sind mindestens drei Werte ueber mindestens 10 Minuten.
 */
object TrendEstimator {
    const val WINDOW_MS = 20L * 60_000L
    const val TAU_MIN = 10.0
    const val MIN_POINTS = 3
    const val MIN_SPAN_MS = 10L * 60_000L
    const val SOLID_POINTS = 5

    /** [ts] aufsteigend sortiert; geschaetzt wird fuer den Punkt mit Index [end]. */
    fun estimate(ts: LongArray, values: IntArray, end: Int): TrendEstimate? {
        if (end < 0 || end >= ts.size) return null
        val t0 = ts[end]
        var start = end
        while (start > 0 && t0 - ts[start - 1] <= WINDOW_MS) start--
        val n = end - start + 1
        if (n < MIN_POINTS || t0 - ts[start] < MIN_SPAN_MS) return null
        var sw = 0.0
        var swt = 0.0
        var swv = 0.0
        for (i in start..end) {
            val tt = (ts[i] - t0) / 60_000.0
            val w = exp(tt / TAU_MIN)
            sw += w; swt += w * tt; swv += w * values[i]
        }
        val tm = swt / sw
        val vm = swv / sw
        var den = 0.0
        var cov = 0.0
        for (i in start..end) {
            val tt = (ts[i] - t0) / 60_000.0
            val w = exp(tt / TAU_MIN)
            den += w * (tt - tm) * (tt - tm)
            cov += w * (tt - tm) * (values[i] - vm)
        }
        if (den <= 1e-9) return null
        val rate = cov / den
        return TrendEstimate(rate, vm - rate * tm, n, values[end], t0)
    }
}

/** Ordnet ein Tempo einer der fuenf Stufen zu - mit etwas Traegheit, damit der Pfeil an den Grenzen nicht flattert. */
object TrendClassifier {
    /** Eine Grenze gilt erst als ueber-/unterschritten, wenn das Tempo um diesen Betrag jenseits liegt. */
    const val HYSTERESIS = 0.15

    fun levelOf(t: Trend?): Int? = when (t) {
        Trend.RISING_QUICK -> 2
        Trend.RISING -> 1
        Trend.STABLE -> 0
        Trend.FALLING -> -1
        Trend.FALLING_QUICK -> -2
        else -> null
    }

    fun trendOf(level: Int): Trend = when {
        level >= 2 -> Trend.RISING_QUICK
        level == 1 -> Trend.RISING
        level == -1 -> Trend.FALLING
        level <= -2 -> Trend.FALLING_QUICK
        else -> Trend.STABLE
    }

    fun classify(rate: Double, th: TrendThresholds, previous: Trend? = null): Trend {
        val prev = levelOf(previous)
        fun on(x: Double, limit: Double, wasOn: Boolean?): Boolean = when {
            wasOn == null -> x > limit
            x > limit + HYSTERESIS -> true
            x < limit - HYSTERESIS -> false
            else -> wasOn
        }
        val up1 = on(rate, th.riseSlight, prev?.let { it >= 1 })
        val up2 = on(rate, th.riseStrong, prev?.let { it >= 2 })
        val dn1 = on(-rate, th.fallSlight, prev?.let { it <= -1 })
        val dn2 = on(-rate, th.fallStrong, prev?.let { it <= -2 })
        val level = when {
            up2 -> 2
            up1 -> 1
            dn2 -> -2
            dn1 -> -1
            else -> 0
        }
        return trendOf(level)
    }
}

/**
 * Vorschau fuer 5/10/15 Minuten (absolute Werte in mg/dL, verankert am aktuellen Messwert).
 * [mid] = wahrscheinlicher Verlauf, [lo]..[hi] = ueblicher Bereich (8 bzw. 9 von 10 Faellen),
 * [extreme] = Extremlinie fuer Abfaelle (nur bei fallendem Pfeil gesetzt).
 */
data class Forecast(
    val anchorTs: Long,
    val anchorValue: Int,
    val mid: List<Int>,
    val lo: List<Int>,
    val hi: List<Int>,
    val extreme: List<Int>?,
    /** true = aus dem eigenen Verlauf gelernt, false = Startwerte (noch zu wenig Daten). */
    val learned: Boolean,
    val samples: Int
) {
    /** Minuten, bis die Extremlinie [limit] erreicht (linear zwischen den Stuetzstellen, bis 30 min); null = nicht absehbar. */
    fun extremeMinutesTo(limit: Int): Int? {
        val e = extreme ?: return null
        if (anchorValue <= limit) return 0
        val minutes = TrendConfig.FORECAST_MINUTES
        var prevT = 0.0
        var prevV = anchorValue.toDouble()
        for (i in e.indices) {
            val t = minutes[i].toDouble()
            val v = e[i].toDouble()
            if (v <= limit) {
                val span = prevV - v
                val frac = if (span <= 0.0) 1.0 else (prevV - limit) / span
                return (prevT + frac * (t - prevT)).roundToInt()
            }
            prevT = t; prevV = v
        }
        // Ueber 15 min hinaus mit dem Tempo des letzten Abschnitts weiterrechnen.
        val n = e.size
        if (n < 2) return null
        val slope = (e[n - 1] - e[n - 2]).toDouble() / (minutes[n - 1] - minutes[n - 2])
        if (slope >= 0.0) return null
        val t = prevT + (limit - prevV) / slope
        return if (t <= 30.0) t.roundToInt() else null
    }
}

/** Trend-Zusatzinfos zum aktuellen Messwert. */
data class TrendInfo(
    val ratePerMin: Double,
    val weak: Boolean,
    /** Berechneter Pfeil (unabhaengig davon, welcher angezeigt wird). */
    val computed: Trend,
    /** Pfeil, wie ihn die Datenquelle geliefert hat. */
    val sensor: Trend,
    val forecast: Forecast?
)

/** Aenderungen (mg/dL gegenueber jetzt) fuer 5/10/15 min. */
class FanDeltas(val mid: FloatArray, val lo: FloatArray, val hi: FloatArray, val samples: Int)

/**
 * Lernt aus dem gespeicherten Verlauf: zu jedem frueheren Live-Wert sind Tempo, Niveau, Tempoaenderung,
 * Abweichung von der Ausgleichsgeraden und die Tageszeit gespeichert - und wie es 5/10/15 Minuten spaeter stand.
 * Fuer die Vorschau werden die [NEIGHBOURS] aehnlichsten Situationen herangezogen.
 * Tageszeit: als Punkt auf dem 24-Stunden-Kreis (23:50 und 00:10 liegen nebeneinander), Ortszeit des Geraets.
 */
class ForecastModel private constructor(
    private val feat: FloatArray,      // size * DIM, skaliert
    private val outc: FloatArray,      // size * 3, NaN = unbekannt
    private val tsMin: IntArray,       // Zeitpunkt in Minuten (fuer die Selbstkontrolle)
    val size: Int,
    val builtAt: Long,
    private val allFalls: Array<FloatArray>,  // je Horizont: alle Aenderungen, aufsteigend sortiert
    private val dayWeight: Double
) {
    /** Genug eigene Daten fuer eine gelernte Vorschau? (entspricht grob einer Woche) */
    val learned: Boolean get() = size >= MIN_SAMPLES

    /** [minuteOfDay]: Ortszeit in Minuten seit Mitternacht (siehe [minuteOfDay]). */
    fun fan(rate: Double, value: Int, prevRate: Double?, fitted: Double, coverage: Int, minuteOfDay: Int): FanDeltas? {
        val q = FloatArray(DIM)
        fill(q, 0, rate, value, prevRate, fitted, minuteOfDay, dayWeight)
        return fanFor(q, 0, coverage, -1, EXCLUDE_MIN)
    }

    private fun fanFor(q: FloatArray, qo: Int, coverage: Int, excludeMin: Int, excludeSpan: Int): FanDeltas? {
        if (size < MIN_NEIGHBOURS) return null
        val q0 = q[qo]; val q1 = q[qo + 1]; val q2 = q[qo + 2]; val q3 = q[qo + 3]; val q4 = q[qo + 4]; val q5 = q[qo + 5]
        val d = FloatArray(size)
        var usable = 0
        for (i in 0 until size) {
            if (excludeMin >= 0 && abs(tsMin[i] - excludeMin) <= excludeSpan) {
                d[i] = Float.MAX_VALUE
                continue
            }
            val o = i * DIM
            val a = feat[o] - q0
            val b = feat[o + 1] - q1
            val c = feat[o + 2] - q2
            val e = feat[o + 3] - q3
            val f = feat[o + 4] - q4
            val g = feat[o + 5] - q5
            d[i] = a * a + b * b + c * c + e * e + f * f + g * g
            usable++
        }
        val k = minOf(NEIGHBOURS, usable)
        if (k < MIN_NEIGHBOURS) return null
        val sorted = d.copyOf()
        sorted.sort()
        val limit = sorted[k - 1]
        val loQ = (100 - coverage.coerceIn(50, 98)) / 200.0
        val mid = FloatArray(3)
        val lo = FloatArray(3)
        val hi = FloatArray(3)
        var samples = Int.MAX_VALUE
        val buf = FloatArray(size.coerceAtMost(k + 64))
        for (h in 0 until 3) {
            var n = 0
            for (i in 0 until size) {
                if (d[i] <= limit && d[i] != Float.MAX_VALUE) {
                    val v = outc[i * 3 + h]
                    if (!v.isNaN() && n < buf.size) buf[n++] = v
                }
            }
            if (n < MIN_NEIGHBOURS) return null
            val part = buf.copyOf(n)
            part.sort()
            lo[h] = quantile(part, loQ)
            mid[h] = quantile(part, 0.5)
            hi[h] = quantile(part, 1.0 - loQ)
            samples = minOf(samples, n)
        }
        return FanDeltas(mid, lo, hi, samples)
    }

    /** Gelernte Extremlinie: so stark fiel der Wert nur in [permille] Promille aller Zeitpunkte (negativ). */
    fun extremeDelta(horizonIndex: Int, permille: Int): Float? {
        val a = allFalls.getOrNull(horizonIndex) ?: return null
        if (a.size < MIN_EXTREME_SAMPLES) return null
        return quantile(a, permille.coerceIn(1, 100) / 1000.0)
    }

    /**
     * Selbstkontrolle: wie oft lag der Wert nach 15 Minuten tatsaechlich im Faecher? Geprueft an bis zu
     * [maxChecks] Zeitpunkten seit [sinceMillis]; die jeweilige Umgebung (+-[EXCLUDE_MIN] min) zaehlt
     * dabei nicht als "aehnliche Situation". @return (Anteil in Prozent, Anzahl) oder null.
     */
    fun selfCheck(coverage: Int, sinceMillis: Long, maxChecks: Int = 200): Pair<Int, Int>? {
        val since = (sinceMillis / 60_000L).toInt()
        val idx = ArrayList<Int>()
        for (i in 0 until size) if (tsMin[i] >= since && !outc[i * 3 + 2].isNaN()) idx.add(i)
        if (idx.size < 20) return null
        val stride = maxOf(1, idx.size / maxChecks)
        var inside = 0
        var total = 0
        var p = 0
        while (p < idx.size) {
            val i = idx[p]
            val f = fanFor(feat, i * DIM, coverage, tsMin[i], EXCLUDE_MIN)
            if (f != null) {
                val y = outc[i * 3 + 2]
                if (y >= f.lo[2] && y <= f.hi[2]) inside++
                total++
            }
            p += stride
        }
        return if (total < 20) null else (inside * 100.0 / total).roundToInt() to total
    }

    /**
     * Guete des Faechers an den eigenen Daten (fuer Tests und Auswertungen): mittlerer Pinball-Verlust je Horizont
     * ueber unteren Rand, Mitte und oberen Rand - kleiner ist besser. Die Umgebung jedes Pruefpunkts
     * (+-[excludeSpan] min) zaehlt nicht als "aehnliche Situation". @return je Horizont der Verlust, dahinter der
     * Anteil im Faecher nach 15 Minuten (0..1); null bei zu wenig Daten.
     */
    internal fun pinball(coverage: Int, excludeSpan: Int, stride: Int): DoubleArray? {
        val loQ = (100 - coverage.coerceIn(50, 98)) / 200.0
        val sum = DoubleArray(3)
        val count = IntArray(3)
        var inside = 0
        var i = 0
        while (i < size) {
            val f = fanFor(feat, i * DIM, coverage, tsMin[i], excludeSpan)
            if (f != null) {
                for (h in 0 until 3) {
                    val y = outc[i * 3 + h]
                    if (y.isNaN()) continue
                    fun loss(q: Double, pred: Float): Double = if (y >= pred) q * (y - pred) else (1 - q) * (pred - y)
                    sum[h] += (loss(loQ, f.lo[h]) + loss(0.5, f.mid[h]) + loss(1 - loQ, f.hi[h])) / 3.0
                    count[h]++
                    if (h == 2 && y >= f.lo[2] && y <= f.hi[2]) inside++
                }
            }
            i += maxOf(1, stride)
        }
        if (count[2] < 20) return null
        return doubleArrayOf(sum[0] / count[0], sum[1] / count[1], sum[2] / count[2], inside.toDouble() / count[2])
    }

    companion object {
        /** Merkmale je Situation: Tempo, Niveau, Tempoaenderung, Abweichung, Tageszeit (zwei Koordinaten). */
        const val DIM = 6
        /** Gewicht der Tageszeit: 12 Stunden Abstand zaehlen so viel wie [DAY_WEIGHT] * 2 Einheiten der anderen Merkmale. */
        const val DAY_WEIGHT = 0.5
        const val NEIGHBOURS = 200
        const val MIN_NEIGHBOURS = 30
        const val MIN_SAMPLES = 1500
        const val MIN_EXTREME_SAMPLES = 2000
        const val MAX_SAMPLES = 120_000
        const val EXCLUDE_MIN = 30
        private const val HALF_WINDOW_MS = 150_000L          // Zielwert = Mittel der Live-Werte +-2,5 min
        private const val PREV_GAP_MS = 10L * 60_000L        // Tempo "vor 10 Minuten" ...
        private const val PREV_MAX_MS = 14L * 60_000L        // ... hoechstens 14 Minuten alt

        /** Merkmale skaliert ablegen (gleiche Skalierung fuer Aufbau und Abfrage). */
        internal fun fill(dst: FloatArray, off: Int, rate: Double, value: Int, prevRate: Double?, fitted: Double, minuteOfDay: Int, dayWeight: Double) {
            dst[off] = rate.toFloat()
            dst[off + 1] = ((value - 140) / 40.0).toFloat()
            dst[off + 2] = (if (prevRate == null) 0.0 else (rate - prevRate) * 0.7).toFloat()
            dst[off + 3] = ((value - fitted) / 6.0).toFloat()
            val angle = 2.0 * Math.PI * (((minuteOfDay % 1440) + 1440) % 1440) / 1440.0
            dst[off + 4] = (dayWeight * cos(angle)).toFloat()
            dst[off + 5] = (dayWeight * sin(angle)).toFloat()
        }

        /** Ortszeit des Geraets in Minuten seit Mitternacht (mit Sommerzeit). */
        fun minuteOfDay(epochMillis: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Int {
            val local = epochMillis + zone.getOffset(epochMillis)
            return (((local / 60_000L) % 1440L + 1440L) % 1440L).toInt()
        }

        /** Quantil mit linearer Interpolation; [sorted] aufsteigend. */
        internal fun quantile(sorted: FloatArray, q: Double): Float {
            if (sorted.isEmpty()) return Float.NaN
            val pos = q.coerceIn(0.0, 1.0) * (sorted.size - 1)
            val i = floor(pos).toInt()
            if (i >= sorted.size - 1) return sorted[sorted.size - 1]
            val frac = (pos - i).toFloat()
            return sorted[i] + frac * (sorted[i + 1] - sorted[i])
        }

        /** Erster Index mit ts >= x. */
        private fun lowerBound(ts: LongArray, x: Long): Int {
            var lo = 0
            var hi = ts.size
            while (lo < hi) {
                val m = (lo + hi) ushr 1
                if (ts[m] < x) lo = m + 1 else hi = m
            }
            return lo
        }

        /** Startwerte ohne (genug) eigenen Verlauf: gedaempfte Fortsetzung mit typischer Streuung. */
        fun fallback(rate: Double, coverage: Int): FanDeltas {
            val widen = if (coverage >= 90) 1.3 else 1.0
            val k = if (rate < 0) 0.3 else 0.25
            val mid = FloatArray(3)
            val lo = FloatArray(3)
            val hi = FloatArray(3)
            for (h in 0 until 3) {
                val minutes = TrendConfig.FORECAST_MINUTES[h].toDouble()
                val m = k * rate * minutes
                val half = 2.4 * minutes.pow(0.75) * widen
                mid[h] = m.toFloat()
                lo[h] = (m - half).toFloat()
                hi[h] = (m + half).toFloat()
            }
            return FanDeltas(mid, lo, hi, 0)
        }

        /** [ts]/[values]: nur Live-Werte, aufsteigend nach Zeit. */
        fun build(
            ts: LongArray, values: IntArray, now: Long,
            zone: java.util.TimeZone = java.util.TimeZone.getDefault(), dayWeight: Double = DAY_WEIGHT
        ): ForecastModel {
            val n = ts.size
            val prefix = LongArray(n + 1)
            for (i in 0 until n) prefix[i + 1] = prefix[i] + values[i]
            val rate = DoubleArray(n) { Double.NaN }
            val fitted = DoubleArray(n)
            for (i in 0 until n) {
                val e = TrendEstimator.estimate(ts, values, i) ?: continue
                rate[i] = e.ratePerMin
                fitted[i] = e.fitted
            }
            val horizons = TrendConfig.FORECAST_MINUTES
            val out = FloatArray(n * 3)
            val allCount = IntArray(3)
            for (i in 0 until n) {
                for (h in 0 until 3) {
                    val target = ts[i] + horizons[h] * 60_000L
                    val a = lowerBound(ts, target - HALF_WINDOW_MS)
                    val b = lowerBound(ts, target + HALF_WINDOW_MS + 1)
                    if (b > a) {
                        out[i * 3 + h] = ((prefix[b] - prefix[a]).toDouble() / (b - a) - values[i]).toFloat()
                        allCount[h]++
                    } else out[i * 3 + h] = Float.NaN
                }
            }
            val allFalls = Array(3) { h ->
                val arr = FloatArray(allCount[h])
                var c = 0
                for (i in 0 until n) {
                    val v = out[i * 3 + h]
                    if (!v.isNaN()) arr[c++] = v
                }
                arr.sort()
                arr
            }
            // Brauchbare Punkte: Tempo jetzt und vor ~10 Minuten bekannt, mindestens ein Zielwert vorhanden.
            val keep = ArrayList<Int>()
            val prevRate = DoubleArray(n) { Double.NaN }
            var j = -1
            for (i in 0 until n) {
                while (j + 1 < n && ts[j + 1] <= ts[i] - PREV_GAP_MS) j++
                if (rate[i].isNaN() || j < 0) continue
                if (ts[i] - ts[j] > PREV_MAX_MS || rate[j].isNaN()) continue
                val o = i * 3
                if (out[o].isNaN() && out[o + 1].isNaN() && out[o + 2].isNaN()) continue
                prevRate[i] = rate[j]
                keep.add(i)
            }
            val from = maxOf(0, keep.size - MAX_SAMPLES)
            val size = keep.size - from
            val feat = FloatArray(size * DIM)
            val outc = FloatArray(size * 3)
            val tsMin = IntArray(size)
            for (p in 0 until size) {
                val i = keep[from + p]
                fill(feat, p * DIM, rate[i], values[i], prevRate[i], fitted[i], minuteOfDay(ts[i], zone), dayWeight)
                outc[p * 3] = out[i * 3]
                outc[p * 3 + 1] = out[i * 3 + 1]
                outc[p * 3 + 2] = out[i * 3 + 2]
                tsMin[p] = (ts[i] / 60_000L).toInt()
            }
            return ForecastModel(feat, outc, tsMin, size, now, allFalls, dayWeight)
        }
    }
}

/** Kennzahlen fuer die Vorschau im Reiter "Trend": was haetten diese Grenzen im Verlauf bewirkt? */
data class TrendPreview(
    val days: Double,
    /** Anteil der Zeitpunkte mit Pfeil nach oben bzw. unten (schraeg oder senkrecht), in Prozent. */
    val upPct: Int,
    val downPct: Int,
    /** Senkrechte Pfeile pro Tag (zusammenhaengende Phasen). */
    val strongUpPerDay: Double,
    val strongDownPerDay: Double
) {
    companion object {
        private const val EPISODE_GAP_MS = 10L * 60_000L

        fun compute(ts: LongArray, values: IntArray, th: TrendThresholds): TrendPreview? {
            if (ts.size < 50) return null
            var total = 0
            var up = 0
            var down = 0
            var strongUp = 0
            var strongDown = 0
            var prev: Trend? = null
            var prevTs = 0L
            var lastStrongUp = Long.MIN_VALUE / 2
            var lastStrongDown = Long.MIN_VALUE / 2
            for (i in ts.indices) {
                val e = TrendEstimator.estimate(ts, values, i) ?: continue
                val t = TrendClassifier.classify(e.ratePerMin, th, if (ts[i] - prevTs <= EPISODE_GAP_MS) prev else null)
                prev = t; prevTs = ts[i]
                total++
                when (t) {
                    Trend.RISING, Trend.RISING_QUICK -> up++
                    Trend.FALLING, Trend.FALLING_QUICK -> down++
                    else -> {}
                }
                if (t == Trend.RISING_QUICK) {
                    if (ts[i] - lastStrongUp > EPISODE_GAP_MS) strongUp++
                    lastStrongUp = ts[i]
                }
                if (t == Trend.FALLING_QUICK) {
                    if (ts[i] - lastStrongDown > EPISODE_GAP_MS) strongDown++
                    lastStrongDown = ts[i]
                }
            }
            if (total < 50) return null
            val days = ((ts[ts.size - 1] - ts[0]) / 86_400_000.0).coerceAtLeast(0.5)
            return TrendPreview(
                days = days,
                upPct = (up * 100.0 / total).roundToInt(),
                downPct = (down * 100.0 / total).roundToInt(),
                strongUpPerDay = strongUp / days,
                strongDownPerDay = strongDown / days
            )
        }
    }
}

/** Stand des gelernten Modells fuer die Anzeige in den Einstellungen. */
data class TrendModelStatus(
    /** Anzahl gelernter Situationen. */
    val samples: Int,
    val learned: Boolean,
    /** Aktuelle Extremlinie als Aenderung in mg/dL nach 5/10/15 min (negativ). */
    val extremeDeltas: List<Int>,
    val extremeLearned: Boolean,
    /** Selbstkontrolle: Anteil der Werte im Faecher (Prozent), null = noch nicht bestimmbar. */
    val insidePct: Int?,
    val checked: Int
)

/**
 * Haelt das gelernte Modell und den zuletzt gezeigten Pfeil (fuer die Traegheit). Nicht thread-sicher fuer
 * [evaluate] - der Aufrufer serialisiert (im Repository unter dem Abruf-Lock).
 */
class TrendEngine {
    @Volatile private var model: ForecastModel? = null
    private var prevTrend: Trend? = null
    private var prevTrendTs = 0L

    val modelSize: Int get() = model?.size ?: 0
    val modelLearned: Boolean get() = model?.learned == true

    fun modelDue(now: Long): Boolean {
        val m = model ?: return true
        return now - m.builtAt !in 0 until REBUILD_MS
    }

    /** Modell aus dem gespeicherten Verlauf neu aufbauen (rechenintensiv -> nicht auf dem Main-Thread). */
    fun rebuild(all: List<GlucoseReading>, now: Long) {
        val (ts, v) = liveArrays(all, null)
        model = ForecastModel.build(ts, v, now)
    }

    fun reset() {
        model = null
        prevTrend = null
        prevTrendTs = 0L
    }

    /** Aktuelle Extremlinie als Aenderung (mg/dL, negativ) fuer 5/10/15 min - unabhaengig vom Pfeil. */
    fun extremeDeltas(s: Settings): List<Int> = List(3) { h -> extremeDelta(s, h).roundToInt() }

    /** true, wenn die Extremlinie gerade aus dem eigenen Verlauf stammt (sonst Vorgabe-Tempo). */
    fun extremeLearned(s: Settings): Boolean =
        s.extremeMode == ExtremeMode.LEARNED && model?.extremeDelta(2, s.extremeRarityPermille) != null

    fun selfCheck(coverage: Int, sinceMillis: Long): Pair<Int, Int>? =
        model?.takeIf { it.learned }?.selfCheck(coverage, sinceMillis)

    private fun extremeDelta(s: Settings, h: Int): Double {
        val minutes = TrendConfig.FORECAST_MINUTES[h]
        val manual = -s.extremeManualRate.coerceIn(TrendConfig.EXTREME_RATE_MIN, TrendConfig.EXTREME_RATE_MAX).toDouble() * minutes
        if (s.extremeMode == ExtremeMode.MANUAL) return manual
        val learned = model?.extremeDelta(h, s.extremeRarityPermille)
        return learned?.toDouble() ?: (-TrendConfig.EXTREME_RATE_DEFAULT.toDouble() * minutes)
    }

    /**
     * @param recent gespeicherte Werte der letzten ~45 Minuten (Live-Werte tragen einen Trend != UNKNOWN)
     * @param reading der aktuelle Messwert (zaehlt immer als Live-Wert)
     */
    fun evaluate(recent: List<GlucoseReading>, reading: GlucoseReading, s: Settings): TrendInfo? {
        val (ts, v) = liveArrays(recent, reading)
        val end = ts.size - 1
        if (end < 0 || ts[end] != reading.timestampEpochMillis) return null
        val est = TrendEstimator.estimate(ts, v, end)
        if (est == null) {
            prevTrend = null
            return null
        }
        var j = end
        while (j >= 0 && ts[end] - ts[j] < PREV_GAP_MS) j--
        val prevRate = if (j >= 0 && ts[end] - ts[j] <= PREV_MAX_MS) {
            TrendEstimator.estimate(ts, v, j)?.ratePerMin
        } else null

        val th = TrendConfig.thresholds(s)
        val prev = if (reading.timestampEpochMillis - prevTrendTs in 0..PREV_VALID_MS) prevTrend else null
        val trend = TrendClassifier.classify(est.ratePerMin, th, prev)
        prevTrend = trend
        prevTrendTs = reading.timestampEpochMillis

        val forecast = if (!s.forecastEnabled) null else buildForecast(est, prevRate, trend, reading, s)
        return TrendInfo(est.ratePerMin, est.weak, trend, reading.trend, forecast)
    }

    private fun buildForecast(est: TrendEstimate, prevRate: Double?, trend: Trend, reading: GlucoseReading, s: Settings): Forecast {
        val m = model
        val learnedFan = if (m != null && m.learned) {
            m.fan(est.ratePerMin, reading.valueMgDl, prevRate, est.fitted, s.forecastCoverage,
                ForecastModel.minuteOfDay(reading.timestampEpochMillis))
        } else null
        val d = learnedFan ?: ForecastModel.fallback(est.ratePerMin, s.forecastCoverage)
        val base = reading.valueMgDl
        fun at(delta: Float): Int = (base + delta).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)
        val mid = List(3) { at(d.mid[it]) }
        val lo = List(3) { minOf(at(d.lo[it]), mid[it]) }
        val hi = List(3) { maxOf(at(d.hi[it]), mid[it]) }
        val falling = trend == Trend.FALLING || trend == Trend.FALLING_QUICK
        val extreme = if (s.extremeEnabled && falling) {
            var floorV = base
            List(3) { h ->
                val e = minOf(at(extremeDelta(s, h).toFloat()), lo[h], floorV)
                floorV = e
                e
            }
        } else null
        return Forecast(reading.timestampEpochMillis, base, mid, lo, hi, extreme, learnedFan != null, d.samples)
    }

    companion object {
        const val REBUILD_MS = 6L * 60 * 60_000L          // Modell alle 6 Stunden neu lernen
        const val LEARN_WINDOW_MS = 90L * 24 * 60 * 60_000L
        const val RECENT_WINDOW_MS = 45L * 60_000L
        private const val PREV_GAP_MS = 10L * 60_000L
        private const val PREV_MAX_MS = 14L * 60_000L
        private const val PREV_VALID_MS = 10L * 60_000L   // aelterer Pfeil zaehlt nicht mehr fuer die Traegheit
        private const val VALUE_MIN = 20
        private const val VALUE_MAX = 500

        /** Live-Werte (Trend != UNKNOWN) als sortierte Arrays; [current] zaehlt immer dazu. */
        fun liveArrays(list: List<GlucoseReading>, current: GlucoseReading?): Pair<LongArray, IntArray> {
            val live = ArrayList<GlucoseReading>(list.size + 1)
            for (r in list) {
                if (r.trend == Trend.UNKNOWN) continue
                if (current != null && r.timestampEpochMillis >= current.timestampEpochMillis) continue
                live.add(r)
            }
            live.sortBy { it.timestampEpochMillis }
            if (current != null) live.add(current)
            val ts = LongArray(live.size)
            val v = IntArray(live.size)
            var n = 0
            var last = Long.MIN_VALUE
            for (r in live) {
                if (r.timestampEpochMillis == last) continue
                last = r.timestampEpochMillis
                ts[n] = r.timestampEpochMillis
                v[n] = r.valueMgDl
                n++
            }
            return if (n == ts.size) ts to v else ts.copyOf(n) to v.copyOf(n)
        }
    }
}
