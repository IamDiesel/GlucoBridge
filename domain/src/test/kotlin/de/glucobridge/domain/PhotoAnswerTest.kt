package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoAnswerTest {
    @Test fun plain_format() {
        assertEquals(
            listOf(RecognizedFood("Banane", 120.0), RecognizedFood("Naturjoghurt", 150.0), RecognizedFood("Müsli", null)),
            PhotoAnswer.parse("Banane; 120\nNaturjoghurt; 150 g\nMüsli;")
        )
    }

    @Test fun tolerant_of_bullets_and_other_separators() {
        val r = PhotoAnswer.parse("- **Reis (gekocht)**: ca. 180 g\n2. Hähnchenbrust - 0,15 kg\n• Brokkoli 80g\n* Soße | 30 ml")
        assertEquals(listOf("Reis (gekocht)", "Hähnchenbrust", "Brokkoli", "Soße"), r.map { it.name })
        assertEquals(listOf(180.0, 150.0, 80.0, 30.0), r.map { it.grams })
    }

    @Test fun drops_explanations_duplicates_and_none() {
        assertTrue(PhotoAnswer.parse("none").isEmpty())
        assertTrue(PhotoAnswer.parse("Here is the list of foods that I can see in the photo you provided").isEmpty())
        assertTrue(PhotoAnswer.parse("Name; Gramm; Zustand; KH\nHier sind die Lebensmittel:").isEmpty())
        assertEquals(1, PhotoAnswer.parse("Brot; 50\nbrot; 60\n\n12345").size)
        assertEquals(PhotoAnswer.MAX_ITEMS, PhotoAnswer.parse((1..20).joinToString("\n") { "Ding$it; 10" }).size)
        assertEquals(null, PhotoAnswer.parse("Suppe; 9000 g").single().grams)
    }

    @Test fun handles_missing_grams_count_words_cooked_raw_and_ranges() {
        val salat = PhotoAnswer.parse("Salat; -; raw; 2").single()
        assertEquals(null, salat.grams)
        assertEquals(false, salat.cooked)
        assertEquals(2.0, salat.carbsPer100g!!, 1e-9)

        assertEquals(60.0, PhotoAnswer.parse("Brot; 2 Scheiben (60 g); cooked; 45").single().grams!!, 1e-9)
        assertEquals(null, PhotoAnswer.parse("Brot; 2 Scheiben; cooked; 45").single().grams)

        assertEquals(true, PhotoAnswer.parse("Kartoffeln, roh gebraten; 200; cooked; 22").single().cooked)
        assertEquals(true, PhotoAnswer.parse("Kartoffeln, roh gebraten").single().cooked)
        assertEquals(null, PhotoAnswer.parse("Reis; 150; raw or cooked; 28").single().cooked)

        assertEquals(12.0, PhotoAnswer.parse("Apfel; 150; raw; 12 g / 100 g").single().carbsPer100g!!, 1e-9)

        val range = PhotoAnswer.parse("Reis; 150-200 g; cooked; 25-30").single()
        assertEquals(175.0, range.grams!!, 1e-9)
        assertEquals(27.5, range.carbsPer100g!!, 1e-9)
    }

    @Test fun photo_alias_codec_roundtrips_escaped_fields() {
        val simple = PhotoAlias("nudeln", "id-1", "Spaghetti Vollkorn")
        assertEquals(simple, PhotoAliasCodec.parseLine(PhotoAliasCodec.line(simple)))
        val escaped = PhotoAlias("nudeln\\mix", "id\t2", "Spaghetti\nVollkorn")
        assertEquals(escaped, PhotoAliasCodec.parseLine(PhotoAliasCodec.line(escaped)))
    }

    @Test fun dish_extracts_clean_names_and_rejects_item_rows() {
        assertEquals("Käsespätzle", PhotoAnswer.dish("Gericht: Käsespätzle"))
        assertEquals("", PhotoAnswer.dish("Gericht: Brot; 50"))
        assertEquals("", PhotoAnswer.dish("Gericht: Soße | 30 ml"))
    }
}
