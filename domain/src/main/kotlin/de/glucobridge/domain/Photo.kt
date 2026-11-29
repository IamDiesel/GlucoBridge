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
    /** Waermt das On-Device-Modell optional vor, damit der erste Scan sofort greift. */
    suspend fun warmup() {}
    /** Laedt das Modell auf das Geraet (einmalig); [onProgress] meldet die geladenen Bytes. */
    suspend fun prepare(onProgress: (Long) -> Unit)
    /** Gericht und Lebensmittel auf einem Foto (JPEG) erkennen. */
    suspend fun recognize(jpeg: ByteArray): PhotoResult
    /** Optionaler KI-Schaetzer fuer das Gewichtsverhaeltnis gegart/roh; null, falls nicht verfuegbar. */
    suspend fun estimateCookFactor(foodName: String, rawCarbsPer100g: Double): Double? = null
}

object PhotoAnswer {
    /** Die Anweisung an das Modell. Englisch, weil das Modell auf dem Geraet das am sichersten versteht. */
    const val PROMPT = "Look at this photo of a meal. First line: 'Gericht: ' followed by the German name of the dish, " +
        "or 'Gericht: -' if it is not one dish. Then list the foods visible, including sauces, breading, dressings, side dishes, and drinks. " +
        "One line per food in the exact format: " +
        "name; estimated grams (or '-' if unknown); raw or cooked; estimated grams of carbohydrates per 100 g. " +
        "Example:\nGericht: Schnitzel mit Pommes\nSchweineschnitzel, paniert; 180; cooked; 12\nPommes frites; 150; cooked; 32\n" +
        "Use German food names. No header row, no other text, no explanations. At most 8 food lines. " +
        "If there is no food in the photo, answer: none"
    const val MAX_ITEMS = 8
    private const val MAX_NAME = 40

    private val BULLET = Regex("""^\s*(?:[-*•–]+|\d{1,2}[.)])\s*""")
    private val DISH = Regex("""^\s*(?:[-*•–]+\s*)?\**\s*(?:gericht|dish|name)\s*\**\s*[:=]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val NO_DISH = setOf("", "-", "–", "none", "keins", "kein", "unbekannt", "unknown", "n/a")
    private val HEADER_NAMES = setOf(
        "name", "lebensmittel", "food", "foods", "zutat", "zutaten",
        "gericht", "dish", "item", "items", "produkt", "produkte", "speise", "speisen"
    )
    private val EXPLANATION_PREFIXES = listOf(
        "hier sind", "hier ist", "here is", "here are", "auf dem foto", "das bild",
        "ich sehe", "i see", "folgende", "folgendes", "keine lebensmittel", "no food"
    )

    /** Der Name des Gerichts, den das Modell in einer Zeile "Gericht: ..." nennt - oder "". */
    fun dish(text: String): String {
        for (raw in text.lines()) {
            val m = DISH.find(raw) ?: continue
            val name = m.groupValues[1].replace("*", "").trim().trim('.', '"', '„', '“', '\'').trim()
            if (';' in name || '|' in name) continue
            return if (name.lowercase() in NO_DISH || name.length > 60 || name.none { it.isLetter() }) "" else name
        }
        return ""
    }

    fun result(text: String): PhotoResult = PhotoResult(dish(text), parse(text))

    private val RAW = Regex("""\b(raw|uncooked|roh|rohe[rsn]?|ungekocht)\b""", RegexOption.IGNORE_CASE)
    private val COOKED = Regex(
        """\b(cooked|boiled|fried|baked|grilled|steamed|roasted|sauteed|saut\u00e9ed|braised|pan-fried|deep-fried|stewed|simmered|gekocht|gegart|gebraten|gebacken|gegrillt|ged\u00fcnstet|ged\u00e4mpft|geschmort|frittiert|blanchiert|pochiert|ger\u00f6stet|\u00fcberbacken|paniert)\w*""",
        RegexOption.IGNORE_CASE
    )
    private val PROMPT_ECHO = Regex(
        """\b(raw\s*(?:or|/|oder)\s*cooked|cooked\s*(?:or|/|oder)\s*raw|roh\s*(?:or|/|oder)\s*gegart|gegart\s*(?:or|/|oder)\s*roh)\b""",
        RegexOption.IGNORE_CASE
    )
    private val UNKNOWN_AMOUNT = Regex("""^(?:[-–—?]+|unbekannt|unknown|n/?a|k\.?\s*a\.?)$""", RegexOption.IGNORE_CASE)
    private val COUNT_WORDS = Regex(
        """\b(scheiben?|st\u00fcck|stueck|slices?|pieces?|cups?|tassen?|becher|gl\u00e4ser|glas|el|tl|essl\u00f6ffel|teel\u00f6ffel|portion(?:en)?|teller)\b""",
        RegexOption.IGNORE_CASE
    )
    private val PER_100G = Regex("""(?:/|pro|per|je)\s*100\s*(?:g|ml)?\b""", RegexOption.IGNORE_CASE)
    private val RANGE_OR_NUMBER = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)(?:\s*[-–]\s*(\d{1,4}(?:[.,]\d{1,2})?))?""")
    private val GRAMS_WITH_UNIT = Regex(
        """(\d{1,4}(?:[.,]\d{1,2})?)(?:\s*[-–]\s*(\d{1,4}(?:[.,]\d{1,2})?))?\s*(kg|g|gramm|grams?|ml)\b""",
        RegexOption.IGNORE_CASE
    )

    private fun parseValue(m: MatchResult): Double? {
        val a = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull()
        return if (b != null) (a + b) / 2.0 else a
    }

    private fun parseGrams(field: String): Double? {
        val t = field.trim()
        if (t.isEmpty() || UNKNOWN_AMOUNT.matches(t)) return null
        val withUnit = GRAMS_WITH_UNIT.find(t)
        var grams = if (withUnit != null) {
            var v = parseValue(withUnit)
            if (v != null && withUnit.groupValues[3].equals("kg", true)) v *= 1000.0
            v
        } else {
            if (t.contains('%') || COUNT_WORDS.containsMatchIn(t)) null
            else RANGE_OR_NUMBER.find(t)?.let { parseValue(it) }
        }
        if (grams != null && (grams <= 0.0 || grams > 2000.0)) grams = null
        return grams
    }

    private fun stateIn(s: String): Boolean? {
        if (PROMPT_ECHO.containsMatchIn(s)) return null
        val hasCooked = COOKED.containsMatchIn(s)
        val hasRaw = RAW.containsMatchIn(s)
        return when {
            hasCooked -> true
            hasRaw -> false
            else -> null
        }
    }

    /**
     * Antwort des Modells lesen: eine Zeile je Lebensmittel, "Name; Gramm; Zustand; KH" - nachsichtig gegenueber
     * Aufzaehlungszeichen, anderen Trennern und fehlender Menge. Zeilen, die nach Erklaerung oder Kopfzeile aussehen, entfallen.
     */
    fun parse(text: String): List<RecognizedFood> {
        val out = ArrayList<RecognizedFood>()
        val seen = HashSet<String>()
        for (raw in text.lines()) {
            if (DISH.containsMatchIn(raw)) continue   // die Zeile mit dem Namen des Gerichts ist kein Lebensmittel
            val line = raw.replace(BULLET, "").replace("*", "").trim()
            if (line.isEmpty() || line.equals("none", true) || line.equals("keine", true)) continue
            val lower = line.lowercase()
            if (EXPLANATION_PREFIXES.any { lower.startsWith(it) }) continue

            var fields = line.split(';', '|')
            val cut = line.indexOfFirst { it == ';' || it == '|' || it == ':' }.let { if (it >= 0) it else line.indexOf(" - ") }
            val firstDigit = line.indexOfFirst { it.isDigit() }
            if (fields.size == 1 && cut < 0) {
                val commaParts = line.split(',')
                if (commaParts.size >= 3 && (
                        RANGE_OR_NUMBER.containsMatchIn(commaParts[1]) ||
                            UNKNOWN_AMOUNT.matches(commaParts[1].trim()) ||
                            stateIn(commaParts[2]) != null
                        )
                ) {
                    fields = commaParts
                }
            }
            if (fields.size == 1 && cut < 0 && firstDigit < 0 && line.split(Regex("""\s+""")).size > 5) continue

            val split = when {
                cut > 0 -> cut
                firstDigit > 0 -> firstDigit
                else -> line.length
            }
            val rawName = if (fields.size >= 2) fields[0] else line.substring(0, split)
            val name = rawName.trim().trimEnd(',', '(', '-', '~').trim()
                .replace(Regex("""\s*\(?(ca\.?|circa|etwa|about|approx\.?)\s*$""", RegexOption.IGNORE_CASE), "").trim()
            if (name.length < 2 || name.length > MAX_NAME || name.none { it.isLetter() }) continue
            if (name.lowercase() in HEADER_NAMES) continue

            val gramsField = if (fields.size >= 2) fields[1] else if (split < line.length) line.substring(split) else ""
            val grams = parseGrams(gramsField)

            val cooked = if (fields.size >= 3) {
                if (PROMPT_ECHO.containsMatchIn(fields[2])) null
                else stateIn(fields[2]) ?: stateIn(fields[0]) ?: stateIn(fields[1])
            } else {
                stateIn(line)
            }

            val carbField = when {
                fields.size >= 4 -> fields[3]
                fields.size == 3 && stateIn(fields[2]) == null && !PROMPT_ECHO.containsMatchIn(fields[2]) -> fields[2]
                else -> null
            }
            val cleanedCarb = carbField?.replace(PER_100G, " ")
            val per = cleanedCarb?.let { RANGE_OR_NUMBER.find(it) }?.let { parseValue(it) }?.takeIf { it in 0.0..100.0 }

            if (seen.add(FoodSearch.fold(name))) out.add(RecognizedFood(name, grams, cooked, per))
            if (out.size >= MAX_ITEMS) break
        }
        return out
    }
}

/** Gelernte Zuordnung: vom Foto erkannter Name -> vom Nutzer gewaehltes Lebensmittel. */
data class PhotoAlias(val key: String, val foodId: String, val name: String)

object PhotoAliasCodec {
    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")
    private fun unesc(s: String): String {
        if (!s.contains('\\')) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    else -> out.append(s[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    fun line(a: PhotoAlias): String = listOf(esc(a.key), esc(a.foodId), esc(a.name)).joinToString("\t")

    fun parseLine(line: String): PhotoAlias? {
        val p = line.split('\t')
        if (p.size < 3) return null
        val key = unesc(p[0]).trim()
        val name = unesc(p[2]).trim()
        if (key.isEmpty() || name.isEmpty()) return null
        return PhotoAlias(key, unesc(p[1]).trim(), name)
    }
}
