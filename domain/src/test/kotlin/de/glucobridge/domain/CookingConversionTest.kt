package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookingConversionTest {

    @Test
    fun cookingEstimator_matches_common_foods_and_skips_cooked_or_canned() {
        val pasta = CookingEstimator.estimate("Barilla Spaghetti", 71.0)
        assertNotNull(pasta)
        assertEquals(2.3, pasta!!.factor, 0.01)

        val wholePasta = CookingEstimator.estimate("Alnatura Vollkornpenne", 66.0)
        assertNotNull(wholePasta)
        assertEquals(2.2, wholePasta!!.factor, 0.01)

        val rice = CookingEstimator.estimate("Oryza Basmatireis", 78.0)
        assertNotNull(rice)
        assertEquals(2.7, rice!!.factor, 0.01)

        val potatoes = CookingEstimator.estimate("Festkochende Kartoffeln", 15.0)
        assertNotNull(potatoes)
        assertEquals(1.0, potatoes!!.factor, 0.01)

        // Bereits gekocht, Konserve oder zu niedriger KH-Gehalt (z. B. Linsensuppe) duerfen nicht doppelt konvertiert werden
        assertNull(CookingEstimator.estimate("Spaghetti gekocht", 30.0))
        assertNull(CookingEstimator.estimate("Kichererbsen (Dose, abgetropft)", 16.0))
        assertNull(CookingEstimator.estimate("Linsensuppe", 8.0))
    }

    @Test
    fun parseAiFactor_and_estimateFromSibling_validate_bounds() {
        assertEquals(2.35, CookingEstimator.parseAiFactor("Etwa 2,35x")!!, 0.001)
        assertEquals(2.4, CookingEstimator.parseAiFactor("2.4")!!, 0.001)
        assertNull(CookingEstimator.parseAiFactor("9.5"))
        assertNull(CookingEstimator.parseAiFactor("-"))

        val cookedBls = Food("bls1", "Reis poliert, gekocht", 28.0, source = FoodSource.BLS)
        val est = CookingEstimator.estimateFromSibling(78.0, cookedBls)
        assertNotNull(est)
        assertEquals(CookFactorSource.REFERENCE, est!!.source)
        assertEquals(2.79, est.factor, 0.01)
    }

    @Test
    fun food_and_journalCodec_roundTrip_with_legacy_compatibility() {
        val pasta = Food(
            id = "f1",
            name = "Spaghetti",
            carbsPer100g = 71.0,
            fatPer100g = 2.0,
            proteinPer100g = 12.0,
            fiberPer100g = 3.0,
            cookFactor = 2.4,
            cookRawGrams = 250.0,
            cookPreparedGrams = 600.0,
            cookFactorSource = CookFactorSource.USER,
            defaultCooked = true,
            pendingRawGrams = 200.0
        )
        assertEquals(29.58, pasta.cookedCarbsPer100g()!!, 0.02)
        assertEquals(pasta.cookedCarbsPer100g()!!, pasta.effectiveCarbsPer100g(true), 0.001)
        assertEquals(71.0, pasta.effectiveCarbsPer100g(false), 0.001)

        val encoded = JournalCodec.foodLine(pasta)
        val decoded = JournalCodec.parseFood(encoded)
        assertEquals(pasta, decoded)

        // Legacy-17-Feld-Zeile ohne Koch-Felder bleibt lesbar
        val legacyLine = listOf("f_old", "Apfel", "11.4", "Stück", "150", "1", "BLS", "", "3", "1000", "0.2", "0.3", "52", "SNACK", "0", "10.0", "2.0").joinToString("\t")
        val legacyFood = JournalCodec.parseFood(legacyLine)!!
        assertNull(legacyFood.cookFactor)
        assertFalse(legacyFood.defaultCooked)
        assertNull(legacyFood.pendingRawGrams)

        // MealItem.cooked round-trip
        val meal = Meal("m1", 100_000L, listOf(MealItem("Spaghetti", 200.0, 29.6, "f1", cooked = true)))
        val decodedMeal = JournalCodec.parseMeal(JournalCodec.mealLine(meal))!!
        assertTrue(decodedMeal.items.single().cooked)
    }

    @Test
    fun itemsNutrition_scales_macros_when_item_is_cooked() {
        val pasta = Food(
            id = "f1",
            name = "Spaghetti",
            carbsPer100g = 72.0,
            sugarPer100g = 3.6,
            fiberPer100g = 4.8,
            fatPer100g = 2.4,
            proteinPer100g = 12.0,
            kcalPer100g = 360.0,
            cookFactor = 2.4,
            cookFactorSource = CookFactorSource.USER
        )
        val item = MealItem("Spaghetti", 240.0, 30.0, "f1", cooked = true) // 240 g gekocht = 100 g roh
        val n = ContextDetector.itemsNutrition(listOf(item), mapOf("f1" to pasta))
        assertEquals(72.0, n.carbs, 0.01)
        assertEquals(3.6, n.sugar!!, 0.01)
        assertEquals(4.8, n.fiber!!, 0.01)
        assertEquals(2.4, n.fat!!, 0.01)
        assertEquals(12.0, n.protein!!, 0.01)
        assertEquals(360.0, n.kcal!!, 0.01)
    }

    @Test
    fun mergeOwnFoods_preserves_user_cookFactor_and_exportFoodsCsv_writes_cooked_columns() {
        val f1 = Food("f1", "Spaghetti", 71.0, cookFactor = 2.3, cookFactorSource = CookFactorSource.REFERENCE)
        val f2 = Food("f2", "Spaghetti", 71.0, cookFactor = 2.45, cookRawGrams = 200.0, cookPreparedGrams = 490.0, cookFactorSource = CookFactorSource.USER, defaultCooked = true, pendingRawGrams = 150.0)
        val merged = FoodDedupe.mergeOwnFoods(listOf(f1, f2)).foods.single()
        assertEquals(2.45, merged.cookFactor!!, 0.001)
        assertEquals(CookFactorSource.USER, merged.cookFactorSource)
        assertTrue(merged.defaultCooked)
        assertEquals(150.0, merged.pendingRawGrams!!, 0.01)

        val csv = JournalExport.foodsCsv(listOf(merged))
        assertTrue(csv.contains("cooked_carbs_per_100g"))
        assertTrue(csv.contains("28.98"))
        assertTrue(csv.contains("2.45"))
        assertTrue(csv.contains("USER"))
    }
}
