package de.glucobridge.domain

import de.glucobridge.core.model.Trend
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Ein Teil eines geplanten Split-Bolus ([sharePct] in %, [delayMin] nach der Mahlzeit in Minuten). */
data class SplitPartSpec(val sharePct: Int, val delayMin: Int)

object BolusSplitSpec {
    fun parse(spec: String): List<SplitPartSpec> {
        if (spec.isBlank()) return emptyList()
        val parsed = spec.split(',').mapNotNull { token ->
            val p = token.trim().split(':')
            val pct = p.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            val delay = p.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            if (pct !in 1..100 || delay !in 0..480) return@mapNotNull null
            SplitPartSpec(pct, delay)
        }
        return if (parsed.size >= 2) parsed else emptyList()
    }

    fun format(parts: List<SplitPartSpec>): String =
        if (parts.size < 2) "" else parts.joinToString(",") { "${it.sharePct}:${it.delayMin}" }

    fun humanLabel(parts: List<SplitPartSpec>): String {
        if (parts.size < 2) return ""
        val pcts = parts.joinToString("/") { it.sharePct.toString() }
        val delays = parts.drop(1).joinToString(", ") { "+${formatDelay(it.delayMin)}" }
        return "$pcts ($delays)"
    }

    private fun formatDelay(min: Int): String = when {
        min % 60 == 0 -> "${min / 60} h"
        min == 90 -> "1,5 h"
        min == 150 -> "2,5 h"
        min > 60 && min % 60 == 30 -> "${min / 60},5 h"
        else -> "$min min"
    }

    fun splitUnits(total: Double, sharesPct: List<Int>, penStep: Double): List<Double> {
        if (total <= 0.0 || sharesPct.isEmpty()) return emptyList()
        val step = penStep.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val pctSum = sharesPct.sum().coerceAtLeast(1)
        fun roundStep(v: Double): Double = ((v / step).roundToInt() * step).coerceAtLeast(0.0)
        val totalRounded = roundStep(total).coerceAtLeast(step)
        val out = MutableList(sharesPct.size) { 0.0 }
        var assigned = 0.0
        for (i in 0 until sharesPct.lastIndex) {
            val u = roundStep(totalRounded * (sharesPct[i].toDouble() / pctSum))
            out[i] = u
            assigned += u
        }
        out[sharesPct.lastIndex] = roundStep((totalRounded - assigned).coerceAtLeast(0.0))
        return out
    }
}

enum class SafetyReason(val shortText: String) {
    NO_READING("kein aktueller Messwert"),
    STALE("Messwert veraltet"),
    SENSOR_GAP("Sensor-Lücke erkannt"),
    SUDDEN_DROP("sehr schneller Abfall"),
    BRIDGED_DIP("Sensor-Einbruch erkannt"),
    OUT_OF_RANGE("Messwert unplausibel"),
    LOW("Wert niedrig / nah an Untergrenze"),
    FALLING("Wert fällt")
}

data class BolusSafetyStatus(
    val glucoseMgDl: Int?,
    val readingAgeMin: Int?,
    val trend: Trend,
    val reasons: List<SafetyReason>,
    val summary: String
) {
    val hasWarning: Boolean get() = reasons.isNotEmpty()
    val isCritical: Boolean
        get() = reasons.any {
            it == SafetyReason.NO_READING ||
                it == SafetyReason.STALE ||
                it == SafetyReason.SENSOR_GAP ||
                it == SafetyReason.SUDDEN_DROP ||
                it == SafetyReason.BRIDGED_DIP ||
                it == SafetyReason.OUT_OF_RANGE ||
                it == SafetyReason.LOW
        }
}

object BolusSafetyEvaluator {
    private const val DEFAULT_FRESH_MS = 5L * 60_000L
    private const val MIN_PLAUSIBLE_MG_DL = 40
    private const val MAX_PLAUSIBLE_MG_DL = 400

    fun evaluate(
        content: GlucoseState.Content?,
        lowTarget: Int,
        now: Long,
        freshMs: Long = DEFAULT_FRESH_MS
    ): BolusSafetyStatus {
        val reading = content?.reading
        if (reading == null) {
            return BolusSafetyStatus(
                glucoseMgDl = null,
                readingAgeMin = null,
                trend = Trend.UNKNOWN,
                reasons = listOf(SafetyReason.NO_READING),
                summary = "Kein aktueller Messwert vorhanden – bitte zuerst blutig oder am Sensor prüfen."
            )
        }

        val ageMs = (now - reading.timestampEpochMillis).coerceAtLeast(0L)
        val ageMin = (ageMs / 60_000L).toInt()
        val reasons = ArrayList<SafetyReason>()
        val parts = ArrayList<String>()

        if (ageMs > freshMs) {
            reasons.add(SafetyReason.STALE)
            parts.add("Messwert $ageMin min alt")
        }
        if (content.sensor.gap != null) {
            reasons.add(SafetyReason.SENSOR_GAP)
            parts.add("Sensor-Lücke")
        }
        if (content.sensor.suddenDrop != null) {
            reasons.add(SafetyReason.SUDDEN_DROP)
            parts.add("sehr schneller Abfall")
        }
        if (content.sensor.bridgedDip != null) {
            reasons.add(SafetyReason.BRIDGED_DIP)
            parts.add("Sensor-Einbruch")
        }
        if (reading.valueMgDl !in MIN_PLAUSIBLE_MG_DL..MAX_PLAUSIBLE_MG_DL) {
            reasons.add(SafetyReason.OUT_OF_RANGE)
            parts.add("Wert unplausibel (${reading.valueMgDl})")
        }
        if (reading.valueMgDl <= lowTarget + 15) {
            reasons.add(SafetyReason.LOW)
            parts.add("niedrig (${reading.valueMgDl} mg/dL)")
        }
        if (reading.trend == Trend.FALLING || reading.trend == Trend.FALLING_QUICK) {
            reasons.add(SafetyReason.FALLING)
            parts.add("fallender Trend")
        }

        val summary = if (parts.isEmpty()) "" else parts.joinToString(" · ") + " – vor dem Spritzen prüfen"
        return BolusSafetyStatus(
            glucoseMgDl = reading.valueMgDl,
            readingAgeMin = ageMin,
            trend = reading.trend,
            reasons = reasons,
            summary = summary
        )
    }
}

data class SplitInfo(
    val partCount: Int,
    val firstSharePct: Int,
    val partSharesPct: List<Int>,
    val delaysMinFromMeal: List<Int>,
    val delaysMinFromFirst: List<Int>,
    val totalUnits: Double
) {
    fun toSpec(): List<SplitPartSpec> =
        partSharesPct.mapIndexed { idx, pct ->
            val delay = delaysMinFromMeal.getOrElse(idx) { 0 }.coerceAtLeast(0)
            SplitPartSpec(pct, if (idx == 0) 0 else delay)
        }
}

enum class TimingVerdict(val label: String) {
    ON_TARGET("Ziel getroffen"),
    SEA_TOO_SHORT("SEA etwas kurz"),
    SEA_TOO_LONG_OR_FIRST_TOO_BIG("Früher Abfall"),
    LATE_RISE_NEEDS_SPLIT("Spätanstieg"),
    CHECK_TOTAL_DOSE("Gesamtdosis prüfen"),
    PENDING("Noch im Verlauf"),
    DISTURBED("Mit Einfluss")
}

data class TimingAssessment(
    val verdict: TimingVerdict,
    val headline: String,
    val detail: String,
    val suggestion: String?,
    val seaMin: Int?,
    val split: SplitInfo?
)

object BolusTimingEvaluator {
    fun evaluate(report: MealDetailReport, lowTarget: Int, highTarget: Int): TimingAssessment {
        val seaMin = report.leadMin
        val split = report.split
        val latestMin = report.points.lastOrNull()?.first ?: -1

        if (report.totalBolus <= 0.0) {
            return TimingAssessment(
                verdict = TimingVerdict.PENDING,
                headline = "Kein Bolus zugeordnet",
                detail = "Für diese Mahlzeit liegt kein verknüpfter Bolus vor.",
                suggestion = null,
                seaMin = null,
                split = null
            )
        }

        if (report.absorptionSpeed == AbsorptionSpeed.PENDING || latestMin < 180) {
            return TimingAssessment(
                verdict = TimingVerdict.PENDING,
                headline = "Verlauf noch offen",
                detail = "Für eine belastbare Timing-Bewertung werden mindestens 3 Stunden Verlauf benötigt.",
                suggestion = null,
                seaMin = seaMin,
                split = split
            )
        }

        if (!report.quiet) {
            val reasons = buildList {
                if (report.hasSport) add("Sport")
                if (report.stacked) add("Überlagerung")
                report.contexts.forEach { add(it.label) }
            }.joinToString(", ")
            return TimingAssessment(
                verdict = TimingVerdict.DISTURBED,
                headline = "Kein ruhiger Vergleichsfall ($reasons)",
                detail = "Externe Einflüsse überlagern die reine Mahlzeiten- und Bolus-Reaktion.",
                suggestion = null,
                seaMin = seaMin,
                split = split
            )
        }

        val start = report.startMgDl
        val peakMin = report.peakMinute
        val peakDelta = report.peakDelta
        val peakMg = report.peakMgDl
        val lowMin = report.lowMinute
        val lowDelta = report.lowDelta
        val lowMg = report.lowMgDl
        val after2h = report.after2h
        val after3h = report.after3h
        val lateRise = report.lateRiseDelta
        val endDelta3h = if (start != null && after3h != null) after3h - start else null

        val earlyDip = lowMin != null && lowMin in 10..95 &&
            ((lowDelta != null && lowDelta <= -25) || (lowMg != null && lowMg <= lowTarget))
        val bounceAfterDip = earlyDip && peakMin != null && peakMin > (lowMin ?: 0) &&
            ((peakDelta != null && peakDelta >= 25) || (lateRise != null && lateRise >= 20))
        if (bounceAfterDip) {
            val hint = if (split != null) {
                "Ersten Split-Anteil (${split.firstSharePct} %) etwas verkleinern oder SEA verkürzen."
            } else if ((seaMin ?: 0) >= 10) {
                "SEA (bisher $seaMin min) um 5–10 min verkürzen oder Split testen."
            } else {
                "Bei träger Verdauung Split-Bolus testen (kleinerer Teil vorab, Rest verzögert)."
            }
            return TimingAssessment(
                verdict = TimingVerdict.SEA_TOO_LONG_OR_FIRST_TOO_BIG,
                headline = "Insulin wirkte schneller als die Mahlzeit",
                detail = "Früher Tiefpunkt nach $lowMin min (${formatSigned(lowDelta ?: 0)}), danach Anstieg.",
                suggestion = hint,
                seaMin = seaMin,
                split = split
            )
        }

        val hasLateRise = (lateRise != null && lateRise >= 25) ||
            (after3h != null && after2h != null && after3h - after2h >= 25 && (peakMin ?: 0) >= 150)
        if (hasLateRise) {
            val fpe = report.nutrition.fpe
            val fpeText = if (fpe != null && fpe >= 1.5) " (${f(fpe)} FPE)" else ""
            val hint = if (split == null) {
                "Nächstes Mal Split-Bolus testen (z. B. 70/30 oder 60/40 mit 2. Teil nach +2 h)."
            } else {
                "2. Split-Teil etwas erhöhen oder +30 min später abgeben."
            }
            return TimingAssessment(
                verdict = TimingVerdict.LATE_RISE_NEEDS_SPLIT,
                headline = "Spätanstieg nach 2–6 h erkannt$fpeText",
                detail = "Anstieg im Spätbereich nach dem ersten Essensteil (Gipfel nach ${peakMin ?: 0} min).",
                suggestion = hint,
                seaMin = seaMin,
                split = split
            )
        }

        val earlySpike = peakMin != null && peakMin <= 95 &&
            ((peakDelta != null && peakDelta >= 50) || (peakMg != null && peakMg > highTarget + 15))
        val returnedWell = endDelta3h != null && endDelta3h in -25..30
        if (earlySpike && returnedWell) {
            val nextSea = ((seaMin ?: 0) + 10).coerceIn(5, 25)
            return TimingAssessment(
                verdict = TimingVerdict.SEA_TOO_SHORT,
                headline = "Dosis passte, Insulin kam etwas spät",
                detail = "Früher Gipfel +${peakDelta ?: 0} nach $peakMin min, nach 3 h wieder bei ${formatSigned(endDelta3h ?: 0)}.",
                suggestion = "Beim nächsten Mal SEA von ~$nextSea min testen (sofern Start-BZ stabil).",
                seaMin = seaMin,
                split = split
            )
        }

        val lateHypo = lowMg != null && lowMg <= lowTarget && (lowMin ?: 0) > 95
        val staysHigh = endDelta3h != null && endDelta3h >= 40
        if (lateHypo || staysHigh) {
            return TimingAssessment(
                verdict = TimingVerdict.CHECK_TOTAL_DOSE,
                headline = if (lateHypo) "Später Tiefwert ($lowMg nach $lowMin min)" else "Anhaltend erhöht nach 3 h (+$endDelta3h)",
                detail = if (lateHypo) "Gesamtdosis oder 2. Split-Teil war insgesamt eher zu hoch." else "Dauerhaft erhöhter Verlauf deutet eher auf insgesamt zu wenig Insulin hin.",
                suggestion = "Eher Gesamtdosis / KH-Schätzung prüfen als nur den SEA.",
                seaMin = seaMin,
                split = split
            )
        }

        return TimingAssessment(
            verdict = TimingVerdict.ON_TARGET,
            headline = "Timing & Verlauf gut getroffen",
            detail = buildString {
                if (peakDelta != null && peakMin != null) append("Moderater Gipfel +$peakDelta nach $peakMin min")
                if (endDelta3h != null) append(", nach 3 h ${formatSigned(endDelta3h)}")
            }.ifBlank { "Ruhiger Verlauf ohne frühen Abfall oder starken Spätanstieg." },
            suggestion = "Diese Einstellung lässt sich beim nächsten Mal wieder als Orientierung übernehmen.",
            seaMin = seaMin,
            split = split
        )
    }

    private fun formatSigned(v: Int): String = if (v >= 0) "+$v mg/dL" else "$v mg/dL"
    private fun f(v: Double): String = String.format(Locale.GERMANY, "%.1f", v)
}

data class TimingRecommendation(
    val title: String,
    val detail: String,
    val recommendedSeaMin: Int?,
    val recommendedSplit: List<SplitPartSpec>?,
    val guardrailWarning: String?,
    val basisCount: Int,
    val fromPinnedTemplate: Boolean = false
)

object BolusTimingAdvisor {
    fun recommend(
        journal: Journal,
        templateId: String,
        name: String,
        items: List<MealItem>,
        nutrition: MealNutrition,
        lowTarget: Int,
        highTarget: Int,
        safety: BolusSafetyStatus?,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): TimingRecommendation? {
        val emptyTimes = LongArray(0)
        val emptyValues = IntArray(0)

        // 1. Vom Nutzer explizit gepinnte Vorlage hat Vorrang
        val tpl = templateId.takeIf { it.isNotEmpty() }?.let { id -> journal.templates.firstOrNull { it.id == id } }
        val pinnedSplit = tpl?.let { BolusSplitSpec.parse(it.defaultSplitSpec) }?.takeIf { it.size >= 2 }
        val pinnedSea = tpl?.defaultSeaMin
        if (tpl != null && (pinnedSea != null || pinnedSplit != null)) {
            return applyGuardrail(
                TimingRecommendation(
                    title = "Gespeicherte Vorgabe für „${tpl.name}“",
                    detail = buildTimingSummary(pinnedSea, pinnedSplit),
                    recommendedSeaMin = pinnedSea,
                    recommendedSplit = pinnedSplit,
                    guardrailWarning = null,
                    basisCount = tpl.uses.coerceAtLeast(1),
                    fromPinnedTemplate = true
                ),
                safety
            )
        }

        // 2. Eigene fruehere ruhige Episoden auswerten
        val candidates = MealAnalysis.recentMatches(journal, templateId, name, items, limit = 8, zone = zone)
            .filter { it.quiet && it.units > 0.0 }

        if (candidates.isNotEmpty()) {
            val evaluated = candidates.map { c ->
                val rep = MealDetailAnalytics.analyze(c.meal, journal, emptyTimes, emptyValues, lowTarget, highTarget, now, zone)
                c to BolusTimingEvaluator.evaluate(rep, lowTarget, highTarget)
            }
            val good = evaluated.filter { it.second.verdict == TimingVerdict.ON_TARGET }
            if (good.isNotEmpty()) {
                val bestCase = good.first().first
                val sea = bestCase.leadMin?.coerceIn(-15, 30)
                val split = bestCase.split?.toSpec()
                val label = buildTimingSummary(sea, split)
                if (label.isNotEmpty()) {
                    val outcome = Episodes.outcome(bestCase.episode)
                    val peakTxt = outcome?.let { " · Gipfel +${it.peak - it.start}" } ?: ""
                    return applyGuardrail(
                        TimingRecommendation(
                            title = "Bewährt (${good.size}× ruhig im Ziel)",
                            detail = "$label$peakTxt",
                            recommendedSeaMin = sea,
                            recommendedSplit = split,
                            guardrailWarning = null,
                            basisCount = good.size
                        ),
                        safety
                    )
                }
            }

            // Aus dem haeufigsten Problem einen naechsten sinnvollen Schritt ableiten
            val latest = evaluated.first()
            val verdict = latest.second.verdict
            val lastSea = latest.first.leadMin
            val lastSplit = latest.first.split?.toSpec()
            when (verdict) {
                TimingVerdict.LATE_RISE_NEEDS_SPLIT -> {
                    val fpe = nutrition.fpe ?: 0.0
                    val suggestedSplit = if (lastSplit == null) {
                        if (fpe >= 2.5) listOf(SplitPartSpec(60, 0), SplitPartSpec(40, 120))
                        else listOf(SplitPartSpec(70, 0), SplitPartSpec(30, 120))
                    } else {
                        val first = (lastSplit.first().sharePct - 10).coerceAtLeast(40)
                        listOf(SplitPartSpec(first, 0), SplitPartSpec(100 - first, lastSplit[1].delayMin.coerceAtLeast(120)))
                    }
                    return applyGuardrail(
                        TimingRecommendation(
                            title = "Zuletzt Spätanstieg erkannt",
                            detail = "Vorschlag: ${buildTimingSummary(lastSea ?: 0, suggestedSplit)}",
                            recommendedSeaMin = lastSea ?: 0,
                            recommendedSplit = suggestedSplit,
                            guardrailWarning = null,
                            basisCount = evaluated.size
                        ),
                        safety
                    )
                }
                TimingVerdict.SEA_TOO_SHORT -> {
                    val nextSea = ((lastSea ?: 0) + 10).coerceIn(5, 25)
                    return applyGuardrail(
                        TimingRecommendation(
                            title = "Zuletzt früher Spitzenanstieg",
                            detail = "Vorschlag: SEA auf $nextSea min erhöhen",
                            recommendedSeaMin = nextSea,
                            recommendedSplit = lastSplit,
                            guardrailWarning = null,
                            basisCount = evaluated.size
                        ),
                        safety
                    )
                }
                TimingVerdict.SEA_TOO_LONG_OR_FIRST_TOO_BIG -> {
                    val nextSea = ((lastSea ?: 0) - 10).coerceAtLeast(0)
                    val nextSplit = lastSplit ?: if ((nutrition.fpe ?: 0.0) >= 1.5) {
                        listOf(SplitPartSpec(60, 0), SplitPartSpec(40, 120))
                    } else null
                    return applyGuardrail(
                        TimingRecommendation(
                            title = "Zuletzt früher Abfall nach dem Essen",
                            detail = "Vorschlag: ${buildTimingSummary(nextSea, nextSplit)}",
                            recommendedSeaMin = nextSea,
                            recommendedSplit = nextSplit,
                            guardrailWarning = null,
                            basisCount = evaluated.size
                        ),
                        safety
                    )
                }
                else -> Unit
            }
        }

        // 3. Kaltstart bei hoher Fett-/Eiweiss-Last
        val fpe = nutrition.fpe
        if (fpe != null && fpe >= 1.5) {
            val defaultSplit = if (fpe >= 2.5) {
                listOf(SplitPartSpec(60, 0), SplitPartSpec(40, 120))
            } else {
                listOf(SplitPartSpec(70, 0), SplitPartSpec(30, 120))
            }
            return applyGuardrail(
                TimingRecommendation(
                    title = "Fett-/eiweißreiche Mahlzeit (${String.format(Locale.GERMANY, "%.1f", fpe)} FPE)",
                    detail = "Leitlinien-Orientierung: Split ${BolusSplitSpec.humanLabel(defaultSplit)} erwägen",
                    recommendedSeaMin = 0,
                    recommendedSplit = defaultSplit,
                    guardrailWarning = null,
                    basisCount = 0
                ),
                safety
            )
        }
        return null
    }

    private fun buildTimingSummary(seaMin: Int?, split: List<SplitPartSpec>?): String = buildList {
        if (seaMin != null) {
            add(
                when {
                    seaMin > 0 -> "SEA $seaMin min davor"
                    seaMin == 0 -> "zum Essen"
                    else -> "${-seaMin} min danach"
                }
            )
        }
        if (split != null && split.size >= 2) {
            add("Split ${BolusSplitSpec.humanLabel(split)}")
        }
    }.joinToString(" · ")

    private fun applyGuardrail(rec: TimingRecommendation, safety: BolusSafetyStatus?): TimingRecommendation {
        val sea = rec.recommendedSeaMin ?: return rec
        if (sea <= 0 || safety == null || !safety.hasWarning) return rec
        return rec.copy(
            recommendedSeaMin = 0,
            guardrailWarning = "Üblich $sea min SEA – wegen aktuellem Hinweis (${safety.summary}) heute vorsichtig ohne SEA."
        )
    }
}

/**
 * Plant taegliche Basisinsulin-Erinnerungen anhand [BasalSlot] und ueberspringt Termine,
 * sobald bereits eine echte Basal-Gabe innerhalb des passenden Zeitfensters dokumentiert wurde.
 */
object BasalSchedulePlanner {
    const val OVERDUE_WINDOW_MS = 2L * 60 * 60_000L
    const val MIN_COVER_WINDOW_MS = 2L * 60 * 60_000L
    const val COVER_WINDOW_MS = MIN_COVER_WINDOW_MS
    const val MAX_MULTI_SLOT_COVER_MS = 4L * 60 * 60_000L
    const val DEFAULT_SINGLE_SLOT_COVER_MS = 6L * 60 * 60_000L
    const val MANUAL_MATCH_WINDOW_MS = 12L * 60 * 60_000L

    /**
     * Erkennungsfenster fuer automatisches Smart-Skip:
     * - 1 aktiver Slot pro Tag -> +/-6 h (z. B. 19:00 deckt 22:00 sauber ab)
     * - 2+ Slots pro Tag -> halber minimaler Zyklusabstand, gedeckelt auf 2..4 h.
     */
    fun coverWindowMs(activeSlots: List<BasalSlot>): Long {
        if (activeSlots.size <= 1) return DEFAULT_SINGLE_SLOT_COVER_MS
        val sorted = activeSlots.map { it.minuteOfDay.coerceIn(0, 1439) }.sorted()
        var minGapMin = 1440
        for (i in sorted.indices) {
            val next = if (i == sorted.lastIndex) sorted.first() + 1440 else sorted[i + 1]
            val gap = (next - sorted[i]).coerceAtLeast(0)
            if (gap < minGapMin) minGapMin = gap
        }
        return ((minGapMin / 2L) * 60_000L).coerceIn(MIN_COVER_WINDOW_MS, MAX_MULTI_SLOT_COVER_MS)
    }

    fun findMatchingBasalDose(
        slotTimeMs: Long,
        doses: List<InsulinDose>,
        windowMs: Long = MANUAL_MATCH_WINDOW_MS
    ): InsulinDose? =
        doses.filter {
            it.kind == InsulinKind.BASAL &&
                it.units > 0.0 &&
                abs(it.time - slotTimeMs) <= windowMs
        }.minByOrNull { abs(it.time - slotTimeMs) }

    fun isCoveredByDose(
        slotTimeMs: Long,
        doses: List<InsulinDose>,
        windowMs: Long = DEFAULT_SINGLE_SLOT_COVER_MS
    ): Boolean = findMatchingBasalDose(slotTimeMs, doses, windowMs) != null

    fun occurrenceId(slotId: String, triggerMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = Instant.ofEpochMilli(triggerMs).atZone(zone).toLocalDate()
        val ymd = String.format(Locale.US, "%04d%02d%02d", d.year, d.monthValue, d.dayOfMonth)
        return "basal:$slotId:$ymd"
    }

    fun parseOccurrenceId(occId: String): Pair<String, LocalDate>? {
        val parts = occId.split(':')
        if (parts.size != 3 || parts[0] != "basal") return null
        val slotId = parts[1].takeIf { it.isNotBlank() } ?: return null
        val ymd = parts[2]
        if (ymd.length != 8) return null
        val year = ymd.substring(0, 4).toIntOrNull() ?: return null
        val month = ymd.substring(4, 6).toIntOrNull() ?: return null
        val day = ymd.substring(6, 8).toIntOrNull() ?: return null
        val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
        return slotId to date
    }

    fun nextTriggerEpochMs(
        slot: BasalSlot,
        nowMs: Long,
        doses: List<InsulinDose>,
        resolvedIds: Set<String> = emptySet(),
        zone: ZoneId = ZoneId.systemDefault(),
        coverWindowMs: Long = DEFAULT_SINGLE_SLOT_COVER_MS
    ): Long {
        val min = slot.minuteOfDay.coerceIn(0, 1439)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        for (dayOffset in 0L..7L) {
            val d = today.plusDays(dayOffset)
            val trigger = d.atStartOfDay(zone).plusMinutes(min.toLong()).toInstant().toEpochMilli()
            if (trigger < nowMs - OVERDUE_WINDOW_MS) continue
            val occ = occurrenceId(slot.id, trigger, zone)
            if (occ in resolvedIds) continue
            if (isCoveredByDose(trigger, doses, coverWindowMs)) continue
            return trigger
        }
        return today.plusDays(1).atStartOfDay(zone).plusMinutes(min.toLong()).toInstant().toEpochMilli()
    }
}
