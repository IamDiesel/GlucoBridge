package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlsTest {
    private fun parse(vararg rows: List<String>): BlsParse = BlsParser().apply { rows.forEach { row(it) } }.result()

    private val header = listOf("BLS Code", "Lebensmittelbezeichnung", "Food name", "Energie (Kilokalorien) [kcal/100g]", "Wasser [g/100g]",
        "Protein [g/100g]", "Fett [g/100g]", "Kohlenhydrate, verfügbar [g/100g]", "Kohlenhydrate, gesamt [g/100g]")

    @Test fun columns_are_found_by_header_not_position() {
        val r = parse(
            listOf("Bundeslebensmittelschlüssel 4.0"), header,
            listOf("F503100", "Banane roh", "Banana raw", "93", "74,0", "1,1", "0,2", "20,0", "22,0"),
            listOf("C133000", "Reis poliert gekocht", "Rice cooked", "112", "70", "2.2", "0.2", "24.7", "25"),
            listOf("", "Zwischenzeile ohne Code"),
            listOf("X999999", "Ohne Kohlenhydratwert", "No value", "10", "1", "1", "1", "", "")
        )
        assertEquals(2, r.foods.size)
        val banana = r.foods[0]
        assertEquals("Banane roh", banana.name)
        assertEquals(20.0, banana.carbsPer100g, 1e-9)
        assertEquals(0.2, banana.fatPer100g!!, 1e-9)
        assertEquals(1.1, banana.proteinPer100g!!, 1e-9)
        assertEquals(93.0, banana.kcalPer100g!!, 1e-9)
        assertTrue(r.info.contains("Spalte H"))
        assertEquals(FoodSource.BLS, banana.toFood().source)
    }

    @Test fun falls_back_to_plain_carbohydrate_column_and_reports_missing_one() {
        val r = parse(listOf("Code", "Name", "Name engl.", "Kohlenhydrate"), listOf("B100000", "Brot", "Bread", "45,5"))
        assertEquals(45.5, r.foods.single().carbsPer100g, 1e-9)
        val none = parse(listOf("Code", "Name", "Name engl.", "Wasser"), listOf("B100000", "Brot", "Bread", "45,5"))
        assertTrue(none.foods.isEmpty())
        assertTrue(none.info.contains("Überschriften"))
        assertTrue(parse(listOf("nur", "Text")).foods.isEmpty())
    }

    @Test fun storage_line_and_search_order() {
        val foods = listOf(
            BlsFood("A1", "Vollkornbrot mit Banane", 40.0), BlsFood("A2", "Banane roh", 20.0, 0.2, 1.1, 93.0),
            BlsFood("A3", "Bananenchips", 58.0), BlsFood("A4", "Obstsalat (Banane, Apfel)", 12.0), BlsFood("A5", "Apfel roh", 11.0)
        )
        assertEquals(foods, foods.map { Bls.parseLine(Bls.line(it)) })
        assertEquals(listOf("Banane roh", "Bananenchips", "Vollkornbrot mit Banane", "Obstsalat (Banane, Apfel)"), Bls.search(foods, "banane").map { it.name })
        assertEquals(listOf("Banane roh"), Bls.search(foods, "banane roh").map { it.name })
        assertTrue(Bls.search(foods, "x").isEmpty())
        assertEquals(2, Bls.search(foods, "roh", limit = 2).size)
    }

    @Test fun online_hits_are_ordered_by_how_well_the_name_fits() {
        fun f(name: String, code: String = "") = Food("", name, 10.0, barcode = code)
        val hits = listOf(
            f("Gerble - Cookie Flavored w/ Banana"), f("Corny Schoko-Banane", "1"), f("Bio et équitable (Carrefour BIO)"),
            f("Bananenchips"), f("Banane Bio lose", "2"), f("Corny Schoko-Banane", "1"), f("Smoothie Erdbeer Banane")
        )
        assertEquals(
            listOf("Banane Bio lose", "Corny Schoko-Banane", "Smoothie Erdbeer Banane", "Bananenchips", "Gerble - Cookie Flavored w/ Banana", "Bio et équitable (Carrefour BIO)"),
            FoodSearch.rank(hits, "Banane").map { it.name }
        )
        assertEquals(6, FoodSearch.rank(hits, "").size)
    }

    /** Der BLS schreibt "Broccoli", die Foto-Erkennung "Brokkoli" - die Suche darf daran nicht scheitern. */
    @Test fun search_ignores_spelling_and_plural() {
        val foods = listOf(
            BlsFood("G1", "Broccoli roh", 2.3), BlsFood("G2", "Broccoli gekocht", 2.5), BlsFood("G3", "Broccoli gedünstet", 2.5),
            BlsFood("G4", "Broccoliauflauf", 3.2), BlsFood("K1", "Kartoffel geschält, roh", 17.9), BlsFood("K2", "Kartoffeln geschält, gekocht", 15.0),
            BlsFood("T1", "Tomate roh", 2.6), BlsFood("T2", "Tee schwarz (Getränk)", 0.0), BlsFood("S1", "Spaghetti gekocht", 25.0),
            BlsFood("S2", "Grundsoße hell", 6.0), BlsFood("J1", "Joghurt 3,5 % Fett", 4.0)
        )
        fun names(q: String) = Bls.search(foods, q).map { it.name }
        assertEquals(listOf("Broccoli roh", "Broccoli gekocht", "Broccoli gedünstet", "Broccoliauflauf"), names("Brokkoli"))
        assertEquals(listOf("Broccoli gekocht"), names("Brokkoli gekocht"))
        assertEquals(listOf("Broccoli roh"), names("brokoli roh"))
        // kein Name traegt beide Woerter: das erste zaehlt allein
        assertEquals(4, names("Brokkoli frittiert").size)
        // Mehrzahl: genaue Treffer zuerst, dann die ueber die Grundform
        assertEquals(listOf("Kartoffeln geschält, gekocht", "Kartoffel geschält, roh"), names("Kartoffeln"))
        assertEquals(listOf("Tomate roh"), names("Tomaten"))
        assertEquals(listOf("Tee schwarz (Getränk)"), names("Tee"))
        assertEquals(listOf("Spaghetti gekocht"), names("Spagetti"))
        assertEquals(listOf("Grundsoße hell"), names("sosse"))
        assertEquals(listOf("Joghurt 3,5 % Fett"), names("Jogurt"))
        assertEquals("milch", FoodSearch.fold("Milch"))
        assertTrue(FoodSearch.matches("Brokkoli (Kaufland)", "Broccoli"))
        assertTrue(FoodSearch.matches("Corny - Schoko-Banane", "bananen"))
        assertTrue(FoodSearch.matches("Äpfel", "ä"))
        assertFalse(FoodSearch.matches("Tomate roh", "Tee"))
    }

    @Test fun sanitizes_control_chars_and_parses_fiber_sugar_and_legacy_lines() {
        val dirty = BlsFood("C1", "Reis\r\n\tgekocht", 25.0, 0.2, 2.2, 112.0, 1.4, 0.3)
        val parsed = Bls.parseLine(Bls.line(dirty))!!
        assertEquals("Reis   gekocht", parsed.name)
        assertEquals(1.4, parsed.fiberPer100g!!, 1e-9)
        assertEquals(0.3, parsed.sugarPer100g!!, 1e-9)

        val legacy = Bls.parseLine("A1\tBanane roh\t20.0\t0.2\t1.1\t93.0")!!
        assertEquals(20.0, legacy.carbsPer100g, 1e-9)
        assertEquals(93.0, legacy.kcalPer100g!!, 1e-9)
        assertEquals(null, legacy.fiberPer100g)
        assertEquals(null, legacy.sugarPer100g)

        val res = parse(
            listOf("BLS Code", "Lebensmittelbezeichnung", "Kohlenhydrate, verfügbar [g/100g]", "Ballaststoffe, gesamt [g/100g]", "Zucker gesamt [g/100g]"),
            listOf("F503100", "Banane roh", "20,0", "1,8", "12,2")
        )
        val banana = res.foods.single()
        assertEquals(1.8, banana.fiberPer100g!!, 1e-9)
        assertEquals(12.2, banana.sugarPer100g!!, 1e-9)
    }

    @Test fun stems_diacritics_synonyms_and_multiword_head() {
        val foods = listOf(
            BlsFood("A1", "Apfel roh", 11.4), BlsFood("N1", "Haselnuss", 10.0),
            BlsFood("S1", "Apfelsaft", 10.5), BlsFood("W1", "Bratwurst", 0.5),
            BlsFood("E1", "Hühnerei gekocht", 0.7), BlsFood("T1", "Teigwaren gekocht", 25.0),
            BlsFood("P1", "Kartoffel frittiert", 32.0), BlsFood("S2", "Grundsoße hell", 6.0),
            BlsFood("K3", "Kartoffelbrei", 14.0), BlsFood("H1", "Rind Hackfleisch, roh", 0.0),
            BlsFood("T2", "Grüner Tee (Getränk)", 0.0), BlsFood("S3", "Kopfsalat", 1.1),
            BlsFood("R1", "Reis poliert, gekocht", 26.0), BlsFood("C1", "Corny Schoko-Banane", 64.0)
        )
        assertEquals("Apfel roh", Bls.search(foods, "Äpfel").first().name)
        assertEquals("Haselnuss", Bls.search(foods, "Nüsse").first().name)
        assertEquals("Apfelsaft", Bls.search(foods, "Säfte").first().name)
        assertEquals("Bratwurst", Bls.search(foods, "Würste").first().name)
        assertEquals("Hühnerei gekocht", Bls.search(foods, "Eier").first().name)

        assertEquals(FoodSearch.fold("Joghurt"), FoodSearch.fold("Yoghurt"))
        assertTrue(FoodSearch.matches("Crème fraîche", "Creme fraiche"))
        assertEquals("Reis poliert, gekocht", Bls.search(foods, "Reis (gekocht)").first().name)
        assertEquals("Corny Schoko-Banane", Bls.search(foods, "Schoko-Banane").first().name)

        assertEquals("Teigwaren gekocht", Bls.search(foods, "Nudeln").first().name)
        assertEquals("Kartoffel frittiert", Bls.search(foods, "Pommes").first().name)
        assertEquals("Grundsoße hell", Bls.search(foods, "Sauce").first().name)
        assertEquals("Kartoffelbrei", Bls.search(foods, "Kartoffelpüree").first().name)
        assertEquals("Rind Hackfleisch, roh", Bls.search(foods, "Faschiertes").first().name)

        val salad = Bls.search(foods, "Grüner Salat").map { it.name }
        assertTrue("Kopfsalat" in salad)
        assertFalse("Grüner Tee (Getränk)" in salad)
    }

    @Test fun swiss_food_parser_handles_blv_columns_spuren_and_synonyms() {
        val p = SwissFoodParser()
        p.row(listOf("Schweizer Nährwertdatenbank – Generische Lebensmittel V 7.1"))
        p.row(listOf(""))
        p.row(
            listOf(
                "ID", "Name", "Synonyme", "Energie, Kilokalorien (kcal)", "Fett, total (g)",
                "Kohlenhydrate, verfügbar (g)", "Zucker (g)", "Nahrungsfasern (g)", "Protein (g)"
            )
        )
        p.row(listOf("10536", "Agavensirup", "Agavendicksaft", "310", "Spuren", "75,0", "68,0", "< 0,5", "k.A."))
        val res = p.result()
        val f = res.foods.single()
        assertEquals("CH10536", f.code)
        assertEquals("Agavensirup", f.name)
        assertEquals("Agavendicksaft", f.synonyms)
        assertEquals(75.0, f.carbsPer100g, 1e-9)
        assertEquals(0.0, f.fatPer100g!!, 1e-9)
        assertEquals(0.25, f.fiberPer100g!!, 1e-9)
        assertEquals(null, f.proteinPer100g)
        assertEquals(FoodSource.SWISS, f.origin)
    }

    @Test fun bls_ten_col_roundtrip_and_unified_reference_merge_with_swiss_synonyms() {
        val swissAgave = BlsFood("CH10536", "Agavensirup", 75.0, 0.5, 0.0, 310.0, 0.0, 68.0, FoodSource.SWISS, "Agavendicksaft")
        assertEquals(swissAgave, Bls.parseLine(Bls.line(swissAgave)))
        val agaveFood = swissAgave.toFood()
        assertEquals(68.0, agaveFood.sugarPer100g!!, 1e-9)
        assertEquals(0.0, agaveFood.fiberPer100g!!, 1e-9)

        val bls = listOf(BlsFood("F100100", "Apfel roh", 11.4))
        val swiss = listOf(
            BlsFood("CH1", "Apfel, roh", 11.4, fiberPer100g = 2.0, origin = FoodSource.SWISS, synonyms = "Tafelapfel"),
            BlsFood("CH2", "Apfelsaft", 10.5, origin = FoodSource.SWISS),
            BlsFood("CH3", "Apfel roh", 20.0, origin = FoodSource.SWISS),
            swissAgave
        )
        val merged = FoodDedupe.mergeReferences(bls, swiss)
        assertEquals(4, merged.size)
        val apple = merged.first()
        assertEquals(FoodSource.BLS, apple.origin)
        assertEquals(2.0, apple.fiberPer100g!!, 1e-9)
        assertEquals("Tafelapfel", apple.synonyms)

        assertEquals("Agavensirup", Bls.search(merged, "Agavendicksaft").first().name)
    }

    @Test fun dedupes_online_and_own_foods_preserving_metadata() {
        val online = FoodDedupe.dedupeOnline(
            listOf(
                Food("", "Haferflocken", 58.0, source = FoodSource.BARCODE, barcode = "4001234567890", sugarPer100g = 1.2),
                Food("", "Haferflocken", 59.0, source = FoodSource.USDA, proteinPer100g = 13.5, fiberPer100g = 10.0),
                Food("", "Apples, raw", 11.4, source = FoodSource.USDA)
            )
        )
        assertEquals(2, online.size)
        assertEquals(FoodSource.BARCODE, online[0].source)
        assertEquals(13.5, online[0].proteinPer100g!!, 1e-9)
        assertEquals(1.2, online[0].sugarPer100g!!, 1e-9)
        assertEquals(10.0, online[0].fiberPer100g!!, 1e-9)

        val merged = FoodDedupe.mergeOwnFoods(
            listOf(
                Food("f1", "Apfel, roh", 11.4, source = FoodSource.OWN, uses = 3, tags = setOf(MealTag.MORNING), verifiedAt = 100L, sugarPer100g = 10.3),
                Food("f2", "Apfel roh", 11.4, favorite = true, source = FoodSource.BLS, uses = 2, kcalPer100g = 52.0, tags = setOf(MealTag.SNACK), verifiedAt = 5_000L, fiberPer100g = 2.4)
            )
        )
        assertEquals(1, merged.removed)
        assertEquals("f2", merged.idMap["f1"])
        val win = merged.foods.single()
        assertEquals(5, win.uses)
        assertTrue(win.favorite)
        assertEquals(52.0, win.kcalPer100g!!, 1e-9)
        assertEquals(10.3, win.sugarPer100g!!, 1e-9)
        assertEquals(2.4, win.fiberPer100g!!, 1e-9)
        assertEquals(setOf(MealTag.MORNING, MealTag.SNACK), win.tags)
        assertEquals(5_000L, win.verifiedAt)

        // Transitiver Merge ueber 3 Eintraege (A<->C ueber Barcode, B<->C ueber Name+KH) + gepaarte Portion + Source-Prioritaet + KH-Bounds beim Parsen
        val transitive = FoodDedupe.mergeOwnFoods(
            listOf(
                Food("fa", "Hafer Drink A", 6.0, barcode = "4001", portionName = "Glas", portionGrams = 200.0, source = FoodSource.OWN),
                Food("fb", "Hafer-Drink", 6.0, barcode = "4002", uses = 5, portionName = "", portionGrams = 500.0, source = FoodSource.USDA),
                Food("fc", "Hafer-Drink", 6.0, barcode = "4001", favorite = true, source = FoodSource.BARCODE, proteinPer100g = 1.0)
            )
        )
        assertEquals(2, transitive.removed)
        val tw = transitive.foods.single()
        assertEquals("fc", tw.id)
        assertEquals(FoodSource.BARCODE, tw.source)
        assertEquals("Glas", tw.portionName)
        assertEquals(200.0, tw.portionGrams, 1e-9)

        val badBls = parse(
            header,
            listOf("B100001", "Zu hoch", "Too high", "10", "1", "1", "1", "120", "120"),
            listOf("B100002", "Negativ", "Neg", "10", "1", "1", "1", "-5", "0"),
            listOf("F100003", "Apfel", "Apple", "52", "84", "0,3", "0,2", "11,4", "12")
        )
        assertEquals(listOf("F100003"), badBls.foods.map { it.code })
    }
}
