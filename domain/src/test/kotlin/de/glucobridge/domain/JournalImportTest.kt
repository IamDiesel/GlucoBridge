package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class JournalImportTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun row(vararg cells: Pair<Int, String>): List<String> {
        val out = MutableList(17) { "" }
        for ((i, v) in cells) out[i] = v
        return out
    }

    private val header = row(0 to "Datum", 1 to "Foto", 2 to "Name", 3 to "Marke", 4 to "Kohlenhydrate [g]", 5 to "Ballaststoffe [g]",
        6 to "Fett [g]", 7 to "Protein [g]", 8 to "Kalorien [kcal]", 9 to "Netto Kohlenhydrate [g]", 16 to "Notizen (15 min vor & 60 min nach der Mahlzeit)")

    private fun snaqRows(): List<List<String>> = listOf(
        row(0 to "Bericht"), header,
        row(0 to "12.05.26, 09:40", 2 to "Müsli mit Banane", 4 to "70.0", 6 to "6.0", 7 to "12.0", 8 to "389.0", 16 to "09:40 - 10IE"),
        row(2 to "    Banane", 4 to "21.0"),
        row(2 to "    Müsli Schoko", 3 to "Hausmarke", 4 to "49.0"),
        row(0 to "02.05.26, 20:32", 2 to "Pizza", 4 to "70.0", 16 to "20:32 - 4 dann 3 IE"),
        row(2 to "    Pizza", 4 to "70.0"),
        row(0 to "01.05.26, 23:50", 2 to "Brot", 4 to "15.0", 16 to "00:05 - 2,5 IE")
    )

    @Test fun snaq_meals_items_and_clean_doses() {
        val b = JournalImport.snaq(snaqRows(), zone)
        assertEquals(3, b.meals.size)
        val muesli = b.meals.first { it.name == "Müsli mit Banane" }
        assertEquals(at(2026, 5, 12, 9, 40), muesli.time)
        assertEquals(2, muesli.items.size)
        assertEquals(70.0, muesli.carbs, 1e-9)
        assertTrue(muesli.items.all { it.isNamedCarbs && it.carbsOnly && !it.isPlainCarbs })
        assertEquals("Müsli Schoko (Hausmarke)", muesli.items[1].name)
        assertEquals(6.0, muesli.fat!!, 1e-9)
        assertEquals(389.0, muesli.kcal!!, 1e-9)
        val dose = b.doses.first { it.mealId == muesli.id }
        assertEquals(10.0, dose.units, 1e-9)
        assertEquals(InsulinKind.BOLUS, dose.kind)
        assertEquals(muesli.time, dose.time)
    }

    @Test fun snaq_unclear_note_is_kept_as_note_not_guessed() {
        val b = JournalImport.snaq(snaqRows(), zone)
        val pizza = b.meals.first { it.name == "Pizza" }
        assertTrue(b.doses.none { it.mealId == pizza.id })
        assertEquals("20:32 - 4 dann 3 IE", pizza.note)
        assertEquals(1, b.unclear.size)
    }

    @Test fun snaq_note_after_midnight_lands_on_next_day() {
        val b = JournalImport.snaq(snaqRows(), zone)
        val brot = b.meals.first { it.name == "Brot" }
        // Mahlzeit ohne Positionen: eine Position mit dem Namen der Mahlzeit.
        assertEquals(1, brot.items.size)
        assertEquals(15.0, brot.carbs, 1e-9)
        val dose = b.doses.first { it.mealId == brot.id }
        assertEquals(2.5, dose.units, 1e-9)
        assertEquals(at(2026, 5, 2, 0, 5), dose.time)
    }

    private val lvLines = sequenceOf(
        "Glukose-Werte,Erstellt am,27-11-2026 08:00 UTC,Erstellt von,Vorname Nachname",
        "Gerät,Seriennummer,Gerätezeitstempel,Aufzeichnungstyp,Glukosewert-Verlauf mg/dL,Glukose-Scan mg/dL,Nicht numerisches schnellwirkendes Insulin,Schnellwirkendes Insulin (Einheiten),Nicht numerische Nahrungsdaten,Kohlenhydrate (Gramm),Kohlenhydrate (Portionen),Nicht numerisches Depotinsulin,Depotinsulin (Einheiten),Notizen",
        "App,X,12-05-2026 09:35,0,145,,,,,,,,,",
        "App,X,12-05-2026 09:44,4,,,,\"10,0\",,,,,,",
        "App,X,12-05-2026 09:44,4,,,,,,,,,\"6,0\",",
        "App,X,12-05-2026 09:46,5,,,,,,72,,,,\"Müsli, wie immer\"",
        "App,X,12-05-2026 13:40,5,,,,,,35,,,,Brot",
        "App,X,12-05-2026 13:41,4,,,,\"3,0\",,,,,,",
        "App,X,12-05-2026 18:00,5,,,,,,,,,,nur Notiz",
        "App,X,12-05-2026 18:05,6,,,,,,,,,,Sport"
    )

    @Test fun libreview_takes_only_own_entries() {
        val b = JournalImport.libreView(lvLines, zone)
        assertEquals(2, b.meals.size)
        assertEquals(3, b.doses.size)
        assertEquals(1, b.doses.count { it.kind == InsulinKind.BASAL })
        val m = b.meals.first()
        assertEquals(at(2026, 5, 12, 9, 46), m.time)
        assertEquals(72.0, m.carbs, 1e-9)
        assertEquals("Müsli, wie immer", m.name)
        assertTrue(m.items.single().isPlainCarbs)
        // Der Name aus der ersten Zeile der Datei taucht nirgends auf.
        assertTrue(b.meals.none { it.name.contains("Nachname") || it.note.contains("Nachname") })
    }

    @Test fun libreview_free_notes_become_notes() {
        val b = JournalImport.libreView(lvLines, zone)
        assertEquals(listOf("nur Notiz", "Sport"), b.notes.map { it.text })
        assertEquals(at(2026, 5, 12, 18, 5), b.notes[1].time)
        val r = JournalImport.merge(Journal(), b, zone)
        assertEquals(2, r.notesAdded)
        assertEquals(0, JournalImport.merge(r.journal, b, zone).changes)
        assertTrue(JournalImport.removeImported(r.journal).notes.isEmpty())
        val note = r.journal.notes.first()
        assertEquals(note, JournalCodec.parseNote(JournalCodec.noteLine(note)))
    }

    @Test fun nightscout_treatments_json() {
        val t = at(2026, 5, 12, 9, 40)
        val j = Journal(
            meals = listOf(Meal("m", t, listOf(MealItem.plainCarbs(45.0)), "Brot \"hell\"")),
            doses = listOf(InsulinDose("b", t - 600_000L, 4.5, InsulinKind.BOLUS, "m"), InsulinDose("c", t + 7_200_000L, 2.0, InsulinKind.BOLUS),
                InsulinDose("l", t, 12.0, InsulinKind.BASAL)),
            activities = listOf(ActivityEvent("a", t + 3_600_000L, t + 5_400_000L, "Laufen")),
            notes = listOf(JournalNote("n", t + 60_000L, "blutig 92"))
        )
        val json = JournalExport.nightscoutTreatments(j)
        assertEquals(6, json.trim().lines().size - 2)
        assertTrue(json.contains("\"eventType\":\"Meal Bolus\"") && json.contains("\"insulin\":4.5"))
        assertTrue(json.contains("\"eventType\":\"Carb Correction\"") && json.contains("\"carbs\":45") && json.contains("Brot \\\"hell\\\""))
        assertTrue(json.contains("\"eventType\":\"Correction Bolus\"") && json.contains("\"insulin\":2"))
        assertTrue(json.contains("Basal Toujeo 12 IE") && json.contains("\"duration\":30") && json.contains("blutig 92"))
        assertTrue(json.contains("\"created_at\":\"2026-05-12T07:40:00Z\""))
    }

    @Test fun libreview_us_time_format() {
        val b = JournalImport.libreView(sequenceOf("App,X,05-12-2026 01:40 PM,5,,,,,,35,,,,Brot"), zone)
        assertEquals(at(2026, 5, 12, 13, 40), b.meals.single().time)
    }

    @Test fun csv_fields_with_quotes() {
        assertEquals(listOf("a", "b,c", "d \"e\"", ""), JournalImport.csvFields("a,\"b,c\",\"d \"\"e\"\"\","))
    }

    @Test fun merge_is_repeatable() {
        val snaq = JournalImport.snaq(snaqRows(), zone)
        val first = JournalImport.merge(Journal(), snaq)
        assertEquals(3, first.mealsAdded)
        assertEquals(2, first.dosesAdded)
        val again = JournalImport.merge(first.journal, snaq)
        assertEquals(0, again.changes)
        assertEquals(first.journal, again.journal)
    }

    @Test fun merge_same_result_in_either_order() {
        val snaq = JournalImport.snaq(snaqRows(), zone)
        val lv = JournalImport.libreView(lvLines, zone)
        val a = JournalImport.merge(JournalImport.merge(Journal(), snaq).journal, lv).journal
        val b = JournalImport.merge(JournalImport.merge(Journal(), lv).journal, snaq).journal
        assertEquals(a.meals.map { it.id }, b.meals.map { it.id })
        assertEquals(a.doses.map { it.id to it.mealId }, b.doses.map { it.id to it.mealId })
        // Müsli steht in beiden Quellen: es bleibt die Snaq-Mahlzeit (mit Positionen), die LibreView-Notiz haengt daran.
        val muesli = a.meals.single { it.time in at(2026, 5, 12, 9, 0)..at(2026, 5, 12, 10, 0) }
        assertTrue(muesli.id.startsWith(JournalImport.SNAQ))
        assertTrue(muesli.note.contains("wie immer"))
        // Die 10 IE stehen in beiden Quellen: einmal, mit der Uhrzeit aus LibreView, an der Mahlzeit.
        val ten = a.doses.single { it.kind == InsulinKind.BOLUS && it.units == 10.0 }
        assertTrue(ten.id.startsWith(JournalImport.LIBREVIEW))
        assertEquals(at(2026, 5, 12, 9, 44), ten.time)
        assertEquals(muesli.id, ten.mealId)
        // Die 3 IE um 13:41 gehoeren zum Brot um 13:40.
        val brot = a.meals.single { it.name == "Brot" && it.time == at(2026, 5, 12, 13, 40) }
        assertEquals(brot.id, a.doses.single { it.units == 3.0 }.mealId)
        // Basal bleibt ohne Mahlzeit.
        assertEquals("", a.doses.single { it.kind == InsulinKind.BASAL }.mealId)
    }

    @Test fun merge_does_not_duplicate_manual_entries() {
        val manualMeal = Meal("m1", at(2026, 5, 12, 9, 42), listOf(MealItem("Müsli", 100.0, 60.0, "f1")))
        val manualDose = InsulinDose("d1", at(2026, 5, 12, 9, 30), 10.0, InsulinKind.BOLUS, "m1")
        val start = Journal(meals = listOf(manualMeal), doses = listOf(manualDose))
        val r = JournalImport.merge(start, JournalImport.snaq(snaqRows(), zone))
        assertEquals(2, r.mealsAdded)
        assertEquals(1, r.mealsKnown)
        assertEquals(1, r.dosesKnown)
        assertTrue(r.journal.meals.any { it.id == "m1" })
        assertEquals(1, r.journal.doses.count { it.units == 10.0 })
    }

    @Test fun remove_imported_keeps_manual() {
        val manualMeal = Meal("m1", at(2026, 6, 1, 12, 0), listOf(MealItem.plainCarbs(30.0)))
        val r = JournalImport.merge(Journal(meals = listOf(manualMeal)), JournalImport.snaq(snaqRows(), zone))
        assertEquals(5, JournalImport.importedCount(r.journal))
        val cleaned = JournalImport.removeImported(r.journal)
        assertEquals(listOf("m1"), cleaned.meals.map { it.id })
        assertTrue(cleaned.doses.isEmpty())
    }

    @Test fun codec_keeps_named_carbs_and_totals() {
        val meal = JournalImport.snaq(snaqRows(), zone).meals.first { it.name == "Müsli mit Banane" }
        val back = JournalCodec.parseMeal(JournalCodec.mealLine(meal))
        assertEquals(meal, back)
        // Zeile im alten Format (ohne die neuen Felder am Ende) bleibt lesbar.
        val old = JournalCodec.mealLine(meal).split('\t').take(7).joinToString("\t")
        assertEquals(meal.copy(fat = null, protein = null, kcal = null), JournalCodec.parseMeal(old))
        assertTrue(JournalCodec.parseTherapy(emptyList()).showInChart)
        assertFalse(JournalCodec.parseTherapy(JournalCodec.therapyLines(TherapySettings(showInChart = false))).showInChart)
    }

    @Test fun marks_join_meal_and_bolus() {
        val t = at(2026, 5, 12, 9, 40)
        val j = Journal(
            meals = listOf(Meal("m", t, listOf(MealItem.plainCarbs(70.0)))),
            doses = listOf(
                InsulinDose("b", t - 10 * 60_000L, 8.0, InsulinKind.BOLUS, "m"),
                InsulinDose("l", t - 12 * 60_000L, 6.0, InsulinKind.BASAL),
                InsulinDose("c", t + 3 * 3_600_000L, 2.0, InsulinKind.BOLUS)
            )
        )
        val marks = JournalMarks.between(j, t - 3_600_000L, t + 4 * 3_600_000L)
        assertEquals(2, marks.size)
        assertEquals(ChartMark(t, 70.0, 8.0, 6.0), marks[0])
        assertFalse(marks[1].hasMeal)
        assertEquals(2.0, marks[1].bolus, 1e-9)
        assertTrue(JournalMarks.between(j, t + 5 * 3_600_000L, t + 6 * 3_600_000L).isEmpty())
    }

    @Test fun export_csv_rows() {
        val t = at(2026, 5, 12, 9, 40)
        val j = Journal(
            meals = listOf(Meal("m", t, listOf(MealItem("Brot, hell", 50.0, 48.0, "f"), MealItem.namedCarbs("Banane", 21.0)), "Frühstück")),
            doses = listOf(InsulinDose("b", t - 600_000L, 4.5, InsulinKind.BOLUS, "m", 4.3))
        )
        val lines = JournalExport.csv(j, zone).trim().lines()
        assertEquals(JournalExport.HEADER, lines[0])
        assertEquals(3, lines.size)
        assertTrue(lines[1].contains(",BOLUS,,,4.5,Fiasp,4.3,"))
        assertTrue(lines[2].contains("2026-05-12 09:40,MEAL,Frühstück,45,"))
        assertTrue(lines[2].contains("\"Brot, hell 50 g (48/100 g) | Banane 21 g KH\""))
    }

    @Test fun basal_curve_boundaries_and_stacking() {
        assertEquals(36, defaultBasalDurationHours("Toujeo"))
        assertEquals(42, defaultBasalDurationHours("Tresiba"))
        assertEquals(18, defaultBasalDurationHours("Levemir"))
        assertEquals(24, defaultBasalDurationHours("Lantus"))

        val curve = BasalCurve(24.0)
        assertEquals(1.0, curve.remaining(0.0), 1e-6)
        assertEquals(0.0, curve.remaining(24.0 * 60.0), 1e-6)
        val r6 = curve.remaining(6.0 * 60.0)
        val r12 = curve.remaining(12.0 * 60.0)
        val r18 = curve.remaining(18.0 * 60.0)
        assertTrue(r6 in 0.65..0.85)
        assertTrue(r12 in 0.35..0.60)
        assertTrue(r18 in 0.05..0.30)
        assertTrue(r6 > r12 && r12 > r18)

        // Numerical integral of ratePerHour over 24h must equal ~1.0 (total dose)
        val dtH = 0.05
        var integral = 0.0
        var h = 0.0
        while (h < 24.0) {
            integral += curve.ratePerHour((h + dtH / 2.0) * 60.0) * dtH
            h += dtH
        }
        assertEquals(1.0, integral, 0.01)

        // Toujeo 36 h stacking: after 24 h, a second dose stacks on the remaining from yesterday.
        val t0 = at(2026, 6, 1, 22, 0)
        val t1 = t0 + 24 * 3_600_000L
        val tSteady = t0 + 4 * 24 * 3_600_000L + 12 * 3_600_000L
        val doses = listOf(
            InsulinDose("b0", t0 - 2 * 24 * 3_600_000L, 12.0, InsulinKind.BASAL),
            InsulinDose("b0b", t0 - 24 * 3_600_000L, 12.0, InsulinKind.BASAL),
            InsulinDose("b1", t0, 12.0, InsulinKind.BASAL),
            InsulinDose("b2", t1, 12.0, InsulinKind.BASAL),
            InsulinDose("b3", t0 + 2 * 24 * 3_600_000L, 12.0, InsulinKind.BASAL),
            InsulinDose("b4", t0 + 3 * 24 * 3_600_000L, 12.0, InsulinKind.BASAL),
            InsulinDose("b5", t0 + 4 * 24 * 3_600_000L, 12.0, InsulinKind.BASAL)
        )
        val toujeo = TherapySettings(basalName = "Toujeo").basalCurve()
        val activeAtSecond = toujeo.active(listOf(InsulinDose("b1", t0, 12.0, InsulinKind.BASAL), InsulinDose("b2", t1, 12.0, InsulinKind.BASAL)), t1)
        assertTrue(activeAtSecond > 12.0 && activeAtSecond < 18.0)
        val steadyRate = toujeo.activityPerHour(doses, tSteady)
        // Steady-state hourly delivery for 12 IE/day is centered around ~0.5 IE/h (within 0.35..0.65 IE/h).
        assertTrue(steadyRate in 0.35..0.65)
        // After skipping doses past 36h, rate decays smoothly toward 0.
        assertTrue(toujeo.activityPerHour(doses, tSteady + 20 * 3_600_000L) < steadyRate)

        // Codec round-trip for optional basalDurationHours
        val saved = JournalCodec.parseTherapy(JournalCodec.therapyLines(TherapySettings(basalDurationHours = 30)))
        assertEquals(30, saved.basalDurationHours)
        assertEquals(null, JournalCodec.parseTherapy(emptyList()).basalDurationHours)
    }

    @Test fun insulin_series_peaks_and_toggles() {
        val t0 = at(2026, 6, 2, 8, 0)
        val j = Journal(
            doses = listOf(
                InsulinDose("b1", t0 + 60 * 60_000L, 6.0, InsulinKind.BOLUS),
                InsulinDose("l1", t0 - 2 * 3_600_000L, 14.0, InsulinKind.BASAL),
                InsulinDose("l2", t0 + 4 * 3_600_000L, 10.0, InsulinKind.BASAL)
            ),
            therapy = TherapySettings(basalName = "Toujeo", bolusPeakMin = 55, bolusDurationMin = 360)
        )
        val both = JournalMarks.insulinSeries(j, t0, t0 + 6 * 3_600_000L, includeBolus = true, basalMode = BasalChartMode.REMAINING_DEPOT)
        assertTrue(both.points.isNotEmpty())
        assertTrue(both.peaks.any { it.kind == InsulinKind.BOLUS && it.time == t0 + 60 * 60_000L && it.value == 6.0 })
        assertTrue(both.peaks.any { it.kind == InsulinKind.BASAL && it.time == t0 + 4 * 3_600_000L && it.value > 10.0 && !it.isRatePerHour })
        assertTrue(both.maxUnits > 10.0)
        assertEquals(1, both.basalMarkers.size)

        val rateMode = JournalMarks.insulinSeries(j, t0, t0 + 6 * 3_600_000L, includeBolus = true, basalMode = BasalChartMode.ACTIVITY_RATE)
        assertTrue(rateMode.maxBasalRate > 0.1)
        assertTrue(rateMode.peaks.any { it.kind == InsulinKind.BASAL && it.isRatePerHour })
        assertTrue(JournalMarks.basalRateAt(rateMode.points, t0 + 2 * 3_600_000L) > 0.05)

        val markerOnly = JournalMarks.insulinSeries(j, t0, t0 + 6 * 3_600_000L, includeBolus = false, basalMode = BasalChartMode.MARKER_ONLY)
        assertEquals(1, markerOnly.basalMarkers.size)
        assertTrue(markerOnly.peaks.none { it.kind == InsulinKind.BASAL })

        val onlyBolus = JournalMarks.insulinSeries(j, t0, t0 + 6 * 3_600_000L, includeBolus = true, basalMode = BasalChartMode.OFF)
        assertTrue(onlyBolus.points.all { it.basalIob == 0.0 && it.basalRatePerHour == 0.0 })
        assertTrue(onlyBolus.basalMarkers.isEmpty())
        assertEquals(6.0, onlyBolus.maxUnits, 1e-6)

        val interp = JournalMarks.insulinAt(both.points, t0 + 60 * 60_000L)
        assertEquals(6.0, interp.first, 0.2)
        assertTrue(interp.second > 0.0)
    }
}
