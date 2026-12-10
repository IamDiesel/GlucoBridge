package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BolusTimingTest {

    @Test
    fun codec_roundtrips_planned_bolus_and_template_timing_defaults() {
        val sea = PlannedBolus(
            id = "p1",
            mealId = "m1",
            mealTitle = "Porridge",
            kind = PlannedBolusKind.SEA_EAT,
            plannedTime = 1_700_000_900_000L,
            units = 0.0,
            partIndex = 1,
            partTotal = 1,
            createdAt = 1_700_000_000_000L,
            status = PlannedBolusStatus.PENDING,
            penStep = 0.5
        )
        val split = PlannedBolus(
            id = "p2",
            mealId = "m2",
            mealTitle = "Pizza Margherita",
            kind = PlannedBolusKind.SPLIT_BOLUS,
            plannedTime = 1_700_007_200_000L,
            units = 3.5,
            partIndex = 2,
            partTotal = 3,
            createdAt = 1_700_000_000_000L,
            status = PlannedBolusStatus.TAKEN,
            takenDoseId = "d2",
            penStep = 0.5
        )
        val parsedSea = JournalCodec.parsePlanned(JournalCodec.plannedLine(sea))
        val parsedSplit = JournalCodec.parsePlanned(JournalCodec.plannedLine(split))
        assertEquals(sea, parsedSea)
        assertEquals(split, parsedSplit)

        val tpl = MealTemplate(
            id = "t1",
            name = "Pizza",
            items = listOf(MealItem("Pizza", 300.0, 28.0)),
            defaultSeaMin = 10,
            defaultSplitSpec = "60:0,40:120"
        )
        val parsedTpl = JournalCodec.parseTemplate(JournalCodec.templateLine(tpl))
        assertEquals(tpl, parsedTpl)

        // Abwaertskompatibilitaet fuer aeltere 12-Felder-Vorlagen ohne SEA/Split-Vorgabe
        val legacyLine = "t0\tToast\tToast\u001F50.0\u001F48.0\u001F\t3\t1700000000000\tMORNING\t1\t\t\t\t\t"
        val legacy = JournalCodec.parseTemplate(legacyLine)!!
        assertNull(legacy.defaultSeaMin)
        assertEquals("", legacy.defaultSplitSpec)
    }

    @Test
    fun split_units_rounds_cleanly_for_2_and_3_parts() {
        assertEquals(listOf(5.0, 3.0), BolusSplitSpec.splitUnits(8.0, listOf(60, 40), penStep = 1.0))
        assertEquals(listOf(4.0, 2.5, 1.5), BolusSplitSpec.splitUnits(8.0, listOf(50, 30, 20), penStep = 0.5))
        assertEquals("50/30/20 (+1,5 h, +3 h)", BolusSplitSpec.humanLabel(BolusSplitSpec.parse("50:0,30:90,20:180")))
    }

    @Test
    fun safety_evaluator_detects_missing_stale_unplausible_low_and_falling() {
        val now = 1_700_000_000_000L

        // Fehlender Wert
        val noData = BolusSafetyEvaluator.evaluate(null, lowTarget = 70, now = now)
        assertTrue(noData.hasWarning && noData.isCritical)
        assertTrue(SafetyReason.NO_READING in noData.reasons)

        // Veraltet (> 5 min)
        val staleContent = GlucoseState.Content(
            reading = GlucoseReading(145, Trend.STABLE, now - 8 * 60_000L)
        )
        val stale = BolusSafetyEvaluator.evaluate(staleContent, lowTarget = 70, now = now)
        assertTrue(stale.hasWarning && stale.isCritical)
        assertTrue(SafetyReason.STALE in stale.reasons)

        // Sensor-Luecke + Einbruch + Unplausibel
        val buggySensor = GlucoseState.Content(
            reading = GlucoseReading(32, Trend.FALLING_QUICK, now - 60_000L),
            sensor = SensorInfo(
                gap = SensorGap(now - 6 * 60_000L, now, serverReachable = true),
                suddenDrop = 28,
                bridgedDip = GlucoseReading(45, Trend.FALLING, now - 120_000L)
            )
        )
        val buggy = BolusSafetyEvaluator.evaluate(buggySensor, lowTarget = 70, now = now)
        assertTrue(SafetyReason.SENSOR_GAP in buggy.reasons)
        assertTrue(SafetyReason.SUDDEN_DROP in buggy.reasons)
        assertTrue(SafetyReason.BRIDGED_DIP in buggy.reasons)
        assertTrue(SafetyReason.OUT_OF_RANGE in buggy.reasons)
        assertTrue(SafetyReason.LOW in buggy.reasons)
        assertTrue(SafetyReason.FALLING in buggy.reasons)

        // Sauberer Normalfall -> keine Warnung
        val clean = GlucoseState.Content(
            reading = GlucoseReading(152, Trend.STABLE, now - 90_000L)
        )
        val ok = BolusSafetyEvaluator.evaluate(clean, lowTarget = 70, now = now)
        assertFalse(ok.hasWarning)
    }

    @Test
    fun timing_evaluator_classifies_all_patterns_and_disturbed() {
        val now = 1_700_050_000_000L
        val mealTime = now - 6 * 3_600_000L

        fun eval(curveAt: (Int) -> Int, doses: List<InsulinDose>, activities: List<ActivityEvent> = emptyList()): TimingAssessment {
            val times = LongArray(79) { i -> mealTime + (-30 + i * 5) * 60_000L }
            val values = IntArray(79) { i -> curveAt(-30 + i * 5) }
            val meal = Meal("m1", mealTime, listOf(MealItem("Test", 100.0, 50.0)), name = "Test")
            val j = Journal(meals = listOf(meal), doses = doses, activities = activities)
            val rep = MealDetailAnalytics.analyze(meal, j, times, values, lowTarget = 70, highTarget = 180, now = now)
            return BolusTimingEvaluator.evaluate(rep, lowTarget = 70, highTarget = 180)
        }

        val stdDose = listOf(InsulinDose("d1", mealTime - 15 * 60_000L, 5.0, InsulinKind.BOLUS, "m1"))

        // 1. Ziel getroffen
        val onTarget = eval(curveAt = { m -> if (m in 15..120) 135 else 110 }, doses = stdDose)
        assertEquals(TimingVerdict.ON_TARGET, onTarget.verdict)

        // 2. SEA zu kurz: frueher steiler Spike (+75 nach 50 min), nach 3 h wieder normal
        val seaShort = eval(curveAt = { m ->
            when {
                m <= 0 -> 110
                m in 40..65 -> 185
                m >= 165 -> 115
                else -> 140
            }
        }, doses = listOf(InsulinDose("d1", mealTime, 5.0, InsulinKind.BOLUS, "m1")))
        assertEquals(TimingVerdict.SEA_TOO_SHORT, seaShort.verdict)

        // 3. SEA zu lang / Teil 1 zu gross: frueher Dip (-35 nach 45 min), danach Anstieg
        val earlyDip = eval(curveAt = { m ->
            when {
                m <= 0 -> 115
                m in 35..55 -> 78
                m >= 150 -> 165
                else -> 125
            }
        }, doses = stdDose)
        assertEquals(TimingVerdict.SEA_TOO_LONG_OR_FIRST_TOO_BIG, earlyDip.verdict)

        // 4. Spaetanstieg -> Split testen
        val lateRise = eval(curveAt = { m ->
            when {
                m <= 120 -> 115
                m == 180 -> 135
                m >= 240 -> 190
                else -> 150
            }
        }, doses = stdDose)
        assertEquals(TimingVerdict.LATE_RISE_NEEDS_SPLIT, lateRise.verdict)

        // 5. Gesamtdosis pruefen (bleibt hoch nach 3 h)
        val highAll = eval(curveAt = { m ->
            when {
                m <= 0 -> 110
                m <= 180 -> 175
                else -> 175
            }
        }, doses = stdDose)
        assertEquals(TimingVerdict.CHECK_TOTAL_DOSE, highAll.verdict)

        // 6. Mit Einfluss (Sport)
        val sport = eval(
            curveAt = { 115 },
            doses = stdDose,
            activities = listOf(ActivityEvent("a1", mealTime + 30 * 60_000L, mealTime + 90 * 60_000L, "Laufen"))
        )
        assertEquals(TimingVerdict.DISTURBED, sport.verdict)
    }

    @Test
    fun analysis_lead_uses_first_split_dose_and_advisor_applies_guardrail() {
        val now = 1_700_050_000_000L
        val mealTime = now - 6 * 3_600_000L
        val meal = Meal("m1", mealTime, listOf(MealItem("Pizza", 300.0, 25.0)), name = "Pizza", templateId = "t1", fat = 28.0, protein = 24.0)
        val d1 = InsulinDose("d1", mealTime - 15 * 60_000L, 6.0, InsulinKind.BOLUS, "m1")
        val d2 = InsulinDose("d2", mealTime + 120 * 60_000L, 4.0, InsulinKind.BOLUS, "m1")

        assertEquals(15, MealAnalysis.bolusLeadMinutes(meal, listOf(d2, d1)))
        val split = MealAnalysis.splitInfo(meal, listOf(d2, d1))!!
        assertEquals(2, split.partCount)
        assertEquals(60, split.firstSharePct)
        assertEquals(listOf(60, 40), split.partSharesPct)

        val ep = Episode("m1", mealTime, List(Episodes.SIZE) { idx ->
            val min = -30 + idx * 5
            if (min in 30..90) 135 else 115
        })
        val tpl = MealTemplate("t1", "Pizza", meal.items, defaultSeaMin = 15, defaultSplitSpec = "60:0,40:120")
        val j = Journal(templates = listOf(tpl), meals = listOf(meal), doses = listOf(d1, d2), episodes = listOf(ep))

        val lowSafety = BolusSafetyEvaluator.evaluate(
            GlucoseState.Content(GlucoseReading(78, Trend.FALLING, now - 60_000L)),
            lowTarget = 70,
            now = now
        )
        val rec = BolusTimingAdvisor.recommend(
            journal = j,
            templateId = "t1",
            name = "Pizza",
            items = meal.items,
            nutrition = MealNutrition(75.0, null, null, 28.0, 24.0, null),
            lowTarget = 70,
            highTarget = 180,
            safety = lowSafety,
            now = now
        )!!
        assertEquals(0, rec.recommendedSeaMin)
        assertNotNull(rec.guardrailWarning)
        assertNotNull(rec.recommendedSplit)
    }

    @Test
    fun therapy_codec_roundtrips_basal_schedule_and_migrates_legacy() {
        val slots = listOf(
            BasalSlot("s1", "Morgens | Früh", 7 * 60 + 30, 8.0, reminderEnabled = true),
            BasalSlot("s2", "Mittags; klein", 13 * 60, 2.5, reminderEnabled = false),
            BasalSlot("s3", "Abends", 22 * 60 + 15, 10.0, reminderEnabled = true)
        )
        val settings = TherapySettings(
            basalName = "Levemir",
            basalMorning = 8.0,
            basalEvening = 10.0,
            basalSchedule = slots
        )
        val parsed = JournalCodec.parseTherapy(JournalCodec.therapyLines(settings))
        assertEquals(3, parsed.basalSchedule.size)
        assertEquals(8.0, parsed.basalSchedule[0].units, 0.001)
        assertEquals(7 * 60 + 30, parsed.basalSchedule[0].minuteOfDay)
        assertEquals(2.5, parsed.basalSchedule[1].units, 0.001)
        assertFalse(parsed.basalSchedule[1].reminderEnabled)
        assertEquals(20.5, parsed.totalBasalDaily(), 0.001)

        val legacy = TherapySettings(basalMorning = 6.0, basalEvening = 12.0)
        val migrated = legacy.effectiveBasalSchedule()
        assertEquals(2, migrated.size)
        assertEquals(7 * 60, migrated[0].minuteOfDay)
        assertEquals(22 * 60, migrated[1].minuteOfDay)
        assertFalse(migrated[0].reminderEnabled)
        assertFalse(migrated[1].reminderEnabled)
        assertEquals(18.0, legacy.totalBasalDaily(), 0.001)
    }

    @Test
    fun basal_schedule_planner_handles_future_overdue_covered_and_resolved() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val slotEvening = BasalSlot("ev", "Abends", 22 * 60, 10.0, reminderEnabled = true)
        val slotMorning = BasalSlot("mo", "Morgens", 7 * 60, 8.0, reminderEnabled = true)

        val todayNoon = java.time.LocalDate.of(2026, 6, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val expectedEveningToday = java.time.LocalDate.of(2026, 6, 15).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        val expectedEveningTomorrow = java.time.LocalDate.of(2026, 6, 16).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        val expectedMorningTomorrow = java.time.LocalDate.of(2026, 6, 16).atTime(7, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. Zukuenftiger Slot heute -> heute 22:00
        assertEquals(
            expectedEveningToday,
            BasalSchedulePlanner.nextTriggerEpochMs(slotEvening, todayNoon, emptyList(), emptySet(), zone)
        )

        // 2. Bereits > 2 h abgelaufener Slot (07:00 um 12:00) -> morgen 07:00
        assertEquals(
            expectedMorningTomorrow,
            BasalSchedulePlanner.nextTriggerEpochMs(slotMorning, todayNoon, emptyList(), emptySet(), zone)
        )

        // 3. Durch manuelle Basal-Gabe innerhalb +/- 2 h abgedeckt -> morgen 22:00
        val manualDose = InsulinDose("b1", expectedEveningToday - 45 * 60_000L, 10.0, InsulinKind.BASAL)
        assertEquals(
            expectedEveningTomorrow,
            BasalSchedulePlanner.nextTriggerEpochMs(slotEvening, todayNoon, listOf(manualDose), emptySet(), zone)
        )

        // 4. Durch resolvedIds (TAKEN/SKIPPED) heute erledigt -> morgen 22:00
        val todayOcc = BasalSchedulePlanner.occurrenceId("ev", expectedEveningToday, zone)
        assertEquals(
            expectedEveningTomorrow,
            BasalSchedulePlanner.nextTriggerEpochMs(slotEvening, todayNoon, emptyList(), setOf(todayOcc), zone)
        )

        // 5. Einzelner Basal-Slot 22:00 wird auch durch Gabe um 19:00 (-3 h, +/-6 h Fenster) abgedeckt
        val earlyEveningDose = InsulinDose("b_early", expectedEveningToday - 3 * 3_600_000L, 12.0, InsulinKind.BASAL)
        val singleWindow = BasalSchedulePlanner.coverWindowMs(listOf(slotEvening))
        assertEquals(6L * 3_600_000L, singleWindow)
        assertEquals(
            expectedEveningTomorrow,
            BasalSchedulePlanner.nextTriggerEpochMs(
                slotEvening, todayNoon, listOf(earlyEveningDose), emptySet(), zone, coverWindowMs = singleWindow
            )
        )
    }

    @Test
    fun basal_cover_window_matching_and_occurrence_parsing_work() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val twoFar = listOf(
            BasalSlot("mo", "Morgens", 7 * 60, 8.0, true),
            BasalSlot("ev", "Abends", 22 * 60, 10.0, true)
        )
        // Abstand 9 h / 15 h -> halber min. Abstand 4,5 h -> gedeckelt auf 4 h
        assertEquals(4L * 3_600_000L, BasalSchedulePlanner.coverWindowMs(twoFar))

        val twoClose = listOf(
            BasalSlot("s1", "Früh", 8 * 60, 5.0, true),
            BasalSlot("s2", "Mittag", 12 * 60, 5.0, true)
        )
        // Abstand 4 h -> halber min. Abstand = 2 h
        assertEquals(2L * 3_600_000L, BasalSchedulePlanner.coverWindowMs(twoClose))

        val slotMs = java.time.LocalDate.of(2026, 6, 15).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        val morning = InsulinDose("m", slotMs - 15 * 3_600_000L, 8.0, InsulinKind.BASAL)
        val early = InsulinDose("e", slotMs - 3 * 3_600_000L, 10.0, InsulinKind.BASAL)
        val bolus = InsulinDose("x", slotMs - 10 * 60_000L, 4.0, InsulinKind.BOLUS)
        assertEquals(early.id, BasalSchedulePlanner.findMatchingBasalDose(slotMs, listOf(morning, early, bolus))?.id)

        val occId = BasalSchedulePlanner.occurrenceId("evening_1", slotMs, zone)
        val parsed = BasalSchedulePlanner.parseOccurrenceId(occId)
        assertNotNull(parsed)
        assertEquals("evening_1", parsed!!.first)
        assertEquals(java.time.LocalDate.of(2026, 6, 15), parsed.second)
        assertNull(BasalSchedulePlanner.parseOccurrenceId("invalid:id"))
    }
}
