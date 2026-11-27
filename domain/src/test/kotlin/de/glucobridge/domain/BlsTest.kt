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
        assertEquals(listOf("Broccoli roh", "Broccoliauflauf", "Broccoli gekocht", "Broccoli gedünstet"), names("Brokkoli"))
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
}
