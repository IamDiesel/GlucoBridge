package de.glucobridge.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * ERWEITERTE AUSWERTUNG (reine Logik):
 *  - Ueberblick (TIR, GMI, CV %, 24h-AGP-Profil)
 *  - Bolus (isolierte Korrekturen, SEA-Vergleich, 3h-Bilanz je Tageszeit)
 *  - Basal (ruhige Schlaf-/Nachtdrift vs. Sport & Alkohol, Basaldosis-Vergleich)
 *  - Bewegung / Sport (je Sportart, waehrenddessen & 6h-Nachwirkung, IOB vs. ohne Bolus)
 *  - Ausnahmen (Alkohol 0-12h + Folgenacht, Krankheit / Stress / Neuer Sensor im Vergleich zu ruhigen Tagen)
 */

private const val DAY_MS = 24L * 60 * 60_000L
private const val HOUR_MS = 60L * 60_000L

private fun doubleMedian(values: List<Double>): Double {
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
}

private data class DailyInsulin(val day: LocalDate, val bolus: Double, val basal: Double) {
    val total: Double get() = bolus + basal
}

private fun dailyInsulinList(journal: Journal, days: Int, now: Long, zone: ZoneId): List<DailyInsulin> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return (1..days).map { back ->
        val day = today.minusDays(back.toLong())
        val dStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val dEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
        var bolus = 0.0
        var basal = 0.0
        for (d in journal.doses) {
            if (d.time in dStart..dEnd && d.units > 0.0) {
                if (d.kind == InsulinKind.BOLUS) bolus += d.units else basal += d.units
            }
        }
        DailyInsulin(day, bolus, basal)
    }
}

private fun hasLateDisturbance3to6h(meal: Meal, journal: Journal, now: Long): Boolean {
    val linkedIds = MealAnalysis.dosesForMeal(meal, journal.doses).map { it.id }.toSet()
    val winEnd = meal.time + 6 * HOUR_MS
    val hasExtraMeal = journal.meals.any { it.id != meal.id && it.carbs >= 5.0 && it.time in (meal.time + 1L)..winEnd }
    if (hasExtraMeal) return true
    val hasExtraBolus = journal.doses.any {
        it.kind == InsulinKind.BOLUS && it.units > 0.0 && it.id !in linkedIds && it.time in (meal.time + 1L)..winEnd
    }
    if (hasExtraBolus) return true
    return ContextDetector.hasNearbySport(meal.time, winEnd, journal.activities, now)
}

private fun minMaxIn(times: LongArray, values: IntArray, from: Long, to: Long): Triple<Int, Int, Long>? {
    if (times.isEmpty() || to < from) return null
    var i = times.binarySearch(from).let { if (it >= 0) it else -it - 1 }
    if (i >= times.size) return null
    var minV = Int.MAX_VALUE
    var maxV = Int.MIN_VALUE
    var minT = from
    while (i < times.size && times[i] <= to) {
        val v = values[i]
        if (v > 0) {
            if (v < minV) { minV = v; minT = times[i] }
            if (v > maxV) maxV = v
        }
        i++
    }
    return if (minV == Int.MAX_VALUE) null else Triple(minV, maxV, minT)
}

// ============================================================================
// 1. UEBERBLICK & AGP-TAGESPROFIL
// ============================================================================

data class AgpHour(val hour: Int, val count: Int, val p10: Int, val p25: Int, val p50: Int, val p75: Int, val p90: Int)

data class OverviewReport(
    val days: Int,
    val readingsCount: Int,
    val meanMgDl: Double,
    val gmiPct: Double,
    val cvPct: Double,
    val veryLowPct: Double,
    val lowPct: Double,
    val inRangePct: Double,
    val highPct: Double,
    val veryHighPct: Double,
    val agp: List<AgpHour>
)

object OverviewAnalytics {
    fun compute(
        times: LongArray,
        values: IntArray,
        days: Int,
        lowTarget: Int,
        highTarget: Int,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): OverviewReport? {
        val from = now - days * DAY_MS
        val buckets = Array(24) { ArrayList<Int>() }
        val all = ArrayList<Int>()
        var sum = 0.0
        var veryLow = 0
        var low = 0
        var inRange = 0
        var high = 0
        var veryHigh = 0

        for (i in times.indices) {
            val t = times[i]
            if (t !in from..now) continue
            val v = values[i]
            if (v <= 0) continue
            all.add(v)
            sum += v
            when {
                v < 54 -> veryLow++
                v < lowTarget -> low++
                v <= highTarget -> inRange++
                v <= maxOf(250, highTarget) -> high++
                else -> veryHigh++
            }
            val hour = Instant.ofEpochMilli(t).atZone(zone).hour.coerceIn(0, 23)
            buckets[hour].add(v)
        }
        val n = all.size
        if (n < 10) return null
        val mean = sum / n
        val gmi = 3.31 + 0.02392 * mean
        var sq = 0.0
        for (v in all) {
            val d = v - mean
            sq += d * d
        }
        val sd = sqrt(sq / n)
        val cv = if (mean > 0.0) sd / mean * 100.0 else 0.0

        val agp = ArrayList<AgpHour>(24)
        for (h in 0 until 24) {
            val list = buckets[h]
            if (list.size < 3) continue
            list.sort()
            agp.add(
                AgpHour(
                    hour = h,
                    count = list.size,
                    p10 = MealAnalysis.quantile(list, 0.10),
                    p25 = MealAnalysis.quantile(list, 0.25),
                    p50 = MealAnalysis.quantile(list, 0.50),
                    p75 = MealAnalysis.quantile(list, 0.75),
                    p90 = MealAnalysis.quantile(list, 0.90)
                )
            )
        }
        return OverviewReport(
            days = days,
            readingsCount = n,
            meanMgDl = mean,
            gmiPct = gmi,
            cvPct = cv,
            veryLowPct = veryLow * 100.0 / n,
            lowPct = low * 100.0 / n,
            inRangePct = inRange * 100.0 / n,
            highPct = high * 100.0 / n,
            veryHighPct = veryHigh * 100.0 / n,
            agp = agp
        )
    }
}

// ============================================================================
// 2. BOLUS-AUSWERTUNG (Korrektur, SEA, 3h-Bilanz)
// ============================================================================

data class CorrectionCase(
    val dose: InsulinDose,
    val part: DayPart,
    val start: Int,
    val nadir: Int,
    val nadirMin: Int,
    val after3h: Int?,
    val dropPerUnit: Double,
    val quiet: Boolean,
    val hasSport: Boolean,
    val contexts: Set<ContextTag>,
    val deltas: List<Int?>
)

data class SeaBucket(
    val label: String,
    val count: Int,
    val medianPeakDelta: Int,
    val medianPeakMin: Int,
    val medianAfter3h: Int?
)

data class DayPartBolusCheck(
    val part: DayPart,
    val correctionCount: Int,
    val observedCf: Double?,
    val configuredCf: Double?,
    val mealCount: Int,
    val medianMeal3hDelta: Int?,
    val configuredCarbFactor: Double?
)

data class IsfPoint(val time: Long, val dropPerUnit: Double, val units: Double)

data class SplitComparison(
    val singleCount: Int,
    val splitCount: Int,
    val singleMedianPeak: Int?,
    val splitMedianPeak: Int?,
    val singleMedianLateDelta: Int?,
    val splitMedianLateDelta: Int?,
    val singleHypoPct: Int?,
    val splitHypoPct: Int?
)

data class BolusReport(
    val corrections: List<CorrectionCase>,
    val quietCorrections: List<CorrectionCase>,
    val correctionCurvePerUnit: Reaction?,
    val observedCfOverall: Double?,
    val seaBuckets: List<SeaBucket>,
    val byDayPart: List<DayPartBolusCheck>,
    val avgTdd: Double? = null,
    val avgDailyBolus: Double? = null,
    val avgDailyBasal: Double? = null,
    val referenceIsf1800: Double? = null,
    val isfPoints: List<IsfPoint> = emptyList(),
    val isfRecentMedian: Double? = null,
    val isfEarlierMedian: Double? = null,
    val splitComparison: SplitComparison? = null
)

object BolusAnalytics {
    val CORRECTION_MINUTES: List<Int> = (0..240 step 15).toList()

    /** Einzelner Korrektur-Verlauf ab [dose.time] (z. B. fuer die Heute-Detailkarte). */
    fun bolusOutcome(dose: InsulinDose, times: LongArray, values: IntArray, now: Long = Long.MAX_VALUE): CorrectionCase? {
        if (dose.kind != InsulinKind.BOLUS || dose.units <= 0.0 || times.isEmpty()) return null
        val start = Episodes.valueAt(times, values, dose.time)
        if (start <= 0) return null
        val endLimit = minOf(now, dose.time + 240L * 60_000L)
        if (endLimit - dose.time < 90L * 60_000L) return null
        val mm = minMaxIn(times, values, dose.time + 15L * 60_000L, endLimit) ?: return null
        val deltas = CORRECTION_MINUTES.map { m ->
            val t = dose.time + m * 60_000L
            if (t > endLimit) null else Episodes.valueAt(times, values, t).takeIf { it > 0 }?.let { it - start }
        }
        val after3h = deltas.getOrNull(180 / 15)?.let { start + it }
            ?: Episodes.valueAt(times, values, minOf(endLimit, dose.time + 150L * 60_000L)).takeIf { it > 0 }
        val refEnd = after3h ?: mm.first
        val dropPerUnit = (start - refEnd) / dose.units
        val nadirMin = ((mm.third - dose.time) / 60_000L).toInt().coerceAtLeast(15)
        return CorrectionCase(
            dose = dose,
            part = DayPart.MORNING,
            start = start,
            nadir = mm.first,
            nadirMin = nadirMin,
            after3h = after3h,
            dropPerUnit = dropPerUnit,
            quiet = true,
            hasSport = false,
            contexts = emptySet(),
            deltas = deltas
        )
    }

    fun compute(
        journal: Journal,
        times: LongArray,
        values: IntArray,
        days: Int,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): BolusReport {
        val since = now - days * DAY_MS
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)
        val isolated = ArrayList<CorrectionCase>()

        for (d in journal.doses) {
            if (d.kind != InsulinKind.BOLUS || d.mealId.isNotEmpty() || d.units <= 0.0) continue
            if (d.time !in since..(now - 150L * 60_000L)) continue
            val nearMeal = journal.meals.any { it.carbs >= 5.0 && abs(it.time - d.time) <= 3 * HOUR_MS }
            if (nearMeal) continue
            val stackedBolus = journal.doses.any {
                it.id != d.id && it.kind == InsulinKind.BOLUS && it.units > 0.0 && abs(it.time - d.time) <= 3 * HOUR_MS
            }
            if (stackedBolus) continue
            val raw = bolusOutcome(d, times, values, now) ?: continue
            val zt = Instant.ofEpochMilli(d.time).atZone(zone)
            val part = journal.therapy.dayPart(zt.hour * 60 + zt.minute)
            val contexts = ContextDetector.activeContextsAt(d.time, journal)
            val hasSport = ContextDetector.hasNearbySport(d.time, d.time + 4 * HOUR_MS, journal.activities, now)
            val quiet = !hasSport && contexts.isEmpty()
            isolated.add(
                raw.copy(
                    part = part,
                    quiet = quiet,
                    hasSport = hasSport,
                    contexts = contexts
                )
            )
        }
        isolated.sortByDescending { it.dose.time }
        val quietCorr = isolated.filter { it.quiet }
        val corrPool = if (quietCorr.size >= minN) quietCorr else emptyList()
        val corrCurve = if (corrPool.size >= minN) {
            val perUnitSeries = corrPool.map { c ->
                c.deltas.map { d -> d?.let { (it / c.dose.units).roundToInt() } }
            }
            MealAnalysis.reactionFromDeltas(
                series = perUnitSeries,
                minutes = CORRECTION_MINUTES,
                basis = "ruhige Korrektur-Boli (je 1 IE)"
            )
        } else null
        val observedCf = if (corrPool.isNotEmpty()) doubleMedian(corrPool.map { it.dropPerUnit }) else null

        // SEA-Vergleich & 3h-Bilanz aus Mahlzeiten
        val allMealCases = MealAnalysis.cases(journal, zone, now).filter { it.meal.time >= since }
        val mealPool = allMealCases.filter { it.quiet }.takeIf { it.size >= minN } ?: allMealCases

        fun bucketName(lead: Int?): String? = when {
            lead == null -> null
            lead < -2 -> "danach"
            lead <= 4 -> "zum Essen"
            lead <= 17 -> "10–15 min davor"
            else -> "≥ 20 min davor"
        }

        val seaOrder = listOf("≥ 20 min davor", "10–15 min davor", "zum Essen", "danach")
        val groupedSea = mealPool.mapNotNull { c -> bucketName(c.leadMin)?.let { it to c } }.groupBy({ it.first }, { it.second })
        val seaBuckets = seaOrder.mapNotNull { lbl ->
            val list = groupedSea[lbl].orEmpty()
            if (list.size < 2) return@mapNotNull null
            val outcomes = list.mapNotNull { Episodes.outcome(it.episode) }
            if (outcomes.isEmpty()) return@mapNotNull null
            val peaks = outcomes.map { it.peak - it.start }.sorted()
            val peakMins = outcomes.map { it.peakMinute }.sorted()
            val after3 = list.mapNotNull { it.episode.delta(180) }.sorted()
            SeaBucket(
                label = lbl,
                count = list.size,
                medianPeakDelta = MealAnalysis.quantile(peaks, 0.5),
                medianPeakMin = MealAnalysis.quantile(peakMins, 0.5),
                medianAfter3h = if (after3.isEmpty()) null else MealAnalysis.quantile(after3, 0.5)
            )
        }

        val byDayPart = DayPart.entries.map { part ->
            val corrP = quietCorr.filter { it.part == part }.takeIf { it.size >= 2 }
                ?: isolated.filter { it.part == part }
            val mealsP = mealPool.filter { it.part == part }
            val d3h = mealsP.mapNotNull { it.episode.delta(180) }.sorted()
            DayPartBolusCheck(
                part = part,
                correctionCount = corrP.size,
                observedCf = if (corrP.size >= 2) doubleMedian(corrP.map { it.dropPerUnit }) else null,
                configuredCf = journal.therapy.correctionFactor.getOrNull(part.ordinal),
                mealCount = mealsP.size,
                medianMeal3hDelta = if (d3h.size >= 2) MealAnalysis.quantile(d3h, 0.5) else null,
                configuredCarbFactor = journal.therapy.carbFactor.getOrNull(part.ordinal)
            )
        }

        val daily = dailyInsulinList(journal, days, now, zone).filter { it.total > 0.0 }
        val avgDailyBolus = if (daily.size >= 3) daily.map { it.bolus }.average() else null
        val avgDailyBasal = if (daily.size >= 3) daily.map { it.basal }.average() else null
        val avgTdd = if (daily.size >= 3) daily.map { it.total }.average() else null
        val referenceIsf1800 = if (avgTdd != null && avgTdd >= 5.0) 1800.0 / avgTdd else null
        val isfPoints = quietCorr.sortedBy { it.dose.time }.map { IsfPoint(it.dose.time, it.dropPerUnit, it.dose.units) }
        val (isfEarlierMedian, isfRecentMedian) = if (isfPoints.size >= 4) {
            val mid = isfPoints.size / 2
            doubleMedian(isfPoints.subList(0, mid).map { it.dropPerUnit }) to
                doubleMedian(isfPoints.subList(mid, isfPoints.size).map { it.dropPerUnit })
        } else {
            null to null
        }

        val singleCases = mealPool.filter { it.split == null }
        val splitCases = mealPool.filter { it.split != null }
        val splitComparison = if (singleCases.size >= 2 && splitCases.size >= 2) {
            fun peakMedian(list: List<MealAnalysis.Case>): Int? {
                val p = list.mapNotNull { Episodes.outcome(it.episode)?.let { o -> o.peak - o.start } }.sorted()
                return if (p.isEmpty()) null else MealAnalysis.quantile(p, 0.5)
            }
            fun lateMedian(list: List<MealAnalysis.Case>): Int? {
                val l = list.mapNotNull { c ->
                    val d3 = c.episode.delta(180) ?: return@mapNotNull null
                    val d6 = c.episode.delta(360) ?: c.episode.delta(240) ?: return@mapNotNull null
                    d6 - d3
                }.sorted()
                return if (l.isEmpty()) null else MealAnalysis.quantile(l, 0.5)
            }
            fun hypoPct(list: List<MealAnalysis.Case>): Int {
                val hypos = list.count { c -> Episodes.outcome(c.episode)?.let { it.low in 1 until 70 } == true }
                return (hypos * 100.0 / list.size).roundToInt()
            }
            SplitComparison(
                singleCount = singleCases.size,
                splitCount = splitCases.size,
                singleMedianPeak = peakMedian(singleCases),
                splitMedianPeak = peakMedian(splitCases),
                singleMedianLateDelta = lateMedian(singleCases),
                splitMedianLateDelta = lateMedian(splitCases),
                singleHypoPct = hypoPct(singleCases),
                splitHypoPct = hypoPct(splitCases)
            )
        } else null

        return BolusReport(
            corrections = isolated,
            quietCorrections = quietCorr,
            correctionCurvePerUnit = corrCurve,
            observedCfOverall = observedCf,
            seaBuckets = seaBuckets,
            byDayPart = byDayPart,
            avgTdd = avgTdd,
            avgDailyBolus = avgDailyBolus,
            avgDailyBasal = avgDailyBasal,
            referenceIsf1800 = referenceIsf1800,
            isfPoints = isfPoints,
            isfRecentMedian = isfRecentMedian,
            isfEarlierMedian = isfEarlierMedian,
            splitComparison = splitComparison
        )
    }
}

// ============================================================================
// 3. BASAL-AUSWERTUNG (Nacht- & Schlaf-Drift)
// ============================================================================

data class NightCase(
    val start: Long,
    val end: Long,
    val fromSleep: Boolean,
    val startVal: Int,
    val endVal: Int,
    val minVal: Int,
    val hours: Double,
    val driftPerHour: Double,
    val basalUnits24h: Double?,
    val quiet: Boolean,
    val afterSport: Boolean,
    val contexts: Set<ContextTag>,
    val hourlyDeltas: List<Int?>,
    val earlyDriftPerHour: Double? = null,
    val dawnDriftPerHour: Double? = null,
    val beamMgDl: Int = startVal - endVal
)

data class BasalDoseGroup(val units: Double, val nights: Int, val medianDriftPerHour: Double)

data class BasalPhaseBucket(
    val label: String,
    val fromHours: Int,
    val toHours: Int,
    val samples: Int,
    val medianDriftPerHour: Double
)

data class BasalReport(
    val nights: List<NightCase>,
    val quietNights: List<NightCase>,
    val sportNights: List<NightCase>,
    val alcoholNights: List<NightCase>,
    val quietCurve: Reaction?,
    val quietDriftPerHour: Double?,
    val sportDriftPerHour: Double?,
    val alcoholDriftPerHour: Double?,
    val doseGroups: List<BasalDoseGroup>,
    val quietEarlyDriftPerHour: Double? = null,
    val quietDawnDriftPerHour: Double? = null,
    val quietBeamMedian: Int? = null,
    val basalShareOfTddPct: Int? = null,
    val avgDailyBasal: Double? = null,
    val avgTdd: Double? = null,
    val lowFpeLateDriftPerHour: Double? = null,
    val phaseBuckets: List<BasalPhaseBucket> = emptyList()
)

object BasalAnalytics {
    val NIGHT_MINUTES: List<Int> = (0..360 step 60).toList()

    fun nightOutcome(start: Long, end: Long, times: LongArray, values: IntArray): Triple<Int, Int, Double>? {
        if (times.isEmpty() || end - start < 2 * HOUR_MS) return null
        val s = Episodes.valueAt(times, values, start)
        val e = Episodes.valueAt(times, values, end)
        if (s <= 0 || e <= 0) return null
        val hours = (end - start) / 3_600_000.0
        return Triple(s, e, (e - s) / hours)
    }

    fun compute(
        journal: Journal,
        times: LongArray,
        values: IntArray,
        days: Int,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): BasalReport {
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val sleepSpans = journal.activities.filter { ActivityTracker.isSleep(it) && !it.ongoing && it.end - it.start >= 3 * HOUR_MS }
        val nights = ArrayList<NightCase>()

        for (back in 0 until days) {
            val day: LocalDate = today.minusDays(back.toLong())
            val dayStartMs = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val sleepLatestEndMs = day.atTime(13, 0).atZone(zone).toInstant().toEpochMilli()
            val sleep = sleepSpans.filter { it.end in (dayStartMs + 2 * HOUR_MS)..sleepLatestEndMs }
                .maxByOrNull { it.end - it.start }
            val winStart = sleep?.start ?: dayStartMs
            val defaultEndMs = day.atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
            val winEnd = minOf(now, sleep?.end ?: defaultEndMs)
            if (winEnd - winStart < 2.5 * HOUR_MS) continue

            // Kein Essen / Bolus waehrend des Fensters, und >= 4 h Abstand nach letzter Mahlzeit/Bolus davor.
            val lastDisturbanceBefore = maxOf(
                journal.meals.filter { it.carbs >= 5.0 && it.time <= winStart }.maxOfOrNull { it.time } ?: 0L,
                journal.doses.filter { it.kind == InsulinKind.BOLUS && it.units > 0.0 && it.time <= winStart }.maxOfOrNull { it.time } ?: 0L
            )
            val cleanStart = maxOf(winStart, if (lastDisturbanceBefore > 0L) lastDisturbanceBefore + 4 * HOUR_MS else winStart)
            if (winEnd - cleanStart < 2.5 * HOUR_MS) continue

            val interrupted = journal.meals.any { it.carbs >= 5.0 && it.time in (winStart + 1L) until winEnd } ||
                journal.doses.any { it.kind == InsulinKind.BOLUS && it.units > 0.0 && it.time in (winStart + 1L) until winEnd }
            if (interrupted) continue

            val sVal = Episodes.valueAt(times, values, cleanStart)
            val eVal = Episodes.valueAt(times, values, winEnd)
            if (sVal <= 0 || eVal <= 0) continue
            val mm = minMaxIn(times, values, cleanStart, winEnd) ?: continue

            val hours = (winEnd - cleanStart) / 3_600_000.0
            val drift = (eVal - sVal) / hours
            fun spanDrift(fromMs: Long, toMs: Long): Double? {
                if (toMs - fromMs < 90L * 60_000L) return null
                val a = Episodes.valueAt(times, values, fromMs)
                val b = Episodes.valueAt(times, values, toMs)
                if (a <= 0 || b <= 0) return null
                return (b - a) / ((toMs - fromMs) / 3_600_000.0)
            }
            val defaultSplitMs = day.atTime(3, 0).atZone(zone).toInstant().toEpochMilli()
            val splitAt = if (sleep != null) cleanStart + (winEnd - cleanStart) / 2L else defaultSplitMs
            val earlyDrift = spanDrift(cleanStart, minOf(splitAt, winEnd))
            val dawnDrift = spanDrift(maxOf(cleanStart, splitAt), winEnd)

            val deltas = NIGHT_MINUTES.map { m ->
                val t = cleanStart + m * 60_000L
                if (t > winEnd) null else Episodes.valueAt(times, values, t).takeIf { it > 0 }?.let { it - sVal }
            }
            val basalSum = journal.doses
                .filter { it.kind == InsulinKind.BASAL && it.time in (cleanStart - DAY_MS + 1L)..cleanStart }
                .sumOf { it.units }
                .takeIf { it > 0.0 }

            val afterSport = journal.activities.any { a ->
                if (ActivityTracker.isSleep(a)) return@any false
                val aEnd = ActivityTracker.endOf(a, now)
                val dur = (aEnd - a.start) / 60_000L
                (dur >= 20L || a.avgHr >= 115) && aEnd in (cleanStart - 10 * HOUR_MS)..winEnd
            }
            val contexts = (ContextDetector.activeContextsAt(cleanStart, journal) + ContextDetector.activeContextsAt(winEnd, journal))
            val quiet = !afterSport && contexts.isEmpty()

            nights.add(
                NightCase(
                    start = cleanStart,
                    end = winEnd,
                    fromSleep = sleep != null,
                    startVal = sVal,
                    endVal = eVal,
                    minVal = mm.first,
                    hours = hours,
                    driftPerHour = drift,
                    basalUnits24h = basalSum,
                    quiet = quiet,
                    afterSport = afterSport,
                    contexts = contexts,
                    hourlyDeltas = deltas,
                    earlyDriftPerHour = earlyDrift,
                    dawnDriftPerHour = dawnDrift,
                    beamMgDl = sVal - eVal
                )
            )
        }

        val sorted = nights.sortedByDescending { it.start }
        val quietNights = sorted.filter { it.quiet }
        val sportNights = sorted.filter { it.afterSport && ContextTag.ALCOHOL !in it.contexts }
        val alcoholNights = sorted.filter { ContextTag.ALCOHOL in it.contexts }

        val quietCurve = if (quietNights.size >= minN) {
            MealAnalysis.reactionFromDeltas(
                series = quietNights.map { it.hourlyDeltas },
                minutes = NIGHT_MINUTES,
                basis = "ruhige Nächte"
            )
        } else null

        val doseGroups = quietNights
            .filter { it.basalUnits24h != null }
            .groupBy { ((it.basalUnits24h ?: 0.0) * 2.0).roundToInt() / 2.0 }
            .filter { it.value.size >= 2 }
            .map { (u, list) -> BasalDoseGroup(u, list.size, doubleMedian(list.map { it.driftPerHour })) }
            .sortedBy { it.units }

        val earlies = quietNights.mapNotNull { it.earlyDriftPerHour }
        val dawns = quietNights.mapNotNull { it.dawnDriftPerHour }
        val beams = quietNights.map { it.beamMgDl }.sorted()
        val bothInsulinDays = dailyInsulinList(journal, days, now, zone).filter { it.bolus > 0.0 && it.basal > 0.0 }
        val avgDailyBasal = if (bothInsulinDays.size >= 3) bothInsulinDays.map { it.basal }.average() else null
        val avgTdd = if (bothInsulinDays.size >= 3) bothInsulinDays.map { it.total }.average() else null
        val basalSharePct = if (avgDailyBasal != null && avgTdd != null && avgTdd > 0.0) {
            ((avgDailyBasal / avgTdd) * 100.0).roundToInt().coerceIn(0, 100)
        } else null

        val since = now - days * DAY_MS
        val foodsById = journal.foods.associateBy { it.id }
        val templatesById = journal.templates.associateBy { it.id }
        val lowFpeDrifts = MealAnalysis.cases(journal, zone, now)
            .filter { it.quiet && it.meal.time in since..now && !hasLateDisturbance3to6h(it.meal, journal, now) }
            .mapNotNull { c ->
                val fpe = ContextDetector.mealNutrition(c.meal, foodsById, templatesById).fpe ?: return@mapNotNull null
                if (fpe >= 1.0) return@mapNotNull null
                val d4 = c.episode.delta(240) ?: return@mapNotNull null
                val d6 = c.episode.delta(360) ?: return@mapNotNull null
                (d6 - d4) / 2.0
            }

        // Empirischer Glukose-Drift nach Stunden seit letzter Basal-Gabe in ruhigen 2h-Nuechternphasen.
        val basalDosesAll = journal.doses.filter { it.kind == InsulinKind.BASAL && it.units > 0.0 }.sortedBy { it.time }
        val phaseBuckets = if (basalDosesAll.isNotEmpty() && times.isNotEmpty()) {
            val defs = listOf(
                Triple("0–6 h (Anlauf)", 0, 6),
                Triple("6–18 h (Plateau)", 6, 18),
                Triple("18–26 h (Spätphase)", 18, 26),
                Triple("> 26 h (Überlauf)", 26, 48)
            )
            val samplesByBucket = Array(defs.size) { ArrayList<Double>() }
            val stepMs = 2 * HOUR_MS
            val windowFrom = maxOf(since, times.first())
            val windowTo = minOf(now - stepMs, times.last() - stepMs)
            var t = windowFrom
            while (t <= windowTo) {
                val tEnd = t + stepMs
                val tMid = t + HOUR_MS
                val lastBasal = basalDosesAll.lastOrNull { it.time <= tMid && tMid - it.time <= 48 * HOUR_MS }
                if (lastBasal != null) {
                    val hasMealOrBolus = journal.meals.any { it.carbs >= 5.0 && it.time in (t - 4 * HOUR_MS)..tEnd } ||
                        journal.doses.any { it.kind == InsulinKind.BOLUS && it.units > 0.0 && it.time in (t - 4 * HOUR_MS)..tEnd }
                    val hasSport = journal.activities.any { a ->
                        if (ActivityTracker.isSleep(a)) return@any false
                        val aEnd = ActivityTracker.endOf(a, now)
                        val dur = (aEnd - a.start) / 60_000L
                        (dur >= 20L || a.avgHr >= 115) && aEnd in (t - 6 * HOUR_MS)..tEnd
                    }
                    val hasContext = ContextDetector.activeContextsAt(t, journal).isNotEmpty() ||
                        ContextDetector.activeContextsAt(tEnd, journal).isNotEmpty()
                    if (!hasMealOrBolus && !hasSport && !hasContext) {
                        val vs = Episodes.valueAt(times, values, t)
                        val ve = Episodes.valueAt(times, values, tEnd)
                        if (vs > 0 && ve > 0) {
                            val hSince = (tMid - lastBasal.time) / 3_600_000.0
                            val drift = (ve - vs) / 2.0
                            val bIdx = defs.indexOfFirst { (_, a, b) -> hSince >= a && hSince < b }
                            if (bIdx >= 0) samplesByBucket[bIdx].add(drift)
                        }
                    }
                }
                t += stepMs
            }
            defs.mapIndexedNotNull { idx, (label, a, b) ->
                val list = samplesByBucket[idx]
                if (list.size >= 2) BasalPhaseBucket(label, a, b, list.size, doubleMedian(list)) else null
            }
        } else emptyList()

        return BasalReport(
            nights = sorted,
            quietNights = quietNights,
            sportNights = sportNights,
            alcoholNights = alcoholNights,
            quietCurve = quietCurve,
            quietDriftPerHour = if (quietNights.size >= minN) doubleMedian(quietNights.map { it.driftPerHour }) else null,
            sportDriftPerHour = if (sportNights.size >= 2) doubleMedian(sportNights.map { it.driftPerHour }) else null,
            alcoholDriftPerHour = if (alcoholNights.size >= 2) doubleMedian(alcoholNights.map { it.driftPerHour }) else null,
            doseGroups = if (doseGroups.size >= 2) doseGroups else emptyList(),
            quietEarlyDriftPerHour = if (earlies.size >= minN) doubleMedian(earlies) else null,
            quietDawnDriftPerHour = if (dawns.size >= minN) doubleMedian(dawns) else null,
            quietBeamMedian = if (beams.size >= minN) MealAnalysis.quantile(beams, 0.5) else null,
            basalShareOfTddPct = basalSharePct,
            avgDailyBasal = avgDailyBasal,
            avgTdd = avgTdd,
            lowFpeLateDriftPerHour = if (lowFpeDrifts.size >= minN) doubleMedian(lowFpeDrifts) else null,
            phaseBuckets = phaseBuckets
        )
    }
}

// ============================================================================
// 4. BEWEGUNGS- / SPORT-AUSWERTUNG
// ============================================================================

data class ActivityCase(
    val event: ActivityEvent,
    val durationMin: Int,
    val startVal: Int,
    val endVal: Int,
    val duringDelta: Int,
    val deltaPer30Min: Double,
    val postLow: Int?,
    val postDelta3h: Int?,
    val startIob: Double,
    val withIob: Boolean,
    val contexts: Set<ContextTag>,
    val postDeltas: List<Int?>
)

data class SportSummary(
    val type: String,
    val count: Int,
    val avgDurationMin: Int,
    val avgHr: Int?,
    val medianDuringDelta: Int,
    val medianDeltaPer30Min: Double,
    val medianPostLow: Int?,
    val hypoAfterPct: Int,
    val withIobCount: Int,
    val withIobDeltaPer30Min: Double?,
    val noIobCount: Int,
    val noIobDeltaPer30Min: Double?,
    val postCurve: Reaction?,
    val cases: List<ActivityCase>
)

data class ActivityReport(
    val cases: List<ActivityCase>,
    val byType: List<SportSummary>
)

object ActivityAnalytics {
    val POST_MINUTES: List<Int> = (0..360 step 30).toList()

    fun activityOutcome(
        event: ActivityEvent,
        now: Long,
        times: LongArray,
        values: IntArray,
        journal: Journal
    ): ActivityCase? {
        if (ActivityTracker.isSleep(event) || times.isEmpty()) return null
        val end = minOf(now, ActivityTracker.endOf(event, now))
        val durMin = ((end - event.start) / 60_000L).toInt()
        if (durMin < 10) return null
        val sVal = Episodes.valueAt(times, values, event.start)
        val eVal = Episodes.valueAt(times, values, end)
        if (sVal <= 0 || eVal <= 0) return null

        val duringDelta = eVal - sVal
        val deltaPer30 = duringDelta / (durMin / 30.0).coerceAtLeast(0.33)
        val postEnd = minOf(now, end + 6 * HOUR_MS)
        val postLow = if (postEnd > end + 20L * 60_000L) minMaxIn(times, values, end, postEnd)?.first else null
        val post3h = if (postEnd >= end + 3 * HOUR_MS) {
            Episodes.valueAt(times, values, end + 3 * HOUR_MS).takeIf { it > 0 }?.let { it - sVal }
        } else null
        val postDeltas = POST_MINUTES.map { m ->
            val t = end + m * 60_000L
            if (t > postEnd) null else Episodes.valueAt(times, values, t).takeIf { it > 0 }?.let { it - eVal }
        }
        val iob = journal.therapy.bolusCurve().active(journal.doses, event.start)
        return ActivityCase(
            event = event,
            durationMin = durMin,
            startVal = sVal,
            endVal = eVal,
            duringDelta = duringDelta,
            deltaPer30Min = deltaPer30,
            postLow = postLow,
            postDelta3h = post3h,
            startIob = iob,
            withIob = iob >= 0.5,
            contexts = ContextDetector.activeContextsAt(event.start, journal),
            postDeltas = postDeltas
        )
    }

    fun compute(
        journal: Journal,
        times: LongArray,
        values: IntArray,
        days: Int,
        lowTarget: Int,
        now: Long,
        iobFilter: Boolean? = null
    ): ActivityReport {
        val since = now - days * DAY_MS
        val all = journal.activities.mapNotNull { a ->
            if (a.start !in since..now) return@mapNotNull null
            activityOutcome(a, now, times, values, journal)
        }.sortedByDescending { it.event.start }

        val filtered = if (iobFilter == null) all else all.filter { it.withIob == iobFilter }
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)

        val byType = filtered.groupBy { it.event.type.trim().ifBlank { "Bewegung" } }
            .mapNotNull { (type, list) ->
                if (list.isEmpty()) return@mapNotNull null
                val hrs = list.map { it.event.avgHr }.filter { it > 0 }
                val lows = list.mapNotNull { it.postLow }.sorted()
                val during = list.map { it.duringDelta }.sorted()
                val withIob = list.filter { it.withIob }
                val noIob = list.filter { !it.withIob }
                val curve = if (list.size >= minN && list.any { c -> c.postDeltas.count { it != null } >= 3 }) {
                    MealAnalysis.reactionFromDeltas(
                        series = list.map { it.postDeltas },
                        minutes = POST_MINUTES,
                        basis = "$type (danach bis 6 h)"
                    )
                } else null
                SportSummary(
                    type = type,
                    count = list.size,
                    avgDurationMin = list.map { it.durationMin }.average().roundToInt(),
                    avgHr = if (hrs.isEmpty()) null else hrs.average().roundToInt(),
                    medianDuringDelta = MealAnalysis.quantile(during, 0.5),
                    medianDeltaPer30Min = doubleMedian(list.map { it.deltaPer30Min }),
                    medianPostLow = if (lows.isEmpty()) null else MealAnalysis.quantile(lows, 0.5),
                    hypoAfterPct = if (lows.isEmpty()) 0 else (lows.count { it <= lowTarget } * 100.0 / lows.size).roundToInt(),
                    withIobCount = withIob.size,
                    withIobDeltaPer30Min = if (withIob.isEmpty()) null else doubleMedian(withIob.map { it.deltaPer30Min }),
                    noIobCount = noIob.size,
                    noIobDeltaPer30Min = if (noIob.isEmpty()) null else doubleMedian(noIob.map { it.deltaPer30Min }),
                    postCurve = curve,
                    cases = list
                )
            }
            .sortedWith(compareByDescending<SportSummary> { it.count }.thenBy { it.type.lowercase() })

        return ActivityReport(cases = filtered, byType = byType)
    }
}

// ============================================================================
// 5. AUSNAHMEN-AUSWERTUNG (Alkohol & Krankheit/Stress/Sensor)
// ============================================================================

data class AlcoholCase(
    val time: Long,
    val label: String,
    val fromMeal: Boolean,
    val startVal: Int,
    val minVal: Int,
    val minHour: Double,
    val hypo: Boolean,
    val hourlyDeltas: List<Int?>
)

data class TagDayComparison(
    val tag: ContextTag,
    val days: Int,
    val meanMgDl: Double?,
    val quietMeanMgDl: Double?,
    val tirPct: Double?,
    val quietTirPct: Double?,
    val nightDriftPerHour: Double?,
    val quietNightDriftPerHour: Double?,
    val dailyBolus: Double?,
    val quietDailyBolus: Double?
)

data class ExceptionReport(
    val alcoholCases: List<AlcoholCase>,
    val alcoholCurve: Reaction?,
    val alcoholHypoPct: Int,
    val alcoholNightDrift: Double?,
    val quietNightDrift: Double?,
    val comparisons: List<TagDayComparison>
) {
    val totalCount: Int get() = alcoholCases.size + comparisons.filter { it.tag != ContextTag.ALCOHOL }.sumOf { it.days }
}

object ExceptionAnalytics {
    val ALCOHOL_HOURS_MIN: List<Int> = (0..720 step 60).toList()

    fun compute(
        journal: Journal,
        basalReport: BasalReport,
        times: LongArray,
        values: IntArray,
        days: Int,
        lowTarget: Int,
        highTarget: Int,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): ExceptionReport {
        val since = now - days * DAY_MS
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)

        // 1) Alkohol-Anlaesse aus Mahlzeiten und markierten Notizen zusammenfuehren (Abstand < 3 h = ein Anlass).
        data class RawOccasion(val time: Long, val label: String, val fromMeal: Boolean)
        val rawAlcohol = ArrayList<RawOccasion>()
        val templatesById = journal.templates.associateBy { it.id }
        for (m in journal.meals) {
            if (m.time in since..now && ContextDetector.containsAlcohol(m, templatesById)) {
                val lbl = m.name.ifBlank { m.items.joinToString(", ") { it.name }.ifBlank { "Alkohol" } }
                rawAlcohol.add(RawOccasion(m.time, lbl.take(40), fromMeal = true))
            }
        }
        for (n in journal.notes) {
            if (n.time in since..now && ContextDetector.noteTag(n) == ContextTag.ALCOHOL) {
                rawAlcohol.add(RawOccasion(n.time, n.text.ifBlank { ContextTag.ALCOHOL.label }.take(40), fromMeal = false))
            }
        }
        rawAlcohol.sortBy { it.time }
        val occasions = ArrayList<RawOccasion>()
        for (o in rawAlcohol) {
            val prev = occasions.lastOrNull()
            if (prev == null || o.time - prev.time > 3 * HOUR_MS) {
                occasions.add(o)
            }
        }

        val alcoholCases = occasions.mapNotNull { occ ->
            val end = minOf(now, occ.time + 12 * HOUR_MS)
            if (end - occ.time < 2 * HOUR_MS) return@mapNotNull null
            val sVal = Episodes.valueAt(times, values, occ.time)
            if (sVal <= 0) return@mapNotNull null
            val mm = minMaxIn(times, values, occ.time, end) ?: return@mapNotNull null
            val deltas = ALCOHOL_HOURS_MIN.map { m ->
                val t = occ.time + m * 60_000L
                if (t > end) null else Episodes.valueAt(times, values, t).takeIf { it > 0 }?.let { it - sVal }
            }
            AlcoholCase(
                time = occ.time,
                label = occ.label,
                fromMeal = occ.fromMeal,
                startVal = sVal,
                minVal = mm.first,
                minHour = (mm.third - occ.time) / 3_600_000.0,
                hypo = mm.first <= lowTarget,
                hourlyDeltas = deltas
            )
        }.sortedByDescending { it.time }

        val alcoholCurve = if (alcoholCases.size >= minN) {
            MealAnalysis.reactionFromDeltas(
                series = alcoholCases.map { it.hourlyDeltas },
                minutes = ALCOHOL_HOURS_MIN,
                basis = "Nach Alkohol (0–12 h)"
            )
        } else null
        val alcHypoPct = if (alcoholCases.isEmpty()) 0 else (alcoholCases.count { it.hypo } * 100.0 / alcoholCases.size).roundToInt()

        // 2) Tages-Vergleich je Ausnahme-Tag vs. ruhige Tage
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        data class DayStats(val tags: Set<ContextTag>, val mean: Double, val tir: Double, val bolus: Double)
        val dayStatsList = ArrayList<DayStats>()

        for (back in 0 until days) {
            val day = today.minusDays(back.toLong())
            val dStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val dEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
            var count = 0; var sum = 0.0; var inRange = 0
            var i = times.binarySearch(dStart).let { if (it >= 0) it else -it - 1 }
            while (i < times.size && times[i] <= dEnd) {
                val v = values[i]
                if (v > 0) {
                    count++
                    sum += v
                    if (v in lowTarget..highTarget) inRange++
                }
                i++
            }
            if (count < 12) continue

            val tags = LinkedHashSet<ContextTag>()
            for (n in journal.notes) {
                val tag = ContextDetector.noteTag(n) ?: continue
                if (n.time <= dEnd && n.time + tag.effectWindowMs >= dStart) tags.add(tag)
            }
            for (m in journal.meals) {
                if (ContextDetector.containsAlcohol(m, templatesById) && m.time <= dEnd && m.time + ContextTag.ALCOHOL.effectWindowMs >= dStart) {
                    tags.add(ContextTag.ALCOHOL)
                }
            }
            val bolusSum = journal.doses.filter { it.kind == InsulinKind.BOLUS && it.time in dStart..dEnd }.sumOf { it.units }
            dayStatsList.add(DayStats(tags, sum / count, inRange * 100.0 / count, bolusSum))
        }

        val quietDays = dayStatsList.filter { it.tags.isEmpty() }
        val quietMean = if (quietDays.isNotEmpty()) quietDays.map { it.mean }.average() else null
        val quietTir = if (quietDays.isNotEmpty()) quietDays.map { it.tir }.average() else null
        val quietBolus = if (quietDays.isNotEmpty()) quietDays.map { it.bolus }.average() else null

        val comparisons = ContextTag.entries.mapNotNull { tag ->
            val taggedDays = dayStatsList.filter { tag in it.tags }
            val tagNights = basalReport.nights.filter { tag in it.contexts }
            if (taggedDays.isEmpty() && tagNights.isEmpty()) return@mapNotNull null
            TagDayComparison(
                tag = tag,
                days = taggedDays.size,
                meanMgDl = if (taggedDays.isNotEmpty()) taggedDays.map { it.mean }.average() else null,
                quietMeanMgDl = quietMean,
                tirPct = if (taggedDays.isNotEmpty()) taggedDays.map { it.tir }.average() else null,
                quietTirPct = quietTir,
                nightDriftPerHour = if (tagNights.isNotEmpty()) doubleMedian(tagNights.map { it.driftPerHour }) else null,
                quietNightDriftPerHour = basalReport.quietDriftPerHour,
                dailyBolus = if (taggedDays.isNotEmpty()) taggedDays.map { it.bolus }.average() else null,
                quietDailyBolus = quietBolus
            )
        }

        return ExceptionReport(
            alcoholCases = alcoholCases,
            alcoholCurve = alcoholCurve,
            alcoholHypoPct = alcHypoPct,
            alcoholNightDrift = basalReport.alcoholDriftPerHour,
            quietNightDrift = basalReport.quietDriftPerHour,
            comparisons = comparisons
        )
    }
}

// ============================================================================
// 6. NAEHRWERT-EINFLUSS (FPE, ZUCKER, BALLASTSTOFFE)
// ============================================================================

data class MacroImpactReport(
    val evaluatedMeals: Int,
    val fpeHighCount: Int,
    val fpeLowCount: Int,
    val fpeHighLateDelta: Int?,
    val fpeLowLateDelta: Int?,
    val sugarHighCount: Int,
    val sugarLowCount: Int,
    val sugarHighPeakMin: Int?,
    val sugarLowPeakMin: Int?,
    val sugarHighPeakDelta: Int?,
    val sugarLowPeakDelta: Int?,
    val fiberHighCount: Int,
    val fiberLowCount: Int,
    val fiberHighPeakDelta: Int?,
    val fiberLowPeakDelta: Int?
) {
    val hasAnyComparison: Boolean
        get() = (fpeHighLateDelta != null && fpeLowLateDelta != null) ||
            (sugarHighPeakMin != null && sugarLowPeakMin != null) ||
            (fiberHighPeakDelta != null && fiberLowPeakDelta != null)
}

object MacroAnalytics {
    fun compute(
        journal: Journal,
        days: Int? = null,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): MacroImpactReport {
        val since = if (days != null) now - days * DAY_MS else Long.MIN_VALUE
        val foodsById = journal.foods.associateBy { it.id }
        val templatesById = journal.templates.associateBy { it.id }
        val quiet = MealAnalysis.cases(journal, zone, now).filter { it.quiet && it.meal.time in since..now }

        val fpeHighLate = ArrayList<Int>()
        val fpeLowLate = ArrayList<Int>()
        val sugarHighPeakMin = ArrayList<Int>()
        val sugarHighPeakDelta = ArrayList<Int>()
        val sugarLowPeakMin = ArrayList<Int>()
        val sugarLowPeakDelta = ArrayList<Int>()
        val fiberHighPeakDelta = ArrayList<Int>()
        val fiberLowPeakDelta = ArrayList<Int>()

        for (c in quiet) {
            val nut = ContextDetector.mealNutrition(c.meal, foodsById, templatesById)
            val o = Episodes.outcome(c.episode)
            val d3 = c.episode.delta(180)
            val d6 = c.episode.delta(360)
            val fpe = nut.fpe
            if (fpe != null && d3 != null && d6 != null && !hasLateDisturbance3to6h(c.meal, journal, now)) {
                val late = d6 - d3
                if (fpe >= 1.5) fpeHighLate.add(late) else fpeLowLate.add(late)
            }
            val sugarShare = nut.sugarSharePct
            if (sugarShare != null && o != null && c.meal.carbs >= 10.0) {
                if (sugarShare >= 35) {
                    sugarHighPeakMin.add(o.peakMinute)
                    sugarHighPeakDelta.add(o.peak - o.start)
                } else {
                    sugarLowPeakMin.add(o.peakMinute)
                    sugarLowPeakDelta.add(o.peak - o.start)
                }
            }
            val fiber = nut.fiber
            if (fiber != null && o != null) {
                if (fiber >= 6.0) fiberHighPeakDelta.add(o.peak - o.start)
                else fiberLowPeakDelta.add(o.peak - o.start)
            }
        }

        fun medianOrNull(list: List<Int>): Int? =
            if (list.size < 2) null else MealAnalysis.quantile(list.sorted(), 0.5)

        return MacroImpactReport(
            evaluatedMeals = quiet.size,
            fpeHighCount = fpeHighLate.size,
            fpeLowCount = fpeLowLate.size,
            fpeHighLateDelta = medianOrNull(fpeHighLate),
            fpeLowLateDelta = medianOrNull(fpeLowLate),
            sugarHighCount = sugarHighPeakDelta.size,
            sugarLowCount = sugarLowPeakDelta.size,
            sugarHighPeakMin = medianOrNull(sugarHighPeakMin),
            sugarLowPeakMin = medianOrNull(sugarLowPeakMin),
            sugarHighPeakDelta = medianOrNull(sugarHighPeakDelta),
            sugarLowPeakDelta = medianOrNull(sugarLowPeakDelta),
            fiberHighCount = fiberHighPeakDelta.size,
            fiberLowCount = fiberLowPeakDelta.size,
            fiberHighPeakDelta = medianOrNull(fiberHighPeakDelta),
            fiberLowPeakDelta = medianOrNull(fiberLowPeakDelta)
        )
    }
}

// ============================================================================
// 7. MAHLZEIT-DETAILAUSWERTUNG (Verlauf, Tempo / Quasi-GI, Keywerte, Zutaten)
// ============================================================================

enum class AbsorptionSpeed(val label: String) {
    FAST("Schnell (hoher GI-Effekt)"),
    MEDIUM("Mittel"),
    SLOW("Verzögert / langsam"),
    FLAT("Flach / gut abgedeckt"),
    PENDING("Noch im Verlauf")
}

enum class TimelineMarkerKind { BOLUS, MEAL, EXTRA_MEAL, EXTRA_BOLUS, BASAL, SPORT, NOTE }

data class MealTimelineMarker(
    val minuteOffset: Int,
    val kind: TimelineMarkerKind,
    val label: String,
    val detail: String,
    val endMinuteOffset: Int? = null
)

data class MealItemBreakdown(
    val item: MealItem,
    val carbSharePct: Int,
    val nutrition: MealNutrition
)

data class MealDetailReport(
    val meal: Meal,
    val episode: Episode?,
    val points: List<Pair<Int, Int>>,
    val startMgDl: Int?,
    val preTrendPerMin: Double?,
    val peakMgDl: Int?,
    val peakDelta: Int?,
    val peakMinute: Int?,
    val lowMgDl: Int?,
    val lowDelta: Int?,
    val lowMinute: Int?,
    val after2h: Int?,
    val after3h: Int?,
    val after4h: Int?,
    val after6h: Int?,
    val onsetMinute: Int?,
    val maxRiseRatePer10Min: Double?,
    val maxRiseMinute: Int?,
    val returnToBaselineMinute: Int?,
    val lateRiseDelta: Int?,
    val iAucMgDlMin: Int?,
    val timeAboveTargetMin: Int,
    val absorptionSpeed: AbsorptionSpeed,
    val compositionHint: String?,
    val doses: List<InsulinDose>,
    val totalBolus: Double,
    val calculatedBolus: Double?,
    val leadMin: Int?,
    val startIob: Double,
    val effectiveGramsPerUnit: Double?,
    val iobCurve: List<Pair<Int, Double>>,
    val markers: List<MealTimelineMarker>,
    val nutrition: MealNutrition,
    val itemBreakdowns: List<MealItemBreakdown>,
    val expectedComparison: Reaction?,
    val quiet: Boolean,
    val hasSport: Boolean,
    val stacked: Boolean,
    val contexts: Set<ContextTag>,
    val recentBasal24h: Double? = null,
    val recentBasalTime: Long? = null,
    val split: SplitInfo? = null,
    val timingAssessment: TimingAssessment? = null
)

object MealDetailAnalytics {
    fun analyze(
        meal: Meal,
        journal: Journal,
        times: LongArray,
        values: IntArray,
        lowTarget: Int,
        highTarget: Int,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): MealDetailReport {
        val windowStart = meal.time - 45L * 60_000L
        val windowEnd = minOf(now, meal.time + 360L * 60_000L)
        val rawByMin = LinkedHashMap<Int, Int>()
        if (times.isNotEmpty() && windowEnd >= windowStart) {
            var idx = times.binarySearch(windowStart).let { if (it >= 0) it else -it - 1 }
            while (idx < times.size && times[idx] <= windowEnd) {
                val v = values[idx]
                if (v > 0) {
                    val min = ((times[idx] - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                    rawByMin[min] = v
                }
                idx++
            }
        }
        val storedEpisode = journal.episodes.firstOrNull { it.mealId == meal.id && it.mealTime == meal.time }
            ?: Episodes.build(meal.id, meal.time, times, values)

        val points: List<Pair<Int, Int>> = if (rawByMin.size >= 3) {
            rawByMin.entries.map { it.key to it.value }.sortedBy { it.first }
        } else {
            storedEpisode?.values?.mapIndexedNotNull { idx, v ->
                if (v > 0) (-Episodes.PRE_MIN + idx * Episodes.STEP_MIN) to v else null
            }.orEmpty()
        }

        val startMgDl = Episodes.valueAt(times, values, meal.time).takeIf { it > 0 }
            ?: storedEpisode?.start?.takeIf { it > 0 }
            ?: points.minByOrNull { abs(it.first) }?.takeIf { abs(it.first) <= 10 }?.second

        val prePoints = points.filter { it.first in -35..0 }
        val preTrendPerMin = if (prePoints.size >= 2) {
            val a = prePoints.first()
            val b = prePoints.last()
            val dt = b.first - a.first
            if (dt >= 10) (b.second - a.second).toDouble() / dt else null
        } else storedEpisode?.let { Episodes.outcome(it)?.preTrendPerMin }

        val post = points.filter { it.first in 0..360 }
        val peakPt = post.maxByOrNull { it.second }
        val lowPt = post.minByOrNull { it.second }
        val peakMgDl = peakPt?.second
        val peakMinute = peakPt?.first
        val peakDelta = if (peakMgDl != null && startMgDl != null) peakMgDl - startMgDl else null
        val lowMgDl = lowPt?.second
        val lowMinute = lowPt?.first
        val lowDelta = if (lowMgDl != null && startMgDl != null) lowMgDl - startMgDl else null

        fun atMinute(min: Int): Int? {
            if (meal.time + min * 60_000L > now && storedEpisode?.delta(min) == null) return null
            val nearest = points.minByOrNull { abs(it.first - min) }?.takeIf { abs(it.first - min) <= 10 }?.second
            if (nearest != null) return nearest
            val ep = storedEpisode ?: return null
            val d = ep.delta(min) ?: return null
            return if (ep.start > 0) ep.start + d else null
        }

        val after2h = atMinute(120)
        val after3h = atMinute(180)
        val after4h = atMinute(240)
        val after6h = atMinute(360)

        val onsetMinute = if (startMgDl != null && (peakDelta ?: 0) >= 15) {
            post.firstOrNull { it.first >= 5 && it.second - startMgDl >= 10 }?.first
        } else null

        var bestSlope: Double? = null
        var bestSlopeMin: Int? = null
        val upEnd = peakMinute ?: 360
        val risePts = post.filter { it.first <= upEnd }
        fun scanSlope(minSpan: Int, maxSpan: Int) {
            for (i in 0 until risePts.lastIndex) {
                for (j in i + 1 until risePts.size) {
                    val dt = risePts[j].first - risePts[i].first
                    if (dt < minSpan) continue
                    if (dt > maxSpan) break
                    val dv = risePts[j].second - risePts[i].second
                    if (dv <= 0) continue
                    val rate10 = dv * 10.0 / dt
                    if (bestSlope == null || rate10 > bestSlope!!) {
                        bestSlope = rate10
                        bestSlopeMin = risePts[j].first
                    }
                }
            }
        }
        scanSlope(10, 20)
        if (bestSlope == null) scanSlope(5, 30)

        val returnMin = if (startMgDl != null && peakMinute != null && (peakDelta ?: 0) >= 15) {
            var found: Int? = null
            for (i in post.indices) {
                val (m, v) = post[i]
                if (m <= peakMinute) continue
                if (v <= startMgDl + 15) {
                    val next = post.getOrNull(i + 1)
                    if (next == null || next.first - m > 25 || next.second <= startMgDl + 20) {
                        found = m
                        break
                    }
                }
            }
            found
        } else null

        val lateRef = after6h ?: after4h
        val lateRiseDelta = if (lateRef != null && after3h != null) lateRef - after3h else null

        val iAuc = if (startMgDl != null && post.size >= 2) {
            var area = 0.0
            for (i in 0 until post.lastIndex) {
                val (m1, v1) = post[i]
                val (m2, v2) = post[i + 1]
                val dt = m2 - m1
                if (dt <= 0 || dt > 30) continue
                val p1 = maxOf(0, v1 - startMgDl)
                val p2 = maxOf(0, v2 - startMgDl)
                area += 0.5 * (p1 + p2) * dt
            }
            area.roundToInt()
        } else null

        var aboveTarget = 0.0
        for (i in 0 until post.lastIndex) {
            val (m1, v1) = post[i]
            val (m2, v2) = post[i + 1]
            val dt = m2 - m1
            if (dt in 1..30 && (v1 + v2) / 2.0 > highTarget) aboveTarget += dt
        }

        val latestPostMin = post.lastOrNull()?.first ?: -1
        val speed = when {
            startMgDl == null || peakDelta == null || latestPostMin < 45 -> AbsorptionSpeed.PENDING
            peakDelta < 20 -> AbsorptionSpeed.FLAT
            (peakMinute ?: 999) <= 65 && ((bestSlope ?: 0.0) >= 12.0 || (onsetMinute ?: 999) <= 25) -> AbsorptionSpeed.FAST
            (peakMinute ?: 0) >= 120 || (lateRiseDelta != null && lateRiseDelta >= 15) -> AbsorptionSpeed.SLOW
            else -> AbsorptionSpeed.MEDIUM
        }

        val linkedDoses = MealAnalysis.dosesForMeal(meal, journal.doses)
        val totalBolus = linkedDoses.sumOf { it.units }
        val calcBolus = linkedDoses.sumOf { it.calculated ?: 0.0 }.takeIf { linkedDoses.any { d -> d.calculated != null } }
        val leadMin = MealAnalysis.bolusLeadMinutes(meal, journal.doses)
        val linkedIds = linkedDoses.map { it.id }.toSet()
        val curve = journal.therapy.bolusCurve()
        val startIob = curve.active(journal.doses.filter { it.id !in linkedIds }, meal.time)
        val effRatio = if (totalBolus > 0.0 && meal.carbs > 0.0) meal.carbs / totalBolus else null

        val iobCurve = (-30..360 step 15).mapNotNull { m ->
            val t = meal.time + m * 60_000L
            if (t > now) null else m to curve.active(journal.doses, t)
        }

        val foodsById = journal.foods.associateBy { it.id }
        val templatesById = journal.templates.associateBy { it.id }
        val nutrition = ContextDetector.mealNutrition(meal, foodsById, templatesById)
        val fpe = nutrition.fpe
        val sugarShare = nutrition.sugarSharePct
        val fiber = nutrition.fiber
        val compositionHint = buildList {
            if (fpe != null && fpe >= 1.5) {
                add("Fett/Eiweiß (${String.format(java.util.Locale.GERMANY, "%.1f", fpe)} FPE) verlangsamt oft die Aufnahme und kann späte Anstiege nach 3–6 h erklären.")
            }
            if (sugarShare != null && sugarShare >= 40) {
                add("Hoher Zuckeranteil ($sugarShare % der KH) begünstigt einen schnellen Anstieg.")
            }
            if (fiber != null && fiber >= 6.0) {
                add("Ballaststoffe (${String.format(java.util.Locale.GERMANY, "%.1f", fiber)} g) können die frühe Spitze abflachen.")
            }
        }.firstOrNull()

        val totalCarbs = meal.carbs
        val itemBreakdowns = meal.items.map { item ->
            val pct = if (totalCarbs > 0.0) ((item.carbs / totalCarbs) * 100.0).roundToInt().coerceIn(0, 100) else 0
            MealItemBreakdown(item, pct, ContextDetector.itemsNutrition(listOf(item), foodsById, templatesById))
        }

        val markers = ArrayList<MealTimelineMarker>()
        linkedDoses.forEachIndexed { idx, d ->
            val m = ((d.time - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
            val label = if (linkedDoses.size >= 2) {
                "Bolus ${idx + 1}/${linkedDoses.size}: ${String.format(java.util.Locale.GERMANY, "%.1f", d.units)} IE"
            } else {
                "Bolus ${String.format(java.util.Locale.GERMANY, "%.1f", d.units)} IE"
            }
            markers.add(MealTimelineMarker(m, TimelineMarkerKind.BOLUS, label, d.note))
        }
        markers.add(MealTimelineMarker(0, TimelineMarkerKind.MEAL, meal.name.ifBlank { "Mahlzeit" }, "${String.format(java.util.Locale.GERMANY, "%.1f", meal.carbs)} g KH"))

        val postWindowEnd = meal.time + 360L * 60_000L
        for (other in journal.meals) {
            if (other.id != meal.id && other.carbs > 0.0 && other.time in windowStart..postWindowEnd) {
                val m = ((other.time - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                val title = other.name.ifBlank { "Folge-Mahlzeit" }
                val carbFmt = if (other.carbs >= 10.0) "%.0f g KH" else "%.1f g KH"
                markers.add(MealTimelineMarker(m, TimelineMarkerKind.EXTRA_MEAL, title, String.format(java.util.Locale.GERMANY, carbFmt, other.carbs)))
            }
        }
        for (d in journal.doses) {
            if (d.kind == InsulinKind.BOLUS && d.id !in linkedIds && d.units > 0.0 && d.time in windowStart..postWindowEnd) {
                val m = ((d.time - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                markers.add(MealTimelineMarker(m, TimelineMarkerKind.EXTRA_BOLUS, "Weiterer Bolus", "${String.format(java.util.Locale.GERMANY, "%.1f", d.units)} IE"))
            } else if (d.kind == InsulinKind.BASAL && d.units > 0.0 && d.time in windowStart..postWindowEnd) {
                val m = ((d.time - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                val bName = journal.therapy.basalName.trim().ifEmpty { "Basal" }
                markers.add(MealTimelineMarker(m, TimelineMarkerKind.BASAL, bName, "${String.format(java.util.Locale.GERMANY, "%.1f", d.units)} IE"))
            }
        }
        val basalWindow24 = journal.doses.filter {
            it.kind == InsulinKind.BASAL && it.units > 0.0 && it.time in (meal.time - DAY_MS)..meal.time
        }
        val recentBasal24h = basalWindow24.sumOf { it.units }.takeIf { it > 0.0 }
        val recentBasalTime = basalWindow24.maxOfOrNull { it.time }
        for (a in journal.activities) {
            if (ActivityTracker.isSleep(a)) continue
            val aEnd = ActivityTracker.endOf(a, now)
            if (aEnd >= windowStart && a.start <= postWindowEnd) {
                val m = ((a.start - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                val endM = ((aEnd - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                val durMin = ((aEnd - a.start) / 60_000L).toInt().coerceAtLeast(1)
                markers.add(MealTimelineMarker(m, TimelineMarkerKind.SPORT, ActivityTracker.exerciseName(a.type), "$durMin min", endMinuteOffset = endM))
            }
        }
        for (n in journal.notes) {
            val tag = ContextDetector.noteTag(n) ?: continue
            if (n.time in (meal.time - 60L * 60_000L)..postWindowEnd) {
                val m = ((n.time - meal.time) / 60_000.0).roundToInt().coerceIn(-45, 360)
                markers.add(MealTimelineMarker(m, TimelineMarkerKind.NOTE, tag.label, n.text))
            }
        }
        markers.sortBy { it.minuteOffset }

        val contexts = ContextDetector.activeContextsAt(meal.time, journal)
        val hasSport = ContextDetector.hasNearbySport(meal.time, meal.time + 240L * 60_000L, journal.activities, now)
        val stacked = ContextDetector.hasMealStacking(meal, journal.meals, journal.doses)
        val quiet = !hasSport && !stacked && contexts.isEmpty()

        val expected = MealAnalysis.expected(
            journal = journal,
            time = meal.time,
            templateId = meal.templateId,
            name = meal.name,
            excludeMealId = meal.id,
            items = meal.items,
            onlyQuiet = true,
            zone = zone
        )

        val split = MealAnalysis.splitInfo(meal, journal.doses)
        val report = MealDetailReport(
            meal = meal,
            episode = storedEpisode,
            points = points,
            startMgDl = startMgDl,
            preTrendPerMin = preTrendPerMin,
            peakMgDl = peakMgDl,
            peakDelta = peakDelta,
            peakMinute = peakMinute,
            lowMgDl = lowMgDl,
            lowDelta = lowDelta,
            lowMinute = lowMinute,
            after2h = after2h,
            after3h = after3h,
            after4h = after4h,
            after6h = after6h,
            onsetMinute = onsetMinute,
            maxRiseRatePer10Min = bestSlope,
            maxRiseMinute = bestSlopeMin,
            returnToBaselineMinute = returnMin,
            lateRiseDelta = lateRiseDelta,
            iAucMgDlMin = iAuc,
            timeAboveTargetMin = aboveTarget.roundToInt(),
            absorptionSpeed = speed,
            compositionHint = compositionHint,
            doses = linkedDoses,
            totalBolus = totalBolus,
            calculatedBolus = calcBolus,
            leadMin = leadMin,
            startIob = startIob,
            effectiveGramsPerUnit = effRatio,
            iobCurve = iobCurve,
            markers = markers,
            nutrition = nutrition,
            itemBreakdowns = itemBreakdowns,
            expectedComparison = expected,
            quiet = quiet,
            hasSport = hasSport,
            stacked = stacked,
            contexts = contexts,
            recentBasal24h = recentBasal24h,
            recentBasalTime = recentBasalTime,
            split = split
        )
        return report.copy(timingAssessment = BolusTimingEvaluator.evaluate(report, lowTarget, highTarget))
    }
}
