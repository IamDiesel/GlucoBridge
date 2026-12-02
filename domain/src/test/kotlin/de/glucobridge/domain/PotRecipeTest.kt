package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PotRecipeTest {

    @Test
    fun yieldPer100g_handlesReduction_andSwelling_withMacroScaling() {
        val pasta = Food(
            id = "f_pasta",
            name = "Vollkornpasta",
            carbsPer100g = 62.0,
            sugarPer100g = 3.0,
            fiberPer100g = 8.0,
            fatPer100g = 2.0,
            proteinPer100g = 12.0,
            kcalPer100g = 340.0
        )
        val sauce = Food(
            id = "f_sauce",
            name = "Tomatensauce",
            carbsPer100g = 6.0,
            sugarPer100g = 4.0,
            fiberPer100g = 1.5,
            fatPer100g = 3.0,
            proteinPer100g = 2.0,
            kcalPer100g = 60.0
        )
        val foods = mapOf(pasta.id to pasta, sauce.id to sauce)
        // Rohzutaten: 200 g Pasta + 500 g Sauce = 700 g (124 + 30 = 154 g KH)
        val items = listOf(
            MealItem("Vollkornpasta", 200.0, 62.0, pasta.id),
            MealItem("Tomatensauce", 500.0, 6.0, sauce.id)
        )

        // Fall A: Einkochen auf 600 g -> Dichte steigt: 154 / 6 = 25,67 g KH / 100 g
        val reduced = PotCalculator.yieldPer100g(items, 600.0, foods)!!
        assertEquals(700.0, reduced.rawTotalGrams, 0.01)
        assertEquals(154.0, reduced.totalCarbs, 0.01)
        assertEquals(154.0 / 6.0, reduced.carbsPer100g, 0.01)
        assertEquals((6.0 + 20.0) / 6.0, reduced.sugarPer100g!!, 0.01)
        assertEquals((16.0 + 7.5) / 6.0, reduced.fiberPer100g!!, 0.01)

        // Fall B: Aufquellen mit Kochwasser auf 1000 g -> Dichte sinkt auf 15,4 g KH / 100 g
        val swelled = PotCalculator.yieldPer100g(items, 1000.0, foods)!!
        assertEquals(15.4, swelled.carbsPer100g, 0.01)
    }

    @Test
    fun portionByGrams_andByCount_computeExactProportionAndNutrition() {
        val rice = Food(
            id = "f_rice",
            name = "Risotto-Reis",
            carbsPer100g = 78.0,
            fatPer100g = 1.0,
            proteinPer100g = 7.0,
            kcalPer100g = 350.0,
            sugarPer100g = 0.5,
            fiberPer100g = 1.2
        )
        val parmesan = Food(
            id = "f_cheese",
            name = "Parmesan",
            carbsPer100g = 0.0,
            fatPer100g = 28.0,
            proteinPer100g = 32.0,
            kcalPer100g = 380.0
        )
        val foods = mapOf(rice.id to rice, parmesan.id to parmesan)
        val items = listOf(
            MealItem("Risotto-Reis", 300.0, 78.0, rice.id), // 234 g KH
            MealItem("Parmesan", 100.0, 0.0, parmesan.id)    // 28 g Fett, 32 g Eiweiss
        )
        val yieldGrams = 1200.0

        val byGrams = PotCalculator.portionByGrams(items, yieldGrams, 300.0, foods)!!
        assertEquals(0.25, byGrams.fraction, 0.0001)
        assertEquals(58.5, byGrams.carbs, 0.01)
        assertEquals(7.75, byGrams.nutrition.fat!!, 0.01) // (3 + 28) * 0.25
        assertEquals(13.25, byGrams.nutrition.protein!!, 0.01) // (21 + 32) * 0.25

        val byCount = PotCalculator.portionByCount(items, yieldGrams, totalPortions = 4.0, foodsById = foods)!!
        assertEquals(byGrams.portionGrams, byCount.portionGrams, 0.01)
        assertEquals(byGrams.carbs, byCount.carbs, 0.01)
    }

    @Test
    fun netWeightFromTare_validatesInputs() {
        assertEquals(1420.0, PotCalculator.netWeightFromTare(2100.0, 680.0)!!, 0.01)
        assertEquals(500.0, PotCalculator.netWeightFromTare(500.0, 0.0)!!, 0.01)
        assertNull(PotCalculator.netWeightFromTare(600.0, 600.0))
        assertNull(PotCalculator.netWeightFromTare(500.0, 700.0))
        assertNull(PotCalculator.netWeightFromTare(500.0, -10.0))
    }

    @Test
    fun journalCodec_roundTripsPotTemplate_andLegacyFormat() {
        val tpl = MealTemplate(
            id = "tpl_bolog",
            name = "Bolognese",
            items = listOf(
                MealItem("Passierte Tomaten", 500.0, 4.0, "f1"),
                MealItem("Rinderhack", 400.0, 0.0, "f2")
            ),
            uses = 3,
            lastUsed = 1_700_000_000_000L,
            tags = setOf(MealTag.NOON, MealTag.EVENING),
            favorite = true,
            yieldGrams = 1150.0,
            defaultPortionGrams = 350.0,
            potTareGrams = 720.0
        )
        val line = JournalCodec.templateLine(tpl)
        val parsed = JournalCodec.parseTemplate(line)!!
        assertTrue(parsed.isPotRecipe)
        assertEquals(1150.0, parsed.yieldGrams!!, 0.01)
        assertEquals(350.0, parsed.defaultPortionGrams!!, 0.01)
        assertEquals(720.0, parsed.potTareGrams!!, 0.01)
        assertEquals(tpl.carbs * (350.0 / 1150.0), parsed.displayCarbs, 0.01)

        // Rueckwaertskompatibel mit altem 7-Felder-Format
        val legacyLine = listOf(
            "tpl_old", "Frühstück", "Haferflocken\u001F60.0\u001F60.0\u001Ff0", "5", "0", "M", "1"
        ).joinToString("\t")
        val legacy = JournalCodec.parseTemplate(legacyLine)!!
        assertFalse(legacy.isPotRecipe)
        assertNull(legacy.yieldGrams)
        assertNull(legacy.defaultPortionGrams)
        assertNull(legacy.potTareGrams)
    }

    @Test
    fun contextDetector_resolvesPotNutrition_andAlcoholFromPotTemplate() {
        val lentils = Food(id = "f_len", name = "Linsen", carbsPer100g = 50.0, fatPer100g = 2.0, proteinPer100g = 24.0)
        val wine = Food(id = "f_wine", name = "Rotwein", carbsPer100g = 2.0, kcalPer100g = 80.0)
        val potTpl = MealTemplate(
            id = "tpl_stew",
            name = "Linsentopf",
            items = listOf(
                MealItem("Linsen", 200.0, 50.0, lentils.id),
                MealItem("Rotwein", 200.0, 2.0, wine.id)
            ),
            yieldGrams = 1000.0,
            defaultPortionGrams = 400.0
        )
        val portionItem = MealItem("Linsentopf", 400.0, 10.4, MealItem.potRef(potTpl.id))
        val meal = Meal(id = "m_pot", time = 1_700_000_000_000L, items = listOf(portionItem), name = "Linsentopf", templateId = potTpl.id)

        val templatesMap = mapOf(potTpl.id to potTpl)
        val foodsMap = mapOf(lentils.id to lentils, wine.id to wine)
        val nut = ContextDetector.mealNutrition(meal, foodsMap, templatesMap)
        assertEquals(41.6, nut.carbs, 0.01)
        assertEquals(1.6, nut.fat!!, 0.01)     // 200g/100g * 2g * 0.4
        assertEquals(19.2, nut.protein!!, 0.01) // 200g/100g * 24g * 0.4
        assertEquals(64.0, nut.kcal!!, 0.01)    // 200g/100g * 80kcal * 0.4

        assertTrue(ContextDetector.containsAlcohol(meal, templatesMap))
        assertNotNull(portionItem.potTemplateId)
    }
}
