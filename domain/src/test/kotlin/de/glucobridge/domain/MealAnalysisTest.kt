package de.glucobridge.domain

import org.junit.Assert.assertEquals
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
        assertEquals("dieselbe Mahlzeit", same.basis)
        assertEquals(10, same.n)
        val (lo, mid, hi) = same.at(90)!!
        assertEquals(49, mid)                        // Gipfel +40 .. +58, Mitte 49
        assertTrue(lo in 40..44 && hi in 54..58)
        assertEquals(0, same.at(240)!!.second)
        assertEquals(90, same.peakMinuteMid)
        val other = MealAnalysis.expected(j, at(20, 9), name = "Brot", zone = zone)!!
        assertEquals("Mahlzeiten morgens", other.basis)
        // Abends gibt es keine Faelle: dann alle.
        assertEquals("alle Mahlzeiten", MealAnalysis.expected(j, at(20, 19), zone = zone)!!.basis)
        // Der bearbeitete Fall selbst zaehlt nicht mit.
        assertEquals(9, MealAnalysis.expected(j, at(1, 8), name = "Müsli", excludeMealId = "m1", zone = zone)!!.n)
    }

    @Test fun too_few_cases_or_no_bolus_gives_nothing() {
        assertNull(MealAnalysis.expected(journal(5), at(20, 8), zone = zone))
        val j = journal(10)
        assertTrue(MealAnalysis.cases(j.copy(doses = emptyList()), zone).isEmpty())
        assertNull(MealAnalysis.selfCheck(journal(8), zone))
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
}
