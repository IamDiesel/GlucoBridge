package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class JournalTest {
    @Test fun meal_carbs_are_summed_from_items() {
        val meal = Meal("m", 0L, listOf(MealItem("Brot", 80.0, 45.0), MealItem("Apfel", 150.0, 12.0), MealItem.plainCarbs(10.0)))
        assertEquals(36.0 + 18.0 + 10.0, meal.carbs, 1e-9)
        assertTrue(meal.items[2].isPlainCarbs)
    }

    @Test fun day_parts_follow_the_set_boundaries() {
        val t = TherapySettings(carbFactor = listOf(1.5, 1.0, 1.2))
        assertEquals(DayPart.EVENING, t.dayPart(4 * 60 + 59))
        assertEquals(DayPart.MORNING, t.dayPart(5 * 60))
        assertEquals(DayPart.NOON, t.dayPart(11 * 60))
        assertEquals(DayPart.EVENING, t.dayPart(17 * 60))
        assertEquals(DayPart.EVENING, t.dayPart(23 * 60 + 59))
        assertEquals(1.5, t.carbFactorAt(8 * 60)!!, 0.0)
        assertEquals(1.2, t.carbFactorAt(2 * 60)!!, 0.0)
        assertNull(TherapySettings().carbFactorAt(8 * 60))
    }

    @Test fun insulin_curve_starts_full_ends_empty_and_peaks_where_set() {
        val c = InsulinCurve(55.0, 360.0)
        assertEquals(1.0, c.remaining(0.0), 1e-9)
        assertEquals(0.0, c.remaining(360.0), 1e-9)
        assertEquals(0.0, c.remaining(500.0), 0.0)
        // faellt stetig, und die Wirkung pro Minute ist die Abnahme des Rests
        var prev = 1.0
        var sum = 0.0
        var peakAt = 0
        var peak = 0.0
        for (m in 1..360) {
            val r = c.remaining(m.toDouble())
            assertTrue(r <= prev + 1e-12)
            assertEquals(prev - r, c.activity(m - 0.5), 2e-5)
            sum += c.activity(m - 0.5)
            if (c.activity(m.toDouble()) > peak) { peak = c.activity(m.toDouble()); peakAt = m }
            prev = r
        }
        assertEquals(1.0, sum, 1e-3)
        assertTrue(abs(peakAt - 55) <= 1)
        // nach dem Gipfel ist ein gutes Stueck schon gewirkt, nach 3 h das meiste
        assertTrue(c.remaining(55.0) in 0.70..0.90)
        assertTrue(c.remaining(180.0) in 0.10..0.35)
    }

    @Test fun active_insulin_counts_bolus_only() {
        val c = InsulinCurve(55.0, 360.0)
        val now = 10_000_000L
        val doses = listOf(
            InsulinDose("a", now - 60 * 60_000L, 4.0, InsulinKind.BOLUS),
            InsulinDose("b", now - 30 * 60_000L, 7.0, InsulinKind.BASAL),
            InsulinDose("c", now - 400 * 60_000L, 5.0, InsulinKind.BOLUS),
            InsulinDose("d", now + 60_000L, 5.0, InsulinKind.BOLUS)
        )
        assertEquals(4.0 * c.remaining(60.0), c.active(doses, now), 1e-9)
    }

    @Test fun codec_round_trips_every_record_including_awkward_text() {
        val food = Food(
            "f1", "Müsli\tmit \"Tab\"\nund Zeile \\ Backslash", 61.5, "Schale", 60.0, true,
            FoodSource.BARCODE, "4001234567890", 7, 123L, 6.0, null, 370.0, setOf(MealTag.MORNING), 1_750_000_000_000L,
            14.2, 8.5
        )
        assertEquals(food, JournalCodec.parseFood(JournalCodec.foodLine(food)))
        val items = listOf(MealItem("Vollkornbrot, dunkel", 80.0, 41.0, "f2"), MealItem.plainCarbs(12.5), MealItem("Käse\t\\x", 30.0, 0.0))
        val meal = Meal("m1", 1_800_000_000_000L, items, "Frühstück", "t1", "Notiz\nzweite Zeile", "photos/m1.jpg", 12.0, 15.0, 410.0, 6.5, 4.2)
        assertEquals(meal, JournalCodec.parseMeal(JournalCodec.mealLine(meal)))
        assertEquals((12.0 * 9.0 + 15.0 * 4.0) / 100.0, meal.fpe!!, 1e-9)
        val empty = Meal("m2", 5L, emptyList())
        assertEquals(empty, JournalCodec.parseMeal(JournalCodec.mealLine(empty)))
        val template = MealTemplate("t1", "Frühstück", items, 12, 99L)
        assertEquals(template, JournalCodec.parseTemplate(JournalCodec.templateLine(template)))
        val dose = InsulinDose("d1", 77L, 9.5, InsulinKind.BOLUS, "m1", 9.3, "vor dem Essen")
        assertEquals(dose, JournalCodec.parseDose(JournalCodec.doseLine(dose)))
        val plain = InsulinDose("d2", 78L, 7.0, InsulinKind.BASAL)
        assertEquals(plain, JournalCodec.parseDose(JournalCodec.doseLine(plain)))
        val act = ActivityEvent("a1", 10L, 20L, "WALKING", 104, 131)
        assertEquals(act, JournalCodec.parseActivity(JournalCodec.activityLine(act)))
        // Jede Zeile bleibt eine Zeile
        for (l in listOf(JournalCodec.foodLine(food), JournalCodec.mealLine(meal), JournalCodec.templateLine(template))) assertTrue('\n' !in l)
    }

    @Test fun codec_skips_broken_lines_and_fills_missing_fields() {
        assertNull(JournalCodec.parseFood(""))
        assertNull(JournalCodec.parseFood("id\tName\tkeineZahl"))
        assertNull(JournalCodec.parseDose("id\t12\t3.0\tUNBEKANNT"))
        // aeltere, kuerzere Zeile: fehlende Felder bekommen ihre Vorgabe
        val f = JournalCodec.parseFood("id\tApfel\t12.0")!!
        assertEquals(Food("id", "Apfel", 12.0), f)
    }

    @Test fun therapy_settings_round_trip() {
        val t = TherapySettings(
            morningStartMin = 300, noonStartMin = 690, eveningStartMin = 1050,
            carbFactor = listOf(1.5, 1.0, null), correctionFactor = listOf(40.0, null, 50.0), targetMgDl = listOf(110, 120, null),
            suggestionEnabled = true, correctionEnabled = true, penStep = 0.5, maxDose = 15.0,
            bolusName = "Fiasp", bolusPeakMin = 55, bolusDurationMin = 330, basalName = "Toujeo", basalMorning = 7.0, basalEvening = null,
            minQuietCases = 5
        )
        assertEquals(t, JournalCodec.parseTherapy(JournalCodec.therapyLines(t)))
        assertEquals(3, TherapySettings().minQuietCases)
        assertEquals(TherapySettings(), JournalCodec.parseTherapy(emptyList()))
        assertEquals(1, JournalCodec.parseTherapy(listOf("minQuietCases=0")).minQuietCases)
        assertEquals(20, JournalCodec.parseTherapy(listOf("minQuietCases=99")).minQuietCases)
    }

    @Test fun notes_with_context_tags_round_trip_and_legacy_notes_parse() {
        val tagged = JournalNote("n1", 1000L, "Erkaeltung", ContextTag.ILLNESS)
        val tagOnly = JournalNote("n2", 2000L, "", ContextTag.ALCOHOL)
        val plain = JournalNote("n3", 3000L, "Normaler Tag", null)
        assertEquals(tagged, JournalCodec.parseNote(JournalCodec.noteLine(tagged)))
        assertEquals(tagOnly, JournalCodec.parseNote(JournalCodec.noteLine(tagOnly)))
        assertEquals(plain, JournalCodec.parseNote(JournalCodec.noteLine(plain)))
        assertEquals(
            JournalNote("n4", 4000L, "Altes Format", null),
            JournalCodec.parseNote("n4\t4000\tAltes Format")
        )
        assertNull(JournalCodec.parseNote("n5\t5000\t   "))
    }

    @Test fun episodes_parse_both_6h_and_legacy_4h_formats() {
        val ep6h = Episode("m_new", 2000L, List(Episodes.SIZE) { 100 + it - Episodes.ZERO })
        assertEquals(ep6h, JournalCodec.parseEpisode(JournalCodec.episodeLine(ep6h)))

        val legacyCsv = (0 until Episodes.LEGACY_SIZE).joinToString(",") { "${100 + it * 2}" }
        val parsedLegacy = JournalCodec.parseEpisode("m_old\t1000\t$legacyCsv")!!
        assertEquals("m_old", parsedLegacy.mealId)
        assertEquals(1000L, parsedLegacy.mealTime)
        assertEquals(Episodes.SIZE, parsedLegacy.values.size)
        assertEquals(100, parsedLegacy.values[0])
        assertEquals(208, parsedLegacy.values[Episodes.LEGACY_SIZE - 1])
        assertEquals(0, parsedLegacy.delta(0))
        assertTrue(parsedLegacy.delta(240) != null)
        assertNull(parsedLegacy.delta(360))
    }
}
