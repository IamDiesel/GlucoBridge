package de.glucobridge.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AnalyticsTest {

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 6, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    /** Erzeugt eine 5-Minuten-Glukosekurve ueber einen Zeitraum mit optionalem Sinus-/Offset-Verlauf. */
    private fun flatSeries(startMs: Long, endMs: Long, valueAt: (Long) -> Int): Pair<LongArray, IntArray> {
        val step = 5 * 60_000L
        val count = ((endMs - startMs) / step).toInt() + 1
        val times = LongArray(count) { startMs + it * step }
        val values = IntArray(count) { valueAt(times[it]) }
        return times to values
    }

    @Test fun overview_analytics_calculates_tir_gmi_cv_and_agp() {
        val now = at(10, 23, 55)
        val start = at(1, 0, 0)
        // Tagesmuster: 00-08 = 110, 08-12 = 210 (hoch), 12-16 = 62 (niedrig), 16-24 = 125
        val (times, values) = flatSeries(start, now) { t ->
            val hour = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), zone).hour
            when (hour) {
                in 0..7 -> 110
                in 8..11 -> 210
                in 12..15 -> 62
                else -> 125
            }
        }
        val report = OverviewAnalytics.compute(times, values, days = 14, lowTarget = 70, highTarget = 180, now = now, zone = zone)!!
        assertEquals(24, report.agp.size)
        assertTrue(report.inRangePct in 60.0..70.0)
        assertTrue(report.highPct > 10.0)
        assertTrue(report.lowPct > 10.0)
        assertTrue(report.gmiPct in 5.5..7.5)
        assertTrue(report.cvPct > 20.0)
    }

    @Test fun bolus_analytics_isolates_corrections_and_computes_cf() {
        val now = at(10, 20, 0)
        val start = at(1, 0, 0)
        val c1 = at(3, 15, 0)
        val c2 = at(5, 16, 0)
        val c3 = at(8, 15, 0)
        val mealT = at(7, 12, 0)
        val cNearMeal = mealT + 30 * 60_000L

        val (times, values) = flatSeries(start, now) { t ->
            val dc1 = ((t - c1) / 60_000L).toInt()
            val dc2 = ((t - c2) / 60_000L).toInt()
            val dc3 = ((t - c3) / 60_000L).toInt()
            when {
                dc1 in 0..240 -> 200 - (dc1.coerceAtMost(180) * 80) / 180   // -80 mg/dL bei 2 IE => CF 40
                dc2 in 0..240 -> 220 - (dc2.coerceAtMost(180) * 100) / 180  // -100 mg/dL bei 2 IE => CF 50
                dc3 in 0..240 -> 210 - (dc3.coerceAtMost(180) * 90) / 180   // -90 mg/dL bei 2 IE => CF 45
                else -> 120
            }
        }
        val j = Journal(
            meals = listOf(Meal("m1", mealT, listOf(MealItem("Brot", 100.0, 45.0, "fb")), "Brot")),
            doses = listOf(
                InsulinDose("d1", c1, 2.0, InsulinKind.BOLUS),
                InsulinDose("d2", c2, 2.0, InsulinKind.BOLUS),
                InsulinDose("d3", cNearMeal, 2.0, InsulinKind.BOLUS), // darf NICHT als isolierte Korrektur zaehlen
                InsulinDose("d4", c3, 2.0, InsulinKind.BOLUS)
            )
        )
        val report = BolusAnalytics.compute(j, times, values, days = 14, now = now, zone = zone)
        assertEquals(3, report.corrections.size)
        assertTrue((report.observedCfOverall ?: 0.0) in 40.0..50.0)
        assertNotNull(report.correctionCurvePerUnit)
    }

    @Test fun basal_analytics_separates_quiet_sport_and_alcohol_nights() {
        val now = at(11, 12, 0)
        val start = at(1, 0, 0)
        // Naechte Tag 2,3,4,10,11: ruhig, konstant 110 -> Drift ~0
        // Naechte Tag 5,6 (nach Abend-Alkohol Tag 4,5 19:30): faellt stark 150 -> 80
        // Naechte Tag 8,9 (nach Abendsport Tag 7,8 18:00): faellt leicht 130 -> 95
        val (times, values) = flatSeries(start, now) { t ->
            val zdt = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), zone)
            val mins = zdt.hour * 60 + zdt.minute
            when {
                (zdt.dayOfMonth == 5 || zdt.dayOfMonth == 6) && zdt.hour < 6 -> 150 - (mins * 70) / 360
                (zdt.dayOfMonth == 8 || zdt.dayOfMonth == 9) && zdt.hour < 6 -> 130 - (mins * 35) / 360
                else -> 110
            }
        }
        val alcMeals = listOf(4, 5).map { d ->
            Meal("m_alc_$d", at(d, 19, 30), listOf(MealItem("Rotwein", 250.0, 2.0, "fw")), "Wein")
        }
        val sports = listOf(7, 8).map { d ->
            ActivityEvent("a_eve_$d", at(d, 18, 0), at(d, 19, 0), "RUNNING")
        }
        val basals = (1..10).map { d ->
            InsulinDose("b_$d", at(d, 22, 0), 12.0, InsulinKind.BASAL)
        }
        val j = Journal(meals = alcMeals, doses = basals, activities = sports)
        val report = BasalAnalytics.compute(j, times, values, days = 14, now = now, zone = zone)
        assertTrue(report.quietNights.size >= 3)
        assertEquals(2, report.alcoholNights.size)
        assertEquals(2, report.sportNights.size)
        assertTrue((report.quietDriftPerHour ?: 99.0) > -3.0)
        assertTrue((report.alcoholDriftPerHour ?: 0.0) < -5.0)
        assertTrue((report.sportDriftPerHour ?: 0.0) < -2.0)
    }

    @Test fun activity_analytics_groups_by_sport_and_splits_iob() {
        val now = at(10, 12, 0)
        val start = at(1, 0, 0)
        val r1s = at(2, 16, 0); val r1e = at(2, 17, 0)
        val r2s = at(4, 16, 0); val r2e = at(4, 17, 0)
        val b1s = at(6, 10, 0); val b1e = at(6, 11, 0)
        val runNoIob = ActivityEvent("r1", r1s, r1e, "RUNNING", avgHr = 145)
        val runWithIob = ActivityEvent("r2", r2s, r2e, "RUNNING", avgHr = 148)
        val bike = ActivityEvent("b1", b1s, b1e, "CYCLING", avgHr = 128)

        val (times, values) = flatSeries(start, now) { t ->
            when {
                t in r1s..r1e -> 140 - (((t - r1s) / 60_000L).toInt() * 15) / 60
                t in r2s..r2e -> 160 - (((t - r2s) / 60_000L).toInt() * 55) / 60
                t in b1s..b1e -> 130 - (((t - b1s) / 60_000L).toInt() * 20) / 60
                else -> 125
            }
        }
        val j = Journal(
            activities = listOf(runNoIob, runWithIob, bike),
            doses = listOf(InsulinDose("d_iob", at(4, 15, 0), 6.0, InsulinKind.BOLUS))
        )
        val report = ActivityAnalytics.compute(j, times, values, days = 14, lowTarget = 70, now = now)
        assertEquals(3, report.cases.size)
        assertEquals(2, report.byType.size)
        val running = report.byType.first { it.type == "RUNNING" }
        assertNotNull(running.noIobDeltaPer30Min)
        assertNotNull(running.withIobDeltaPer30Min)
        assertTrue(running.withIobDeltaPer30Min!! < running.noIobDeltaPer30Min!!)
    }

    @Test fun exception_analytics_tracks_alcohol_and_tagged_days() {
        val now = at(10, 12, 0)
        val start = at(1, 0, 0)
        val alcTimes = listOf(at(3, 20, 0), at(5, 20, 0), at(7, 20, 0))
        val illTime = at(9, 9, 0)
        val (times, values) = flatSeries(start, now) { t ->
            val zdt = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), zone)
            val afterAlcMin = alcTimes.firstNotNullOfOrNull { a ->
                val d = ((t - a) / 60_000L).toInt()
                if (d in 0..480) d else null
            }
            when {
                afterAlcMin != null -> 140 - (afterAlcMin * 60) / 480
                zdt.dayOfMonth == 9 -> 215
                else -> 115
            }
        }
        val j = Journal(
            meals = listOf(
                Meal("m_wine1", alcTimes[0], listOf(MealItem("Weißwein", 250.0, 2.0, "fw1")), "Weißwein"),
                Meal("m_wine2", alcTimes[1], listOf(MealItem("Prosecco", 200.0, 1.5, "fw2")), "Prosecco")
            ),
            notes = listOf(
                JournalNote("n_alc3", alcTimes[2], "Feier", ContextTag.ALCOHOL),
                JournalNote("n_ill", illTime, "Grippe", ContextTag.ILLNESS)
            )
        )
        val basal = BasalAnalytics.compute(j, times, values, days = 14, now = now, zone = zone)
        val exc = ExceptionAnalytics.compute(j, basal, times, values, days = 14, lowTarget = 70, highTarget = 180, now = now, zone = zone)
        assertEquals(3, exc.alcoholCases.size)
        assertNotNull(exc.alcoholCurve)
        assertTrue(exc.comparisons.any { it.tag == ContextTag.ILLNESS })
        val illComp = exc.comparisons.first { it.tag == ContextTag.ILLNESS }
        assertTrue((illComp.meanMgDl ?: 0.0) > (illComp.quietMeanMgDl ?: 999.0))
    }

    @Test fun meal_detail_analytics_computes_speed_return_iauc_and_markers() {
        val mealT = at(4, 12, 0)
        val start = mealT - 45 * 60_000L
        val end = mealT + 360 * 60_000L
        val now = end + 60_000L
        val (times, values) = flatSeries(start, end) { t ->
            val m = ((t - mealT) / 60_000L).toInt()
            when {
                m <= 0 -> 100
                m <= 45 -> 100 + (m * 70) / 45       // schnell auf 170 mg/dL (+70 in 45 min)
                m <= 150 -> 170 - ((m - 45) * 60) / 105 // abgebaut bei 150 min (110 <= 115)
                else -> 110
            }
        }
        val soda = Food("f_soda", "Cola", 10.6, fatPer100g = 0.0, proteinPer100g = 0.0, sugarPer100g = 10.6, fiberPer100g = 0.0)
        val meal = Meal("m_fast", mealT, listOf(MealItem("Cola", 400.0, 10.6, soda.id)), "Cola")
        val dose = InsulinDose("d_fast", mealT - 15 * 60_000L, 4.0, InsulinKind.BOLUS, meal.id, calculated = 3.5)
        val sport = ActivityEvent("s1", mealT + 120 * 60_000L, mealT + 150 * 60_000L, "WALKING")
        val j = Journal(foods = listOf(soda), meals = listOf(meal), doses = listOf(dose), activities = listOf(sport))

        val detail = MealDetailAnalytics.analyze(meal, j, times, values, lowTarget = 70, highTarget = 180, now = now, zone = zone)
        assertEquals(AbsorptionSpeed.FAST, detail.absorptionSpeed)
        assertEquals(100, detail.startMgDl)
        assertEquals(70, detail.peakDelta)
        assertEquals(45, detail.peakMinute)
        assertNotNull(detail.onsetMinute)
        assertTrue((detail.maxRiseRatePer10Min ?: 0.0) >= 14.0)
        assertNotNull(detail.returnToBaselineMinute)
        assertTrue(detail.returnToBaselineMinute!! in 140..160)
        assertTrue((detail.iAucMgDlMin ?: 0) > 2000)
        assertEquals(15, detail.leadMin)
        assertEquals(3.5, detail.calculatedBolus!!, 1e-6)
        assertTrue(detail.iobCurve.isNotEmpty())
        assertTrue(detail.hasSport)
        assertFalse(detail.quiet)
        assertTrue(detail.markers.any { it.kind == TimelineMarkerKind.BOLUS })
        assertTrue(detail.markers.any { it.kind == TimelineMarkerKind.SPORT })
        assertEquals(100, detail.nutrition.sugarSharePct)
        assertEquals(1, detail.itemBreakdowns.size)
    }

    @Test fun macro_analytics_compares_fpe_sugar_and_fiber() {
        val now = at(12, 12, 0)
        val highFpeFood = Food("ff_hi", "Pizza Salami", 28.0, fatPer100g = 12.0, proteinPer100g = 11.0, sugarPer100g = 2.0, fiberPer100g = 1.5)
        val lowFpeFood = Food("ff_lo", "Linsen-Salat", 22.0, fatPer100g = 1.0, proteinPer100g = 8.0, sugarPer100g = 2.0, fiberPer100g = 8.0)
        val sugarFood = Food("ff_su", "Gummibärchen", 77.0, fatPer100g = 0.0, proteinPer100g = 5.0, sugarPer100g = 48.0, fiberPer100g = 0.0)

        fun buildEp(id: String, t: Long, peakIdx: Int, peakDelta: Int, lateDelta: Int): Episode {
            val vals = List(Episodes.SIZE) { idx ->
                val d = when {
                    idx <= Episodes.ZERO -> 0
                    idx <= peakIdx -> (peakDelta * (idx - Episodes.ZERO)) / (peakIdx - Episodes.ZERO)
                    idx <= 42 -> peakDelta - ((peakDelta - 10) * (idx - peakIdx)) / (42 - peakIdx) // bis 3h (idx=42) auf +10
                    else -> 10 + (lateDelta * (idx - 42)) / (78 - 42)
                }
                100 + d
            }
            return Episode(id, t, vals)
        }

        val meals = listOf(
            Meal("mf1", at(2, 12), listOf(MealItem("Pizza", 250.0, 28.0, highFpeFood.id)), "Pizza"),
            Meal("mf2", at(3, 12), listOf(MealItem("Pizza", 250.0, 28.0, highFpeFood.id)), "Pizza"),
            Meal("ml1", at(4, 12), listOf(MealItem("Linsen", 150.0, 22.0, lowFpeFood.id)), "Linsen"),
            Meal("ml2", at(5, 12), listOf(MealItem("Linsen", 150.0, 22.0, lowFpeFood.id)), "Linsen"),
            Meal("ms1", at(6, 12), listOf(MealItem("Gummi", 60.0, 77.0, sugarFood.id)), "Süß"),
            Meal("ms2", at(7, 12), listOf(MealItem("Gummi", 60.0, 77.0, sugarFood.id)), "Süß")
        )
        val doses = meals.map { InsulinDose("d_${it.id}", it.time, 5.0, InsulinKind.BOLUS, it.id) }
        val eps = listOf(
            buildEp("mf1", meals[0].time, 24, 50, 45),
            buildEp("mf2", meals[1].time, 24, 50, 45),
            buildEp("ml1", meals[2].time, 24, 30, 0),
            buildEp("ml2", meals[3].time, 24, 30, 0),
            buildEp("ms1", meals[4].time, 14, 75, 0), // Peak nach (14-6)*5 = 40 min
            buildEp("ms2", meals[5].time, 14, 75, 0)
        )
        val j = Journal(foods = listOf(highFpeFood, lowFpeFood, sugarFood), meals = meals, doses = doses, episodes = eps)
        val report = MacroAnalytics.compute(j, days = 14, now = now, zone = zone)
        assertTrue(report.hasAnyComparison)
        assertTrue(report.fpeHighLateDelta!! > report.fpeLowLateDelta!!)
        assertTrue(report.sugarHighPeakMin!! < report.sugarLowPeakMin!!)
        assertTrue(report.fiberHighPeakDelta!! < report.fiberLowPeakDelta!!)
    }

    @Test fun bolus_and_basal_analytics_compute_tdd_isf_trend_beam_dawn_and_share() {
        val now = at(10, 12, 0)
        val start = at(1, 0, 0)
        val corrTimes = listOf(at(2, 15, 0), at(4, 15, 0), at(6, 15, 0), at(8, 15, 0))
        val (times, values) = flatSeries(start, now) { t ->
            val zdt = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), zone)
            val cIdx = corrTimes.indexOfFirst { t in it..(it + 240 * 60_000L) }
            when {
                // Frühe Nächte/alle ruhigen Nächte: 00-03 stabil bei 150, 03-06 steigt leicht +15 (Dawn), BeAM = 150 - 110 -> oder abfallend:
                zdt.hour < 3 -> 160
                zdt.hour in 3..5 -> 160 - (((zdt.hour - 3) * 60 + zdt.minute) * 50) / 180 // 03-06 faellt 160->110 (BeAM +50)
                cIdx in 0..1 -> 200 - (((t - corrTimes[cIdx]) / 60_000L).toInt().coerceAtMost(180) * 60) / 180 // CF 30
                cIdx in 2..3 -> 200 - (((t - corrTimes[cIdx]) / 60_000L).toInt().coerceAtMost(180) * 90) / 180 // CF 45
                else -> 115
            }
        }
        val lowFatFood = Food("f_lf", "Reis", 28.0, fatPer100g = 0.2, proteinPer100g = 2.5)
        val eveningMeals = listOf(1, 3, 5, 7, 9).map { d ->
            Meal("meal_$d", at(d, 19, 0), listOf(MealItem("Reis", 150.0, 28.0, lowFatFood.id)), "Reis")
        }
        val mealEpisodes = eveningMeals.map { m ->
            Episode(m.id, m.time, List(Episodes.SIZE) { idx -> if (idx <= 54) 115 else 115 + ((idx - 54) * 12) / 24 })
        }
        val bolusDoses = corrTimes.mapIndexed { idx, ct -> InsulinDose("cb_$idx", ct, 2.0, InsulinKind.BOLUS) } +
            eveningMeals.map { m -> InsulinDose("mb_${m.id}", m.time, 5.0, InsulinKind.BOLUS, m.id) }
        val basalDoses = listOf(1, 3, 5, 7, 9).map { d -> InsulinDose("ba_$d", at(d, 22, 0), 12.0, InsulinKind.BASAL) }

        val j = Journal(foods = listOf(lowFatFood), meals = eveningMeals, doses = bolusDoses + basalDoses, episodes = mealEpisodes)
        val bolus = BolusAnalytics.compute(j, times, values, days = 14, now = now, zone = zone)
        assertNotNull(bolus.avgTdd)
        assertNotNull(bolus.referenceIsf1800)
        assertEquals(4, bolus.isfPoints.size)
        assertTrue(bolus.isfRecentMedian!! > bolus.isfEarlierMedian!!)

        val basal = BasalAnalytics.compute(j, times, values, days = 14, now = now, zone = zone)
        assertNotNull(basal.basalShareOfTddPct)
        assertTrue(basal.basalShareOfTddPct!! in 40..75)
        assertNotNull(basal.quietBeamMedian)
        assertTrue(basal.quietBeamMedian!! >= 45)
        assertNotNull(basal.quietEarlyDriftPerHour)
        assertNotNull(basal.quietDawnDriftPerHour)
        assertTrue(basal.quietEarlyDriftPerHour!! > basal.quietDawnDriftPerHour!!)
        assertNotNull(basal.lowFpeLateDriftPerHour)
        assertTrue(basal.lowFpeLateDriftPerHour!! > 2.0)
    }

    @Test fun review_edge_cases_pending_gaps_night_disturbance_bolus_stacking_and_macro_all_time() {
        val mealTime = at(1, 12, 0)
        val food = Food("f1", "Nudeln", 28.0, fatPer100g = 1.0, proteinPer100g = 4.0)
        val meal = Meal("m_gap", mealTime, listOf(MealItem("Nudeln", 150.0, 28.0, food.id)), "Nudeln")
        val j = Journal(foods = listOf(food), meals = listOf(meal))

        // < 45 min nach Mahlzeit -> AbsorptionSpeed.PENDING
        val shortTimes = longArrayOf(mealTime - 600_000L, mealTime, mealTime + 15 * 60_000L, mealTime + 30 * 60_000L)
        val shortVals = intArrayOf(100, 102, 130, 155)
        val pendingReport = MealDetailAnalytics.analyze(meal, j, shortTimes, shortVals, 70, 180, mealTime + 35 * 60_000L, zone)
        assertEquals(AbsorptionSpeed.PENDING, pendingReport.absorptionSpeed)

        // Luecke dt > 30 min wird in iAUC und timeAboveTargetMin ignoriert
        val gapTimes = longArrayOf(mealTime, mealTime + 10 * 60_000L, mealTime + 100 * 60_000L, mealTime + 110 * 60_000L)
        val gapVals = intArrayOf(190, 210, 190, 150)
        val gapReport = MealDetailAnalytics.analyze(meal, j, gapTimes, gapVals, 70, 180, mealTime + 120 * 60_000L, zone)
        assertEquals(10, gapReport.timeAboveTargetMin)
        assertEquals(100, gapReport.iAucMgDlMin) // 0..10m über Start 190: 0.5 * (0 + 20) * 10 = 100; 10..100m (dt=90) und 100..110m (<=190) = 0

        // BasalAnalytics schliesst Nacht mit Snack 15 min vor winEnd aus & filtert späte Stör-Mahlzeit bei Low-FPE
        val nStart = at(2, 0, 0)
        val nEnd = at(2, 23, 55)
        val (bt, bv) = flatSeries(nStart, nEnd) { 120 }
        val snackInEnd = Meal("m_snack", at(2, 5, 45), listOf(MealItem.plainCarbs(20.0)), "Früher Snack")
        val lowFpeWithExtra = Meal("m_base", at(2, 14, 0), listOf(MealItem("Nudeln", 150.0, 28.0, food.id)), "Nudeln")
        val extraAt35h = Meal("m_extra", at(2, 17, 30), listOf(MealItem.plainCarbs(30.0)), "Spät-Snack")
        val baseDose = InsulinDose("d_base", lowFpeWithExtra.time, 4.0, InsulinKind.BOLUS, lowFpeWithExtra.id)
        val baseEp = Episode(lowFpeWithExtra.id, lowFpeWithExtra.time, List(Episodes.SIZE) { 110 + it })
        val basalJournal = Journal(foods = listOf(food), meals = listOf(snackInEnd, lowFpeWithExtra, extraAt35h), doses = listOf(baseDose), episodes = listOf(baseEp))
        val basalRep = BasalAnalytics.compute(basalJournal, bt, bv, days = 5, now = nEnd, zone = zone)
        assertTrue(basalRep.quietNights.isEmpty())
        assertNull(basalRep.lowFpeLateDriftPerHour)

        // BolusAnalytics: weiterer Bolus 2 h VOR der Korrektur schliesst sie als ueberlagert aus
        val corrT = at(2, 16, 0)
        val priorBolus = InsulinDose("d_prev", corrT - 2 * 3_600_000L, 3.0, InsulinKind.BOLUS)
        val corrBolus = InsulinDose("d_corr", corrT, 2.0, InsulinKind.BOLUS)
        val bolusRep = BolusAnalytics.compute(Journal(doses = listOf(priorBolus, corrBolus)), bt, bv, days = 5, now = nEnd, zone = zone)
        assertTrue(bolusRep.corrections.isEmpty())

        // MacroAnalytics mit days = null wertet auch aeltere Mahlzeiten (> 14 Tage) aus
        val now = at(30, 12, 0)
        val old1 = Meal("mo1", at(1, 12, 0), listOf(MealItem("P", 200.0, 25.0, "fp")), "Pizza")
        val old2 = Meal("mo2", at(2, 12, 0), listOf(MealItem("P", 200.0, 25.0, "fp")), "Pizza")
        val low1 = Meal("ml1", at(3, 12, 0), listOf(MealItem("R", 150.0, 28.0, "fr")), "Reis")
        val low2 = Meal("ml2", at(4, 12, 0), listOf(MealItem("R", 150.0, 28.0, "fr")), "Reis")
        val pfFood = Food("fp", "Pizza", 25.0, fatPer100g = 15.0, proteinPer100g = 12.0)
        val rfFood = Food("fr", "Reis", 28.0, fatPer100g = 0.2, proteinPer100g = 2.0)
        val oldMeals = listOf(old1, old2, low1, low2)
        val oldDoses = oldMeals.map { InsulinDose("d_${it.id}", it.time, 5.0, InsulinKind.BOLUS, it.id) }
        val oldEps = listOf(
            Episode("mo1", old1.time, List(Episodes.SIZE) { idx -> if (idx <= 42) 120 else 160 }),
            Episode("mo2", old2.time, List(Episodes.SIZE) { idx -> if (idx <= 42) 120 else 160 }),
            Episode("ml1", low1.time, List(Episodes.SIZE) { 120 }),
            Episode("ml2", low2.time, List(Episodes.SIZE) { 120 })
        )
        val mj = Journal(foods = listOf(pfFood, rfFood), meals = oldMeals, doses = oldDoses, episodes = oldEps)
        assertEquals(0, MacroAnalytics.compute(mj, days = 14, now = now, zone = zone).evaluatedMeals)
        val allMacro = MacroAnalytics.compute(mj, days = null, now = now, zone = zone)
        assertEquals(4, allMacro.evaluatedMeals)
        assertEquals(40, allMacro.fpeHighLateDelta)
        assertEquals(0, allMacro.fpeLowLateDelta)
    }

    @Test fun meal_detail_includes_small_and_large_extra_meals_extra_bolus_and_sport_end_offset() {
        val t0 = at(5, 12, 0)
        val tEnd = t0 + 6 * 3_600_000L
        val (times, values) = flatSeries(t0 - 60 * 60_000L, tEnd) { t ->
            val m = ((t - t0) / 60_000L).toInt()
            when {
                m < 0 -> 110
                m <= 90 -> 110 + m / 2
                else -> 155 - (m - 90) / 6
            }
        }
        val mainMeal = Meal("m_main", t0, listOf(MealItem.plainCarbs(50.0)), "Mittagessen")
        val smallExtra = Meal("m_small", t0 + 120 * 60_000L, listOf(MealItem.plainCarbs(4.2)), "Gummibärchen")
        val largeExtra = Meal("m_large", t0 + 242 * 60_000L, listOf(MealItem.plainCarbs(125.0)), "Butter Chicken")
        val mainDose = InsulinDose("d_main", t0 - 15 * 60_000L, 5.0, InsulinKind.BOLUS, mainMeal.id)
        val extraBolus = InsulinDose("d_extra", t0 + 242 * 60_000L, 11.0, InsulinKind.BOLUS, largeExtra.id)
        val sport = ActivityEvent("a_run", t0 + 150 * 60_000L, t0 + 190 * 60_000L, "RUNNING")

        val report = MealDetailAnalytics.analyze(
            meal = mainMeal,
            journal = Journal(
                meals = listOf(mainMeal, smallExtra, largeExtra),
                doses = listOf(mainDose, extraBolus),
                activities = listOf(sport)
            ),
            times = times,
            values = values,
            lowTarget = 70,
            highTarget = 180,
            now = tEnd + 60_000L,
            zone = zone
        )

        val extraMeals = report.markers.filter { it.kind == TimelineMarkerKind.EXTRA_MEAL }
        assertEquals(2, extraMeals.size)
        assertEquals("Gummibärchen", extraMeals[0].label)
        assertEquals("4,2 g KH", extraMeals[0].detail)
        assertEquals("Butter Chicken", extraMeals[1].label)
        assertEquals("125 g KH", extraMeals[1].detail)

        val extraBoli = report.markers.filter { it.kind == TimelineMarkerKind.EXTRA_BOLUS }
        assertEquals(1, extraBoli.size)
        assertEquals(242, extraBoli[0].minuteOffset)
        assertEquals("11,0 IE", extraBoli[0].detail)

        val sportMarkers = report.markers.filter { it.kind == TimelineMarkerKind.SPORT }
        assertEquals(1, sportMarkers.size)
        assertEquals(150, sportMarkers[0].minuteOffset)
        assertEquals(190, sportMarkers[0].endMinuteOffset)
    }

    @Test fun meal_detail_includes_basal_markers_and_recent_24h_basal() {
        val t0 = at(8, 12)
        val times = LongArray(90) { i -> t0 - 30L * 60_000L + i * 5L * 60_000L }
        val values = IntArray(90) { 115 }
        val meal = Meal("m1", t0, listOf(MealItem.plainCarbs(50.0)), name = "Mittag")
        val bolus = InsulinDose("b1", t0, 5.0, InsulinKind.BOLUS, "m1")
        val basalEarlier = InsulinDose("ba1", t0 - 5L * 3_600_000L, 18.0, InsulinKind.BASAL)
        val basalInWindow = InsulinDose("ba2", t0 + 180L * 60_000L, 10.0, InsulinKind.BASAL)

        val report = MealDetailAnalytics.analyze(
            meal = meal,
            journal = Journal(
                meals = listOf(meal),
                doses = listOf(bolus, basalEarlier, basalInWindow)
            ),
            times = times,
            values = values,
            lowTarget = 70,
            highTarget = 180,
            now = t0 + 360L * 60_000L,
            zone = zone
        )

        assertEquals(18.0, report.recentBasal24h!!, 1e-9)
        assertEquals(basalEarlier.time, report.recentBasalTime)
        val basalMarkers = report.markers.filter { it.kind == TimelineMarkerKind.BASAL }
        assertEquals(1, basalMarkers.size)
        assertEquals(180, basalMarkers[0].minuteOffset)
        assertEquals("10,0 IE", basalMarkers[0].detail)
    }

    @Test fun basal_phase_buckets_track_hours_since_basal_dose() {
        val base = at(1, 0)
        // Basal every day at 22:00 on day 1; then silent 30h tail without meals/boli so 0-6, 6-18, 18-26 and >26h all get >=2 clean 2h windows.
        val basalTime = base + 22L * 3_600_000L
        val end = basalTime + 32L * 3_600_000L
        val (times, values) = flatSeries(basalTime, end) { t ->
            val h = (t - basalTime) / 3_600_000.0
            when {
                h < 6.0 -> 110 + (h * 4.0).toInt()          // +4 mg/dL/h in 0-6h
                h < 18.0 -> 134                             // 0 mg/dL/h plateau
                h < 26.0 -> 134 + ((h - 18.0) * 3.0).toInt() // +3 mg/dL/h late
                else -> 158 + ((h - 26.0) * 6.0).toInt()     // +6 mg/dL/h tail
            }
        }
        val j = Journal(
            doses = listOf(InsulinDose("ba", basalTime, 14.0, InsulinKind.BASAL)),
            therapy = TherapySettings(basalName = "Toujeo")
        )
        val report = BasalAnalytics.compute(j, times, values, days = 5, now = end, zone = zone)
        assertTrue(report.phaseBuckets.any { it.fromHours == 0 && it.medianDriftPerHour > 2.0 })
        assertTrue(report.phaseBuckets.any { it.fromHours == 6 && kotlin.math.abs(it.medianDriftPerHour) < 1.0 })
        assertTrue(report.phaseBuckets.any { it.fromHours == 18 && it.medianDriftPerHour > 1.5 })
        assertTrue(report.phaseBuckets.any { it.fromHours == 26 && it.medianDriftPerHour > 4.0 })
    }
}
