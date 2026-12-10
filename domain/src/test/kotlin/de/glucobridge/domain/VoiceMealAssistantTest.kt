package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMealAssistantTest {

    @Test
    fun favorite_base_applies_spoken_overrides_and_keeps_unmentioned_defaults() {
        val banana = Food(id = "f_ban", name = "Banane roh", carbsPer100g = 20.0, portionGrams = 120.0, portionName = "Stück")
        val muesli = Food(id = "f_mue", name = "Bio-Müsli", carbsPer100g = 60.0)
        val milk = Food(id = "f_milk", name = "Hafermilch", carbsPer100g = 6.0)
        val bread = Food(id = "f_bread", name = "Vollkornbrot", carbsPer100g = 42.0, portionGrams = 50.0, portionName = "Scheibe")
        val jam = Food(id = "f_jam", name = "Erdbeermarmelade", carbsPer100g = 55.0)

        val fav = MealTemplate(
            id = "tpl_muesli",
            name = "Müsli mit Marmeladenbrot",
            tags = setOf(MealTag.MORNING),
            favorite = true,
            uses = 12,
            defaultSeaMin = 15,
            items = listOf(
                MealItem("Banane roh", 80.0, 20.0, "f_ban"),
                MealItem("Bio-Müsli", 50.0, 60.0, "f_mue"),
                MealItem("Hafermilch", 150.0, 6.0, "f_milk"),
                MealItem("Vollkornbrot", 50.0, 42.0, "f_bread"),
                MealItem("Erdbeermarmelade", 20.0, 55.0, "f_jam")
            )
        )
        val journal = Journal(foods = listOf(banana, muesli, milk, bread, jam), templates = listOf(fav))

        val state = VoiceMealAssistant.startSession(
            sessionId = "s1",
            spokenText = "Frühstück Favorit Müsli mit Marmeladenbrot darin 100g Banane, 40g Müsli, 2 Scheiben Brot",
            journal = journal
        )

        assertEquals("tpl_muesli", state.baseTemplateId)
        assertEquals(MealTag.MORNING, state.mealTag)
        assertEquals(15, state.defaultSeaMin)
        assertTrue(state.questions.isEmpty())
        assertEquals(5, state.items.size)

        val rBanana = state.items.first { it.item.foodId == "f_ban" }
        assertEquals(100.0, rBanana.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_OVERRIDE, rBanana.source)

        val rMuesli = state.items.first { it.item.foodId == "f_mue" }
        assertEquals(40.0, rMuesli.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_OVERRIDE, rMuesli.source)

        val rBread = state.items.first { it.item.foodId == "f_bread" }
        assertEquals(100.0, rBread.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_OVERRIDE, rBread.source)

        // Nicht aufgezaehlte Bestandteile behalten ihre Favoriten-Standardwerte:
        val rMilk = state.items.first { it.item.foodId == "f_milk" }
        assertEquals(150.0, rMilk.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_DEFAULT, rMilk.source)

        val rJam = state.items.first { it.item.foodId == "f_jam" }
        assertEquals(20.0, rJam.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_DEFAULT, rJam.source)

        // Folge-Aenderung per Sprache ("ohne Marmelade") und per Krone (Banane auf 120 g)
        val afterOhne = VoiceMealAssistant.applyFollowUpVoice(state, "ohne Marmelade", journal)
        assertEquals(4, afterOhne.items.size)
        assertTrue(afterOhne.items.none { it.item.foodId == "f_jam" })

        val afterEdit = VoiceMealAssistant.updateItemGrams(afterOhne, rBanana.id, 120.0)
        assertEquals(120.0, afterEdit.items.first { it.id == rBanana.id }.item.grams, 0.1)
    }

    @Test
    fun ambiguous_food_triggers_question_and_resolves_to_item() {
        val muesliSweet = Food(id = "f1", name = "Knuspermüsli Schoko", carbsPer100g = 68.0)
        val muesliProtein = Food(id = "f2", name = "Low Carb Müsli Nuss", carbsPer100g = 18.0)
        val journal = Journal(foods = listOf(muesliSweet, muesliProtein))

        val s1 = VoiceMealAssistant.startSession("s2", "40 g Müsli", journal)
        val q = s1.currentQuestion
        assertNotNull(q)
        assertEquals(VoiceQuestionKind.PICK_FOOD, q!!.kind)
        assertTrue(q.options.size >= 2)

        val optLowCarb = q.options.first { it.food?.id == "f2" }
        val s2 = VoiceMealAssistant.applyAnswer(s1, q.id, optLowCarb.id, journal = journal)
        assertTrue(s2.questions.isEmpty())
        assertEquals(1, s2.items.size)
        assertEquals(40.0, s2.items[0].item.grams, 0.1)
        assertEquals(7.2, s2.totalCarbs, 0.1)
    }

    @Test
    fun explicit_favorite_without_existing_match_sets_save_as_favorite() {
        val oats = Food(id = "f_oats", name = "Haferflocken", carbsPer100g = 58.0)
        val banana = Food(id = "f_ban", name = "Banane", carbsPer100g = 20.0, portionGrams = 120.0)
        val journal = Journal(foods = listOf(oats, banana))

        val s1 = VoiceMealAssistant.startSession(
            "s3",
            "Frühstück Favorit Power-Müsli darin 50 g Haferflocken und 100 g Banane",
            journal
        )
        assertTrue(s1.saveAsFavorite)
        assertEquals("Power-Müsli", s1.title)
        assertEquals(MealTag.MORNING, s1.mealTag)
        assertEquals(2, s1.items.size)
        assertEquals(49.0, s1.totalCarbs, 0.1)
    }

    @Test
    fun matches_favorite_ignoring_german_connector_words() {
        val muesli = Food(id = "f_muesli", name = "Müsli", carbsPer100g = 60.0)
        val marmeladenbrot = Food(id = "f_brot", name = "Marmeladenbrot", carbsPer100g = 50.0, portionGrams = 50.0, portionName = "Stück")
        val tpl = MealTemplate(
            id = "tpl_muesli_brot",
            name = "Müsli und Marmeladenbrot",
            favorite = true,
            uses = 12,
            tags = setOf(MealTag.MORNING),
            items = listOf(
                MealItem(muesli.name, 50.0, 60.0, muesli.id),
                MealItem(marmeladenbrot.name, 50.0, 50.0, marmeladenbrot.id)
            )
        )
        val journal = Journal(foods = listOf(muesli, marmeladenbrot), templates = listOf(tpl))

        val sDirect = VoiceMealAssistant.startSession("s4", "Müsli mit Marmeladenbrot", journal)
        assertEquals(tpl.id, sDirect.baseTemplateId)
        assertEquals("Müsli und Marmeladenbrot", sDirect.title)
        assertEquals(2, sDirect.items.size)
        assertEquals(55.0, sDirect.totalCarbs, 0.1)

        val sOverride = VoiceMealAssistant.startSession(
            "s5",
            "Müsli mit Marmeladenbrot darin 40 g Müsli",
            journal
        )
        assertEquals(tpl.id, sOverride.baseTemplateId)
        assertEquals(2, sOverride.items.size)
        assertEquals(49.0, sOverride.totalCarbs, 0.1)
    }

    @Test
    fun one_shot_dictation_without_darin_or_umlauts_matches_favorite_and_overrides() {
        val banana = Food(id = "f_ban", name = "Banane roh", carbsPer100g = 20.0, portionGrams = 120.0)
        val muesli = Food(id = "f_mue", name = "Bio-Müsli", carbsPer100g = 60.0)
        val milk = Food(id = "f_milk", name = "Hafermilch", carbsPer100g = 6.0)
        val bread = Food(id = "f_bread", name = "Vollkornbrot", carbsPer100g = 42.0, portionGrams = 50.0, portionName = "Scheibe")
        val jam = Food(id = "f_jam", name = "Erdbeermarmelade", carbsPer100g = 55.0)

        val fav = MealTemplate(
            id = "tpl_muesli_und_brot",
            name = "Müsli und Marmeladenbrot",
            tags = setOf(MealTag.MORNING),
            favorite = true,
            uses = 15,
            items = listOf(
                MealItem("Banane roh", 80.0, 20.0, "f_ban"),
                MealItem("Bio-Müsli", 50.0, 60.0, "f_mue"),
                MealItem("Hafermilch", 150.0, 6.0, "f_milk"),
                MealItem("Vollkornbrot", 50.0, 42.0, "f_bread"),
                MealItem("Erdbeermarmelade", 20.0, 55.0, "f_jam")
            )
        )
        val journal = Journal(foods = listOf(banana, muesli, milk, bread, jam), templates = listOf(fav))

        // 1. Fehlendes Umlaut + "mit" statt "und": "Musli mit Marmeladenbrot"
        val sNoUmlaut = VoiceMealAssistant.startSession("s6", "Musli mit Marmeladenbrot", journal)
        assertEquals(fav.id, sNoUmlaut.baseTemplateId)
        assertEquals("Müsli und Marmeladenbrot", sNoUmlaut.title)
        assertTrue(sNoUmlaut.questions.isEmpty())
        assertEquals(5, sNoUmlaut.items.size)

        // 2. Exakte Spracheingabe des Nutzers ohne "darin" mit abschliessendem Komma:
        val sOneShot = VoiceMealAssistant.startSession(
            "s7",
            "Favorit Müsli mit Marmeladenbrot 120g Banane, 40g Müsli, 10g Marmelade,",
            journal
        )
        assertEquals(fav.id, sOneShot.baseTemplateId)
        assertTrue(sOneShot.questions.isEmpty())
        assertEquals(5, sOneShot.items.size)
        assertEquals(120.0, sOneShot.items.first { it.item.foodId == "f_ban" }.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_OVERRIDE, sOneShot.items.first { it.item.foodId == "f_ban" }.source)
        assertEquals(40.0, sOneShot.items.first { it.item.foodId == "f_mue" }.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_OVERRIDE, sOneShot.items.first { it.item.foodId == "f_mue" }.source)
        assertEquals(10.0, sOneShot.items.first { it.item.foodId == "f_jam" }.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_OVERRIDE, sOneShot.items.first { it.item.foodId == "f_jam" }.source)
        assertEquals(150.0, sOneShot.items.first { it.item.foodId == "f_milk" }.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_DEFAULT, sOneShot.items.first { it.item.foodId == "f_milk" }.source)
        assertEquals(50.0, sOneShot.items.first { it.item.foodId == "f_bread" }.item.grams, 0.1)
        assertEquals(VoiceItemSource.FAVORITE_DEFAULT, sOneShot.items.first { it.item.foodId == "f_bread" }.source)

        // 3. Komplett ohne "Favorit", ohne "darin", ohne Kommas und ohne Umlaute:
        val sPlain = VoiceMealAssistant.startSession(
            "s8",
            "Musli mit Marmeladenbrot 120g Banane 40g Musli 10g Marmelade",
            journal
        )
        assertEquals(fav.id, sPlain.baseTemplateId)
        assertTrue(sPlain.questions.isEmpty())
        assertEquals(5, sPlain.items.size)
        assertEquals(120.0, sPlain.items.first { it.item.foodId == "f_ban" }.item.grams, 0.1)
        assertEquals(40.0, sPlain.items.first { it.item.foodId == "f_mue" }.item.grams, 0.1)
        assertEquals(10.0, sPlain.items.first { it.item.foodId == "f_jam" }.item.grams, 0.1)
        assertEquals(150.0, sPlain.items.first { it.item.foodId == "f_milk" }.item.grams, 0.1)
        assertEquals(50.0, sPlain.items.first { it.item.foodId == "f_bread" }.item.grams, 0.1)
    }
}
