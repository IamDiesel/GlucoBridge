package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NutritionLabelParserTest {

    @Test
    fun parses_german_two_column_label_preferring_100g() {
        val ocr = """
            Nährwerte pro 100 g | pro Riegel (35 g)
            Brennwert 1980 kJ / 473 kcal | 693 kJ / 166 kcal
            Fett 22,5 g | 7,9 g
            davon gesättigte Fettsäuren 11,0 g | 3,9 g
            Kohlenhydrate 54,2 g | 19,0 g
            davon Zucker 31,4 g | 11,0 g
            Ballaststoffe 4,8 g | 1,7 g
            Eiweiß 7,3 g | 2,6 g
            Portionsgröße: 1 Riegel (35 g)
        """.trimIndent()

        val res = NutritionLabelParser.parseFreeText(ocr)
        assertEquals(54.2, res.carbsPer100g!!, 0.01)
        assertEquals(31.4, res.sugarPer100g!!, 0.01)
        assertEquals(4.8, res.fiberPer100g!!, 0.01)
        assertEquals(22.5, res.fatPer100g!!, 0.01)
        assertEquals(7.3, res.proteinPer100g!!, 0.01)
        assertEquals(473.0, res.kcalPer100g!!, 0.01)
        assertEquals(35.0, res.portionGrams!!, 0.01)
        assertEquals("Riegel", res.portionName)
    }

    @Test
    fun parses_reversed_columns_when_portion_column_comes_first() {
        val ocr = """
            Nährwertangaben pro Portion (40 g) | pro 100 g
            Kohlenhydrate 18,4 g | 46,0 g
            davon Zucker 6,0 g | 15,0 g
            Fett 3,2 g | 8,0 g
            Eiweiß 4,4 g | 11,0 g
        """.trimIndent()

        val res = NutritionLabelParser.parseFreeText(ocr)
        assertEquals(46.0, res.carbsPer100g!!, 0.01)
        assertEquals(15.0, res.sugarPer100g!!, 0.01)
        assertEquals(8.0, res.fatPer100g!!, 0.01)
        assertEquals(11.0, res.proteinPer100g!!, 0.01)
    }

    @Test
    fun converts_kj_only_energy_and_parses_english_shop_text() {
        val shopText = """
            Nutrition facts per 100g
            Energy 1674 kJ
            Fat 5.5g
            of which saturates 1.2g
            Carbohydrate 71.0 g
            of which sugars 2.3g
            Dietary fibre 6.4g
            Protein 11.2g
            Serving size: 60 g
        """.trimIndent()

        val res = NutritionLabelParser.parseFreeText(shopText)
        assertEquals(71.0, res.carbsPer100g!!, 0.01)
        assertEquals(2.3, res.sugarPer100g!!, 0.01)
        assertEquals(6.4, res.fiberPer100g!!, 0.01)
        assertEquals(5.5, res.fatPer100g!!, 0.01)
        assertEquals(11.2, res.proteinPer100g!!, 0.01)
        assertEquals(400.0, res.kcalPer100g!!, 2.0)
        assertEquals(60.0, res.portionGrams!!, 0.01)
    }

    @Test
    fun parses_structured_ai_output_merges_with_ocr_and_extracts_product_query() {
        val aiText = """
            Name: Haferkekse Zartbitter
            KH: 58,5 g
            Fett: 21 g
            Zucker: -
        """.trimIndent()
        val ocrFallback = NutritionLabelParser.parseFreeText(
            """
            Kohlenhydrate 57,0 g
            davon Zucker 24,0 g
            Eiweiß 6,5 g
            """.trimIndent()
        )
        val merged = NutritionLabelParser.merge(
            NutritionLabelParser.parseStructured(aiText, usedAi = true),
            ocrFallback
        )
        assertEquals("Haferkekse Zartbitter", merged.name)
        assertEquals(58.5, merged.carbsPer100g!!, 0.01)
        assertEquals(24.0, merged.sugarPer100g!!, 0.01)
        assertEquals(21.0, merged.fatPer100g!!, 0.01)
        assertEquals(6.5, merged.proteinPer100g!!, 0.01)
        assertTrue(merged.usedAi)

        assertEquals(
            "Alnatura Dinkel Haferkekse",
            NutritionLabelParser.parseProductQuery("Produkt: \"Alnatura Dinkel Haferkekse\"")
        )
        assertEquals(
            "Milka Alpenmilch Schokolade",
            NutritionLabelParser.parseProductQuery("none", "100 g\nMilka Alpenmilch\nSchokolade\n1,49 €")
        )
    }

    @Test
    fun validates_plausibility_errors_and_warnings() {
        val clean = NutritionLabelParser.validate(carbs = 50.0, sugar = 12.0, fiber = 4.0, fat = 10.0, protein = 8.0, kcal = 322.0)
        assertTrue(clean.isValid)
        assertTrue(clean.errors.isEmpty())
        assertTrue(clean.warnings.isEmpty())

        val invalidCarbs = NutritionLabelParser.validate(carbs = 120.0)
        assertFalse(invalidCarbs.isValid)
        assertTrue(invalidCarbs.errors.isNotEmpty())

        val negative = NutritionLabelParser.validate(carbs = 10.0, fat = -1.0)
        assertFalse(negative.isValid)
        assertTrue(negative.errors.isNotEmpty())

        val sugarTooHigh = NutritionLabelParser.validate(carbs = 15.0, sugar = 30.0)
        assertTrue(sugarTooHigh.isValid)
        assertTrue(sugarTooHigh.warnings.any { it.contains("Zucker") })

        val macroOverflow = NutritionLabelParser.validate(carbs = 60.0, fat = 40.0, protein = 20.0, kcal = 300.0)
        assertTrue(macroOverflow.isValid)
        assertTrue(macroOverflow.warnings.size >= 2)
    }

    @Test
    fun food_and_template_barcodes_and_journal_codec_round_trip() {
        val food = Food(
            id = "f1",
            name = "Vollkornknäcke",
            carbsPer100g = 62.0,
            barcode = "4001234567890",
            photo = "food_f1.jpg",
            extraBarcodes = listOf("4009876543210")
        )
        assertEquals(listOf("4001234567890", "4009876543210"), food.allBarcodes())
        assertTrue(food.matchesBarcode("4001234567890"))
        assertTrue(food.matchesBarcode("4009876543210"))
        assertFalse(food.matchesBarcode("1111111111111"))

        val withThird = food.withAddedBarcode("4011111111111")
        assertEquals(listOf("4001234567890", "4009876543210", "4011111111111"), withThird.allBarcodes())
        val removedFirst = withThird.withoutBarcode("4001234567890")
        assertEquals("4009876543210", removedFirst.barcode)
        assertEquals(listOf("4011111111111"), removedFirst.extraBarcodes)

        assertEquals(food, JournalCodec.parseFood(JournalCodec.foodLine(food)))

        val tpl = MealTemplate(
            id = "t1",
            name = "TK Pizza Margherita",
            items = listOf(MealItem("Pizza", 350.0, 28.0, "f1")),
            barcode = "4022222222222",
            photo = "tpl_t1.jpg"
        )
        assertTrue(tpl.matchesBarcode("4022222222222"))
        assertFalse(tpl.matchesBarcode("9999999999999"))
        assertEquals(tpl, JournalCodec.parseTemplate(JournalCodec.templateLine(tpl)))
    }
}
