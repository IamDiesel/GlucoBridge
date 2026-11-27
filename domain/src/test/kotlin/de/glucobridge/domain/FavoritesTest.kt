package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class FavoritesTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(day: Int, hour: Int) = ZonedDateTime.of(2026, 11, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private val oats = Food("f1", "Haferflocken", 59.0, favorite = true, uses = 5)
    private val bar = Food("f2", "Corny Schoko-Banane", 64.0, "Riegel", 25.0, favorite = true, tags = setOf(MealTag.SNACK))
    private val juice = Food("f3", "Apfelschorle", 5.5, favorite = true, tags = setOf(MealTag.DRINK))
    private val plain = Food("f4", "Brokkoli (Kaufland)", 7.0)
    private val bolo = MealTemplate("d1", "Bolognese mit Nudeln", listOf(
        MealItem("Spaghetti gekocht", 220.0, 25.0), MealItem("Hackfleisch", 150.0, 0.0), MealItem("Tomaten passiert", 150.0, 4.5)
    ), uses = 3, tags = setOf(MealTag.NOON, MealTag.EVENING))
    private val bread = MealTemplate("d2", "Brot mit Käse", listOf(MealItem("Brot", 100.0, 44.0), MealItem("Käse", 40.0, 0.0)))
    private val hidden = MealTemplate("d3", "Altes Gericht", listOf(MealItem("Reis", 100.0, 26.0)), favorite = false)
    private val journal = Journal(
        foods = listOf(oats, bar, juice, plain), templates = listOf(bolo, bread, hidden),
        meals = listOf(
            Meal("m1", at(24, 7), listOf(MealItem("Haferflocken", 60.0, 59.0, "f1"))),
            Meal("m2", at(25, 7), listOf(MealItem("Haferflocken", 60.0, 59.0, "f1"))),
            Meal("m3", at(25, 19), bread.items, templateId = "d2"),
            Meal("m4", at(26, 19), listOf(MealItem("Hackfleisch", 200.0, 0.0), MealItem("Reis", 150.0, 26.0)))
        )
    )

    @Test fun tags_survive_storage_and_old_lines_still_load() {
        assertEquals(bolo, JournalCodec.parseTemplate(JournalCodec.templateLine(bolo)))
        assertEquals(hidden, JournalCodec.parseTemplate(JournalCodec.templateLine(hidden)))
        assertEquals(bar, JournalCodec.parseFood(JournalCodec.foodLine(bar)))
        // Zeile aus der Zeit vor den Marken: ohne Marke, als Favorit sichtbar
        val old = JournalCodec.templateLine(bread).split('\t').take(5).joinToString("\t")
        assertEquals(bread, JournalCodec.parseTemplate(old))
        assertEquals(setOf(MealTag.NOON, MealTag.DRINK), MealTag.parse("NOON,DRINK,UNSINN"))
    }

    @Test fun start_shows_what_fits_the_time() {
        assertEquals(MealTag.MORNING, Favorites.tagAt(at(27, 7), journal.therapy, zone))
        assertEquals(MealTag.EVENING, Favorites.tagAt(at(27, 20), journal.therapy, zone))
        // morgens: ohne Marke, aber laut Tagebuch morgens gegessen
        assertEquals(listOf("Haferflocken"), Favorites.forTag(journal, MealTag.MORNING, zone).map { it.name })
        // abends: gesetzte Marke zuerst, dann das abends Gegessene ohne Marke; Abgewaehltes und Nicht-Favoriten nie
        assertEquals(listOf("Bolognese mit Nudeln", "Brot mit Käse"), Favorites.forTag(journal, MealTag.EVENING, zone).map { it.name })
        // Snacks und Getraenke: nur mit gesetzter Marke
        assertEquals(listOf("Corny Schoko-Banane"), Favorites.forTag(journal, MealTag.SNACK, zone).map { it.name })
        assertEquals(listOf("Apfelschorle"), Favorites.forTag(journal, MealTag.DRINK, zone).map { it.name })
        // ein Tippen legt die uebliche Portion in die Liste
        assertEquals(16.0, Favorites.forTag(journal, MealTag.SNACK, zone).single().carbs, 1e-9)
        // nichts passt: die Favoriten ohne Marke
        val bare = journal.copy(meals = emptyList())
        assertEquals(listOf("Haferflocken", "Brot mit Käse"), Favorites.forTag(bare, MealTag.MORNING, zone).map { it.name })
        assertEquals(listOf("Bolognese mit Nudeln"), Favorites.search(journal, "bolognese", null).map { it.name })
        assertEquals(listOf("Apfelschorle"), Favorites.search(journal, "", MealTag.DRINK).map { it.name })
    }

    @Test fun recent_meals_once_each_with_tag_from_the_clock() {
        val recent = Favorites.recent(journal, zone)
        assertEquals(listOf("Hackfleisch, Reis", "Brot mit Käse", "Haferflocken"), recent.map { it.name })
        assertEquals(listOf(1, 1, 2), recent.map { it.times })
        assertEquals(MealTag.EVENING, recent[0].tag)
        assertNull(recent[0].dish)
        assertEquals("d2", recent[1].dish?.id)
        val dish = Favorites.dishFrom(recent[0], "neu")
        assertEquals(setOf(MealTag.EVENING), dish.tags)
        assertTrue(dish.favorite)
        assertEquals(2, dish.items.size)
    }

    @Test fun similar_dish_and_what_is_missing() {
        val photo = listOf(MealItem("Rind Hackfleisch, gebraten", 200.0, 0.0), MealItem("Tomate gekocht", 100.0, 2.6), MealItem("Zwiebeln", 50.0, 4.9))
        val s = Favorites.similar(photo, journal.templates)!!
        assertEquals("Bolognese mit Nudeln", s.dish.name)
        assertEquals(2, s.common)
        assertEquals(3, s.of)
        assertEquals(listOf("Spaghetti gekocht"), s.missing.map { it.name })
        assertNull(Favorites.similar(listOf(MealItem("Banane roh", 120.0, 15.9)), journal.templates))
        assertNull(Favorites.similar(bolo.items, journal.templates))
        // das Foto nennt das Gericht: dann genuegt eine gemeinsame Position
        val one = listOf(MealItem("Hackfleischsauce", 250.0, 3.0), MealItem("Parmesan", 10.0, 0.0), MealItem("Basilikum", 2.0, 0.0), MealItem("Tomate gekocht", 50.0, 2.6))
        assertNull(Favorites.similar(one, journal.templates))
        assertEquals("Bolognese mit Nudeln", Favorites.similar(one, journal.templates, "Bolognese")?.dish?.name)
    }

    @Test fun total_weight_scales_all_rows() {
        val items = listOf(MealItem("Reis", 100.0, 26.0), MealItem("Huhn", 100.0, 0.0), MealItem.plainCarbs(10.0))
        val scaled = Favorites.scaleTo(items, 300.0)
        assertEquals(listOf(150.0, 150.0, 10.0), scaled.map { it.grams })
        assertEquals(300.0, Favorites.totalWeight(scaled), 1e-9)
        assertEquals(items, Favorites.scaleTo(items, 0.0))
    }
}
