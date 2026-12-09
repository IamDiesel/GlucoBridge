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
import kotlin.math.sqrt
import kotlin.math.tanh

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
    val FORECAST_HORIZONS: List<Int> = listOf(15, 30, 60)
    /** Waehlbare Seltenheit der gelernten Extremlinie in Promille aller Zeitpunkte (1 %, 0,5 %, 0,2 %). */

    fun normalizeHorizon(minutes: Int): Int = when {
        minutes >= 45 -> 60
        minutes >= 22 -> 30
        else -> 15
    }

    fun stepsForHorizon(minutes: Int): List<Int> = when (normalizeHorizon(minutes)) {
        60 -> listOf(5, 10, 15, 20, 30, 45, 60)
        30 -> listOf(5, 10, 15, 20, 25, 30)
        else -> listOf(5, 10, 15)
    }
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
    val lastTs: Long,
    /** Gewichtete lokale Unruhe (RMS-Abweichung von der Ausgleichsgeraden in mg/dL). */
    val volatility: Double = 0.0
) {
    /** Wenige Werte im Fenster -> Pfeil blass darstellen. */
    val weak: Boolean get() = count < TrendEstimator.SOLID_POINTS
}

/**
 * Steigung ueber die Live-Werte eines Zeitfensters; neuere Werte zaehlen staerker
 * (Gewicht exp(-Alter/tauMin)). Standard: 20 Minuten, tau = 10 Minuten, >= 3 Werte ueber >= 10 Minuten.
 */
object TrendEstimator {
    const val WINDOW_MS = 20L * 60_000L
    const val TAU_MIN = 10.0
    const val MIN_POINTS = 3
    const val MIN_SPAN_MS = 10L * 60_000L
    const val SOLID_POINTS = 5

    /** [ts] aufsteigend sortiert; geschaetzt wird fuer den Punkt mit Index [end]. */
    fun estimate(
        ts: LongArray,
        values: IntArray,
        end: Int,
        windowMs: Long = WINDOW_MS,
        tauMin: Double = TAU_MIN,
        minPoints: Int = MIN_POINTS,
        minSpanMs: Long = MIN_SPAN_MS
    ): TrendEstimate? {
        if (end < 0 || end >= ts.size) return null
        val t0 = ts[end]
        var start = end
        while (start > 0 && t0 - ts[start - 1] <= windowMs) start--
        val n = end - start + 1
        if (n < minPoints || t0 - ts[start] < minSpanMs) return null
        var sw = 0.0
        var swt = 0.0
        var swv = 0.0
        for (i in start..end) {
            val tt = (ts[i] - t0) / 60_000.0
            val w = exp(tt / tauMin)
            sw += w; swt += w * tt; swv += w * values[i]
        }
        val tm = swt / sw
        val vm = swv / sw
        var den = 0.0
        var cov = 0.0
        for (i in start..end) {
            val tt = (ts[i] - t0) / 60_000.0
            val w = exp(tt / tauMin)
            den += w * (tt - tm) * (tt - tm)
            cov += w * (tt - tm) * (values[i] - vm)
        }
        if (den <= 1e-9) return null
        val rate = cov / den
        val fitted = vm - rate * tm
        var sq = 0.0
        for (i in start..end) {
            val tt = (ts[i] - t0) / 60_000.0
            val w = exp(tt / tauMin)
            val err = values[i] - (fitted + rate * tt)
            sq += w * err * err
        }
        val vol = sqrt((sq / sw).coerceAtLeast(0.0))
        return TrendEstimate(rate, fitted, n, values[end], t0, vol)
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
 * Vorschau fuer 5/10/15 Minuten (absolute Werte in mg/dL, verankert am aktuellen Messwert), optional mit
 * 30-Minuten-Ausblick und aktivem Kontext.
 * [mid] = wahrscheinlicher Verlauf, [lo]..[hi] = ueblicher Bereich (8 bzw. 9 von 10 Faellen),
 * [extreme] = Extremlinie fuer Abfaelle (bei fallendem Pfeil oder Sport+IOB-Risiko gesetzt).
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
    val samples: Int,
    val mid30: Int? = null,
    val lo30: Int? = null,
    val contextNote: String? = null,
    val mid60: Int? = null,
    val lo60: Int? = null,
    val regimeSummary: String? = null,
    val horizonMinutes: Int = 15,
    val stepMinutes: List<Int> = TrendConfig.FORECAST_MINUTES,
    val stepMid: List<Int> = mid,
    val stepLo: List<Int> = lo,
    val stepHi: List<Int> = hi,
    val stepExtreme: List<Int>? = extreme
) {
    /** Minuten, bis die Extremlinie [limit] erreicht (linear zwischen den Stuetzstellen); null = nicht absehbar. */
    fun extremeMinutesTo(limit: Int): Int? {
        val baseEx = extreme ?: return null
        val e = stepExtreme ?: baseEx
        if (anchorValue <= limit) return 0
        val minutes = if (e.size == stepMinutes.size) stepMinutes else TrendConfig.FORECAST_MINUTES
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
        val n = e.size
        if (n < 2) return null
        val slope = (e[n - 1] - e[n - 2]).toDouble() / (minutes[n - 1] - minutes[n - 2]).coerceAtLeast(1)
        if (slope >= 0.0) return null
        val t = prevT + (limit - prevV) / slope
        val maxHorizon = maxOf(30.0, horizonMinutes.toDouble())
        return if (t <= maxHorizon) t.roundToInt() else null
    }
}

/** Aktuelle Stoffwechsel- und Bewegungs-Situation fuer einen Zeitpunkt. */
data class ForecastContext(
    val bolusIob: Double = 0.0,
    val activeCarbs: Double = 0.0,
    val activityLoad: Double = 0.0,
    val activeActivityLabel: String? = null,
    val liveHr: Int = 0,
    val minsSinceActivity: Int? = null,
    /** Momentan ueber die naechsten 15 min erwartete Bolus-Wirkung in IE. */
    val bolusActivity15Min: Double = 0.0
) {
    val hasContext: Boolean get() = bolusIob >= 0.25 || activeCarbs >= 5.0 || activityLoad >= 0.2
}

/** Bestimmt [ForecastContext] aus Tagebuch und optional dem Live-Signal der Pixel Watch. */
object ForecastContextBuilder {
    private const val CARBS_WINDOW_MS = 180L * 60_000L
    private const val ACTIVITY_POST_MS = 4L * 60 * 60_000L
    private const val WATCH_STALE_MS = 15L * 60_000L
    private const val ONGOING_WATCH_STALE_MS = 35L * 60_000L

    fun at(ts: Long, journal: Journal?, liveWatch: LiveWatchSignal? = null): ForecastContext {
        val bolusCurve = journal?.therapy?.bolusCurve()
        val bolusIob = if (journal == null || bolusCurve == null) 0.0 else bolusCurve.active(journal.doses, ts)
        var bolusAct15 = 0.0
        if (journal != null && bolusCurve != null) {
            val durMin = journal.therapy.bolusDurationMin.toDouble()
            for (d in journal.doses) {
                if (d.kind != InsulinKind.BOLUS || d.units <= 0.0 || d.time > ts) continue
                val el = (ts - d.time) / 60_000.0
                if (el in 0.0..durMin) bolusAct15 += d.units * bolusCurve.activity(el) * 15.0
            }
        }
        var carbs = 0.0
        if (journal != null) {
            for (m in journal.meals) {
                if (m.time > ts || ts - m.time >= CARBS_WINDOW_MS) continue
                val elapsedMin = (ts - m.time) / 60_000.0
                val rem = if (elapsedMin <= 15.0) 1.0 else ((180.0 - elapsedMin) / 165.0).coerceIn(0.0, 1.0)
                carbs += m.carbs * rem
            }
        }

        var activityLoad = 0.0
        var activeLabel: String? = null
        var minsSince: Int? = null
        if (journal != null) {
            for (a in journal.activities) {
                if (ActivityTracker.isSleep(a) || a.start > ts) continue
                val ongoing = a.end == 0L
                val effectiveEnd = if (ongoing) maxOf(a.lastAt, a.start) else a.end
                if (ongoing) {
                    if (ts - effectiveEnd > ONGOING_WATCH_STALE_MS) continue
                    val load = when {
                        a.type == ActivityTracker.TYPE_WALK -> 0.65
                        a.avgHr >= 140 -> 1.2
                        else -> 1.0
                    }
                    if (load >= activityLoad) {
                        activityLoad = load
                        activeLabel = a.type
                        minsSince = null
                    }
                } else if (a.end >= ts) {
                    val load = when {
                        a.type == ActivityTracker.TYPE_WALK -> 0.65
                        a.avgHr >= 140 -> 1.2
                        else -> 1.0
                    }
                    if (load >= activityLoad) {
                        activityLoad = load
                        activeLabel = a.type
                        minsSince = null
                    }
                } else if (ts - a.end <= ACTIVITY_POST_MS) {
                    val afterMin = ((ts - a.end) / 60_000.0).coerceAtLeast(0.0)
                    val base = if (a.type == ActivityTracker.TYPE_WALK) 0.35 else 0.55
                    val load = base * exp(-afterMin / 130.0)
                    if (load > activityLoad) {
                        activityLoad = load
                        activeLabel = a.type
                        minsSince = afterMin.roundToInt()
                    }
                }
            }
        }

        var liveHr = 0
        if (liveWatch != null && abs(ts - liveWatch.receivedAt) <= WATCH_STALE_MS) {
            if (liveWatch.hr > 0 && abs(ts - liveWatch.hrAt) <= WATCH_STALE_MS) {
                liveHr = liveWatch.hr
                if (liveHr >= ActivityTracker.EFFORT_HR_ON) {
                    val hrLoad = ((liveHr - 95) / 45.0).coerceIn(0.45, 1.2)
                    if (hrLoad > activityLoad) {
                        activityLoad = hrLoad
                        if (activeLabel == null) activeLabel = "Puls $liveHr bpm"
                        minsSince = null
                    }
                }
            }
            if (liveWatch.state == "EXERCISE") {
                if (1.0 > activityLoad) {
                    activityLoad = 1.0
                    activeLabel = activeLabel ?: ActivityTracker.exerciseName(liveWatch.exercise)
                    minsSince = null
                }
            }
        }

        return ForecastContext(
            bolusIob = bolusIob,
            activeCarbs = carbs,
            activityLoad = activityLoad.coerceIn(0.0, 1.3),
            activeActivityLabel = activeLabel,
            liveHr = liveHr,
            minsSinceActivity = minsSince,
            bolusActivity15Min = bolusAct15
        )
    }

    fun formatNote(ctx: ForecastContext): String? {
        if (!ctx.hasContext) return null
        val parts = ArrayList<String>(3)
        if (ctx.activityLoad >= 0.2) {
            val actText = when {
                ctx.minsSinceActivity != null ->
                    "Nachwirkung ${ctx.activeActivityLabel ?: "Sport"} (vor ${ctx.minsSinceActivity} min)"
                ctx.activeActivityLabel != null && ctx.liveHr >= ActivityTracker.EFFORT_HR_ON &&
                    !ctx.activeActivityLabel.startsWith("Puls ") ->
                    "${ctx.activeActivityLabel} (${ctx.liveHr} bpm)"
                ctx.activeActivityLabel != null -> ctx.activeActivityLabel
                else -> "Bewegung"
            }
            parts.add(actText)
        }
        if (ctx.bolusIob >= 0.25) {
            parts.add(String.format(java.util.Locale.GERMAN, "%.1f IE IOB", ctx.bolusIob))
        }
        if (ctx.activeCarbs >= 5.0) {
            parts.add("${ctx.activeCarbs.roundToInt()} g KH aktiv")
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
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

/** Aenderungen (mg/dL gegenueber jetzt) fuer 5/10/15 min, optional mit bedingter Extremlinie und 30-min-Ausblick. */
class FanDeltas(
    val mid: FloatArray,
    val lo: FloatArray,
    val hi: FloatArray,
    val samples: Int,
    val extreme: FloatArray? = null,
    val mid30: Float = Float.NaN,
    val lo30: Float = Float.NaN,
    val meanIob: Float = 0f,
    val meanActivity: Float = 0f,
    val ctxShift15: Float = 0f,
    val hi30: Float = Float.NaN,
    val ext30: Float = Float.NaN,
    val mid60: Float = Float.NaN,
    val lo60: Float = Float.NaN,
    val hi60: Float = Float.NaN,
    val ext60: Float = Float.NaN
)

/**
 * Hybrides Vorhersage-Modell (2-stufige Ridge-Regression + heteroskedastisches Residuen-k-NN):
 *  - Stufe 1 (CGM-Ridge): schaetzt den bedingten Mittelwert fuer 5/10/15/30 min aus mehrskaligen Steigungen,
 *    Niveau, Glukose-Rausch-Korrektur, Steigungs-Asymmetrie und Tageszeit-Harmonischen.
 *  - Stufe 2 (Kontext-Ridge): lernt auf dem belegten Tagebuch-Zeitraum die zusaetzliche Wirkung von momentaner
 *    Bolus-Wirkrate, aktiven KH und Sport/Belastung (ohne unverzeichnete Tage zu verzerren).
 *  - Residuen-k-NN: schaetzt aus den [RES_NEIGHBOURS] aehnlichsten Situationen im 6D-Regime-Raum (inkl. lokaler
 *    Unruhe) die distanz-, aktualitaetsgewichteten und kalibrierten Quantile (Faecher + bedingte Extremlinie).
 */
class ForecastModel private constructor(
    private val regFeat: FloatArray,     // size * DIM (6D Regime-Raum)
    private val outc: FloatArray,        // size * HORIZONS (rohe Aenderungen, NaN = unbekannt)
    private val resOut: FloatArray,      // size * HORIZONS (Residuen nach Ridge [+ Kontext])
    private val basePredAt: FloatArray,  // size * HORIZONS (Basisvorhersage je Trainingspunkt fuer Selbstkontrolle)
    private val tsMin: IntArray,         // Zeitpunkt in Minuten (fuer Selbstkontrolle & Aktualitaet)
    private val iobAt: FloatArray,       // rohes Bolus-IOB je Situation
    private val actAt: FloatArray,       // rohe Aktivitaetslast je Situation
    val size: Int,
    val builtAt: Long,
    private val allFalls: Array<FloatArray>,
    private val wCgm: Array<DoubleArray>,
    private val wCtx: Array<DoubleArray>,
    private val ctxLearned: Boolean,
    private val dayWeight: Double,
    private val hasJournalContext: Boolean
) {
    private val maxTsMin: Int = if (tsMin.isEmpty()) 0 else tsMin.max()

    /** Genug eigene Daten fuer eine gelernte Vorschau? (entspricht grob einer Woche) */
    val learned: Boolean get() = size >= MIN_SAMPLES

    /** [minuteOfDay]: Ortszeit in Minuten seit Mitternacht (siehe [minuteOfDay]). */
    fun fan(
        rate: Double,
        value: Int,
        prevRate: Double?,
        fitted: Double,
        coverage: Int,
        minuteOfDay: Int,
        context: ForecastContext? = null,
        useContext: Boolean = true,
        extremePermille: Int = 5,
        rateShort: Double? = null,
        rateLong: Double? = null,
        lastStepRate: Double? = null,
        volatility: Double? = null,
        accPer10Min: Double? = null
    ): FanDeltas? {
        val regQ = FloatArray(DIM)
        fillRegime(regQ, 0, rate, rateShort, value, volatility, minuteOfDay, dayWeight)

        val xCgm = DoubleArray(RIDGE_DIM)
        val acc = accPer10Min ?: if (prevRate == null) null else rate - prevRate
        fillRidge(xCgm, rate, rateShort, lastStepRate, rateLong, acc, value, fitted, minuteOfDay, dayWeight)

        val applyCtx = useContext && ctxLearned && context != null
        val xCtx = if (applyCtx) {
            DoubleArray(CTX_DIM).also {
                fillCtx(it, context!!.bolusActivity15Min, context.activeCarbs, context.activityLoad, context.bolusIob)
            }
        } else null

        val basePred = DoubleArray(HORIZONS)
        var ctxShift15 = 0f
        for (h in 0 until HORIZONS) {
            var s = dot(xCgm, wCgm[h])
            if (xCtx != null) {
                val cs = dot(xCtx, wCtx[h])
                s += cs
                if (h == 2) ctxShift15 = cs.toFloat()
            }
            basePred[h] = s
        }

        return fanFor(
            qReg = regQ,
            qo = 0,
            basePred = basePred,
            coverage = coverage,
            excludeMin = -1,
            excludeSpan = EXCLUDE_MIN,
            extremePermille = extremePermille,
            ctxShift15 = ctxShift15
        )
    }

    private fun fanFor(
        qReg: FloatArray,
        qo: Int,
        basePred: DoubleArray,
        coverage: Int,
        excludeMin: Int,
        excludeSpan: Int,
        extremePermille: Int = 5,
        ctxShift15: Float = 0f
    ): FanDeltas? {
        if (size < MIN_NEIGHBOURS) return null
        val q0 = qReg[qo]; val q1 = qReg[qo + 1]; val q2 = qReg[qo + 2]
        val q3 = qReg[qo + 3]; val q4 = qReg[qo + 4]; val q5 = qReg[qo + 5]
        val hasQ3 = !q3.isNaN()

        val k = minOf(RES_NEIGHBOURS, size)
        val heapIdx = IntArray(k)
        val heapDist = FloatArray(k)
        var heapSize = 0

        fun siftUp(pos0: Int) {
            var pos = pos0
            while (pos > 0) {
                val p = (pos - 1) ushr 1
                if (heapDist[pos] <= heapDist[p]) break
                val td = heapDist[pos]; heapDist[pos] = heapDist[p]; heapDist[p] = td
                val ti = heapIdx[pos]; heapIdx[pos] = heapIdx[p]; heapIdx[p] = ti
                pos = p
            }
        }

        fun siftDown(pos0: Int) {
            var pos = pos0
            while (true) {
                val left = (pos shl 1) + 1
                if (left >= heapSize) break
                val right = left + 1
                val largest = if (right < heapSize && heapDist[right] > heapDist[left]) right else left
                if (heapDist[pos] >= heapDist[largest]) break
                val td = heapDist[pos]; heapDist[pos] = heapDist[largest]; heapDist[largest] = td
                val ti = heapIdx[pos]; heapIdx[pos] = heapIdx[largest]; heapIdx[largest] = ti
                pos = largest
            }
        }

        for (i in 0 until size) {
            if (excludeMin >= 0 && abs(tsMin[i] - excludeMin) <= excludeSpan) continue
            val o = i * DIM
            val a = regFeat[o] - q0
            val b = regFeat[o + 1] - q1
            val c = regFeat[o + 2] - q2
            val f3 = regFeat[o + 3]
            val e = if (hasQ3 && !f3.isNaN()) f3 - q3 else 0f
            val f = regFeat[o + 4] - q4
            val g = regFeat[o + 5] - q5
            val dSq = a * a + b * b + c * c + e * e + f * f + g * g
            if (heapSize < k) {
                heapIdx[heapSize] = i
                heapDist[heapSize] = dSq
                siftUp(heapSize)
                heapSize++
            } else if (dSq < heapDist[0]) {
                heapIdx[0] = i
                heapDist[0] = dSq
                siftDown(0)
            }
        }
        if (heapSize < MIN_NEIGHBOURS) return null

        val distSorted = heapDist.copyOf(heapSize)
        distSorted.sort()
        val scale = maxOf(distSorted[heapSize / 2], 0.05f).toDouble()

        val weights = FloatArray(heapSize)
        var sumW = 0.0
        var sumIob = 0.0
        var sumAct = 0.0
        for (m in 0 until heapSize) {
            val idx = heapIdx[m]
            val wDist = exp(-0.5 * heapDist[m] / scale)
            val ageDays = ((maxTsMin - tsMin[idx]) / 1440.0).coerceAtLeast(0.0)
            val wAge = exp(-ageDays / RECENCY_TAU_DAYS)
            val w = (wDist * wAge).toFloat().coerceAtLeast(1e-6f)
            weights[m] = w
            sumW += w
            if (hasJournalContext) {
                sumIob += w * iobAt[idx]
                sumAct += w * actAt[idx]
            }
        }
        val meanIob = if (sumW > 0.0 && hasJournalContext) (sumIob / sumW).toFloat() else 0f
        val meanAct = if (sumW > 0.0 && hasJournalContext) (sumAct / sumW).toFloat() else 0f

        val loQ = (100 - coverage.coerceIn(50, 98)) / 200.0
        val condExtQ = when {
            extremePermille <= 2 -> 0.01
            extremePermille <= 5 -> 0.025
            else -> 0.045
        }
        val mid = FloatArray(3)
        val lo = FloatArray(3)
        val hi = FloatArray(3)
        val ext = FloatArray(3)
        var samples = Int.MAX_VALUE
        val valBuf = FloatArray(heapSize)
        val wtBuf = FloatArray(heapSize)

        for (h in 0 until 3) {
            var n = 0
            for (m in 0 until heapSize) {
                val v = resOut[heapIdx[m] * HORIZONS + h]
                if (!v.isNaN()) {
                    valBuf[n] = v
                    wtBuf[n] = weights[m]
                    n++
                }
            }
            if (n < MIN_NEIGHBOURS) return null
            sortPairs(valBuf, wtBuf, n)
            val qExt = weightedQuantile(valBuf, wtBuf, n, condExtQ)
            val qLo = weightedQuantile(valBuf, wtBuf, n, loQ)
            val q50 = weightedQuantile(valBuf, wtBuf, n, 0.5)
            val qHi = weightedQuantile(valBuf, wtBuf, n, 1.0 - loQ)
            val bp = basePred[h].toFloat()
            val mVal = bp + q50
            mid[h] = mVal
            lo[h] = mVal + (qLo - q50) * FAN_CALIB_SCALE
            hi[h] = mVal + (qHi - q50) * FAN_CALIB_SCALE
            ext[h] = mVal + (qExt - q50) * FAN_CALIB_SCALE
            samples = minOf(samples, n)
        }

        var n30 = 0
        for (m in 0 until heapSize) {
            val v = resOut[heapIdx[m] * HORIZONS + 3]
            if (!v.isNaN()) {
                valBuf[n30] = v
                wtBuf[n30] = weights[m]
                n30++
            }
        }
        var mid30 = Float.NaN
        var lo30 = Float.NaN
        var hi30 = Float.NaN
        var ext30 = Float.NaN
        if (n30 >= MIN_NEIGHBOURS) {
            sortPairs(valBuf, wtBuf, n30)
            val qExt30 = weightedQuantile(valBuf, wtBuf, n30, condExtQ)
            val qLo30 = weightedQuantile(valBuf, wtBuf, n30, loQ)
            val q5030 = weightedQuantile(valBuf, wtBuf, n30, 0.5)
            val qHi30 = weightedQuantile(valBuf, wtBuf, n30, 1.0 - loQ)
            val m30 = basePred[3].toFloat() + q5030
            mid30 = m30
            lo30 = m30 + (qLo30 - q5030) * FAN_CALIB_SCALE
            hi30 = m30 + (qHi30 - q5030) * FAN_CALIB_SCALE
            ext30 = m30 + (qExt30 - q5030) * FAN_CALIB_SCALE
        }

        var n60 = 0
        for (m in 0 until heapSize) {
            val v = resOut[heapIdx[m] * HORIZONS + 4]
            if (!v.isNaN()) {
                valBuf[n60] = v
                wtBuf[n60] = weights[m]
                n60++
            }
        }
        var mid60 = Float.NaN
        var lo60 = Float.NaN
        var hi60 = Float.NaN
        var ext60 = Float.NaN
        if (n60 >= MIN_NEIGHBOURS) {
            sortPairs(valBuf, wtBuf, n60)
            val qExt60 = weightedQuantile(valBuf, wtBuf, n60, condExtQ)
            val qLo60 = weightedQuantile(valBuf, wtBuf, n60, loQ)
            val q5060 = weightedQuantile(valBuf, wtBuf, n60, 0.5)
            val qHi60 = weightedQuantile(valBuf, wtBuf, n60, 1.0 - loQ)
            val m60 = basePred[4].toFloat() + q5060
            mid60 = m60
            lo60 = m60 + (qLo60 - q5060) * FAN_CALIB_SCALE
            hi60 = m60 + (qHi60 - q5060) * FAN_CALIB_SCALE
            ext60 = m60 + (qExt60 - q5060) * FAN_CALIB_SCALE
        }

        return FanDeltas(mid, lo, hi, samples, ext, mid30, lo30, meanIob, meanAct, ctxShift15, hi30, ext30, mid60, lo60, hi60, ext60)
    }

    /** Gelernte Extremlinie: so stark fiel der Wert nur in [permille] Promille aller Zeitpunkte (negativ). */
    fun extremeDelta(horizonIndex: Int, permille: Int): Float? {
        val a = allFalls.getOrNull(horizonIndex) ?: return null
        if (a.size < MIN_EXTREME_SAMPLES) return null
        return quantile(a, permille.coerceIn(1, 100) / 1000.0)
    }

    /**
     * Selbstkontrolle: wie oft lag der Wert nach [horizonMinutes] Minuten tatsaechlich im Faecher?
     */
    fun selfCheck(
        coverage: Int,
        sinceMillis: Long,
        maxChecks: Int = 200,
        horizonMinutes: Int = 15
    ): Pair<Int, Int>? {
        val hIdx = when {
            horizonMinutes >= 45 -> 4
            horizonMinutes >= 22 -> 3
            else -> 2
        }
        val since = (sinceMillis / 60_000L).toInt()
        val idx = ArrayList<Int>()
        for (i in 0 until size) if (tsMin[i] >= since && !outc[i * HORIZONS + hIdx].isNaN()) idx.add(i)
        if (idx.size < 20) return null
        val stride = maxOf(1, idx.size / maxChecks)
        var inside = 0
        var total = 0
        var p = 0
        val bp = DoubleArray(HORIZONS)
        while (p < idx.size) {
            val i = idx[p]
            for (h in 0 until HORIZONS) bp[h] = basePredAt[i * HORIZONS + h].toDouble()
            val f = fanFor(regFeat, i * DIM, bp, coverage, tsMin[i], SELF_CHECK_EXCLUDE_MIN)
            if (f != null) {
                val (loH, hiH) = when (hIdx) {
                    3 -> f.lo30 to f.hi30
                    4 -> f.lo60 to f.hi60
                    else -> f.lo[2] to f.hi[2]
                }
                val y = outc[i * HORIZONS + hIdx]
                if (!loH.isNaN() && !hiH.isNaN()) {
                    if (y >= loH && y <= hiH) inside++
                    total++
                }
            }
            p += stride
        }
        return if (total < 20) null else (inside * 100.0 / total).roundToInt() to total
    }

    /** Kausaler 80%-Pinball-Verlust je Horizont (5/10/15/30/60 min) fuer die Ensemble-Gewichtung. */
    fun horizonLosses(coverage: Int, sinceMillis: Long, maxChecks: Int = 120): DoubleArray? {
        val loQ = (100 - coverage.coerceIn(50, 98)) / 200.0
        val since = (sinceMillis / 60_000L).toInt()
        val idx = ArrayList<Int>()
        for (i in 0 until size) if (tsMin[i] >= since && !outc[i * HORIZONS + 2].isNaN()) idx.add(i)
        if (idx.size < 20) return null
        val stride = maxOf(1, idx.size / maxChecks)
        val sum = DoubleArray(HORIZONS)
        val cnt = IntArray(HORIZONS)
        val bp = DoubleArray(HORIZONS)
        var p = 0
        while (p < idx.size) {
            val i = idx[p]
            for (h in 0 until HORIZONS) bp[h] = basePredAt[i * HORIZONS + h].toDouble()
            val f = fanFor(regFeat, i * DIM, bp, coverage, tsMin[i], SELF_CHECK_EXCLUDE_MIN)
            if (f != null) {
                for (h in 0 until HORIZONS) {
                    val y = outc[i * HORIZONS + h]
                    if (y.isNaN()) continue
                    val (loH, hiH) = when (h) {
                        3 -> f.lo30 to f.hi30
                        4 -> f.lo60 to f.hi60
                        else -> f.lo[h] to f.hi[h]
                    }
                    if (loH.isNaN() || hiH.isNaN()) continue
                    fun loss(q: Double, pred: Float): Double = if (y >= pred) q * (y - pred) else (1 - q) * (pred - y)
                    sum[h] += 0.5 * (loss(loQ, loH) + loss(1.0 - loQ, hiH))
                    cnt[h]++
                }
            }
            p += stride
        }
        val out = DoubleArray(HORIZONS) { h -> if (cnt[h] >= 15) sum[h] / cnt[h] else Double.NaN }
        return if (out.any { it.isFinite() }) out else null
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
        val bp = DoubleArray(HORIZONS)
        while (i < size) {
            for (h in 0 until HORIZONS) bp[h] = basePredAt[i * HORIZONS + h].toDouble()
            val f = fanFor(regFeat, i * DIM, bp, coverage, tsMin[i], excludeSpan)
            if (f != null) {
                for (h in 0 until 3) {
                    val y = outc[i * HORIZONS + h]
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
        /** Merkmale im Regime-Raum: Tempo, Kurzfrist-Abweichung, Niveau, lokale Unruhe, Tageszeit (2). */
        const val DIM = 6
        const val RIDGE_DIM = 16
        const val CTX_DIM = 4
        const val HORIZONS = 5
        val HORIZON_MINUTES = intArrayOf(5, 10, 15, 30, 60)
        /** Gewicht der Tageszeit: 12 Stunden Abstand zaehlen so viel wie [DAY_WEIGHT] * 2 Einheiten der anderen Merkmale. */
        const val DAY_WEIGHT = 0.5
        const val CONTEXT_WEIGHT = 0.65
        const val RESIDUAL_SCALE = 12.0
        const val NEIGHBOURS = 200
        const val RES_NEIGHBOURS = 250
        const val MIN_NEIGHBOURS = 30
        const val MIN_SAMPLES = 1500
        const val MIN_EXTREME_SAMPLES = 2000
        const val MAX_SAMPLES = 120_000
        const val EXCLUDE_MIN = 30
        const val SELF_CHECK_EXCLUDE_MIN = 60
        private const val RECENCY_TAU_DAYS = 60.0
        private const val RIDGE_LAMBDA = 60.0
        private const val CTX_LAMBDA = 180.0
        private const val MIN_CTX_SAMPLES = 300
        private const val FAN_CALIB_SCALE = 1.04f
        private const val HALF_WINDOW_MS = 150_000L          // Zielwert = Mittel der Live-Werte +-2,5 min
        private const val PREV_GAP_MS = 8L * 60_000L         // Tempo "vor ~10 Minuten" ...
        private const val PREV_MAX_MS = 16L * 60_000L        // ... hoechstens 16 Minuten alt
        internal const val SHORT_WIN_MS = 10L * 60_000L
        internal const val SHORT_TAU_MIN = 4.0
        internal const val SHORT_MIN_SPAN_MS = 4L * 60_000L
        internal const val LONG_WIN_MS = 40L * 60_000L
        internal const val LONG_TAU_MIN = 20.0
        internal const val LONG_MIN_SPAN_MS = 20L * 60_000L

        /** Merkmale skaliert ablegen (kompatibel fuer Tests). */
        internal fun fill(
            dst: FloatArray,
            off: Int,
            rate: Double,
            value: Int,
            prevRate: Double?,
            fitted: Double,
            minuteOfDay: Int,
            dayWeight: Double
        ) {
            dst[off] = rate.toFloat()
            dst[off + 1] = ((value - 140) / 40.0).toFloat()
            dst[off + 2] = if (prevRate == null) Float.NaN else ((rate - prevRate) * 0.7).toFloat()
            dst[off + 3] = (((value - fitted) / RESIDUAL_SCALE).coerceIn(-2.0, 2.0)).toFloat()
            val angle = 2.0 * Math.PI * (((minuteOfDay % 1440) + 1440) % 1440) / 1440.0
            dst[off + 4] = (dayWeight * cos(angle)).toFloat()
            dst[off + 5] = (dayWeight * sin(angle)).toFloat()
        }

        private fun fillRegime(
            dst: FloatArray,
            off: Int,
            rate20: Double,
            rateShort: Double?,
            value: Int,
            volatility: Double?,
            minuteOfDay: Int,
            dayWeight: Double
        ) {
            val r20 = rate20.coerceIn(-5.0, 5.0)
            val dShort = abs((rateShort ?: r20).coerceIn(-5.0, 5.0) - r20).coerceIn(0.0, 3.0)
            val vz = (value - 140) / 40.0
            val angle = 2.0 * Math.PI * (((minuteOfDay % 1440) + 1440) % 1440) / 1440.0
            dst[off] = r20.toFloat()
            dst[off + 1] = (dShort * 0.7).toFloat()
            dst[off + 2] = (vz * 0.6).toFloat()
            dst[off + 3] = if (volatility == null) Float.NaN else ((volatility.coerceIn(0.0, 20.0) / 3.0) * 0.8).toFloat()
            dst[off + 4] = (dayWeight * cos(angle)).toFloat()
            dst[off + 5] = (dayWeight * sin(angle)).toFloat()
        }

        private fun fillRidge(
            dst: DoubleArray,
            rate20: Double,
            rateShort: Double?,
            lastStep: Double?,
            rateLong: Double?,
            accPer10Min: Double?,
            value: Int,
            fitted: Double,
            minuteOfDay: Int,
            dayWeight: Double
        ) {
            val r20 = rate20.coerceIn(-5.0, 5.0)
            val r8 = (rateShort ?: r20).coerceIn(-5.0, 5.0)
            val ls = (lastStep ?: r8).coerceIn(-5.0, 5.0)
            val r40 = (rateLong ?: r20).coerceIn(-5.0, 5.0)
            val ac = (accPer10Min ?: 0.0).coerceIn(-4.0, 4.0)
            val res = (value - fitted).coerceIn(-25.0, 25.0)
            val vz = (value - 140.0) / 40.0
            val dayScale = if (dayWeight > 0.0) 1.0 else 0.0
            val angle = 2.0 * Math.PI * (((minuteOfDay % 1440) + 1440) % 1440) / 1440.0
            dst[0] = 1.0
            dst[1] = r20
            dst[2] = tanh(r20 / 1.5)
            dst[3] = maxOf(0.0, r20)
            dst[4] = r8 - r20
            dst[5] = ls - r8
            dst[6] = r40 - r20
            dst[7] = ac
            dst[8] = res
            dst[9] = vz
            dst[10] = vz * vz
            dst[11] = vz * r20
            dst[12] = dayScale * cos(angle)
            dst[13] = dayScale * sin(angle)
            dst[14] = dayScale * cos(2.0 * angle)
            dst[15] = dayScale * sin(2.0 * angle)
        }

        private fun fillCtx(
            dst: DoubleArray,
            bolusActivity15: Double,
            carbs: Double,
            activityLoad: Double,
            bolusIob: Double
        ) {
            dst[0] = (bolusActivity15 * 2.0).coerceIn(0.0, 6.0)
            dst[1] = (carbs / 40.0).coerceIn(0.0, 3.0)
            dst[2] = activityLoad.coerceIn(0.0, 1.5)
            dst[3] = (activityLoad.coerceIn(0.0, 1.5) * minOf(bolusIob, 4.0) / 2.0).coerceIn(0.0, 3.0)
        }

        private fun dot(a: DoubleArray, b: DoubleArray): Double {
            var s = 0.0
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        private fun solveSpd(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
            val n = b.size
            val l = Array(n) { DoubleArray(n) }
            for (i in 0 until n) {
                for (j in 0..i) {
                    var sum = a[i][j]
                    for (k in 0 until j) sum -= l[i][k] * l[j][k]
                    if (i == j) {
                        if (!sum.isFinite() || sum <= 1e-12) return DoubleArray(n)
                        l[i][j] = sqrt(sum)
                    } else {
                        l[i][j] = sum / l[j][j]
                    }
                }
            }
            val y = DoubleArray(n)
            for (i in 0 until n) {
                var sum = b[i]
                for (k in 0 until i) sum -= l[i][k] * y[k]
                y[i] = sum / l[i][i]
            }
            val x = DoubleArray(n)
            for (i in n - 1 downTo 0) {
                var sum = y[i]
                for (k in i + 1 until n) sum -= l[k][i] * x[k]
                val v = sum / l[i][i]
                if (!v.isFinite()) return DoubleArray(n)
                x[i] = v
            }
            return x
        }

        /** Ortszeit des Geraets in Minuten seit Mitternacht (mit Sommerzeit). */
        fun minuteOfDay(epochMillis: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Int {
            val local = epochMillis + zone.getOffset(epochMillis)
            return (((local / 60_000L) % 1440L + 1440L) % 1440L).toInt()
        }

        /** In-place Insertion-Sort nach [vals] (fuer <= 250 Nachbarn allokationsfrei). */
        private fun sortPairs(vals: FloatArray, wts: FloatArray, n: Int) {
            for (i in 1 until n) {
                val v = vals[i]
                val w = wts[i]
                var j = i - 1
                while (j >= 0 && vals[j] > v) {
                    vals[j + 1] = vals[j]
                    wts[j + 1] = wts[j]
                    j--
                }
                vals[j + 1] = v
                wts[j + 1] = w
            }
        }

        /** Gewichtetes Quantil ueber sortierte [vals] mit zugehoerigen [wts] > 0. */
        internal fun weightedQuantile(vals: FloatArray, wts: FloatArray, n: Int, q: Double): Float {
            if (n <= 0) return Float.NaN
            if (n == 1) return vals[0]
            var totalW = 0.0
            for (i in 0 until n) totalW += wts[i].toDouble()
            if (totalW <= 0.0) return vals[n / 2]
            val c0 = 0.5 * wts[0]
            val cLast = totalW - 0.5 * wts[n - 1]
            if (cLast <= c0) return vals[0]
            val target = c0 + q.coerceIn(0.0, 1.0) * (cLast - c0)
            var cum = wts[0].toDouble()
            var prevC = c0
            var prevV = vals[0]
            for (i in 1 until n) {
                val wi = wts[i].toDouble()
                val c = cum + 0.5 * wi
                if (target <= c) {
                    val span = c - prevC
                    val frac = if (span <= 1e-12) 0f else ((target - prevC) / span).toFloat()
                    return prevV + frac * (vals[i] - prevV)
                }
                cum += wi
                prevC = c
                prevV = vals[i]
            }
            return vals[n - 1]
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
            val m30 = (0.15 * rate * 30.0).toFloat()
            val half30 = (2.4 * 30.0.pow(0.75) * widen).toFloat()
            val m60 = (0.08 * rate * 60.0).toFloat()
            val half60 = (2.4 * 60.0.pow(0.75) * widen).toFloat()
            return FanDeltas(
                mid = mid,
                lo = lo,
                hi = hi,
                samples = 0,
                mid30 = m30,
                lo30 = m30 - half30,
                hi30 = m30 + half30,
                mid60 = m60,
                lo60 = m60 - half60,
                hi60 = m60 + half60
            )
        }

        /** [ts]/[values]: nur Live-Werte, aufsteigend nach Zeit. Optional mit [journal] fuer Stufe-2-Kontext. */
        fun build(
            ts: LongArray,
            values: IntArray,
            now: Long,
            zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
            dayWeight: Double = DAY_WEIGHT,
            journal: Journal? = null
        ): ForecastModel {
            val n = ts.size
            val prefix = LongArray(n + 1)
            for (i in 0 until n) prefix[i + 1] = prefix[i] + values[i]
            val rate = DoubleArray(n) { Double.NaN }
            val fitted = DoubleArray(n)
            val vol = DoubleArray(n) { 2.0 }
            val rateShort = DoubleArray(n) { Double.NaN }
            val rateLong = DoubleArray(n) { Double.NaN }
            val lastStep = DoubleArray(n) { Double.NaN }

            for (i in 0 until n) {
                val e = TrendEstimator.estimate(ts, values, i)
                if (e != null) {
                    rate[i] = e.ratePerMin
                    fitted[i] = e.fitted
                    vol[i] = e.volatility
                }
                val es = TrendEstimator.estimate(ts, values, i, SHORT_WIN_MS, SHORT_TAU_MIN, 2, SHORT_MIN_SPAN_MS)
                if (es != null) rateShort[i] = es.ratePerMin
                val el = TrendEstimator.estimate(ts, values, i, LONG_WIN_MS, LONG_TAU_MIN, 4, LONG_MIN_SPAN_MS)
                if (el != null) rateLong[i] = el.ratePerMin
                if (i > 0) {
                    val dtMin = (ts[i] - ts[i - 1]) / 60_000.0
                    if (dtMin in 1.0..10.0) lastStep[i] = (values[i] - values[i - 1]) / dtMin
                }
            }

            val out = FloatArray(n * HORIZONS)
            val allCount = IntArray(3)
            for (i in 0 until n) {
                for (h in 0 until HORIZONS) {
                    val target = ts[i] + HORIZON_MINUTES[h] * 60_000L
                    val a = lowerBound(ts, target - HALF_WINDOW_MS)
                    val b = lowerBound(ts, target + HALF_WINDOW_MS + 1)
                    if (b > a) {
                        out[i * HORIZONS + h] = ((prefix[b] - prefix[a]).toDouble() / (b - a) - values[i]).toFloat()
                        if (h < 3) allCount[h]++
                    } else {
                        out[i * HORIZONS + h] = Float.NaN
                    }
                }
            }
            val allFalls = Array(3) { h ->
                val arr = FloatArray(allCount[h])
                var c = 0
                for (i in 0 until n) {
                    val v = out[i * HORIZONS + h]
                    if (!v.isNaN()) arr[c++] = v
                }
                arr.sort()
                arr
            }

            // Brauchbare Punkte: gueltige 20-min-Steigung + mind. ein 5..15-min-Zielwert;
            // fehlende prevRate im [8..16]-min-Fenster wird zeitnormiert toleriert statt den Punkt zu verwerfen.
            val keep = ArrayList<Int>()
            val accArr = DoubleArray(n) { Double.NaN }
            var j = -1
            for (i in 0 until n) {
                while (j + 1 < n && ts[j + 1] <= ts[i] - PREV_GAP_MS) j++
                if (rate[i].isNaN()) continue
                val o = i * HORIZONS
                if (out[o].isNaN() && out[o + 1].isNaN() && out[o + 2].isNaN()) continue
                if (j >= 0 && ts[i] - ts[j] <= PREV_MAX_MS && !rate[j].isNaN()) {
                    val dtMin = ((ts[i] - ts[j]) / 60_000.0).coerceAtLeast(1.0)
                    accArr[i] = (rate[i] - rate[j]) * (10.0 / dtMin)
                }
                keep.add(i)
            }

            val boluses = journal?.doses?.filter { it.kind == InsulinKind.BOLUS && it.units > 0.0 }?.sortedBy { it.time }.orEmpty()
            val meals = journal?.meals?.filter { it.carbs > 0.0 }?.sortedBy { it.time }.orEmpty()
            val acts = journal?.activities?.filter { !ActivityTracker.isSleep(it) }?.sortedBy { it.start }.orEmpty()
            val hasJournalContext = (boluses.size + meals.size + acts.size) >= 5
            val journalStartTs = if (hasJournalContext) {
                minOf(
                    boluses.firstOrNull()?.time ?: Long.MAX_VALUE,
                    meals.firstOrNull()?.time ?: Long.MAX_VALUE,
                    acts.firstOrNull()?.start ?: Long.MAX_VALUE
                )
            } else Long.MAX_VALUE

            val from = maxOf(0, keep.size - MAX_SAMPLES)
            val size = keep.size - from
            val regFeat = FloatArray(size * DIM)
            val outc = FloatArray(size * HORIZONS)
            val resOut = FloatArray(size * HORIZONS) { Float.NaN }
            val basePredAt = FloatArray(size * HORIZONS)
            val tsMin = IntArray(size)
            val iobAt = FloatArray(size)
            val actAt = FloatArray(size)

            val xCgmAll = Array(size) { DoubleArray(RIDGE_DIM) }
            val xCtxAll = if (hasJournalContext) Array(size) { DoubleArray(CTX_DIM) } else emptyArray()
            val inJournal = BooleanArray(size)

            val bolusCurve = journal?.therapy?.bolusCurve()
            val bolusDurMin = journal?.therapy?.bolusDurationMin?.toDouble() ?: 360.0
            val bolusWindowMs = (bolusDurMin * 60_000.0).toLong()
            var dStart = 0; var dEnd = 0
            var mStart = 0; var mEnd = 0
            var aStart = 0; var aEnd = 0

            val maxTsMs = if (size > 0) ts[keep[from + size - 1]] else now
            for (p in 0 until size) {
                val i = keep[from + p]
                val t = ts[i]
                val mod = minuteOfDay(t, zone)
                fillRegime(
                    regFeat, p * DIM, rate[i],
                    rateShort[i].takeIf { !it.isNaN() },
                    values[i], vol[i], mod, dayWeight
                )
                fillRidge(
                    xCgmAll[p], rate[i],
                    rateShort[i].takeIf { !it.isNaN() },
                    lastStep[i].takeIf { !it.isNaN() },
                    rateLong[i].takeIf { !it.isNaN() },
                    accArr[i].takeIf { !it.isNaN() },
                    values[i], fitted[i], mod, dayWeight
                )
                val oo = i * HORIZONS
                val po = p * HORIZONS
                for (h in 0 until HORIZONS) outc[po + h] = out[oo + h]
                tsMin[p] = (t / 60_000L).toInt()

                if (hasJournalContext && bolusCurve != null && t >= journalStartTs) {
                    inJournal[p] = true
                    while (dEnd < boluses.size && boluses[dEnd].time <= t) dEnd++
                    while (dStart < dEnd && t - boluses[dStart].time >= bolusWindowMs) dStart++
                    var iob = 0.0
                    var act15 = 0.0
                    for (k in dStart until dEnd) {
                        val el = (t - boluses[k].time) / 60_000.0
                        if (el in 0.0..bolusDurMin) {
                            iob += boluses[k].units * bolusCurve.remaining(el)
                            act15 += boluses[k].units * bolusCurve.activity(el) * 15.0
                        }
                    }

                    while (mEnd < meals.size && meals[mEnd].time <= t) mEnd++
                    while (mStart < mEnd && t - meals[mStart].time >= 180L * 60_000L) mStart++
                    var carbs = 0.0
                    for (k in mStart until mEnd) {
                        val el = (t - meals[k].time) / 60_000.0
                        val rem = if (el <= 15.0) 1.0 else ((180.0 - el) / 165.0).coerceIn(0.0, 1.0)
                        carbs += meals[k].carbs * rem
                    }

                    while (aEnd < acts.size && acts[aEnd].start <= t) aEnd++
                    while (aStart < aEnd) {
                        val ev = acts[aStart]
                        val evEnd = if (ev.end > 0L) ev.end else maxOf(ev.lastAt, ev.start)
                        if (t - evEnd > 4L * 60 * 60_000L) aStart++ else break
                    }
                    var act = 0.0
                    for (k in aStart until aEnd) {
                        val ev = acts[k]
                        val ongoing = ev.end == 0L
                        val evEnd = if (ongoing) maxOf(ev.lastAt, ev.start) else ev.end
                        val load = when {
                            ongoing && t - evEnd <= 35L * 60_000L -> when {
                                ev.type == ActivityTracker.TYPE_WALK -> 0.65
                                ev.avgHr >= 140 -> 1.2
                                else -> 1.0
                            }
                            !ongoing && ev.end >= t -> when {
                                ev.type == ActivityTracker.TYPE_WALK -> 0.65
                                ev.avgHr >= 140 -> 1.2
                                else -> 1.0
                            }
                            !ongoing && t - ev.end in 0L..(4L * 60 * 60_000L) -> {
                                val afterMin = (t - ev.end) / 60_000.0
                                val base = if (ev.type == ActivityTracker.TYPE_WALK) 0.35 else 0.55
                                base * exp(-afterMin / 130.0)
                            }
                            else -> 0.0
                        }
                        if (load > act) act = load
                    }
                    iobAt[p] = iob.toFloat()
                    actAt[p] = act.toFloat()
                    fillCtx(xCtxAll[p], act15, carbs, act, iob)
                }
            }

            // Stufe 1: CGM-Ridge je Horizont fitten (aktualitaetsgewichtet)
            val wCgm = Array(HORIZONS) { DoubleArray(RIDGE_DIM) }
            val wCtx = Array(HORIZONS) { DoubleArray(CTX_DIM) }
            var ctxSamples = 0
            if (size >= MIN_SAMPLES) {
                for (h in 0 until HORIZONS) {
                    val aMat = Array(RIDGE_DIM) { DoubleArray(RIDGE_DIM) }
                    val bVec = DoubleArray(RIDGE_DIM)
                    for (p in 0 until size) {
                        val y = outc[p * HORIZONS + h]
                        if (y.isNaN()) continue
                        val ageDays = ((maxTsMs - ts[keep[from + p]]) / 86_400_000.0).coerceAtLeast(0.0)
                        val w = exp(-ageDays / RECENCY_TAU_DAYS)
                        val x = xCgmAll[p]
                        val wy = w * y
                        for (r in 0 until RIDGE_DIM) {
                            val wxr = w * x[r]
                            bVec[r] += wxr * y
                            for (c in 0..r) aMat[r][c] += wxr * x[c]
                        }
                    }
                    for (r in 0 until RIDGE_DIM) {
                        for (c in 0 until r) aMat[c][r] = aMat[r][c]
                        aMat[r][r] += if (r == 0) 1e-3 else RIDGE_LAMBDA
                    }
                    wCgm[h] = solveSpd(aMat, bVec)

                    for (p in 0 until size) {
                        val y = outc[p * HORIZONS + h]
                        if (y.isNaN()) continue
                        val pred1 = dot(xCgmAll[p], wCgm[h])
                        basePredAt[p * HORIZONS + h] = pred1.toFloat()
                        resOut[p * HORIZONS + h] = (y - pred1).toFloat()
                    }
                }

                // Stufe 2: Kontext-Ridge ausschliesslich auf dem belegten Tagebuch-Zeitraum fitten
                if (hasJournalContext) {
                    for (p in 0 until size) if (inJournal[p] && !resOut[p * HORIZONS + 2].isNaN()) ctxSamples++
                    if (ctxSamples >= MIN_CTX_SAMPLES) {
                        for (h in 0 until HORIZONS) {
                            val aMat = Array(CTX_DIM) { DoubleArray(CTX_DIM) }
                            val bVec = DoubleArray(CTX_DIM)
                            for (p in 0 until size) {
                                if (!inJournal[p]) continue
                                val rErr = resOut[p * HORIZONS + h]
                                if (rErr.isNaN()) continue
                                val xc = xCtxAll[p]
                                for (r in 0 until CTX_DIM) {
                                    bVec[r] += xc[r] * rErr
                                    for (c in 0..r) aMat[r][c] += xc[r] * xc[c]
                                }
                            }
                            for (r in 0 until CTX_DIM) {
                                for (c in 0 until r) aMat[c][r] = aMat[r][c]
                                aMat[r][r] += CTX_LAMBDA
                            }
                            wCtx[h] = solveSpd(aMat, bVec)

                            for (p in 0 until size) {
                                if (!inJournal[p]) continue
                                val rErr = resOut[p * HORIZONS + h]
                                if (rErr.isNaN()) continue
                                val shift = dot(xCtxAll[p], wCtx[h])
                                basePredAt[p * HORIZONS + h] = (basePredAt[p * HORIZONS + h] + shift).toFloat()
                                resOut[p * HORIZONS + h] = (rErr - shift).toFloat()
                            }
                        }
                    }
                }
            }

            return ForecastModel(
                regFeat = regFeat,
                outc = outc,
                resOut = resOut,
                basePredAt = basePredAt,
                tsMin = tsMin,
                iobAt = iobAt,
                actAt = actAt,
                size = size,
                builtAt = now,
                allFalls = allFalls,
                wCgm = wCgm,
                wCtx = wCtx,
                ctxLearned = hasJournalContext && ctxSamples >= MIN_CTX_SAMPLES,
                dayWeight = dayWeight,
                hasJournalContext = hasJournalContext
            )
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
    val checked: Int,
    /** Zusammenfassung des Auto-Fittings (Sensorrauschen, Dynamik, Ensemble-Gewichte). */
    val autoFitNote: String? = null
)

/**
 * Haelt das gelernte Modell und den zuletzt gezeigten Pfeil (fuer die Traegheit). Nicht thread-sicher fuer
 * [evaluate] - der Aufrufer serialisiert (im Repository unter dem Abruf-Lock).
 */
class TrendEngine {
    @Volatile private var model: ForecastModel? = null
    private val immEngine = ImmForecastEngine()
    @Volatile private var ensembleImmWeights: DoubleArray = doubleArrayOf(0.20, 0.25, 0.30, 0.40, 0.55)
    private var prevTrend: Trend? = null
    private var prevTrendTs = 0L

    val modelSize: Int get() = model?.size ?: immEngine.sampleCount
    val modelLearned: Boolean get() = model?.learned == true || immEngine.isLearned

    fun modelDue(now: Long): Boolean {
        val m = model ?: return true
        return now - m.builtAt !in 0 until REBUILD_MS
    }

    /** Modell aus dem gespeicherten Verlauf neu aufbauen (rechenintensiv -> nicht auf dem Main-Thread). */
    fun rebuild(all: List<GlucoseReading>, now: Long, journal: Journal? = null) {
        val (ts, v) = liveArrays(all, null)
        val built = ForecastModel.build(ts, v, now, journal = journal)
        model = built
        immEngine.fit(all.filter { it.trend != Trend.UNKNOWN }, journal ?: Journal())

        val since14d = now - 14L * 86_400_000L
        val hLoss = if (built.learned) built.horizonLosses(80, since14d) else null
        val iLoss = immEngine.horizonLosses(80, since14d)
        val fallbackW = doubleArrayOf(0.15, 0.20, 0.28, 0.40, 0.55)
        ensembleImmWeights = DoubleArray(5) { h ->
            val lh = hLoss?.getOrNull(h) ?: Double.NaN
            val li = iLoss?.getOrNull(h) ?: Double.NaN
            when {
                !built.learned -> 0.85
                lh.isFinite() && li.isFinite() && lh > 0.05 && li > 0.05 -> {
                    val invH = 1.0 / (lh * lh * lh * lh)
                    val invI = 1.0 / (li * li * li * li)
                    (invI / (invH + invI)).coerceIn(0.05, 0.95)
                }
                else -> fallbackW[h]
            }
        }
    }

    fun reset() {
        model = null
        immEngine.reset()
        ensembleImmWeights = doubleArrayOf(0.20, 0.25, 0.30, 0.40, 0.55)
        prevTrend = null
        prevTrendTs = 0L
    }

    fun autoFitNote(algorithm: ForecastAlgorithm): String? {
        if (algorithm == ForecastAlgorithm.HYBRID) return null
        val base = immEngine.autoFitSummary ?: return null
        return if (algorithm == ForecastAlgorithm.ENSEMBLE) {
            val w15 = (ensembleImmWeights[2] * 100).roundToInt()
            val w30 = (ensembleImmWeights[3] * 100).roundToInt()
            val w60 = (ensembleImmWeights[4] * 100).roundToInt()
            "$base · IMM-Anteil ${w15}% (15m) / ${w30}% (30m) / ${w60}% (60m)"
        } else {
            base
        }
    }

    /** Aktuelle Extremlinie als Aenderung (mg/dL, negativ) fuer 5/10/15 min - unabhaengig vom Pfeil. */
    fun extremeDeltas(s: Settings): List<Int> = List(3) { h -> extremeDelta(s, h).roundToInt() }

    /** true, wenn die Extremlinie gerade aus dem eigenen Verlauf stammt (sonst Vorgabe-Tempo). */
    fun extremeLearned(s: Settings): Boolean =
        s.extremeMode == ExtremeMode.LEARNED &&
            (model?.extremeDelta(2, s.extremeRarityPermille) != null ||
                (s.forecastAlgorithm != ForecastAlgorithm.HYBRID && immEngine.isLearned))

    fun selfCheck(
        coverage: Int,
        sinceMillis: Long,
        algorithm: ForecastAlgorithm = ForecastAlgorithm.HYBRID,
        horizonMinutes: Int = 15
    ): Pair<Int, Int>? = when (algorithm) {
        ForecastAlgorithm.IMM_SLDS -> immEngine.selfCheck(coverage, sinceMillis, horizonMinutes)
        ForecastAlgorithm.HYBRID -> model?.takeIf { it.learned }?.selfCheck(coverage, sinceMillis, horizonMinutes = horizonMinutes)
        ForecastAlgorithm.ENSEMBLE -> {
            val h = model?.takeIf { it.learned }?.selfCheck(coverage, sinceMillis, horizonMinutes = horizonMinutes)
            val im = immEngine.selfCheck(coverage, sinceMillis, horizonMinutes)
            val hIdx = when {
                horizonMinutes >= 45 -> 4
                horizonMinutes >= 22 -> 3
                else -> 2
            }
            val w = ensembleImmWeights[hIdx]
            when {
                h != null && im != null -> ((1.0 - w) * h.first + w * im.first).roundToInt() to ((h.second + im.second) / 2)
                h != null -> h
                else -> im
            }
        }
    }

    private fun extremeDelta(s: Settings, h: Int): Double {
        val minutes = TrendConfig.FORECAST_MINUTES[h]
        return extremeDeltaForMinutes(s, minutes)
    }

    private fun extremeDeltaForMinutes(s: Settings, minutes: Int): Double {
        val manual = -s.extremeManualRate.coerceIn(TrendConfig.EXTREME_RATE_MIN, TrendConfig.EXTREME_RATE_MAX).toDouble() * minutes
        if (s.extremeMode == ExtremeMode.MANUAL) return manual
        val learned = when {
            minutes <= 5 -> model?.extremeDelta(0, s.extremeRarityPermille)?.toDouble()
            minutes <= 10 -> model?.extremeDelta(1, s.extremeRarityPermille)?.toDouble()
            else -> model?.extremeDelta(2, s.extremeRarityPermille)?.toDouble()?.let { it * (minutes / 15.0) }
        }
        return learned ?: (-TrendConfig.EXTREME_RATE_DEFAULT.toDouble() * minutes)
    }

    /**
     * @param recent gespeicherte Werte der letzten ~50 Minuten (Live-Werte tragen einen Trend != UNKNOWN)
     * @param reading der aktuelle Messwert (zaehlt immer als Live-Wert)
     */
    fun evaluate(
        recent: List<GlucoseReading>,
        reading: GlucoseReading,
        s: Settings,
        journal: Journal? = null,
        liveWatch: LiveWatchSignal? = null
    ): TrendInfo? {
        val (ts, v) = liveArrays(recent, reading)
        val end = ts.size - 1
        if (end < 0 || ts[end] != reading.timestampEpochMillis) return null
        val est = TrendEstimator.estimate(ts, v, end)
        if (est == null) {
            prevTrend = null
            return null
        }
        val estShort = TrendEstimator.estimate(
            ts, v, end, ForecastModel.SHORT_WIN_MS, ForecastModel.SHORT_TAU_MIN, 2, ForecastModel.SHORT_MIN_SPAN_MS
        )?.ratePerMin
        val estLong = TrendEstimator.estimate(
            ts, v, end, ForecastModel.LONG_WIN_MS, ForecastModel.LONG_TAU_MIN, 4, ForecastModel.LONG_MIN_SPAN_MS
        )?.ratePerMin
        val lastStepRate = if (end > 0) {
            val dtMin = (ts[end] - ts[end - 1]) / 60_000.0
            if (dtMin in 1.0..10.0) (v[end] - v[end - 1]) / dtMin else null
        } else null
        var j = end
        while (j >= 0 && ts[end] - ts[j] < PREV_GAP_MS) j--
        val prevEst = if (j >= 0 && ts[end] - ts[j] <= PREV_MAX_MS) {
            TrendEstimator.estimate(ts, v, j)
        } else null
        val prevRate = prevEst?.ratePerMin
        val accPer10Min = if (prevEst != null) {
            val dtMin = ((ts[end] - ts[j]) / 60_000.0).coerceAtLeast(1.0)
            (est.ratePerMin - prevEst.ratePerMin) * (10.0 / dtMin)
        } else null

        val th = TrendConfig.thresholds(s)
        val prev = if (reading.timestampEpochMillis - prevTrendTs in 0..PREV_VALID_MS) prevTrend else null
        val trend = TrendClassifier.classify(est.ratePerMin, th, prev)
        prevTrend = trend
        prevTrendTs = reading.timestampEpochMillis

        val forecast = if (!s.forecastEnabled) null else buildForecast(
            est, prevRate, estShort, estLong, lastStepRate, accPer10Min, trend, recent, reading, s, journal, liveWatch
        )
        return TrendInfo(est.ratePerMin, est.weak, trend, reading.trend, forecast)
    }

    private fun buildForecast(
        est: TrendEstimate,
        prevRate: Double?,
        rateShort: Double?,
        rateLong: Double?,
        lastStepRate: Double?,
        accPer10Min: Double?,
        trend: Trend,
        recent: List<GlucoseReading>,
        reading: GlucoseReading,
        s: Settings,
        journal: Journal?,
        liveWatch: LiveWatchSignal?
    ): Forecast {
        val ctx = if (s.forecastContextEnabled && (journal != null || liveWatch != null)) {
            ForecastContextBuilder.at(reading.timestampEpochMillis, journal, liveWatch)
        } else null
        val note = ctx?.let { ForecastContextBuilder.formatNote(it) }
        val base = reading.valueMgDl
        fun at(delta: Double): Int = (base + delta).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)

        val falling = trend == Trend.FALLING || trend == Trend.FALLING_QUICK
        val sportRisk = ctx != null && ctx.activityLoad >= 0.4 && ctx.bolusIob >= 0.5 && est.ratePerMin <= 0.3
        val wantExtreme = s.extremeEnabled && (falling || sportRisk)
        val horizon = TrendConfig.normalizeHorizon(s.forecastHorizonMinutes)
        val steps = TrendConfig.stepsForHorizon(horizon)

        fun interp(minute: Int, anchors: IntArray, vals: DoubleArray): Double {
            if (minute <= anchors[0]) return vals[0]
            if (minute >= anchors.last()) return vals.last()
            for (i in 0 until anchors.lastIndex) {
                if (minute <= anchors[i + 1]) {
                    val span = (anchors[i + 1] - anchors[i]).coerceAtLeast(1)
                    val f = (minute - anchors[i]).toDouble() / span
                    return vals[i] + f * (vals[i + 1] - vals[i])
                }
            }
            return vals.last()
        }

        val immResult = if (s.forecastAlgorithm != ForecastAlgorithm.HYBRID) {
            val immReadings = recent.filter {
                it.trend != Trend.UNKNOWN && it.timestampEpochMillis < reading.timestampEpochMillis
            } + reading
            immEngine.evaluate(
                recentReadings = immReadings,
                journal = journal ?: Journal(),
                watch = liveWatch,
                contextEnabled = s.forecastContextEnabled,
                coverage = s.forecastCoverage / 100.0,
                extremeTail = (s.extremeRarityPermille / 1000.0).coerceIn(0.005, 0.25)
            )
        } else null

        if (s.forecastAlgorithm == ForecastAlgorithm.IMM_SLDS && immResult != null) {
            val sMid = steps.map { m -> immResult.stepMid[(m / 5 - 1).coerceIn(0, 11)] }
            val sLo = List(steps.size) { k -> minOf(immResult.stepLo[(steps[k] / 5 - 1).coerceIn(0, 11)], sMid[k]) }
            val sHi = List(steps.size) { k -> maxOf(immResult.stepHi[(steps[k] / 5 - 1).coerceIn(0, 11)], sMid[k]) }
            val sExtreme = if (wantExtreme) {
                var floorV = base
                List(steps.size) { k ->
                    val mMin = steps[k]
                    val raw = if (s.extremeMode == ExtremeMode.MANUAL) {
                        at(extremeDeltaForMinutes(s, mMin))
                    } else {
                        immResult.stepExtreme[(mMin / 5 - 1).coerceIn(0, 11)]
                    }
                    val e = minOf(raw, sLo[k], floorV)
                    floorV = e
                    e
                }
            } else null

            return Forecast(
                anchorTs = reading.timestampEpochMillis,
                anchorValue = base,
                mid = sMid.take(3),
                lo = sLo.take(3),
                hi = sHi.take(3),
                extreme = sExtreme?.take(3),
                learned = immResult.learned,
                samples = immResult.samples,
                mid30 = immResult.mid30,
                lo30 = minOf(immResult.lo30, immResult.mid30),
                contextNote = note,
                mid60 = immResult.mid60,
                lo60 = minOf(immResult.lo60, immResult.mid60),
                regimeSummary = immResult.regimeSummary,
                horizonMinutes = horizon,
                stepMinutes = steps,
                stepMid = sMid,
                stepLo = sLo,
                stepHi = sHi,
                stepExtreme = sExtreme
            )
        }

        val m = model
        val learnedFan = if (m != null && m.learned) {
            m.fan(
                est.ratePerMin,
                reading.valueMgDl,
                prevRate,
                est.fitted,
                s.forecastCoverage,
                ForecastModel.minuteOfDay(reading.timestampEpochMillis),
                context = ctx,
                useContext = s.forecastContextEnabled,
                extremePermille = s.extremeRarityPermille,
                rateShort = rateShort,
                rateLong = rateLong,
                lastStepRate = lastStepRate,
                volatility = est.volatility,
                accPer10Min = accPer10Min
            )
        } else null
        val d = learnedFan ?: ForecastModel.fallback(est.ratePerMin, s.forecastCoverage)

        // Physiologischer Schutz, falls aktive Belastung + Rest-Bolus noch kaum in Stufe-2/k-NN abgebildet sind.
        val rawExtraRate = if (s.forecastContextEnabled && ctx != null) {
            val unseenAct = (ctx.activityLoad - (learnedFan?.meanActivity?.toDouble() ?: 0.0)).coerceAtLeast(0.0)
            val unseenIob = (ctx.bolusIob - (learnedFan?.meanIob?.toDouble() ?: 0.0)).coerceAtLeast(0.0)
            val carbBuffer = 1.0 - (ctx.activeCarbs / 60.0).coerceIn(0.0, 0.7)
            if (unseenAct > 0.25 || (ctx.activityLoad >= 0.4 && unseenIob > 0.5)) {
                (-(0.20 * unseenAct + 0.20 * ctx.activityLoad.coerceAtMost(1.2) * unseenIob.coerceAtMost(4.0)) * carbBuffer)
                    .coerceIn(-1.5, 0.0)
            } else 0.0
        } else 0.0
        val learnedCtxRate = if (learnedFan != null && learnedFan.ctxShift15 < 0f) (learnedFan.ctxShift15 / 15.0) else 0.0
        val extraRate = if (rawExtraRate < 0.0) (rawExtraRate - learnedCtxRate).coerceIn(-1.5, 0.0) else 0.0

        val widen = if (s.forecastCoverage >= 90) 1.3 else 1.0
        val hAnchors = ForecastModel.HORIZON_MINUTES
        val hMid5 = DoubleArray(5)
        val hLo5 = DoubleArray(5)
        val hHi5 = DoubleArray(5)
        val hExt5 = DoubleArray(5)
        for (h in 0 until 3) {
            val min = hAnchors[h].toDouble()
            hMid5[h] = at(d.mid[h].toDouble() + 0.5 * extraRate * min).toDouble()
            hLo5[h] = minOf(at(d.lo[h].toDouble() + extraRate * min).toDouble(), hMid5[h])
            hHi5[h] = maxOf(at(d.hi[h].toDouble()).toDouble(), hMid5[h])
        }
        val mid30Delta = when {
            !d.mid30.isNaN() -> d.mid30.toDouble()
            ctx != null && ctx.activityLoad >= 0.4 && ctx.bolusIob >= 0.5 -> minOf(est.ratePerMin * 0.25, 0.0) * 30.0
            else -> (hMid5[2] - base) * 1.45
        }
        hMid5[3] = at(mid30Delta + 0.5 * extraRate * 30.0).toDouble()
        hLo5[3] = minOf(
            if (!d.lo30.isNaN()) at(d.lo30.toDouble() + extraRate * 30.0).toDouble()
            else at(mid30Delta - 2.4 * 30.0.pow(0.75) * widen + extraRate * 30.0).toDouble(),
            hMid5[3]
        )
        hHi5[3] = maxOf(
            if (!d.hi30.isNaN()) at(d.hi30.toDouble()).toDouble()
            else at(mid30Delta + 2.4 * 30.0.pow(0.75) * widen).toDouble(),
            hMid5[3]
        )
        val mid60Delta = when {
            !d.mid60.isNaN() -> d.mid60.toDouble()
            else -> (hMid5[3] - base) * 1.35
        }
        hMid5[4] = at(mid60Delta + 0.35 * extraRate * 60.0).toDouble()
        hLo5[4] = minOf(
            if (!d.lo60.isNaN()) at(d.lo60.toDouble() + 0.65 * extraRate * 60.0).toDouble()
            else at(mid60Delta - 2.4 * 60.0.pow(0.75) * widen + 0.65 * extraRate * 60.0).toDouble(),
            hMid5[4]
        )
        hHi5[4] = maxOf(
            if (!d.hi60.isNaN()) at(d.hi60.toDouble()).toDouble()
            else at(mid60Delta + 2.4 * 60.0.pow(0.75) * widen).toDouble(),
            hMid5[4]
        )
        if (wantExtreme) {
            for (h in 0 until 5) {
                val mMin = hAnchors[h]
                val rawExt = when {
                    s.extremeMode == ExtremeMode.MANUAL -> extremeDeltaForMinutes(s, mMin)
                    h < 3 && d.extreme != null && !d.extreme[h].isNaN() ->
                        d.extreme[h].toDouble() + 1.2 * extraRate * mMin
                    h == 3 && !d.ext30.isNaN() -> d.ext30.toDouble() + 1.0 * extraRate * 30.0
                    h == 4 && !d.ext60.isNaN() -> d.ext60.toDouble() + 0.7 * extraRate * 60.0
                    else -> extremeDeltaForMinutes(s, mMin) + 1.0 * extraRate * mMin
                }
                hExt5[h] = at(rawExt).toDouble()
            }
        }

        val stepMidH = steps.map { mMin -> interp(mMin, hAnchors, hMid5).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX) }
        val stepLoH = List(steps.size) { k ->
            minOf(interp(steps[k], hAnchors, hLo5).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX), stepMidH[k])
        }
        val stepHiH = List(steps.size) { k ->
            maxOf(interp(steps[k], hAnchors, hHi5).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX), stepMidH[k])
        }
        val stepExtremeH = if (wantExtreme) {
            var floorV = base
            List(steps.size) { k ->
                val raw = interp(steps[k], hAnchors, hExt5).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)
                val e = minOf(raw, stepLoH[k], floorV)
                floorV = e
                e
            }
        } else null

        if (s.forecastAlgorithm == ForecastAlgorithm.ENSEMBLE && immResult != null) {
            val weightsAt5 = if (learnedFan == null) {
                DoubleArray(5) { 0.85 }
            } else {
                ensembleImmWeights
            }
            val stepMidE = ArrayList<Int>(steps.size)
            val stepLoE = ArrayList<Int>(steps.size)
            val stepHiE = ArrayList<Int>(steps.size)
            for (k in steps.indices) {
                val mMin = steps[k]
                val immIdx = (mMin / 5 - 1).coerceIn(0, 11)
                val wImm = interp(mMin, hAnchors, weightsAt5).coerceIn(0.05, 0.95)
                val wHyb = 1.0 - wImm
                val midVal = (wHyb * stepMidH[k] + wImm * immResult.stepMid[immIdx]).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)
                val loVal = minOf((wHyb * stepLoH[k] + wImm * immResult.stepLo[immIdx]).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX), midVal)
                val hiVal = maxOf((wHyb * stepHiH[k] + wImm * immResult.stepHi[immIdx]).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX), midVal)
                stepMidE.add(midVal)
                stepLoE.add(loVal)
                stepHiE.add(hiVal)
            }
            val stepExtremeE = if (wantExtreme) {
                var floorV = base
                List(steps.size) { k ->
                    val mMin = steps[k]
                    val immIdx = (mMin / 5 - 1).coerceIn(0, 11)
                    val wImm = interp(mMin, hAnchors, weightsAt5).coerceIn(0.05, 0.95)
                    val wHyb = 1.0 - wImm
                    val blended = if (s.extremeMode == ExtremeMode.MANUAL || stepExtremeH == null) {
                        at(extremeDeltaForMinutes(s, mMin))
                    } else {
                        (wHyb * stepExtremeH[k] + wImm * immResult.stepExtreme[immIdx]).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)
                    }
                    val e = minOf(blended, stepLoE[k], floorV)
                    floorV = e
                    e
                }
            } else null

            val w30 = weightsAt5[3]
            val w60 = weightsAt5[4]
            val mid30E = ((1.0 - w30) * hMid5[3] + w30 * immResult.mid30).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)
            val lo30E = minOf(((1.0 - w30) * hLo5[3] + w30 * immResult.lo30).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX), mid30E)
            val mid60E = ((1.0 - w60) * hMid5[4] + w60 * immResult.mid60).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX)
            val lo60E = minOf(((1.0 - w60) * hLo5[4] + w60 * immResult.lo60).roundToInt().coerceIn(VALUE_MIN, VALUE_MAX), mid60E)

            return Forecast(
                anchorTs = reading.timestampEpochMillis,
                anchorValue = base,
                mid = stepMidE.take(3),
                lo = stepLoE.take(3),
                hi = stepHiE.take(3),
                extreme = stepExtremeE?.take(3),
                learned = learnedFan != null || immResult.learned,
                samples = maxOf(d.samples, immResult.samples),
                mid30 = mid30E,
                lo30 = lo30E,
                contextNote = note,
                mid60 = mid60E,
                lo60 = lo60E,
                regimeSummary = immResult.regimeSummary,
                horizonMinutes = horizon,
                stepMinutes = steps,
                stepMid = stepMidE,
                stepLo = stepLoE,
                stepHi = stepHiE,
                stepExtreme = stepExtremeE
            )
        }

        val mid30Out = hMid5[3].roundToInt().takeIf { !d.mid30.isNaN() || (ctx != null && ctx.activityLoad >= 0.4 && ctx.bolusIob >= 0.5) }
        val lo30Out = if (mid30Out != null) minOf(hLo5[3].roundToInt(), mid30Out) else null
        return Forecast(
            anchorTs = reading.timestampEpochMillis,
            anchorValue = base,
            mid = stepMidH.take(3),
            lo = stepLoH.take(3),
            hi = stepHiH.take(3),
            extreme = stepExtremeH?.take(3),
            learned = learnedFan != null,
            samples = d.samples,
            mid30 = mid30Out,
            lo30 = lo30Out,
            contextNote = note,
            mid60 = if (!d.mid60.isNaN()) hMid5[4].roundToInt() else null,
            lo60 = if (!d.lo60.isNaN() && !d.mid60.isNaN()) minOf(hLo5[4].roundToInt(), hMid5[4].roundToInt()) else null,
            regimeSummary = null,
            horizonMinutes = horizon,
            stepMinutes = steps,
            stepMid = stepMidH,
            stepLo = stepLoH,
            stepHi = stepHiH,
            stepExtreme = stepExtremeH
        )
    }

    companion object {
        const val REBUILD_MS = 6L * 60 * 60_000L          // Modell alle 6 Stunden neu lernen
        const val LEARN_WINDOW_MS = 90L * 24 * 60 * 60_000L
        const val RECENT_WINDOW_MS = 120L * 60_000L
        private const val PREV_GAP_MS = 8L * 60_000L
        private const val PREV_MAX_MS = 16L * 60_000L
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
