package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMealParserTest {

    @Test
    fun parses_direct_carb_phrases() {
        val r1 = VoiceMealParser.parse("45 Gramm Kohlenhydrate", Journal())
        assertEquals(45.0, r1.totalCarbs, 0.1)
        assertEquals(1, r1.items.size)

        val r2 = VoiceMealParser.parse("Ich esse gerade 22,5 g KH", Journal())
        assertEquals(22.5, r2.totalCarbs, 0.1)
    }

    @Test
    fun matches_saved_favorite_dish_including_sea_and_split() {
        val pasta = MealTemplate(
            id = "tpl_pasta",
            name = "Vollkornpasta",
            items = listOf(MealItem("Spaghetti", 200.0, 26.0)),
            favorite = true,
            uses = 8,
            defaultSeaMin = 15,
            defaultSplitSpec = "60:0,40:120"
        )
        val res = VoiceMealParser.parse("Vollkornpasta", Journal(templates = listOf(pasta)))
        assertEquals("tpl_pasta", res.templateId)
        assertEquals(52.0, res.totalCarbs, 0.1)
        assertEquals(15, res.defaultSeaMin)
        assertEquals("60:0,40:120", res.defaultSplitSpec)
    }

    @Test
    fun parses_multi_item_german_speech_with_pieces_and_grams() {
        val bread = Food(
            id = "f_bread",
            name = "Vollkornbrot",
            carbsPer100g = 42.0,
            portionGrams = 50.0,
            portionName = "Scheibe"
        )
        val banana = Food(
            id = "f_banana",
            name = "Banane",
            carbsPer100g = 20.0,
            portionGrams = 120.0,
            portionName = "Stück"
        )
        val res = VoiceMealParser.parse(
            "Ich esse 2 Scheiben Vollkornbrot und eine Banane",
            Journal(foods = listOf(bread, banana))
        )
        // 2 * 50g * 42% = 42g + 120g * 20% = 24g -> 66.0g
        assertEquals(2, res.items.size)
        assertEquals(66.0, res.totalCarbs, 0.2)
    }

    @Test
    fun scales_items_and_uses_ai_fallback_when_rules_find_no_match() {
        val j = Journal()
        val ai = listOf(RecognizedFood("Kaiserschmarrn", grams = 250.0, cooked = true, carbsPer100g = 28.0))
        val res = VoiceMealParser.parse("Irgendein unbekanntes Gericht", j, aiFoods = ai)
        assertEquals(70.0, res.totalCarbs, 0.1)
        assertTrue(res.estimated)

        val scaled = VoiceMealParser.scaleItemsToCarbs(res.items, 35.0)
        assertEquals(35.0, scaled.sumOf { it.carbs }, 0.2)
    }
}
