package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MealAnalysisTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(day: Int, h: Int, mi: Int = 0): Long = LocalDateTime.of(2026, 6, day, h, mi).atZone(zone).toInstant().toEpochMilli()

    /** Messreihe im 5-Minuten-Raster um [mealTime]: Start [start], Dreieck mit Gipfel [peak] nach 90 min, Ende wieder Start. */
    private fun series(mealTime: Long, start: Int, peak: Int): Pair<LongArray, IntArray> {
        val n = 60
        val t = LongArray(n) { mealTime + (it - 8) * 5 * 60_000L }
        val v = IntArray(n) {
            val minute = (it - 8) * 5
            when {
                minute <= 0 -> start
                minute <= 90 -> start + (peak - start) * minute / 90
                minute <= 180 -> peak - (peak - start) * (minute - 90) / 90
                else -> start
            }
        }
        return t to v
    }

    /** Tagebuch mit [n] Fruehstuecken (08:00, Bolus dazu), Gipfel +40 .. +40+2(n-1). */
    private fun journal(n: Int, name: String = "Müsli"): Journal {
        var j = Journal()
        for (d in 1..n) {
            val time = at(d, 8)
            val meal = Meal("m$d", time, listOf(MealItem.plainCarbs(60.0)), name)
            val dose = InsulinDose("d$d", time - 600_000L, 6.0, InsulinKind.BOLUS, "m$d")
            val (t, v) = series(time, 120, 160 + 2 * (d - 1))
            val meals = j.meals + meal
            j = j.copy(meals = meals, doses = j.doses + dose, episodes = Episodes.fill(meals, j.episodes, t, v).first)
        }
        return j
    }

    @Test fun episode_grid_interpolation_and_outcome() {
        val time = at(1, 8, 2)                       // liegt zwischen zwei Messwerten
        val (t, v) = series(at(1, 8), 120, 180)
        val e = Episodes.build("m", time, t, v)!!
        assertEquals(Episodes.SIZE, e.values.size)
        assertEquals(121, e.start)                   // 2 min nach Beginn des Anstiegs
        val o = Episodes.outcome(e)!!
        assertTrue(o.peak in 178..180)
        assertTrue(o.peakMinute in 85..90)
        assertEquals(120, o.start + (e.delta(240) ?: 99))
    }

    @Test fun episode_needs_start_value_and_enough_course() {
        val time = at(1, 8)
        val (t, v) = series(time, 120, 180)
        // Verlauf endet 100 min nach der Mahlzeit: zu lueckenhaft.
        assertNull(Episodes.build("m", time, t.copyOf(28), v.copyOf(28)))
        // Grosse Luecke genau um die Mahlzeit: kein Startwert.
        val keep = t.indices.filter { kotlin.math.abs(t[it] - time) > 20 * 60_000L }
        assertNull(Episodes.build("m", time, LongArray(keep.size) { t[keep[it]] }, IntArray(keep.size) { v[keep[it]] }))
    }

    @Test fun fill_adds_once_and_drops_stale() {
        val j = journal(3)
        assertEquals(3, j.episodes.size)
        val (t, v) = series(at(3, 8), 120, 164)
        assertSame(j.episodes, Episodes.fill(j.meals, j.episodes, t, v).first)          // nichts Neues
        // Mahlzeit verschoben: ihre Episode gilt nicht mehr.
        val moved = j.meals.map { if (it.id == "m2") it.copy(time = it.time + 3_600_000L) else it }
        assertEquals(listOf("m1", "m3"), Episodes.fill(moved, j.episodes, LongArray(0), IntArray(0)).first.map { it.mealId })
    }

    @Test fun expected_uses_same_meal_then_day_part() {
        val j = journal(10)
        val same = MealAnalysis.expected(j, at(20, 8, 30), name = "müsli", zone = zone)!!
        assertEquals("dieselbe Mahlzeit (ruhig)", same.basis)
        assertEquals(10, same.n)
        val (lo, mid, hi) = same.at(90)!!
        assertEquals(49, mid)                        // Gipfel +40 .. +58, Mitte 49
        assertTrue(lo in 40..44 && hi in 54..58)
        assertEquals(0, same.at(240)!!.second)
        assertEquals(90, same.peakMinuteMid)
        val other = MealAnalysis.expected(j, at(20, 9), name = "Brot", zone = zone)!!
        assertEquals("Mahlzeiten morgens (ruhig)", other.basis)
        // Abends gibt es keine Faelle: dann alle.
        assertEquals("alle ruhigen Mahlzeiten", MealAnalysis.expected(j, at(20, 19), zone = zone)!!.basis)
        // Der bearbeitete Fall selbst zaehlt nicht mit.
        assertEquals(9, MealAnalysis.expected(j, at(1, 8), name = "Müsli", excludeMealId = "m1", zone = zone)!!.n)
    }

    @Test fun too_few_cases_or_no_bolus_gives_nothing() {
        assertNull(MealAnalysis.expected(journal(2), at(20, 8), zone = zone))
        assertTrue(MealAnalysis.expected(journal(3), at(20, 8), zone = zone) != null)
        val custom = journal(5).let { it.copy(therapy = it.therapy.copy(minQuietCases = 6)) }
        assertNull(MealAnalysis.expected(custom, at(20, 8), zone = zone))
        val j = journal(10)
        assertTrue(MealAnalysis.cases(j.copy(doses = emptyList()), zone).isEmpty())
        assertNull(MealAnalysis.selfCheck(journal(3), zone))
    }

    @Test fun self_check_compares_with_flat_guess() {
        val c = MealAnalysis.selfCheck(journal(12), zone)!!
        assertEquals(12, c.n)
        // Die Faelle sind sich aehnlich: die Mitte trifft viel besser als "bleibt wie zu Beginn".
        assertTrue(c.error[0] < 10 && c.errorFlat[0] > 20)
        assertTrue(c.inBand > 0.6)
    }

    @Test fun rise_without_entry_is_found_and_meal_explains_it() {
        val time = at(1, 13)
        val (t, v) = series(time, 110, 180)                       // +70 in 90 min
        val rise = UnexplainedRises.find(t, v, emptyList(), t.first()).single()
        assertEquals(110, rise.startValue)
        assertEquals(180, rise.peakValue)
        assertEquals(time, rise.start)
        assertEquals(time + 90 * 60_000L, rise.peak)
        // Mahlzeit kurz davor oder mittendrin: erklaert.
        assertTrue(UnexplainedRises.find(t, v, listOf(Meal("m", time - 20 * 60_000L, emptyList())), t.first()).isEmpty())
        assertTrue(UnexplainedRises.find(t, v, listOf(Meal("m", time + 30 * 60_000L, emptyList())), t.first()).isEmpty())
        // Mahlzeit drei Stunden vorher: erklaert ihn nicht.
        assertEquals(1, UnexplainedRises.find(t, v, listOf(Meal("m", time - 180 * 60_000L, emptyList())), t.first()).size)
        // Flacher Anstieg (+30): keiner.
        val (t2, v2) = series(time, 110, 140)
        assertTrue(UnexplainedRises.find(t2, v2, emptyList(), t2.first()).isEmpty())
    }

    @Test fun episode_storage_format() {
        val e = journal(1).episodes.single()
        assertEquals(e, JournalCodec.parseEpisode(JournalCodec.episodeLine(e)))
        assertNull(JournalCodec.parseEpisode("m1\t123\t1,2,3"))
    }

    @Test fun alcohol_detection_positives_and_false_positive_guards() {
        val positives = listOf("Rotwein", "Weißwein 0,2 l", "Helles", "Pils", "Weizenbier", "Radler", "Aperol Spritz", "Prosecco", "Gin Tonic", "Wodka", "Schnaps", "Bier")
        for (p in positives) assertTrue("Expected alcohol for $p", ContextDetector.containsAlcohol(p))

        val negatives = listOf(
            "Alkoholfreies Bier", "Bier alkoholfrei", "0,0% Bier",
            "Weintrauben", "Weingummi", "Apfelessig", "Bierhefe",
            "Malzbier", "Weizenbrot", "Schweinebraten", "Rotweinsauce", "Traubensaft"
        )
        for (n in negatives) assertTrue("False positive for $n", !ContextDetector.containsAlcohol(n))

        val wineMeal = Meal("m_w", 1000L, listOf(MealItem("Spätburgunder Rotwein", 200.0, 2.0, "fw")), "Abend")
        val grapeMeal = Meal("m_g", 1000L, listOf(MealItem("Weintrauben", 100.0, 15.0, "fg")), "Snack")
        assertTrue(ContextDetector.containsAlcohol(wineMeal))
        assertTrue(!ContextDetector.containsAlcohol(grapeMeal))
        assertEquals(ContextTag.STRESS, ContextDetector.noteTag(JournalNote("ns", 1000L, "Viel Stress heute")))
    }

    @Test fun context_detector_notes_sport_and_stacking() {
        val t0 = at(5, 18)
        val note = JournalNote("n1", t0, "Fieber", ContextTag.ILLNESS)
        val alcMeal = Meal("ma", t0, listOf(MealItem("Pils", 330.0, 3.0, "fp")), "Pils")
        val j = Journal(notes = listOf(note), meals = listOf(alcMeal))

        val active = ContextDetector.activeContextsAt(t0 + 60_000L, j)
        assertTrue(ContextTag.ILLNESS in active)
        assertTrue(ContextTag.ALCOHOL in active)

        val afterExpiry = ContextDetector.activeContextsAt(
            t0 + maxOf(ContextTag.ILLNESS.effectWindowMs, ContextTag.ALCOHOL.effectWindowMs) + 60_000L,
            j
        )
        assertTrue(afterExpiry.isEmpty())

        val acts = listOf(ActivityEvent("a1", t0 - 30 * 60_000L, t0 - 10 * 60_000L, "RUNNING"))
        assertTrue(ContextDetector.hasNearbySport(t0, t0 + 180 * 60_000L, acts))
        assertTrue(!ContextDetector.hasNearbySport(t0 + 12 * 3_600_000L, t0 + 15 * 3_600_000L, acts))

        val m1 = Meal("m1", t0, listOf(MealItem("Brot", 80.0, 45.0)))
        val m2 = Meal("m2", t0 + 90 * 60_000L, listOf(MealItem("Apfel", 120.0, 12.0)))
        assertTrue(ContextDetector.hasMealStacking(m1, listOf(m1, m2), emptyList()))
        val mZero = Meal("m2z", t0 + 90 * 60_000L, emptyList())
        assertTrue(!ContextDetector.hasMealStacking(m1, listOf(m1, mZero), emptyList()))
        val mFar = Meal("m3", t0 + 300 * 60_000L, listOf(MealItem("Apfel", 120.0, 12.0)))
        assertTrue(!ContextDetector.hasMealStacking(m1, listOf(m1, mFar), emptyList()))
    }

    @Test fun episodes_6h_build_and_legacy_4h_extension() {
        val t0 = at(3, 12)
        val times = LongArray(79) { i -> t0 + (i - 6) * 5 * 60_000L }
        val values = IntArray(79) { i -> 100 + (i - 6) }
        val meal = Meal("m6h", t0, listOf(MealItem("Pasta", 200.0, 30.0, "f1")), "Pasta")
        val dose = InsulinDose("d6h", t0 - 15 * 60_000L, 6.0, InsulinKind.BOLUS, "m6h")
        val (eps, count) = Episodes.fill(listOf(meal), emptyList(), times, values)
        assertEquals(1, count)

        val ep = eps.single()
        assertEquals(Episodes.SIZE, ep.values.size)
        assertEquals(0, ep.delta(0))
        assertEquals(48, ep.delta(240))
        assertEquals(72, ep.delta(360))

        val filledJournal = Journal(meals = listOf(meal), doses = listOf(dose), episodes = eps)
        val c = MealAnalysis.cases(filledJournal, zone).single()
        val outcome = Episodes.outcome(c.episode)!!
        assertEquals(148, outcome.after4h)
        assertEquals(172, outcome.after6h)
        assertTrue((outcome.preTrendPerMin ?: 0.0) > 0.0)
        assertTrue((c.preTrend ?: 0.0) > 0.0)
        assertEquals(15, c.leadMin)

        // Alte 4h-Episode wird automatisch auf 6h verlaengert
        val legacyCsv = (0 until Episodes.LEGACY_SIZE).joinToString(",") { "${100 + it - 6}" }
        val legacyEp = JournalCodec.parseEpisode("m6h\t$t0\t$legacyCsv")!!
        assertNull(legacyEp.delta(360))
        val (upgradedEps, upgradedCount) = Episodes.fill(listOf(meal), listOf(legacyEp), times, values)
        assertTrue(upgradedCount >= 1)
        assertEquals(72, upgradedEps.single().delta(360))
    }

    @Test fun quiet_cases_and_primary_food_summaries() {
        val oat = Food("f_oat", "Haferflocken", 60.0)
        val meals = (1..3).map { day ->
            Meal("m$day", at(day, 8), listOf(MealItem("Haferflocken", 80.0, 60.0, "f_oat")), "Variante $day")
        } + Meal("m_sport", at(4, 8), listOf(MealItem("Haferflocken", 80.0, 60.0, "f_oat")), "Sport-Hafer")
        val doses = meals.map { InsulinDose("d_${it.id}", it.time, 5.0, InsulinKind.BOLUS, it.id) }
        val sportAct = ActivityEvent("a1", at(4, 9), at(4, 10), "RUNNING")
        val episodes = meals.map { m ->
            val v = List(Episodes.SIZE) { idx ->
                val d = when (idx) {
                    in 0..5 -> 0
                    in 6..24 -> if (m.id == "m_sport") -(idx - 6) else (idx - 6) * 2
                    else -> if (m.id == "m_sport") -30 else 36
                }
                100 + d
            }
            Episode(m.id, m.time, v)
        }
        val j = Journal(foods = listOf(oat), meals = meals, doses = doses, activities = listOf(sportAct), episodes = episodes)
        val cases = MealAnalysis.cases(j, zone)
        assertEquals(3, cases.count { it.quiet })
        assertEquals(1, cases.count { !it.quiet })

        assertTrue(MealAnalysis.primaryFoodKey(meals.first()) != null)
        val summaries = MealAnalysis.byDishOrFood(j, true, zone)
        assertTrue(summaries.isNotEmpty())
        assertTrue(summaries.any { it.quietCount == 3 })
    }

    @Test fun context_detector_meal_nutrition_calculates_sugar_fiber_and_fpe() {
        val juice = Food(
            id = "f_juice", name = "Apfelsaft", carbsPer100g = 11.0,
            fatPer100g = 0.0, proteinPer100g = 0.1, kcalPer100g = 45.0,
            sugarPer100g = 10.0, fiberPer100g = 0.2
        )
        val cheese = Food(
            id = "f_cheese", name = "Gouda", carbsPer100g = 0.0,
            fatPer100g = 30.0, proteinPer100g = 25.0, kcalPer100g = 370.0,
            sugarPer100g = 0.0, fiberPer100g = 0.0
        )
        val foodsById = mapOf(juice.id to juice, cheese.id to cheese)
        val items = listOf(
            MealItem("Apfelsaft", 250.0, 11.0, juice.id),
            MealItem("Gouda", 100.0, 0.0, cheese.id)
        )
        val meal = Meal("mn1", 1000L, items, "Snack")
        val nut = ContextDetector.mealNutrition(meal, foodsById)
        assertEquals(27.5, nut.carbs, 1e-6)
        assertEquals(25.0, nut.sugar!!, 1e-6)
        assertEquals(0.5, nut.fiber!!, 1e-6)
        assertEquals(30.0, nut.fat!!, 1e-6)
        assertEquals(25.25, nut.protein!!, 1e-6)
        assertEquals(3.71, nut.fpe!!, 0.02)
        assertEquals(91, nut.sugarSharePct)
    }

    @Test fun alcohol_detector_avoids_false_positives_and_catches_mixed_and_plurals() {
        fun meal(name: String) = Meal("m", 0L, listOf(MealItem.plainCarbs(20.0)), name)
        assertFalse(ContextDetector.containsAlcohol(meal("Helles Brötchen")))
        assertFalse(ContextDetector.containsAlcohol(meal("Alkoholfreies Weißbier")))
        assertTrue(ContextDetector.containsAlcohol(meal("Alkoholfreies Bier und 1 Glas Rotwein")))
        assertTrue(ContextDetector.containsAlcohol(meal("2 Biere")))
        assertTrue(ContextDetector.containsAlcohol(meal("Weißwein")))
        assertTrue(ContextDetector.containsAlcohol(meal("Helles-Bier")))
    }

    @Test fun episode_valueAt_and_fill_tail_and_fallback_and_unlinked_bolus_behave_safely() {
        assertEquals(0, Episodes.valueAt(longArrayOf(0L, 600_000L), intArrayOf(0, 120), 300_000L))

        val t0 = at(1, 12)
        val meal = Meal("m_tail", t0, listOf(MealItem.plainCarbs(45.0)), "Pasta")
        val partialValues = List(Episodes.SIZE) { idx ->
            when {
                idx <= Episodes.LEGACY_SIZE -> 100 + idx
                idx == Episodes.LEGACY_SIZE + 1 -> 130
                else -> 0
            }
        }
        val partialEp = Episode("m_tail", t0, partialValues)
        val (fullT, fullV) = Pair(
            LongArray(100) { t0 + (it - 8) * 5 * 60_000L },
            IntArray(100) { 100 + (it % 40) }
        )
        val (upgraded, changed) = Episodes.fill(listOf(meal), listOf(partialEp), fullT, fullV)
        assertEquals(1, changed)
        assertTrue((Episodes.LEGACY_SIZE until Episodes.SIZE).all { upgraded.single().values[it] > 0 })

        // byDishOrFood faellt auf alle Faelle zurueck, wenn nur gestoerte Faelle vorliegen (mind. 2 Faelle fuer Auswertung)
        val sportAct = ActivityEvent("s1", t0, t0 + 3600_000L, "RUNNING")
        val t0Day2 = at(3, 12)
        val meal2 = Meal("m_tail2", t0Day2, listOf(MealItem.plainCarbs(45.0)), "Pasta")
        val sportAct2 = ActivityEvent("s2", t0Day2, t0Day2 + 3600_000L, "RUNNING")
        val unlinkedDose = InsulinDose("du1", t0 - 600_000L, 4.0, InsulinKind.BOLUS, "")
        val unlinkedDose2 = InsulinDose("du2", t0Day2 - 600_000L, 4.0, InsulinKind.BOLUS, "")
        val zeroDose = InsulinDose("dz", t0 + 1800_000L, 0.0, InsulinKind.BOLUS, "")
        val quietMeal = Meal("mq", at(2, 12), listOf(MealItem.plainCarbs(50.0)), "Reis")
        val quietUnlinked = InsulinDose("duq", at(2, 12) - 600_000L, 5.0, InsulinKind.BOLUS, "")
        val qEp = Episode("mq", quietMeal.time, List(Episodes.SIZE) { 100 + (it % 30) })
        val sportEp = upgraded.single()
        val sportEp2 = Episode("m_tail2", t0Day2, sportEp.values)
        val onlySportJournal = Journal(
            meals = listOf(meal, meal2),
            doses = listOf(unlinkedDose, unlinkedDose2),
            activities = listOf(sportAct, sportAct2),
            episodes = listOf(sportEp, sportEp2)
        )
        val fallbackSummaries = MealAnalysis.byDishOrFood(onlySportJournal, onlyQuiet = true, zone = zone)
        assertTrue(fallbackSummaries.isNotEmpty())
        assertEquals(0, fallbackSummaries.first().quietCount)

        // Eigener unlinked Bolus (und 0-IE-Bolus) darf nicht als Stacking gezaehlt werden
        val stackJournal = Journal(
            meals = listOf(quietMeal),
            doses = listOf(quietUnlinked, zeroDose),
            episodes = listOf(qEp)
        )
        assertTrue(MealAnalysis.cases(stackJournal, zone, quietMeal.time + 10L * 3_600_000L).single().quiet)
    }
}
