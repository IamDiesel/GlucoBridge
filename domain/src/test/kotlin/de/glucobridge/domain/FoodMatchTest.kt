package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodMatchTest {
    private val bls = listOf(
        BlsFood("G1", "Broccoli roh", 2.3), BlsFood("G2", "Broccoli gekocht", 2.5), BlsFood("G3", "Broccoli gedünstet", 2.5),
        BlsFood("G4", "Broccoli gedünstet, mit gerösteten Mandelblättchen", 2.5), BlsFood("G5", "Broccoliauflauf", 3.2),
        BlsFood("G6", "Broccoli tiefgefroren, gekocht", 2.5),
        BlsFood("K1", "Kartoffel geschält, roh", 17.9), BlsFood("K2", "Kartoffeln geschält, gekocht", 15.0),
        BlsFood("K3", "Kartoffeln geschält, roh gebraten", 22.6),
        BlsFood("F1", "Banane roh", 15.9), BlsFood("F2", "Bananenchips frittiert, gesüßt", 49.4),
        BlsFood("M1", "Rind Hackfleisch, roh", 0.0), BlsFood("M2", "Rind Hackfleisch, gebraten", 0.0),
        BlsFood("X1", "Gewürzgurken Konserve", 1.5), BlsFood("R1", "Reis poliert, roh", 77.1), BlsFood("R2", "Reis poliert, gekocht", 26.0)
    )
    private val own = listOf(
        Food("f1", "Corny - Schoko-Banane", 64.0, favorite = true, uses = 9),
        Food("f2", "Brokkoli (Kaufland)", 7.0, uses = 1)
    )

    @Test fun state_and_base_name() {
        assertEquals(Prep.RAW, FoodMatcher.prepOf("Kartoffel geschält, roh"))
        assertEquals(Prep.COOKED, FoodMatcher.prepOf("Broccoli gedünstet (mit Fett und Salz)"))
        assertEquals(Prep.COOKED, FoodMatcher.prepOf("Kartoffeln geschält, roh gebraten"))
        assertEquals(Prep.COOKED, FoodMatcher.prepOf("Gekochter Reis"))
        assertEquals(Prep.NONE, FoodMatcher.prepOf("Broccoliauflauf"))
        assertEquals(FoodMatcher.baseOf("Broccoli roh"), FoodMatcher.baseOf("Broccoli gekocht"))
        assertEquals(FoodMatcher.baseOf("Kartoffel geschält, roh"), FoodMatcher.baseOf("Kartoffeln geschält, gekocht"))
        assertFalse(FoodMatcher.baseOf("Broccoli tiefgefroren, gekocht") == FoodMatcher.baseOf("Broccoli gekocht"))
    }

    @Test fun sibling_switches_between_raw_and_cooked() {
        assertEquals("Broccoli gekocht", FoodMatcher.sibling("Broccoli roh", bls)?.name)
        assertEquals("Broccoli roh", FoodMatcher.sibling("Broccoli gedünstet", bls)?.name)
        assertEquals("Kartoffeln geschält, gekocht", FoodMatcher.sibling("Kartoffel geschält, roh", bls)?.name)
        assertEquals("Kartoffel geschält, roh", FoodMatcher.sibling("Kartoffeln geschält, gekocht", bls)?.name)
        assertNull(FoodMatcher.sibling("Broccoliauflauf", bls))
        assertNull(FoodMatcher.sibling("Banane roh", bls))
    }

    @Test fun own_food_first_but_only_when_the_name_really_fits() {
        // eigenes Lebensmittel, dessen Name mit dem Gesuchten beginnt
        val broccoli = FoodMatcher.match("Brokkoli", true, own, bls)
        assertEquals("Brokkoli (Kaufland)", broccoli.best?.food?.name)
        assertTrue(broccoli.best!!.own)
        assertEquals("Broccoli gekocht", broccoli.others.first().food.name)
        // "Corny - Schoko-Banane" ist keine Banane: der BLS gewinnt, der Riegel bleibt zur Auswahl
        val banana = FoodMatcher.match("Banane", true, own, bls)
        assertEquals("Banane roh", banana.best?.food?.name)
        assertFalse(banana.best!!.own)
        assertTrue(banana.others.any { it.food.name == "Corny - Schoko-Banane" })
    }

    @Test fun bls_entry_in_the_wanted_state() {
        assertEquals("Broccoli gekocht", FoodMatcher.match("Brokkoli", true, emptyList(), bls).best?.food?.name)
        assertEquals("Broccoli roh", FoodMatcher.match("Brokkoli", false, emptyList(), bls).best?.food?.name)
        // der Name nennt den Zustand selbst
        assertEquals("Reis poliert, gekocht", FoodMatcher.match("Gekochter Reis", null, emptyList(), bls).best?.food?.name)
        assertEquals("Reis poliert, roh", FoodMatcher.match("Reis (roh)", true, emptyList(), bls).best?.food?.name)
        assertEquals("Kartoffeln geschält, gekocht", FoodMatcher.match("Kartoffeln", true, emptyList(), bls).best?.food?.name)
        // kurzer Name, der das Gesuchte als ganzes Wort enthaelt
        assertEquals("Rind Hackfleisch, gebraten", FoodMatcher.match("Hackfleisch", true, emptyList(), bls).best?.food?.name)
    }

    @Test fun nothing_sure_means_estimate() {
        // "Gewürzgurken" ist nicht "Gewürze": kein sicherer Treffer, aber zur Auswahl
        val spice = FoodMatcher.match("Gewürze", true, own, bls)
        assertNull(spice.best)
        assertEquals(listOf("Gewürzgurken Konserve"), spice.others.map { it.food.name })

        val estimated = FoodMatcher.itemFor(RecognizedFood("Gewürze", 10.0, true, 20.0), own, bls)
        assertTrue(estimated.isEstimated)
        assertEquals(2.0, estimated.carbs, 1e-9)
        assertTrue(FoodMatcher.itemFor(RecognizedFood("Dingsbums", null), own, bls).isEstimated)

        val sure = FoodMatcher.itemFor(RecognizedFood("Tomaten", 100.0), own, bls + BlsFood("T1", "Tomate gekocht", 2.6))
        assertFalse(sure.isEstimated)
        assertEquals("Tomate gekocht", sure.name)
        assertEquals("", sure.foodId)
        assertEquals(2.6, sure.carbs, 1e-9)

        val mine = FoodMatcher.itemFor(RecognizedFood("Brokkoli", null), own, bls)
        assertEquals("f2", mine.foodId)
        assertEquals(100.0, mine.grams, 1e-9)
    }

    @Test fun photo_answer_with_state_and_carbs() {
        val r = PhotoAnswer.parse("Reis; 150; cooked; 28\nTomaten; 100 g; raw; 3,5\nHackfleisch; 200; gebraten\nBrot; 50")
        assertEquals(RecognizedFood("Reis", 150.0, true, 28.0), r[0])
        assertEquals(RecognizedFood("Tomaten", 100.0, false, 3.5), r[1])
        assertEquals(RecognizedFood("Hackfleisch", 200.0, true, null), r[2])
        assertEquals(RecognizedFood("Brot", 50.0, null, null), r[3])
        assertEquals(null, PhotoAnswer.parse("Zucker; 10; raw; 250").single().carbsPer100g)
        // erste Zeile: der Name des Gerichts - kein Lebensmittel
        val whole = PhotoAnswer.result("Gericht: Spaghetti Bolognese\nSpaghetti; 200; cooked; 28\nHackfleisch; 120; cooked; 0")
        assertEquals("Spaghetti Bolognese", whole.dish)
        assertEquals(listOf("Spaghetti", "Hackfleisch"), whole.foods.map { it.name })
        assertEquals("", PhotoAnswer.result("Gericht: -\nApfel; 150; raw; 12").dish)
        assertEquals("", PhotoAnswer.result("Apfel; 150").dish)
        assertEquals("Linsensuppe", PhotoAnswer.dish("**Gericht:** Linsensuppe."))
    }

    @Test fun adjective_noun_does_not_misfire_and_baseOf_handles_leading_state() {
        val drinks = listOf(BlsFood("T1", "Grüner Tee (Getränk)", 0.0), BlsFood("G9", "Rote Grütze", 15.0))
        assertNull(FoodMatcher.match("Grüner Salat", null, emptyList(), drinks).best)
        assertNull(FoodMatcher.match("Rote Paprika", null, emptyList(), drinks).best)

        assertEquals("reis", FoodMatcher.baseOf("Gekochter Reis"))
        assertEquals("Reis poliert, roh", FoodMatcher.sibling("Gekochter Reis", bls)?.name)
    }

    @Test fun cook_rank_inflected_and_many_compounds_do_not_crowd_out_best() {
        val potatoes = listOf(BlsFood("K1", "Kartoffeln frittierte", 28.0), BlsFood("K2", "Kartoffeln gekochte", 15.0))
        assertEquals("Kartoffeln gekochte", FoodMatcher.match("Kartoffeln", true, emptyList(), potatoes).best?.food?.name)

        val riceList = (1..30).map { BlsFood("RK$it", "Reiskuchen Sorte $it", 80.0) } + BlsFood("R2", "Reis poliert, gekocht", 26.0)
        assertEquals("Reis poliert, gekocht", FoodMatcher.match("Reis", true, emptyList(), riceList).best?.food?.name)
    }

    @Test fun default_portions_and_synonyms_for_bls() {
        assertEquals(150.0, DefaultPortions.gramsFor("Apfel roh")!!, 1e-9)
        assertEquals(250.0, DefaultPortions.gramsFor("Apfelsaft")!!, 1e-9)
        assertNull(DefaultPortions.gramsFor("Eisbergsalat"))
        assertNull(DefaultPortions.gramsFor("Weintraube roh"))
        assertEquals(180.0, DefaultPortions.gramsFor("Reis poliert, gekocht")!!, 1e-9)
        assertNull(DefaultPortions.gramsFor("Reis poliert, roh"))

        val saladItem = FoodMatcher.itemFor(RecognizedFood("Eisbergsalat", null), emptyList(), listOf(BlsFood("E1", "Eisbergsalat roh", 1.5)))
        assertEquals(100.0, saladItem.grams, 1e-9)
        val appleItem = FoodMatcher.itemFor(RecognizedFood("Apfel", null), emptyList(), listOf(BlsFood("A1", "Apfel roh", 11.4)))
        assertEquals(150.0, appleItem.grams, 1e-9)

        val fries = listOf(BlsFood("P1", "Kartoffel frittiert", 32.0))
        assertEquals("Kartoffel frittiert", FoodMatcher.match("Pommes", true, emptyList(), fries).best?.food?.name)
    }

    @Test fun favorites_search_matches_dish_ingredients() {
        val tpl = MealTemplate(
            "t1", "Mein Frühstück",
            listOf(MealItem("Haferflocken", 50.0, 58.0), MealItem("Heidelbeeren", 80.0, 9.0)),
            favorite = true
        )
        val hits = Favorites.search(Journal(templates = listOf(tpl)), "Heidelbeeren", null)
        assertEquals(listOf("Mein Frühstück"), hits.map { it.name })
    }

    @Test fun own_food_with_leading_prep_still_wins_exact_query() {
        val myOwn = listOf(Food("fr1", "Gekochter Reis", 26.0, uses = 2)) + own
        val m = FoodMatcher.match("Reis", true, myOwn, bls)
        assertTrue(m.best!!.own)
        assertEquals("fr1", m.best!!.food.id)
    }
}
