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
        assertEquals(1, PhotoAnswer.parse("Brot; 50\nbrot; 60\n\n12345").size)
        assertEquals(PhotoAnswer.MAX_ITEMS, PhotoAnswer.parse((1..20).joinToString("\n") { "Ding$it; 10" }).size)
        assertEquals(null, PhotoAnswer.parse("Suppe; 9000 g").single().grams)
    }
}
