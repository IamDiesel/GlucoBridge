package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Probabilistische Stoffwechsel- und Sensor-Regime des Switching Linear Dynamical System (SLDS).
 */
enum class ImmRegime(val index: Int, val label: String, val shortLabel: String) {
    RESTING(0, "Ruhig / Baseline", "Ruhig"),
    ABSORPTION(1, "Mahlzeit / Resorption", "Mahlzeit"),
    INSULIN_ACTIVE(2, "Insulin-Wirkung", "Insulin"),
    EXERCISE_DROP(3, "Bewegung / Sport", "Sport"),
    ARTIFACT_NOISE(4, "Sensor-Artefakt", "Rauschen");

    companion object {
        fun fromIndex(index: Int): ImmRegime = entries.firstOrNull { it.index == index } ?: RESTING
    }
}

/**
 * Ergebnis der IMM/SLDS-Zustandsraum-Schaetzung inkl. Modus-Wahrscheinlichkeiten und Quantil-Faechern.
 */
data class ImmForecastResult(
    val anchorTs: Long,
    val anchorValue: Int,
    val probs: List<Double>,
    val dominant: ImmRegime,
    val stateG: Double,
    val stateV: Double,
    val stateE: Double,
    val mid5: Int,
    val lo5: Int,
    val hi5: Int,
    val mid10: Int,
    val lo10: Int,
    val hi10: Int,
    val mid15: Int,
    val lo15: Int,
    val hi15: Int,
    val mid30: Int,
    val lo30: Int,
    val hi30: Int,
    val mid60: Int,
    val lo60: Int,
    val hi60: Int,
    val extreme5: Int,
    val extreme10: Int,
    val extreme15: Int,
    val samples: Int,
    val learned: Boolean,
    val regimeSummary: String,
    val stepMinutes: List<Int> = List(12) { (it + 1) * 5 },
    val stepMid: List<Int> = listOf(mid5, mid10, mid15),
    val stepLo: List<Int> = listOf(lo5, lo10, lo15),
    val stepHi: List<Int> = listOf(hi5, hi10, hi15),
    val stepExtreme: List<Int> = listOf(extreme5, extreme10, extreme15)
)

/** Kausale Guete-Metrik fuer Selbstkontrolle und Tests des IMM/SLDS-Filters. */
data class ImmSelfCheck(
    val evaluated: Int,
    val insideCount: Int,
    val coverageTarget: Double,
    val coverageActual: Double,
    val pinball5: Double,
    val pinball10: Double,
    val pinball15: Double,
    val pinball30: Double,
    val pinball60: Double,
    val mae15: Double
)

private data class ImmEvalPoint(
    val ts: Long,
    val hIndex: Int,
    val y: Double,
    val mid: Double,
    val loBase: Double,
    val hiBase: Double,
    val pb80: Double
)

private data class ModeFilterState(
    val x: DoubleArray, // [G, v, e_Libre]
    val p: DoubleArray  // 3x3 row-major covariance matrix
)

private data class InputDrive(
    val bolusRatePerMin: Double,
    val carbRateGPerMin: Double,
    val fpeRateGPerMin: Double,
    val sportIntensity: Double,
    val anaerobicImpulse: Double,
    val isSleep: Boolean,
    val activeIob: Double,
    val activeCarbs: Double
)

private data class GaussianComponent(
    val weight: Double,
    val mean: Double,
    val variance: Double
)

private data class ImmParams(
    val gEq: Double = 115.0,
    val isf: Double = 36.0,
    val carbGain: Double = 3.2,
    val sportGain: Double = 0.75,
    val rObs: Double = 4.0,
    val sigE: Double = 2.0,
    val tauE: Double = 3.5,
    val dynScale: Double = 1.0,
    val tauScale: Double = 1.0
)

/**
 * Input-Driven Physics-Informed Interacting Multiple Model (IMM / SLDS) mit On-Device Auto-Fitting.
 *
 * Zustand je Regime m in {0..4}: x = [G, v, e_Libre]^T
 * - G: latenter Blutglukosewert (mg/dL)
 * - v: Glukose-Veraenderungsrate (mg/dL/min) mit regimeabhaengiger Daempfung tau_v[m]
 * - e_Libre: transientes Sensor-Rauschen (AR(1) mit tau_e)
 */
class ImmForecastEngine {
    companion object {
        private const val N_MODES = 5
        private const val DT_ROLLOUT = 5.0
        private const val Q_G_ARTIFACT = 210.0

        private val BASE_TAU_V = doubleArrayOf(8.0, 16.0, 10.0, 13.0, 6.0)
        private val BASE_Q_V = doubleArrayOf(0.025, 0.14, 0.10, 0.12, 0.025)
        private val EVAL_HORIZONS = intArrayOf(5, 10, 15, 30, 60)
        private val EVAL_TOL_MIN = doubleArrayOf(1.6, 2.2, 2.8, 4.2, 6.2)

        private const val MIN_OBS_GAP_MS = 45_000L
        private const val SEARCH_SUBSAMPLE_GAP_MS = 115_000L
        private const val MAX_FILTER_GAP_MS = 45L * 60_000L
        private const val MIN_LEARNED_SAMPLES = 48
        private const val FIT_LOOKBACK_DAYS = 21L
        private const val DAY_MS = 24L * 3_600_000L

        private const val INV_SQRT_2 = 0.7071067811865476
    }

    @Volatile
    private var params: ImmParams = ImmParams()

    @Volatile
    private var aciScales: DoubleArray = doubleArrayOf(1.0, 1.0, 1.0, 1.0, 1.0)

    @Volatile
    private var learnedSamples: Int = 0

    @Volatile
    private var evalPoints: List<ImmEvalPoint> = emptyList()

    @Volatile
    var autoFitSummary: String? = null
        private set

    val sampleCount: Int get() = learnedSamples
    val isLearned: Boolean get() = learnedSamples >= MIN_LEARNED_SAMPLES
    val learnedRObs: Double get() = params.rObs
    val learnedSigE: Double get() = params.sigE

    fun reset() {
        params = ImmParams()
        aciScales = doubleArrayOf(1.0, 1.0, 1.0, 1.0, 1.0)
        learnedSamples = 0
        evalPoints = emptyList()
        autoFitSummary = null
    }

    fun selfCheck(coverage: Int, sinceMillis: Long, horizonMinutes: Int = 15): Pair<Int, Int>? {
        val hIdx = nearestHorizonIndex(horizonMinutes)
        val pts = evalPoints.filter { it.ts >= sinceMillis && it.hIndex == hIdx }
        if (pts.size < 10) return null
        val widthFactor = quantileScaleFrom80((coverage / 100.0).coerceIn(0.50, 0.95))
        var inside = 0
        for (p in pts) {
            val lo = p.mid - (p.mid - p.loBase) * widthFactor
            val hi = p.mid + (p.hiBase - p.mid) * widthFactor
            if (p.y in lo..hi) inside++
        }
        return ((inside * 100.0) / pts.size).roundToInt() to pts.size
    }

    fun horizonLosses(coverage: Int, sinceMillis: Long): DoubleArray? {
        val filtered = evalPoints.filter { it.ts >= sinceMillis }
        if (filtered.isEmpty()) return null
        val out = DoubleArray(EVAL_HORIZONS.size) { Double.NaN }
        var anyValid = false
        for (h in EVAL_HORIZONS.indices) {
            val hPts = filtered.filter { it.hIndex == h }
            if (hPts.size >= 15) {
                var s = 0.0
                for (p in hPts) s += p.pb80
                out[h] = s / hPts.size
                anyValid = true
            }
        }
        return if (anyValid) out else null
    }

    fun selfCheckDetails(coverage: Double = 0.80, sinceMillis: Long = 0L): ImmSelfCheck? {
        val pts15 = evalPoints.filter { it.ts >= sinceMillis && it.hIndex == 2 }
        if (pts15.size < 10) return null
        val targetCov = coverage.coerceIn(0.50, 0.95)
        val widthFactor = quantileScaleFrom80(targetCov)
        var inside = 0
        var sumAe15 = 0.0
        for (p in pts15) {
            val lo = p.mid - (p.mid - p.loBase) * widthFactor
            val hi = p.mid + (p.hiBase - p.mid) * widthFactor
            if (p.y in lo..hi) inside++
            sumAe15 += abs(p.y - p.mid)
        }
        fun avgPb(hIdx: Int): Double {
            val hPts = evalPoints.filter { it.ts >= sinceMillis && it.hIndex == hIdx }
            if (hPts.isEmpty()) return 0.0
            var s = 0.0
            for (p in hPts) s += p.pb80
            return s / hPts.size
        }
        val n = pts15.size
        return ImmSelfCheck(
            evaluated = n,
            insideCount = inside,
            coverageTarget = targetCov,
            coverageActual = inside.toDouble() / n,
            pinball5 = avgPb(0),
            pinball10 = avgPb(1),
            pinball15 = avgPb(2),
            pinball30 = avgPb(3),
            pinball60 = avgPb(4),
            mae15 = sumAe15 / n
        )
    }

    private fun nearestHorizonIndex(horizonMinutes: Int): Int = when {
        horizonMinutes <= 7 -> 0
        horizonMinutes <= 12 -> 1
        horizonMinutes <= 22 -> 2
        horizonMinutes <= 45 -> 3
        else -> 4
    }

    private fun quantileScaleFrom80(targetCov: Double): Double = when {
        targetCov >= 0.92 -> 1.38
        targetCov >= 0.88 -> 1.2835 // z_95 / z_90 = 1.64485 / 1.28155
        targetCov <= 0.72 -> 0.81
        else -> 1.0
    }

    /**
     * Lernt automatisch Sensorrauschen, Prozess-Dynamik (mit kausalem Validation-Guardrail),
     * individuelle Stoffwechsel-Reaktionsparameter und horizontspezifische ACI-Kalibrierung.
     */
    fun fit(
        readings: List<GlucoseReading>,
        journal: Journal,
        coverage: Double = 0.80,
        selfCheckSinceMillis: Long = 0L
    ) {
        if (readings.size < 24) {
            learnedSamples = readings.size
            evalPoints = emptyList()
            autoFitSummary = null
            return
        }

        val sorted = readings.sortedBy { it.timestampEpochMillis }
        val cutoff = sorted.last().timestampEpochMillis - FIT_LOOKBACK_DAYS * DAY_MS
        val recent = sorted.filter { it.timestampEpochMillis >= cutoff }
        val data = if (recent.size >= 48) recent else sorted

        // 1. Persoenliche Therapie-Priors aus Einstellungen ableiten
        val therapyIsf = journal.therapy.correctionFactor.filterNotNull().filter { it in 5.0..150.0 }
        val therapyCr = journal.therapy.carbFactor.filterNotNull().filter { it in 2.0..40.0 }
        val priorIsf = if (therapyIsf.isNotEmpty()) therapyIsf.average() else 36.0
        val priorCarbGain = if (therapyCr.isNotEmpty()) {
            (priorIsf / therapyCr.average()).coerceIn(1.5, 6.0)
        } else {
            3.2
        }

        // 2. Ruhiger Baseline-Zucker (Median ruhiger Phasen) + Empirisches Sensorrauschen aus 2. Differenzen
        val calmValues = mutableListOf<Double>()
        val d2Short = mutableListOf<Double>()
        val d2Med = mutableListOf<Double>()
        for (i in 2 until data.size) {
            val dt1 = (data[i - 1].timestampEpochMillis - data[i - 2].timestampEpochMillis) / 60_000.0
            val dt2 = (data[i].timestampEpochMillis - data[i - 1].timestampEpochMillis) / 60_000.0
            if (dt2 in 0.75..12.0) {
                val slope = abs(data[i].valueMgDl - data[i - 1].valueMgDl) / dt2
                if (slope <= 0.8) calmValues.add(data[i].valueMgDl.toDouble())
            }
            if (dt1 in 0.75..2.5 && dt2 in 0.75..2.5) {
                val r = dt2 / (dt1 + dt2)
                val expected = data[i - 2].valueMgDl + (data[i].valueMgDl - data[i - 2].valueMgDl) * (1.0 - r)
                d2Short.add(abs(data[i - 1].valueMgDl - expected))
            } else if (dt1 in 2.5..7.0 && dt2 in 2.5..7.0) {
                val expected = 0.5 * (data[i - 2].valueMgDl + data[i].valueMgDl)
                d2Med.add(abs(data[i - 1].valueMgDl - expected))
            }
        }
        val estimatedGEq = if (calmValues.size >= 20) {
            calmValues.sorted()[calmValues.size / 2].coerceIn(85.0, 155.0)
        } else {
            data.map { it.valueMgDl.toDouble() }.sorted()[data.size / 2].coerceIn(85.0, 155.0)
        }

        // Robustes Variogramm der 2. Differenz (Var(d2) = 1.5 * sigma_noise^2 bei g - 0.5*(g_prev+g_next))
        val d2Source = if (d2Short.size >= 30) d2Short else d2Med
        val (estRObs, estSigE) = if (d2Source.size >= 20) {
            val medAbs = d2Source.sorted()[d2Source.size / 2]
            val sigmaD2 = 1.4826 * medAbs
            // Bei Dreieck d2 = g_{t} - (g_{t-1}+g_{t+1})/2 gilt Var(d2) = 1.5 * sigma_tot^2 -> sigma_tot^2 = Var(d2)/1.5
            val rRaw = (sigmaD2 * sigmaD2) / 1.5
            val rObsV = (0.65 * rRaw).coerceIn(1.5, 16.0)
            val sigEV = sqrt((0.35 * rRaw).coerceIn(0.6, 12.0))
            rObsV to sigEV
        } else {
            4.0 to 2.0
        }

        var chosen = ImmParams(
            gEq = estimatedGEq,
            isf = priorIsf,
            carbGain = priorCarbGain,
            sportGain = 0.75,
            rObs = estRObs,
            sigE = estSigE,
            tauE = if (d2Short.size >= 30) 3.2 else 4.2,
            dynScale = 1.0,
            tauScale = 1.0
        )

        // 3. Kausale Hyperparameter-Suche (Fit 70% / Validation 30% Guardrail)
        val searchData = if (data.size > 4500) subsampleByGap(data, SEARCH_SUBSAMPLE_GAP_MS) else data
        if (searchData.size >= 200) {
            val split = (searchData.size * 0.70).toInt().coerceIn(120, searchData.size - 60)
            val fitSlice = searchData.subList(0, split)
            val valSlice = searchData.subList(split, searchData.size)

            val fitDrives = Array(fitSlice.size) { idx -> computeInputDrive(journal, null, fitSlice[idx].timestampEpochMillis) }
            val valDrives = Array(valSlice.size) { idx -> computeInputDrive(journal, null, valSlice[idx].timestampEpochMillis) }

            val dynGrid = doubleArrayOf(0.6, 1.2, 2.5, 5.0)
            val tauGrid = doubleArrayOf(0.65, 1.0, 1.4)

            var bestDyn = 1.0
            var bestTau = 1.0
            var bestFitLoss = Double.POSITIVE_INFINITY
            for (dS in dynGrid) {
                for (tS in tauGrid) {
                    val cand = chosen.copy(dynScale = dS, tauScale = tS)
                    val loss = evalCandidateLoss(fitSlice, fitDrives, cand).loss
                    if (loss < bestFitLoss) {
                        bestFitLoss = loss
                        bestDyn = dS
                        bestTau = tS
                    }
                }
            }

            // Guardrail auf Validation-Segment (letzte 30% strikt nach Fit-Zeitraum)
            val baseValLoss = evalCandidateLoss(valSlice, valDrives, chosen).loss
            val candDynTau = chosen.copy(dynScale = bestDyn, tauScale = bestTau)
            val candValLoss = evalCandidateLoss(valSlice, valDrives, candDynTau).loss
            if (candValLoss < baseValLoss) {
                chosen = candDynTau
            }

            // Regularisierter Stoffwechsel-Gain-Fit (isf, carbGain, sportGain) bei genuegend Tagebuch-Aktivitaet
            val fitStats = evalCandidateLoss(fitSlice, fitDrives, chosen, collectMetabolic = true)
            if (fitStats.metabolicRows.size >= 15) {
                val fittedGains = fitMetabolicGains(fitStats.metabolicRows, chosen)
                val candGains = chosen.copy(
                    isf = fittedGains[0],
                    carbGain = fittedGains[1],
                    sportGain = fittedGains[2]
                )
                val beforeGainsVal = evalCandidateLoss(valSlice, valDrives, chosen).loss
                val afterGainsVal = evalCandidateLoss(valSlice, valDrives, candGains).loss
                if (afterGainsVal < beforeGainsVal) {
                    chosen = candGains
                }
            }
        }

        params = chosen

        // 4. Finaler kausaler Vorwaertslauf fuer horizontspezifische ACI-Kalibrierung & Self-Check
        val runningAci = doubleArrayOf(1.0, 1.0, 1.0, 1.0, 1.0)
        val collected = mutableListOf<ImmEvalPoint>()

        val states = initialModeStates(data.first().valueMgDl.toDouble(), 0.0, chosen)
        var modeProbs = doubleArrayOf(0.75, 0.10, 0.08, 0.04, 0.03)
        var prevTs = data.first().timestampEpochMillis
        var lastEvalTs = 0L

        data class PendingHorizon(
            val ts: Long,
            val mids: DoubleArray,
            val los: DoubleArray,
            val his: DoubleArray,
            val done: BooleanArray = BooleanArray(EVAL_HORIZONS.size)
        )
        val pending = ArrayDeque<PendingHorizon>()

        for (i in 1 until data.size) {
            val r = data[i]
            val gapMs = r.timestampEpochMillis - prevTs
            if (gapMs < MIN_OBS_GAP_MS) continue

            if (gapMs > MAX_FILTER_GAP_MS) {
                reanchorStates(states, r.valueMgDl.toDouble(), 0.0, chosen)
                modeProbs = doubleArrayOf(0.75, 0.10, 0.08, 0.04, 0.03)
                prevTs = r.timestampEpochMillis
                pending.clear()
                continue
            }

            val dtMin = (gapMs / 60_000.0).coerceIn(0.75, 25.0)
            val drive = computeInputDrive(journal, null, r.timestampEpochMillis)
            modeProbs = immStep(states, modeProbs, r.valueMgDl.toDouble(), dtMin, drive, chosen)
            prevTs = r.timestampEpochMillis

            while (pending.isNotEmpty() && r.timestampEpochMillis - pending.first().ts >= 67L * 60_000L) {
                pending.removeFirst()
            }

            val y = r.valueMgDl.toDouble()
            for (pe in pending) {
                val ageMin = (r.timestampEpochMillis - pe.ts) / 60_000.0
                for (h in EVAL_HORIZONS.indices) {
                    if (pe.done[h]) continue
                    val targetM = EVAL_HORIZONS[h].toDouble()
                    val tol = EVAL_TOL_MIN[h]
                    if (abs(ageMin - targetM) <= tol) {
                        pe.done[h] = true
                        val lo = pe.los[h]
                        val hi = pe.his[h]
                        val mid = pe.mids[h]
                        val inside = y in lo..hi
                        val err = (if (inside) 0.0 else 1.0) - 0.20
                        runningAci[h] = (runningAci[h] + 0.035 * err).coerceIn(0.55, 1.85)
                        if (pe.ts >= selfCheckSinceMillis) {
                            val pb = 0.5 * (pinball(y, lo, 0.10) + pinball(y, hi, 0.90))
                            collected.add(ImmEvalPoint(pe.ts, h, y, mid, lo, hi, pb))
                        }
                    }
                }
            }

            if (i >= 12 && r.timestampEpochMillis - lastEvalTs >= 15L * 60_000L) {
                val qRes = rolloutSteps(
                    states = states,
                    modeProbs = modeProbs,
                    journal = journal,
                    watch = null,
                    anchorTs = r.timestampEpochMillis,
                    coverage = 0.80,
                    extremeTail = 0.05,
                    scales = runningAci,
                    p = chosen
                )
                // Schritt-Indizes zu [5, 10, 15, 30, 60] sind [0, 1, 2, 5, 11]
                val sIdx = intArrayOf(0, 1, 2, 5, 11)
                pending.addLast(
                    PendingHorizon(
                        ts = r.timestampEpochMillis,
                        mids = DoubleArray(5) { qRes.mids[sIdx[it]] },
                        los = DoubleArray(5) { qRes.los[sIdx[it]] },
                        his = DoubleArray(5) { qRes.his[sIdx[it]] }
                    )
                )
                lastEvalTs = r.timestampEpochMillis
            }
        }

        aciScales = runningAci
        learnedSamples = data.size
        evalPoints = collected
        autoFitSummary = String.format(
            "Sensor ±%.1f · Dyn %.1f× · Tau %.1f×",
            sqrt(chosen.rObs + chosen.sigE * chosen.sigE),
            chosen.dynScale,
            chosen.tauScale
        )
    }

    private fun subsampleByGap(list: List<GlucoseReading>, minGapMs: Long): List<GlucoseReading> {
        val out = ArrayList<GlucoseReading>(list.size / 2)
        var lastTs = Long.MIN_VALUE
        for (r in list) {
            if (r.timestampEpochMillis - lastTs >= minGapMs) {
                out.add(r)
                lastTs = r.timestampEpochMillis
            }
        }
        return out
    }

    private data class MetabolicRow(
        val resid15: Double,
        val fBolus: Double,
        val fCarb: Double,
        val fSport: Double
    )

    private data class CandidateEval(
        val loss: Double,
        val metabolicRows: List<MetabolicRow> = emptyList()
    )

    private fun evalCandidateLoss(
        slice: List<GlucoseReading>,
        drives: Array<InputDrive>,
        p: ImmParams,
        collectMetabolic: Boolean = false
    ): CandidateEval {
        if (slice.size < 40) return CandidateEval(1e6)
        val states = initialModeStates(slice[0].valueMgDl.toDouble(), 0.0, p)
        var modeProbs = doubleArrayOf(0.75, 0.10, 0.08, 0.04, 0.03)
        var prevTs = slice[0].timestampEpochMillis
        var lastQTs = 0L

        data class OpenQ(
            val ts: Long,
            val mid15: Double,
            val lo15: Double,
            val hi15: Double,
            val fBolus: Double,
            val fCarb: Double,
            val fSport: Double,
            var matched: Boolean = false
        )
        val queue = ArrayDeque<OpenQ>()
        val rows = if (collectMetabolic) ArrayList<MetabolicRow>() else emptyList()

        var sumAe = 0.0
        var sumPb = 0.0
        var count = 0

        for (i in 1 until slice.size) {
            val r = slice[i]
            val gapMs = r.timestampEpochMillis - prevTs
            if (gapMs < MIN_OBS_GAP_MS) continue
            if (gapMs > MAX_FILTER_GAP_MS) {
                reanchorStates(states, r.valueMgDl.toDouble(), 0.0, p)
                modeProbs = doubleArrayOf(0.75, 0.10, 0.08, 0.04, 0.03)
                prevTs = r.timestampEpochMillis
                queue.clear()
                continue
            }
            val dtMin = (gapMs / 60_000.0).coerceIn(0.75, 25.0)
            val d = drives[i]
            modeProbs = immStep(states, modeProbs, r.valueMgDl.toDouble(), dtMin, d, p)
            prevTs = r.timestampEpochMillis

            while (queue.isNotEmpty() && r.timestampEpochMillis - queue.first().ts >= 18L * 60_000L) {
                queue.removeFirst()
            }
            val y = r.valueMgDl.toDouble()
            for (q in queue) {
                if (q.matched) continue
                val age = (r.timestampEpochMillis - q.ts) / 60_000.0
                if (age in 12.2..17.8) {
                    q.matched = true
                    sumAe += abs(y - q.mid15)
                    sumPb += 0.5 * (pinball(y, q.lo15, 0.10) + pinball(y, q.hi15, 0.90))
                    count++
                    if (collectMetabolic && (abs(q.fBolus) > 0.05 || abs(q.fCarb) > 0.05 || abs(q.fSport) > 0.05)) {
                        (rows as ArrayList).add(MetabolicRow(y - q.mid15, q.fBolus, q.fCarb, q.fSport))
                    }
                }
            }

            if (i >= 10 && r.timestampEpochMillis - lastQTs >= 15L * 60_000L) {
                // Schnelle analytische 15-min Moment-Approximation (3x5 min ohne Bisektion)
                val simX = Array(N_MODES) { states[it].x.copyOf() }
                val simP = Array(N_MODES) { states[it].p.copyOf() }
                var simW = modeProbs.copyOf()
                for (step in 1..3) {
                    val pi = buildTransitionMatrix(d)
                    val cBar = DoubleArray(N_MODES)
                    for (m in 0 until N_MODES) {
                        var s = 0.0
                        for (k in 0 until N_MODES) s += pi[k][m] * simW[k]
                        cBar[m] = s.coerceAtLeast(1e-9)
                    }
                    for (m in 0 until N_MODES) {
                        val uDrift = modeControlDrift(m, simX[m][0], DT_ROLLOUT, d, p)
                        simX[m] = predictX(m, simX[m], DT_ROLLOUT, uDrift, p)
                        simP[m] = predictP(m, simP[m], DT_ROLLOUT, p)
                    }
                    simW = cBar
                }
                var mean15 = 0.0
                for (m in 0 until N_MODES) mean15 += simW[m] * (simX[m][0] + simX[m][2])
                var var15 = 0.0
                for (m in 0 until N_MODES) {
                    val mm = simX[m][0] + simX[m][2]
                    val vm = simP[m][0] + 2.0 * simP[m][2] + simP[m][8] + p.rObs
                    val dm = mm - mean15
                    var15 += simW[m] * (vm + dm * dm)
                }
                val sd15 = sqrt(var15.coerceAtLeast(9.0))
                val lo15 = mean15 - 1.28155 * sd15
                val hi15 = mean15 + 1.28155 * sd15
                queue.addLast(
                    OpenQ(
                        ts = r.timestampEpochMillis,
                        mid15 = mean15,
                        lo15 = lo15,
                        hi15 = hi15,
                        fBolus = -d.bolusRatePerMin * 12.0,
                        fCarb = d.carbRateGPerMin * 12.0 + 0.65 * d.fpeRateGPerMin * 12.0,
                        fSport = -d.sportIntensity * (1.0 + 0.45 * min(2.0, d.activeIob)) * 8.0
                    )
                )
                lastQTs = r.timestampEpochMillis
            }
        }
        if (count < 10) return CandidateEval(1e6)
        val loss = 0.5 * (sumAe / count) + 0.5 * (sumPb / count)
        return CandidateEval(loss, rows)
    }

    /** Regularisierte Ridge-Loesung auf 15-min Residuen fuer (isf, carbGain, sportGain). */
    private fun fitMetabolicGains(rows: List<MetabolicRow>, prior: ImmParams): DoubleArray {
        val a = Array(3) { DoubleArray(3) }
        val b = DoubleArray(3)
        val lambda = 45.0
        for (row in rows) {
            val f = doubleArrayOf(row.fBolus, row.fCarb, row.fSport)
            for (r in 0..2) {
                b[r] += f[r] * row.resid15
                for (c in 0..2) a[r][c] += f[r] * f[c]
            }
        }
        for (d in 0..2) a[d][d] += lambda
        val delta = solve3x3(a, b) ?: return doubleArrayOf(prior.isf, prior.carbGain, prior.sportGain)
        return doubleArrayOf(
            (prior.isf + delta[0]).coerceIn(12.0, 95.0),
            (prior.carbGain + delta[1]).coerceIn(1.2, 6.5),
            (prior.sportGain + delta[2]).coerceIn(0.3, 1.8)
        )
    }

    private fun solve3x3(mat: Array<DoubleArray>, rhs: DoubleArray): DoubleArray? {
        val a = Array(3) { mat[it].copyOf() }
        val b = rhs.copyOf()
        for (p in 0..2) {
            var maxR = p
            for (r in p + 1..2) if (abs(a[r][p]) > abs(a[maxR][p])) maxR = r
            if (maxR != p) {
                val tmp = a[p]; a[p] = a[maxR]; a[maxR] = tmp
                val tb = b[p]; b[p] = b[maxR]; b[maxR] = tb
            }
            if (abs(a[p][p]) < 1e-9) return null
            for (r in p + 1..2) {
                val f = a[r][p] / a[p][p]
                for (c in p..2) a[r][c] -= f * a[p][c]
                b[r] -= f * b[p]
            }
        }
        val x = DoubleArray(3)
        for (r in 2 downTo 0) {
            var s = b[r]
            for (c in r + 1..2) s -= a[r][c] * x[c]
            x[r] = s / a[r][r]
        }
        return x
    }

    /**
     * Fuehrt einen Echtzeit-IMM-Filterlauf ueber das aktuelle Fenster aus
     * und berechnet die 5..60-Minuten-Vorhersage per Gauss-Mixtur-Quantil-Bisektion.
     */
    fun evaluate(
        recentReadings: List<GlucoseReading>,
        journal: Journal,
        watch: LiveWatchSignal? = null,
        contextEnabled: Boolean = true,
        coverage: Double = 0.80,
        extremeTail: Double = 0.025
    ): ImmForecastResult? {
        if (recentReadings.size < 3) return null
        val sorted = recentReadings.sortedBy { it.timestampEpochMillis }
        val anchor = sorted.last()
        val jUsed = if (contextEnabled) journal else Journal()
        val wUsed = if (contextEnabled) watch else null
        val curParams = params

        val firstSlope = if (sorted.size >= 2) {
            val dt = ((sorted[1].timestampEpochMillis - sorted[0].timestampEpochMillis) / 60_000.0).coerceAtLeast(0.75)
            ((sorted[1].valueMgDl - sorted[0].valueMgDl) / dt).coerceIn(-4.0, 4.0)
        } else 0.0

        val states = initialModeStates(sorted.first().valueMgDl.toDouble(), firstSlope, curParams)
        var modeProbs = doubleArrayOf(0.75, 0.10, 0.08, 0.04, 0.03)
        var prevTs = sorted.first().timestampEpochMillis

        for (i in 1 until sorted.size) {
            val r = sorted[i]
            val gapMs = r.timestampEpochMillis - prevTs
            if (gapMs < MIN_OBS_GAP_MS && i < sorted.lastIndex) continue
            val dtMin = (gapMs / 60_000.0).coerceIn(0.75, 25.0)
            if (gapMs > MAX_FILTER_GAP_MS) {
                reanchorStates(states, r.valueMgDl.toDouble(), 0.0, curParams)
                modeProbs = doubleArrayOf(0.75, 0.10, 0.08, 0.04, 0.03)
            } else {
                val drive = computeInputDrive(jUsed, wUsed, r.timestampEpochMillis)
                modeProbs = immStep(states, modeProbs, r.valueMgDl.toDouble(), dtMin, drive, curParams)
            }
            prevTs = r.timestampEpochMillis
        }

        val rollout = rolloutSteps(
            states = states,
            modeProbs = modeProbs,
            journal = jUsed,
            watch = wUsed,
            anchorTs = anchor.timestampEpochMillis,
            coverage = coverage.coerceIn(0.50, 0.95),
            extremeTail = extremeTail.coerceIn(0.005, 0.25),
            scales = aciScales,
            p = curParams
        )

        var bestIdx = 0
        var gMix = 0.0
        var vMix = 0.0
        var eMix = 0.0
        for (m in 0 until N_MODES) {
            if (modeProbs[m] > modeProbs[bestIdx]) bestIdx = m
            gMix += modeProbs[m] * states[m].x[0]
            vMix += modeProbs[m] * states[m].x[1]
            eMix += modeProbs[m] * states[m].x[2]
        }
        val dominant = ImmRegime.fromIndex(bestIdx)
        val summary = formatRegimeSummary(modeProbs)

        val sMid = List(12) { rollout.mids[it].roundToInt().coerceIn(40, 400) }
        val sLo = List(12) { minOf(rollout.los[it].roundToInt(), sMid[it]).coerceIn(40, 400) }
        val sHi = List(12) { maxOf(rollout.his[it].roundToInt(), sMid[it]).coerceIn(40, 400) }
        val sExt = ArrayList<Int>(12)
        var floorExt = anchor.valueMgDl
        for (it in 0 until 12) {
            val e = minOf(rollout.exts[it].roundToInt(), sLo[it], floorExt).coerceIn(40, 400)
            sExt.add(e)
            floorExt = e
        }

        return ImmForecastResult(
            anchorTs = anchor.timestampEpochMillis,
            anchorValue = anchor.valueMgDl,
            probs = modeProbs.toList(),
            dominant = dominant,
            stateG = gMix,
            stateV = vMix,
            stateE = eMix,
            mid5 = sMid[0], lo5 = sLo[0], hi5 = sHi[0],
            mid10 = sMid[1], lo10 = sLo[1], hi10 = sHi[1],
            mid15 = sMid[2], lo15 = sLo[2], hi15 = sHi[2],
            mid30 = sMid[5], lo30 = sLo[5], hi30 = sHi[5],
            mid60 = sMid[11], lo60 = sLo[11], hi60 = sHi[11],
            extreme5 = sExt[0],
            extreme10 = sExt[1],
            extreme15 = sExt[2],
            samples = learnedSamples.coerceAtLeast(sorted.size),
            learned = learnedSamples >= MIN_LEARNED_SAMPLES,
            regimeSummary = summary,
            stepMinutes = List(12) { (it + 1) * 5 },
            stepMid = sMid,
            stepLo = sLo,
            stepHi = sHi,
            stepExtreme = sExt
        )
    }

    private fun formatRegimeSummary(probs: DoubleArray): String {
        val ranked = (0 until N_MODES)
            .map { ImmRegime.fromIndex(it) to (probs[it] * 100.0).roundToInt() }
            .sortedByDescending { it.second }
        val top1 = ranked[0]
        val top2 = ranked[1]
        return if (top2.second >= 20 && top1.second < 75) {
            "Zustand: ${top1.first.shortLabel} ${top1.second}% · ${top2.first.shortLabel} ${top2.second}%"
        } else {
            "Zustand: ${top1.first.shortLabel} (${top1.second}%)"
        }
    }

    private fun initialModeStates(g0: Double, v0: Double, p: ImmParams): Array<ModeFilterState> =
        Array(N_MODES) {
            ModeFilterState(
                x = doubleArrayOf(g0, v0, 0.0),
                p = doubleArrayOf(
                    25.0, 0.0, 0.0,
                    0.0, 0.6, 0.0,
                    0.0, 0.0, p.sigE * p.sigE
                )
            )
        }

    private fun reanchorStates(states: Array<ModeFilterState>, g0: Double, v0: Double, p: ImmParams) {
        for (m in 0 until N_MODES) {
            states[m].x[0] = g0
            states[m].x[1] = v0
            states[m].x[2] = 0.0
            states[m].p[0] = 25.0; states[m].p[1] = 0.0; states[m].p[2] = 0.0
            states[m].p[3] = 0.0; states[m].p[4] = 0.6; states[m].p[5] = 0.0
            states[m].p[6] = 0.0; states[m].p[7] = 0.0; states[m].p[8] = p.sigE * p.sigE
        }
    }

    /**
     * Berechnet aktuelle Eingangs-Triebkraefte (Bolus, KH, FPE, Sport/Puls, Schlaf) zum Zeitpunkt t.
     */
    private fun computeInputDrive(journal: Journal, watch: LiveWatchSignal?, atMillis: Long): InputDrive {
        val curve = journal.therapy.bolusCurve()
        val bolusWinMs = journal.therapy.bolusDurationMin.toLong() * 60_000L
        var bolusRate = 0.0
        var activeIob = 0.0
        for (d in journal.doses) {
            if (d.kind != InsulinKind.BOLUS) continue
            val ageMs = atMillis - d.time
            if (ageMs < 0L || ageMs > bolusWinMs) continue
            val tMin = ageMs / 60_000.0
            bolusRate += d.units * curve.activity(tMin) / 60.0 // IE / min
            activeIob += d.units * curve.remaining(tMin)
        }

        // Gamma-Resorptionskernel fuer schnelle/normale KH (peak ~38 min, Dauer ~4h) und FPE (peak ~140 min, Dauer ~7h)
        var carbRate = 0.0
        var fpeRate = 0.0
        var activeCarbs = 0.0
        for (m in journal.meals) {
            val ageMs = atMillis - m.time
            if (ageMs < 0L || ageMs > 7L * 3_600_000L) continue
            val tMin = ageMs / 60_000.0
            if (m.carbs > 0.5 && tMin <= 240.0) {
                val tauC = 38.0
                val kernel = (tMin / (tauC * tauC)) * exp(-tMin / tauC)
                carbRate += m.carbs * kernel
                val remFrac = (1.0 + tMin / tauC) * exp(-tMin / tauC)
                activeCarbs += m.carbs * remFrac
            }
            val fpeVal = m.fpe ?: 0.0
            if (fpeVal > 0.2 && tMin >= 30.0) {
                val tF = tMin - 30.0
                val tauF = 110.0
                val fKernel = (tF / (tauF * tauF)) * exp(-tF / tauF)
                fpeRate += (fpeVal * 10.0) * 0.45 * fKernel
            }
        }

        // Aktivitaet & Live-Puls von Uhr / Tagebuch
        var sportIntensity = 0.0
        var anaerobicImpulse = 0.0
        var isSleep = false
        for (a in journal.activities) {
            val end = if (a.ongoing) maxOf(a.lastAt, a.start + 60L * 60_000L) else a.end
            if (atMillis in a.start..(end + 45L * 60_000L)) {
                if (ActivityTracker.isSleep(a)) {
                    if (a.ongoing || atMillis <= end) isSleep = true
                } else {
                    val decay = if (a.ongoing || atMillis <= end) 1.0 else exp(-(atMillis - end) / (30.0 * 60_000.0))
                    val baseW = when {
                        a.type == ActivityTracker.TYPE_WALK -> 0.45
                        a.type == ActivityTracker.TYPE_EFFORT -> 0.85
                        else -> 1.0
                    }
                    sportIntensity = max(sportIntensity, baseW * decay)
                    val sinceStartMin = (atMillis - a.start) / 60_000.0
                    if (sinceStartMin in 0.0..20.0 && baseW >= 0.8) {
                        anaerobicImpulse = max(anaerobicImpulse, 0.35 * exp(-sinceStartMin / 10.0))
                    }
                }
            }
        }
        if (watch != null && atMillis - watch.receivedAt in 0L..12L * 60_000L) {
            val hr = watch.hr
            val st = watch.state?.lowercase() ?: ""
            if (hr != null && hr >= ActivityTracker.EFFORT_HR_ON) {
                val hrScale = ((hr - 105) / 50.0).coerceIn(0.4, 1.3)
                sportIntensity = max(sportIntensity, hrScale)
            } else if (st.contains("walk") || st.contains("gehen")) {
                sportIntensity = max(sportIntensity, 0.45)
            } else if (st.contains("train") || st.contains("sport") || st.contains("run") || st.contains("rad")) {
                sportIntensity = max(sportIntensity, 0.95)
            } else if (st.contains("sleep") || st.contains("schlaf")) {
                isSleep = true
            }
        }

        return InputDrive(
            bolusRatePerMin = bolusRate,
            carbRateGPerMin = carbRate,
            fpeRateGPerMin = fpeRate,
            sportIntensity = sportIntensity,
            anaerobicImpulse = anaerobicImpulse,
            isSleep = isSleep,
            activeIob = activeIob,
            activeCarbs = activeCarbs
        )
    }

    /**
     * Erzeugt die input-getriebene Uebergangsmatrix Pi(u_t) zwischen den 5 Regimes.
     */
    private fun buildTransitionMatrix(drive: InputDrive): Array<DoubleArray> {
        val mealBoost = (drive.carbRateGPerMin * 1.8 + drive.fpeRateGPerMin * 0.9).coerceIn(0.0, 0.45)
        val insBoost = (drive.bolusRatePerMin * 4.5 + drive.activeIob * 0.03).coerceIn(0.0, 0.45)
        val sportBoost = (drive.sportIntensity * 0.38).coerceIn(0.0, 0.48)
        val sleepDamp = if (drive.isSleep) 0.55 else 1.0

        val baseSelf = doubleArrayOf(0.84, 0.78, 0.80, 0.80, 0.30)
        val pi = Array(N_MODES) { i ->
            val row = DoubleArray(N_MODES)
            val restAttr = (0.12 + if (drive.isSleep) 0.14 else 0.0)
            val mealAttr = (0.04 + mealBoost) * sleepDamp
            val insAttr = (0.04 + insBoost)
            val sportAttr = (0.02 + sportBoost) * sleepDamp
            val artAttr = 0.025

            row[0] = restAttr
            row[1] = mealAttr
            row[2] = insAttr
            row[3] = sportAttr
            row[4] = artAttr
            row[i] = max(row[i], baseSelf[i])

            val sum = row.sum()
            for (j in 0 until N_MODES) row[j] /= sum
            row
        }
        return pi
    }

    /**
     * Berechnet den physikalischen Drift-Impuls u_m fuer Zeitschritt dtMin je Regime m.
     */
    private fun modeControlDrift(m: Int, gCurr: Double, dtMin: Double, drive: InputDrive, p: ImmParams): Double {
        val mealSlope = p.carbGain * (drive.carbRateGPerMin + 0.65 * drive.fpeRateGPerMin)
        val insSlope = -p.isf * drive.bolusRatePerMin * (1.0 + 0.35 * drive.sportIntensity)
        val sportSlope = -p.sportGain * drive.sportIntensity * (1.0 + 0.45 * min(2.0, drive.activeIob)) +
            0.65 * drive.anaerobicImpulse
        val restRestore = -0.008 * (gCurr - p.gEq)

        val targetSlope = when (m) {
            0 -> restRestore + 0.25 * mealSlope + 0.25 * insSlope
            1 -> mealSlope + 0.30 * insSlope + 0.10 * restRestore
            2 -> insSlope + 0.25 * mealSlope + 0.15 * sportSlope
            3 -> sportSlope + 0.60 * insSlope + 0.15 * mealSlope
            4 -> 0.0
            else -> 0.0
        }
        val tauV = (BASE_TAU_V[m] * p.tauScale).coerceIn(3.5, 28.0)
        val rho = exp(-dtMin / tauV)
        return targetSlope * (1.0 - rho)
    }

    /**
     * Ein kompletter IMM-Schritt: Mixing -> Kalman Predict je Regime -> Kalman Update -> Modus-Update.
     */
    private fun immStep(
        states: Array<ModeFilterState>,
        modeProbs: DoubleArray,
        obsMgDl: Double,
        dtMin: Double,
        drive: InputDrive,
        par: ImmParams
    ): DoubleArray {
        val pi = buildTransitionMatrix(drive)

        val cBar = DoubleArray(N_MODES)
        for (j in 0 until N_MODES) {
            var s = 0.0
            for (i in 0 until N_MODES) s += pi[i][j] * modeProbs[i]
            cBar[j] = s.coerceAtLeast(1e-9)
        }

        val mixedX = Array(N_MODES) { DoubleArray(3) }
        val mixedP = Array(N_MODES) { DoubleArray(9) }
        for (j in 0 until N_MODES) {
            val invC = 1.0 / cBar[j]
            for (i in 0 until N_MODES) {
                val w = pi[i][j] * modeProbs[i] * invC
                val xi = states[i].x
                mixedX[j][0] += w * xi[0]
                mixedX[j][1] += w * xi[1]
                mixedX[j][2] += w * xi[2]
            }
            for (i in 0 until N_MODES) {
                val w = pi[i][j] * modeProbs[i] * invC
                val xi = states[i].x
                val piMat = states[i].p
                val d0 = xi[0] - mixedX[j][0]
                val d1 = xi[1] - mixedX[j][1]
                val d2 = xi[2] - mixedX[j][2]
                val mp = mixedP[j]
                mp[0] += w * (piMat[0] + d0 * d0)
                mp[1] += w * (piMat[1] + d0 * d1)
                mp[2] += w * (piMat[2] + d0 * d2)
                mp[3] += w * (piMat[3] + d1 * d0)
                mp[4] += w * (piMat[4] + d1 * d1)
                mp[5] += w * (piMat[5] + d1 * d2)
                mp[6] += w * (piMat[6] + d2 * d0)
                mp[7] += w * (piMat[7] + d2 * d1)
                mp[8] += w * (piMat[8] + d2 * d2)
            }
        }

        val logLik = DoubleArray(N_MODES)
        var maxLogL = Double.NEGATIVE_INFINITY
        for (m in 0 until N_MODES) {
            val x = mixedX[m]
            val p = mixedP[m]
            val uDrift = modeControlDrift(m, x[0], dtMin, drive, par)
            val xp = predictX(m, x, dtMin, uDrift, par)
            val pp = predictP(m, p, dtMin, par)

            val yHat = xp[0] + xp[2]
            val innov = obsMgDl - yHat
            val rEff = if (m == 4) par.rObs + Q_G_ARTIFACT else par.rObs
            val sVar = (pp[0] + 2.0 * pp[2] + pp[8] + rEff).coerceAtLeast(1.0)

            val ph0 = pp[0] + pp[2]
            val ph1 = pp[3] + pp[5]
            val ph2 = pp[6] + pp[8]
            val k0 = ph0 / sVar
            val k1 = ph1 / sVar
            val k2 = ph2 / sVar

            states[m].x[0] = (xp[0] + k0 * innov).coerceIn(35.0, 450.0)
            states[m].x[1] = (xp[1] + k1 * innov).coerceIn(-6.0, 6.0)
            states[m].x[2] = (xp[2] + k2 * innov).coerceIn(-45.0, 45.0)

            val pn = states[m].p
            pn[0] = max(0.3, pp[0] - k0 * ph0)
            pn[1] = pp[1] - k0 * ph1
            pn[2] = pp[2] - k0 * ph2
            pn[3] = pp[3] - k1 * ph0
            pn[4] = max(0.002, pp[4] - k1 * ph1)
            pn[5] = pp[5] - k1 * ph2
            pn[6] = pp[6] - k2 * ph0
            pn[7] = pp[7] - k2 * ph1
            pn[8] = max(0.2, pp[8] - k2 * ph2)

            val ll = -0.5 * (ln(2.0 * PI * sVar) + (innov * innov) / sVar)
            logLik[m] = ll
            if (ll > maxLogL) maxLogL = ll
        }

        val newProbs = DoubleArray(N_MODES)
        var sumW = 0.0
        for (m in 0 until N_MODES) {
            val w = cBar[m] * exp((logLik[m] - maxLogL).coerceAtLeast(-50.0))
            newProbs[m] = w
            sumW += w
        }
        if (sumW <= 1e-12) return doubleArrayOf(0.70, 0.10, 0.10, 0.05, 0.05)
        for (m in 0 until N_MODES) newProbs[m] = (newProbs[m] / sumW).coerceAtLeast(1e-4)
        val norm = newProbs.sum()
        for (m in 0 until N_MODES) newProbs[m] /= norm
        return newProbs
    }

    private fun predictX(m: Int, x: DoubleArray, dtMin: Double, uDrift: Double, p: ImmParams): DoubleArray {
        val tauV = (BASE_TAU_V[m] * p.tauScale).coerceIn(3.5, 28.0)
        val rhoV = exp(-dtMin / tauV)
        val phiV = tauV * (1.0 - rhoV)
        val rhoE = exp(-dtMin / p.tauE)
        return doubleArrayOf(
            x[0] + phiV * x[1],
            rhoV * x[1] + uDrift,
            rhoE * x[2]
        )
    }

    private fun predictP(m: Int, pMat: DoubleArray, dtMin: Double, p: ImmParams): DoubleArray {
        val tauV = (BASE_TAU_V[m] * p.tauScale).coerceIn(3.5, 28.0)
        val rhoV = exp(-dtMin / tauV)
        val phiV = tauV * (1.0 - rhoV)
        val rhoE = exp(-dtMin / p.tauE)

        val fp0 = pMat[0] + phiV * pMat[3]; val fp1 = pMat[1] + phiV * pMat[4]; val fp2 = pMat[2] + phiV * pMat[5]
        val fp3 = rhoV * pMat[3];           val fp4 = rhoV * pMat[4];           val fp5 = rhoV * pMat[5]
        val fp6 = rhoE * pMat[6];           val fp7 = rhoE * pMat[7];           val fp8 = rhoE * pMat[8]

        // Abtastraten-invariantes kontinuierliches Ornstein-Uhlenbeck-Prozessrauschen
        val qVRate = BASE_Q_V[m] * p.dynScale
        val qVStep = qVRate * (tauV * 0.5) * (1.0 - rhoV * rhoV)
        val qGStep = (0.18 * dtMin) + (qVRate * dtMin * dtMin * dtMin / 12.0)
        val qE = p.sigE * p.sigE * (1.0 - rhoE * rhoE)

        return doubleArrayOf(
            fp0 + phiV * fp1 + qGStep, fp1 * rhoV,          fp2 * rhoE,
            fp3 + phiV * fp4,          fp4 * rhoV + qVStep, fp5 * rhoE,
            fp6 + phiV * fp7,          fp7 * rhoV,          fp8 * rhoE + qE
        )
    }

    private data class StepRollout(
        val mids: DoubleArray,
        val los: DoubleArray,
        val his: DoubleArray,
        val exts: DoubleArray
    )

    private fun aciScaleForMinutes(scales: DoubleArray, minutes: Double): Double {
        val xs = doubleArrayOf(5.0, 10.0, 15.0, 30.0, 60.0)
        if (minutes <= xs[0]) return scales[0]
        if (minutes >= xs[4]) return scales[4]
        for (i in 0..3) {
            if (minutes <= xs[i + 1]) {
                val frac = (minutes - xs[i]) / (xs[i + 1] - xs[i])
                return scales[i] + frac * (scales[i + 1] - scales[i])
            }
        }
        return scales[2]
    }

    private fun rolloutSteps(
        states: Array<ModeFilterState>,
        modeProbs: DoubleArray,
        journal: Journal,
        watch: LiveWatchSignal?,
        anchorTs: Long,
        coverage: Double,
        extremeTail: Double,
        scales: DoubleArray,
        p: ImmParams
    ): StepRollout {
        val simStates = Array(N_MODES) { m ->
            ModeFilterState(states[m].x.copyOf(), states[m].p.copyOf())
        }
        var simProbs = modeProbs.copyOf()

        val loQ = (1.0 - coverage) / 2.0
        val hiQ = 1.0 - loQ

        val mids = DoubleArray(12)
        val los = DoubleArray(12)
        val his = DoubleArray(12)
        val exts = DoubleArray(12)

        for (step in 1..12) {
            val futureTs = anchorTs + step * 5L * 60_000L
            val drive = computeInputDrive(journal, watch, futureTs)
            val pi = buildTransitionMatrix(drive)

            val cBar = DoubleArray(N_MODES)
            for (j in 0 until N_MODES) {
                var s = 0.0
                for (i in 0 until N_MODES) s += pi[i][j] * simProbs[i]
                cBar[j] = s.coerceAtLeast(1e-9)
            }
            val nextStates = Array(N_MODES) { DoubleArray(3) }
            val nextCovs = Array(N_MODES) { DoubleArray(9) }

            for (j in 0 until N_MODES) {
                val invC = 1.0 / cBar[j]
                val mx = DoubleArray(3)
                for (i in 0 until N_MODES) {
                    val w = pi[i][j] * simProbs[i] * invC
                    mx[0] += w * simStates[i].x[0]
                    mx[1] += w * simStates[i].x[1]
                    mx[2] += w * simStates[i].x[2]
                }
                val mp = DoubleArray(9)
                for (i in 0 until N_MODES) {
                    val w = pi[i][j] * simProbs[i] * invC
                    val xi = simStates[i].x
                    val pm = simStates[i].p
                    val d0 = xi[0] - mx[0]
                    val d1 = xi[1] - mx[1]
                    val d2 = xi[2] - mx[2]
                    mp[0] += w * (pm[0] + d0 * d0); mp[1] += w * (pm[1] + d0 * d1); mp[2] += w * (pm[2] + d0 * d2)
                    mp[3] += w * (pm[3] + d1 * d0); mp[4] += w * (pm[4] + d1 * d1); mp[5] += w * (pm[5] + d1 * d2)
                    mp[6] += w * (pm[6] + d2 * d0); mp[7] += w * (pm[7] + d2 * d1); mp[8] += w * (pm[8] + d2 * d2)
                }
                val uDrift = modeControlDrift(j, mx[0], DT_ROLLOUT, drive, p)
                nextStates[j] = predictX(j, mx, DT_ROLLOUT, uDrift, p)
                nextCovs[j] = predictP(j, mp, DT_ROLLOUT, p)
            }

            for (j in 0 until N_MODES) {
                simStates[j].x[0] = nextStates[j][0].coerceIn(35.0, 450.0)
                simStates[j].x[1] = nextStates[j][1].coerceIn(-6.0, 6.0)
                simStates[j].x[2] = nextStates[j][2].coerceIn(-45.0, 45.0)
                nextCovs[j].copyInto(simStates[j].p)
            }
            simProbs = cBar

            val stepScale = aciScaleForMinutes(scales, step * 5.0)
            val comps = (0 until N_MODES).map { m ->
                val mean = simStates[m].x[0] + simStates[m].x[2]
                val rawVar = (simStates[m].p[0] + 2.0 * simStates[m].p[2] + simStates[m].p[8] + p.rObs)
                GaussianComponent(
                    weight = simProbs[m],
                    mean = mean,
                    variance = (rawVar * stepScale * stepScale).coerceAtLeast(6.0)
                )
            }
            val idx = step - 1
            mids[idx] = mixtureQuantile(comps, 0.5)
            los[idx] = mixtureQuantile(comps, loQ)
            his[idx] = mixtureQuantile(comps, hiQ)
            exts[idx] = mixtureQuantile(comps, extremeTail)
        }

        return StepRollout(mids, los, his, exts)
    }

    /**
     * Quantil-Inversion fuer eine Gauss-Mixtur mittels 14-Schritt-Bisektion.
     */
    private fun mixtureQuantile(components: List<GaussianComponent>, q: Double): Double {
        var loBound = Double.POSITIVE_INFINITY
        var hiBound = Double.NEGATIVE_INFINITY
        for (c in components) {
            val sd = sqrt(c.variance)
            loBound = min(loBound, c.mean - 4.2 * sd)
            hiBound = max(hiBound, c.mean + 4.2 * sd)
        }
        var lo = loBound.coerceAtLeast(25.0)
        var hi = hiBound.coerceAtMost(500.0)
        if (hi <= lo) return lo

        repeat(14) {
            val mid = 0.5 * (lo + hi)
            var cdf = 0.0
            for (c in components) {
                val z = (mid - c.mean) / sqrt(c.variance)
                cdf += c.weight * normalCdf(z)
            }
            if (cdf < q) lo = mid else hi = mid
        }
        return 0.5 * (lo + hi)
    }

    private fun normalCdf(z: Double): Double = 0.5 * (1.0 + erfApprox(z * INV_SQRT_2))

    /** Abramowitz & Stegun 7.1.26 Fehlerfunktions-Approximation (max. Fehler < 1.5e-7). */
    private fun erfApprox(x: Double): Double {
        val sign = if (x < 0.0) -1.0 else 1.0
        val ax = abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t
        return sign * (1.0 - poly * exp(-ax * ax))
    }

    private fun pinball(y: Double, qHat: Double, tau: Double): Double {
        val diff = y - qHat
        return if (diff >= 0.0) tau * diff else (tau - 1.0) * diff
    }
}
