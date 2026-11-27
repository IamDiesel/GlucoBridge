package de.glucobridge.domain

/*
 * FOTO-ERKENNUNG (Schnittstelle und Auswertung der Antwort; reine Logik).
 * Die Erkennung selbst laeuft auf dem Geraet und liegt in einem abschaltbaren Teil der App
 * (app/src/photo, siehe app/build.gradle.kts). Fehlt er, gibt es nur das Foto als Anhang.
 * Erkannt werden Lebensmittel, grob die Menge und der Zustand (roh/gegart). Die Kohlenhydrate kommen aus der
 * eigenen Datenbank oder dem Bundeslebensmittelschluessel ([FoodMatcher]); nur wenn sich dort nichts findet,
 * steht der Schaetzwert des Modells in der Position - als Schaetzung gekennzeichnet.
 */

enum class PhotoStatus { READY, DOWNLOADABLE, DOWNLOADING, UNAVAILABLE }

/**
 * Ein auf dem Foto erkanntes Lebensmittel; [grams] = grobe Schaetzung oder null, [cooked] = gegart (true), roh
 * (false) oder unbekannt, [carbsPer100g] = Schaetzwert des Modells oder null - nur eine Notloesung.
 */
data class RecognizedFood(val name: String, val grams: Double?, val cooked: Boolean? = null, val carbsPer100g: Double? = null)

/** Was auf einem Foto erkannt wurde: der Name des Gerichts ("" = keiner genannt) und die Lebensmittel. */
data class PhotoResult(val dish: String, val foods: List<RecognizedFood>)

interface PhotoRecognizer {
    suspend fun status(): PhotoStatus
    /** Laedt das Modell auf das Geraet (einmalig); [onProgress] meldet die geladenen Bytes. */
    suspend fun prepare(onProgress: (Long) -> Unit)
    /** Gericht und Lebensmittel auf einem Foto (JPEG) erkennen. */
    suspend fun recognize(jpeg: ByteArray): PhotoResult
}

object PhotoAnswer {
    /** Die Anweisung an das Modell. Englisch, weil das Modell auf dem Geraet das am sichersten versteht. */
    const val PROMPT = "Look at this photo of a meal. First line: 'Gericht: ' followed by the German name of the dish, " +
        "or 'Gericht: -' if it is not one dish. Then list the foods visible, one line per food in the format: " +
        "name; estimated grams; raw or cooked; estimated grams of carbohydrates per 100 g. " +
        "Use German food names. No other text, no explanations. At most 8 lines. " +
        "If there is no food in the photo, answer: none"
    const val MAX_ITEMS = 8
    private const val MAX_NAME = 40

    private val BULLET = Regex("""^\s*(?:[-*•–]+|\d{1,2}[.)])\s*""")
    private val DISH = Regex("""^\s*(?:[-*•–]+\s*)?\**\s*(?:gericht|dish|name)\s*\**\s*[:;=]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val NO_DISH = setOf("", "-", "–", "none", "keins", "kein", "unbekannt", "unknown", "n/a")

    /** Der Name des Gerichts, den das Modell in einer Zeile "Gericht: ..." nennt - oder "". */
    fun dish(text: String): String {
        for (raw in text.lines()) {
            val m = DISH.find(raw) ?: continue
            val name = m.groupValues[1].replace("*", "").trim().trim('.', '"', '„', '“', '\'').trim()
            return if (name.lowercase() in NO_DISH || name.length > 60 || name.none { it.isLetter() }) "" else name
        }
        return ""
    }

    fun result(text: String): PhotoResult = PhotoResult(dish(text), parse(text))

    private val NUMBER = Regex("""(\d{1,3}(?:[.,]\d{1,2})?)""")
    private val RAW = Regex("""\b(raw|uncooked|roh|rohe[rsn]?|ungekocht)\b""", RegexOption.IGNORE_CASE)
    private val COOKED = Regex(
        """\b(cooked|boiled|fried|baked|grilled|steamed|roasted|gekocht|gegart|gebraten|gebacken|gegrillt|ged\u00fcnstet|geschmort|frittiert)\w*""",
        RegexOption.IGNORE_CASE
    )
    private val GRAMS = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)\s*(kg|g|gramm|grams?|ml)?\b""", RegexOption.IGNORE_CASE)

    /**
     * Antwort des Modells lesen: eine Zeile je Lebensmittel, "Name; Gramm" - nachsichtig gegenueber
     * Aufzaehlungszeichen, anderen Trennern und fehlender Menge. Zeilen, die nach Erklaerung aussehen, entfallen.
     */
    fun parse(text: String): List<RecognizedFood> {
        val out = ArrayList<RecognizedFood>()
        for (raw in text.lines()) {
            if (DISH.containsMatchIn(raw)) continue   // die Zeile mit dem Namen des Gerichts ist kein Lebensmittel
            val line = raw.replace(BULLET, "").replace("*", "").trim()
            if (line.isEmpty() || line.equals("none", true) || line.equals("keine", true)) continue
            // Trenner zwischen Name und Menge: ; | : oder " - ", sonst die erste Zahl.
            val cut = line.indexOfFirst { it == ';' || it == '|' || it == ':' }.let { if (it >= 0) it else line.indexOf(" - ") }
            val firstDigit = line.indexOfFirst { it.isDigit() }
            val split = when {
                cut > 0 -> cut
                firstDigit > 0 -> firstDigit
                else -> line.length
            }
            val name = line.substring(0, split).trim().trimEnd(',', '(', '-', '~').trim()
                .replace(Regex("""\s*\(?(ca\.?|circa|etwa|about|approx\.?)\s*$""", RegexOption.IGNORE_CASE), "").trim()
            if (name.length < 2 || name.length > MAX_NAME || name.none { it.isLetter() }) continue
            val rest = if (split < line.length) line.substring(split) else ""
            val m = GRAMS.find(rest)
            var grams = m?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
            if (grams != null && m?.groupValues?.get(2).equals("kg", true)) grams *= 1000.0
            if (grams != null && (grams <= 0.0 || grams > 2000.0)) grams = null
            // Weitere Felder: Zustand (roh/gegart) und KH je 100 g. Fehlen sie, bleibt es bei Name und Menge.
            val fields = line.split(';', '|')
            val cooked = when {
                RAW.containsMatchIn(line) -> false
                COOKED.containsMatchIn(line) -> true
                else -> null
            }
            val carbField = when {
                fields.size >= 4 -> fields[3]
                fields.size == 3 && !RAW.containsMatchIn(fields[2]) && !COOKED.containsMatchIn(fields[2]) -> fields[2]
                else -> null
            }
            val per = carbField?.let { NUMBER.find(it) }?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
            if (out.none { it.name.equals(name, true) }) out.add(RecognizedFood(name, grams, cooked, per))
            if (out.size >= MAX_ITEMS) break
        }
        return out
    }
}
