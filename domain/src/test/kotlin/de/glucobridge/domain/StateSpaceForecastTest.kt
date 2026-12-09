package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.math.sin

class StateSpaceForecastTest {
    private val min = 60_000L
    private val t0 = 1_700_000_000_000L

    @Test
    fun imm_detects_meal_rise_and_bolus_sport_regimes() {
        val imm = ImmForecastEngine()

        // Szenario 1: Mahlzeit vor 25 Min + deutlicher Anstieg
        val mealStart = t0
        val mealReadings = List(13) { i ->
            val v = if (i < 7) 115 else 115 + (i - 6) * 8 // zuletzt ~163 und steigend
            GlucoseReading(v, if (i < 7) Trend.STABLE else Trend.RISING, mealStart + i * 5 * min)
        }
        val mealNow = mealReadings.last().timestampEpochMillis
        val mealJournal = Journal(
            meals = listOf(Meal("m1", mealNow - 25 * min, listOf(MealItem.plainCarbs(65.0))))
        )
        val mealRes = imm.evaluate(mealReadings, mealJournal, contextEnabled = true)!!
        assertTrue(
            "Bei KH-Resorption + Anstieg sollte ABSORPTION hoch sein (${mealRes.probs})",
            mealRes.probs[ImmRegime.ABSORPTION.index] > 0.25
        )
        assertTrue("15-min-Mittelwert bei Mahlzeit steigt (${mealRes.mid15})", mealRes.mid15 > mealRes.anchorValue)

        // Szenario 2: Aktiver Bolus + Sport + fallende Tendenz
        val sportReadings = List(13) { i ->
            val v = if (i < 7) 145 else 145 - (i - 6) * 6 // zuletzt ~109 und fallend
            GlucoseReading(v, if (i < 7) Trend.STABLE else Trend.FALLING, mealStart + i * 5 * min)
        }
        val sportNow = sportReadings.last().timestampEpochMillis
        val sportJournal = Journal(
            doses = listOf(InsulinDose("b1", sportNow - 30 * min, 5.0, InsulinKind.BOLUS)),
            activities = listOf(
                ActivityEvent(
                    "a1", sportNow - 20 * min, 0L, "Laufen",
                    avgHr = 148, maxHr = 160, samples = 5, hrAt = sportNow, lastAt = sportNow
                )
            )
        )
        val watch = LiveWatchSignal("EXERCISE", "RUNNING", 150, sportNow, sportNow)
        val sportRes = imm.evaluate(sportReadings, sportJournal, watch = watch, contextEnabled = true)!!
        val dropRegimes = sportRes.probs[ImmRegime.INSULIN_ACTIVE.index] + sportRes.probs[ImmRegime.EXERCISE_DROP.index]
        assertTrue(
            "Insulin+Sport Regime muessen dominieren (sum=$dropRegimes, probs=${sportRes.probs})",
            dropRegimes > 0.50
        )
        assertTrue(
            "Sport+Bolus senkt 30-min-Ausblick (${sportRes.mid30} vs anchor ${sportRes.anchorValue})",
            sportRes.mid30 < sportRes.anchorValue
        )
    }

    @Test
    fun imm_artifact_mode_absorbs_single_tick_spike() {
        val imm = ImmForecastEngine()
        val stable = (0..11).map { i ->
            GlucoseReading(120, Trend.STABLE, t0 + i * 5 * min)
        }
        val spike = stable + GlucoseReading(175, Trend.RISING_QUICK, t0 + 12 * 5 * min)

        val resBase = imm.evaluate(stable + GlucoseReading(120, Trend.STABLE, t0 + 12 * 5 * min), Journal())!!
        val resSpike = imm.evaluate(spike, Journal())!!

        assertTrue(
            "Einzel-Ausreisser erhoeht Artefakt-Wahrscheinlichkeit (${resSpike.probs[ImmRegime.ARTIFACT_NOISE.index]} vs ${resBase.probs[ImmRegime.ARTIFACT_NOISE.index]})",
            resSpike.probs[ImmRegime.ARTIFACT_NOISE.index] > resBase.probs[ImmRegime.ARTIFACT_NOISE.index] * 2.0
        )
        assertTrue(
            "Latenter Glukosezustand bleibt deutlich unter Ausreisser (stateG=${resSpike.stateG})",
            resSpike.stateG < 135.0
        )
        assertTrue(
            "15-min-Vorhersage verfolgt den Einzel-Ausreisser nicht stark nach oben (mid15=${resSpike.mid15})",
            resSpike.mid15 < 140
        )
    }

    @Test
    fun imm_offline_fit_and_aci_self_check() {
        val imm = ImmForecastEngine()
        val steps = 5 * 288 // 5 Tage im 5-Minuten-Takt
        val readings = List(steps) { i ->
            val g = (125.0 + 30.0 * sin(i * 0.14)).roundToInt().coerceIn(60, 250)
            GlucoseReading(g, Trend.STABLE, t0 + i * 5 * min)
        }
        imm.fit(readings, Journal(), coverage = 0.80, selfCheckSinceMillis = t0)
        assertTrue(imm.isLearned)
        assertEquals(steps, imm.sampleCount)

        val check = imm.selfCheckDetails(0.80, t0)
        assertNotNull(check)
        assertTrue("Ausgewertete Punkte >= 100 (war ${check!!.evaluated})", check.evaluated >= 100)
        assertTrue("15-min MAE sinnvoll (< 20 mg/dL, war ${check.mae15})", check.mae15 < 20.0)
        assertTrue("Abdeckung realistisch (> 0.45, war ${check.coverageActual})", check.coverageActual > 0.45)
    }

    @Test
    fun trend_engine_supports_imm_and_ensemble_algorithms() {
        val engine = TrendEngine()
        val steps = 3 * 288
        val all = List(steps) { i ->
            val g = (130.0 + 25.0 * sin(i * 0.12)).roundToInt().coerceIn(70, 220)
            GlucoseReading(g, Trend.STABLE, t0 + i * 5 * min)
        }
        val journal = Journal(
            meals = listOf(Meal("m", t0 + (steps - 8) * 5 * min, listOf(MealItem.plainCarbs(40.0))))
        )
        engine.rebuild(all, all.last().timestampEpochMillis, journal)

        val recent = all.subList(steps - 20, steps - 1)
        val current = all.last()

        val fcHybrid = engine.evaluate(
            recent, current, Settings(forecastAlgorithm = ForecastAlgorithm.HYBRID), journal
        )!!.forecast!!
        val fcImm = engine.evaluate(
            recent, current, Settings(forecastAlgorithm = ForecastAlgorithm.IMM_SLDS), journal
        )!!.forecast!!
        val fcEnsemble = engine.evaluate(
            recent, current, Settings(forecastAlgorithm = ForecastAlgorithm.ENSEMBLE), journal
        )!!.forecast!!

        assertNotNull(fcHybrid.mid60)
        assertNull(fcHybrid.regimeSummary)

        for (fc in listOf(fcImm, fcEnsemble)) {
            assertNotNull(fc.mid30)
            assertNotNull(fc.mid60)
            assertNotNull(fc.regimeSummary)
            assertTrue(fc.regimeSummary!!.isNotBlank())
            for (h in 0..2) {
                assertTrue(fc.lo[h] <= fc.mid[h])
                assertTrue(fc.mid[h] <= fc.hi[h])
            }
        }
        assertNotNull(engine.selfCheck(80, t0, ForecastAlgorithm.IMM_SLDS))
        assertNotNull(engine.selfCheck(80, t0, ForecastAlgorithm.ENSEMBLE))
    }

    @Test
    fun imm_auto_fitting_adapts_sensor_noise_and_supports_variable_horizons() {
        val immClean = ImmForecastEngine()
        val immNoisy = ImmForecastEngine()
        val n = 600 // 10 Stunden im 1-Minuten-Takt
        val clean = List(n) { i ->
            val g = (120.0 + 25.0 * sin(i * 0.04)).roundToInt().coerceIn(70, 200)
            GlucoseReading(g, Trend.STABLE, t0 + i * min)
        }
        val noisy = List(n) { i ->
            val jitter = if (i % 2 == 0) 6 else -6
            val g = (120.0 + 25.0 * sin(i * 0.04) + jitter).roundToInt().coerceIn(60, 210)
            GlucoseReading(g, Trend.STABLE, t0 + i * min)
        }

        immClean.fit(clean, Journal(), coverage = 0.80, selfCheckSinceMillis = t0)
        immNoisy.fit(noisy, Journal(), coverage = 0.80, selfCheckSinceMillis = t0)

        assertNotNull(immClean.autoFitSummary)
        assertNotNull(immNoisy.autoFitSummary)
        assertTrue(
            "Rauscharmes Signal lernt kleineres rObs (${immClean.learnedRObs} vs ${immNoisy.learnedRObs})",
            immClean.learnedRObs < immNoisy.learnedRObs
        )

        val engine = TrendEngine()
        val all = List(4 * 288) { i ->
            val g = (135.0 + 28.0 * sin(i * 0.11)).roundToInt().coerceIn(70, 220)
            GlucoseReading(g, Trend.STABLE, t0 + i * 5 * min)
        }
        engine.rebuild(all, all.last().timestampEpochMillis, Journal())
        assertNotNull(engine.autoFitNote(ForecastAlgorithm.IMM_SLDS))
        assertNotNull(engine.autoFitNote(ForecastAlgorithm.ENSEMBLE))

        val recent = all.subList(all.size - 20, all.size - 1)
        val current = all.last()

        val expectedSteps = mapOf(
            15 to listOf(5, 10, 15),
            30 to listOf(5, 10, 15, 20, 25, 30),
            60 to listOf(5, 10, 15, 20, 30, 45, 60)
        )
        for (algo in ForecastAlgorithm.entries) {
            for ((horizon, steps) in expectedSteps) {
                val fc = engine.evaluate(
                    recent,
                    current,
                    Settings(forecastAlgorithm = algo, forecastHorizonMinutes = horizon),
                    Journal()
                )!!.forecast!!
                assertEquals(horizon, fc.horizonMinutes)
                assertEquals(steps, fc.stepMinutes)
                assertEquals(3, fc.mid.size)
                assertEquals(steps.size, fc.stepMid.size)
                for (k in steps.indices) {
                    assertTrue(fc.stepLo[k] <= fc.stepMid[k])
                    assertTrue(fc.stepMid[k] <= fc.stepHi[k])
                }
            }
        }
    }
}
