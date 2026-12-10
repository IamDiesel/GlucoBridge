package de.glucobridge.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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
    /** Naehrwert-Etikett aus Foto + OCR-Rohtext auslesen (Werte je 100 g / 100 ml). */
    suspend fun recognizeNutritionLabel(jpeg: ByteArray, ocrText: String = ""): NutritionScanResult? = null
    /** Marken- und Produktname fuer die Onlinesuche aus Produktfoto + OCR erkennen. */
    suspend fun recognizeProductName(jpeg: ByteArray, ocrText: String = ""): String? = null
    /** Naehrwerte aus kopiertem Text (Webseite / Zwischenablage) strukturiert extrahieren. */
    suspend fun parseNutritionText(rawText: String): NutritionScanResult? = null
    /** Gesprochene Mahlzeit (z. B. von der Smartwatch) in Lebensmittel + Mengen zerlegen. */
    suspend fun parseSpokenMeal(spokenText: String): PhotoResult? = null
}

/** Ergebnis der Naehrwert-Extraktion (aus Etikett-Foto, OCR oder kopiertem Text). */
data class NutritionScanResult(
    val name: String = "",
    val carbsPer100g: Double? = null,
    val sugarPer100g: Double? = null,
    val fiberPer100g: Double? = null,
    val fatPer100g: Double? = null,
    val proteinPer100g: Double? = null,
    val kcalPer100g: Double? = null,
    val portionName: String = "",
    val portionGrams: Double? = null,
    val rawText: String = "",
    val usedAi: Boolean = false
) {
    val hasAnyNutrient: Boolean
        get() = carbsPer100g != null || sugarPer100g != null || fiberPer100g != null ||
            fatPer100g != null || proteinPer100g != null || kcalPer100g != null
}

/** Ergebnis der Plausibilitaetspruefung eines Lebensmittels. */
data class NutritionValidation(
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList()
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Parser, Prompts und Plausibilitaetspruefung fuer Naehrwert-Etiketten, Produkt-Vorderseiten und
 * kopierten Webtext. Funktioniert rein regelbasiert offline und nahtlos kombiniert mit Gemini Nano + OCR.
 */
object NutritionLabelParser {
    const val LABEL_PROMPT =
        "Read the nutrition facts label in this photo (and optional OCR text below). Extract values STRICTLY per 100 g or 100 ml (NOT per serving if both columns exist). " +
            "Reply ONLY with these exact lines (use '-' if not visible):\n" +
            "Name: <German product name if visible, else ->\n" +
            "KH: <carbohydrates per 100g/100ml as decimal number>\n" +
            "Zucker: <sugars per 100g/100ml as decimal number>\n" +
            "Ballaststoffe: <fiber per 100g/100ml as decimal number>\n" +
            "Fett: <fat per 100g/100ml as decimal number>\n" +
            "Eiweiss: <protein per 100g/100ml as decimal number>\n" +
            "Kcal: <energy kcal per 100g/100ml>\n" +
            "Portion: <serving size in g or ml as number, e.g. 30, or ->\n" +
            "No explanations, no units."

    const val PRODUCT_PROMPT =
        "Look at this product package photo (and optional OCR text below). Identify the exact brand and German product name suitable for searching a food database. " +
            "Reply with ONLY one line:\nProdukt: <Brand and Product Name>\nOr 'Produkt: -' if unreadable."

    const val TEXT_PROMPT =
        "Extract nutrition facts per 100 g or 100 ml from the text below (NOT per serving if both exist). " +
            "Reply ONLY with these exact lines (use '-' if missing):\n" +
            "Name: <Product name if present, else ->\n" +
            "KH: <carbohydrates per 100g/100ml>\n" +
            "Zucker: <sugars per 100g/100ml>\n" +
            "Ballaststoffe: <fiber per 100g/100ml>\n" +
            "Fett: <fat per 100g/100ml>\n" +
            "Eiweiss: <protein per 100g/100ml>\n" +
            "Kcal: <energy kcal per 100g/100ml>\n" +
            "Portion: <serving size in g or ml, or ->"

    private val KV_LINE = Regex("""^\s*[-*•]?\s*([A-Za-zÄÖÜäöüß]+)\s*[:=]\s*(.+)$""")
    private val NUM_VAL = Regex("""<?\s*(\d{1,4}(?:[.,]\d{1,2})?)""")
    private val NUM_WITH_OPT_UNIT = Regex("""<?\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*(?:g|mg|kcal|kj|ml|%)?""", RegexOption.IGNORE_CASE)
    private val NO_VAL = setOf("", "-", "–", "—", "n/a", "none", "unbekannt", "unknown", "?")

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase()
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")

    fun parseStructured(text: String, rawFallback: String = "", usedAi: Boolean = true): NutritionScanResult {
        var name = ""
        var carbs: Double? = null
        var sugar: Double? = null
        var fiber: Double? = null
        var fat: Double? = null
        var protein: Double? = null
        var kcal: Double? = null
        var portionG: Double? = null

        for (raw in text.lines()) {
            val m = KV_LINE.find(raw) ?: continue
            val key = normalizeKey(m.groupValues[1])
            val valStr = m.groupValues[2].trim()
            if (valStr.lowercase() in NO_VAL) continue
            val n = NUM_WITH_OPT_UNIT.find(valStr)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
            when {
                key == "name" || key == "produkt" -> {
                    val clean = valStr.trim().trim('"', '\'', '„', '“').take(60)
                    if (clean.lowercase() !in NO_VAL && clean.any { it.isLetter() }) name = clean
                }
                key == "kh" || key.startsWith("kohlenhydrat") || key.startsWith("carb") ->
                    if (n != null && n in 0.0..100.0) carbs = n
                key.startsWith("zucker") || key.startsWith("sugar") ->
                    if (n != null && n in 0.0..100.0) sugar = n
                key.startsWith("ballast") || key.startsWith("fiber") || key.startsWith("fibre") ->
                    if (n != null && n in 0.0..100.0) fiber = n
                key == "fett" || key == "fat" ->
                    if (n != null && n in 0.0..100.0) fat = n
                key.startsWith("eiweis") || key.startsWith("protein") ->
                    if (n != null && n in 0.0..100.0) protein = n
                key == "kcal" || key.startsWith("energ") || key.startsWith("brenn") ->
                    if (n != null && n in 0.0..950.0) kcal = n
                key.startsWith("portion") || key.startsWith("serving") ->
                    if (n != null && n in 1.0..2000.0) portionG = n
            }
        }
        return NutritionScanResult(
            name = name,
            carbsPer100g = carbs,
            sugarPer100g = sugar,
            fiberPer100g = fiber,
            fatPer100g = fat,
            proteinPer100g = protein,
            kcalPer100g = kcal,
            portionGrams = portionG,
            rawText = rawFallback,
            usedAi = usedAi
        )
    }

    /**
     * Regelbasierter Parser fuer deutschen/englischen Etikett-OCR-Text oder kopierten Shop-Text.
     * Bevorzugt bei 2-spaltigen Tabellen automatisch den "pro 100 g / 100 ml"-Wert.
     */
    fun parseFreeText(raw: String): NutritionScanResult {
        if (raw.isBlank()) return NutritionScanResult()
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val lowerFull = raw.lowercase()
        // Prüfen, ob im Kopf "pro Portion" vor "100 g" steht -> dann ist Spalte 2 der 100g-Wert.
        val idx100 = Regex("""\b100\s*(?:g|ml)\b""").find(lowerFull)?.range?.first
        val idxPortion = Regex("""\b(?:pro|je|per)\s+(?:portion|serving|stück|riegel|becher|scheibe)\b""").find(lowerFull)?.range?.first
        val portionColFirst = idxPortion != null && idx100 != null && idxPortion < idx100

        fun extractColNumber(line: String, maxAllowed: Double): Double? {
            // Zeilenende nach Prozentangaben (% RM / % RI) ignorieren, nur g/mg/ohne-% Zahlen sammeln.
            val scrubbed = line.replace(Regex("""\b\d{1,3}(?:[.,]\d{1,2})?\s*%"""), " ")
                .replace(Regex("""\b100\s*(?:g|ml)\b""", RegexOption.IGNORE_CASE), " ")
            val nums = NUM_VAL.findAll(scrubbed)
                .mapNotNull { it.groupValues[1].replace(',', '.').toDoubleOrNull() }
                .filter { it in 0.0..maxAllowed }
                .toList()
            if (nums.isEmpty()) return null
            return if (portionColFirst && nums.size >= 2) nums[1] else nums.first()
        }

        var carbs: Double? = null
        var sugar: Double? = null
        var fiber: Double? = null
        var fat: Double? = null
        var protein: Double? = null
        var kcal: Double? = null
        var kj: Double? = null
        var portionG: Double? = null
        var portionName = ""

        val reCarbs = Regex("""\b(?:kohlenhydrate|carbohydrates?|carbs?|total\s+carbs?)\b""", RegexOption.IGNORE_CASE)
        val reSugar = Regex("""\b(?:davon\s+zucker|zucker|of\s+which\s+sugars?|sugars?)\b""", RegexOption.IGNORE_CASE)
        val reFiber = Regex("""\b(?:ballaststoffe|dietary\s+fiber|fibre|fiber)\b""", RegexOption.IGNORE_CASE)
        val reFat = Regex("""\b(?:fett|total\s+fat|fat)\b""", RegexOption.IGNORE_CASE)
        val reSatFat = Regex("""\b(?:gesättigt|gesaettigt|saturates?|saturated|davon\s+ges)""", RegexOption.IGNORE_CASE)
        val reProtein = Regex("""(?<![\p{L}])(?:eiwei(?:ß|ss)|protein)(?![\p{L}])""", RegexOption.IGNORE_CASE)
        val reEnergy = Regex("""\b(?:brennwert|energie|energy|kalorien|calories|kcal)\b""", RegexOption.IGNORE_CASE)
        val rePortionLine = Regex("""(?:portion(?:sgr[öo][ßs]e)?|serving\s*size)\s*[:=]?\s*(.{0,40})""", RegexOption.IGNORE_CASE)

        for (idx in lines.indices) {
            val line = lines[idx]
            val nextLine = lines.getOrNull(idx + 1).orEmpty()
            fun numOnThisOrNext(maxVal: Double): Double? =
                extractColNumber(line, maxVal) ?: extractColNumber(nextLine, maxVal)

            if (sugar == null && reSugar.containsMatchIn(line)) {
                sugar = numOnThisOrNext(100.0)
            } else if (carbs == null && reCarbs.containsMatchIn(line)) {
                carbs = numOnThisOrNext(100.0)
            } else if (fiber == null && reFiber.containsMatchIn(line)) {
                fiber = numOnThisOrNext(100.0)
            } else if (fat == null && reFat.containsMatchIn(line) && !reSatFat.containsMatchIn(line)) {
                fat = numOnThisOrNext(100.0)
            } else if (protein == null && reProtein.containsMatchIn(line)) {
                protein = numOnThisOrNext(100.0)
            } else if (kcal == null && reEnergy.containsMatchIn(line)) {
                val kcalMatch = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)\s*kcal\b""", RegexOption.IGNORE_CASE).find(line + " " + nextLine)
                if (kcalMatch != null) {
                    kcal = kcalMatch.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..950.0 }
                } else {
                    val kjMatch = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)\s*kj\b""", RegexOption.IGNORE_CASE).find(line + " " + nextLine)
                    if (kjMatch != null) {
                        kj = kjMatch.groupValues[1].replace(',', '.').toDoubleOrNull()
                    } else {
                        kcal = extractColNumber(line, 950.0)
                    }
                }
            }
            if (portionG == null) {
                rePortionLine.find(line)?.let { pm ->
                    val seg = pm.groupValues[1]
                    val gm = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)\s*(g|ml)\b""", RegexOption.IGNORE_CASE).find(seg)
                    if (gm != null) {
                        portionG = gm.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it in 1.0..2000.0 }
                        if (line.contains("stück", true) || line.contains("riegel", true)) {
                            portionName = if (line.contains("riegel", true)) "Riegel" else "Stück"
                        }
                    }
                }
            }
        }
        if (kcal == null && kj != null && kj > 0.0) {
            kcal = (kj / 4.184).roundToInt().toDouble().takeIf { it in 0.0..950.0 }
        }
        return NutritionScanResult(
            name = "",
            carbsPer100g = carbs,
            sugarPer100g = sugar,
            fiberPer100g = fiber,
            fatPer100g = fat,
            proteinPer100g = protein,
            kcalPer100g = kcal,
            portionName = portionName,
            portionGrams = portionG,
            rawText = raw,
            usedAi = false
        )
    }

    fun merge(primary: NutritionScanResult?, fallback: NutritionScanResult): NutritionScanResult {
        if (primary == null) return fallback
        return NutritionScanResult(
            name = primary.name.ifBlank { fallback.name },
            carbsPer100g = primary.carbsPer100g ?: fallback.carbsPer100g,
            sugarPer100g = primary.sugarPer100g ?: fallback.sugarPer100g,
            fiberPer100g = primary.fiberPer100g ?: fallback.fiberPer100g,
            fatPer100g = primary.fatPer100g ?: fallback.fatPer100g,
            proteinPer100g = primary.proteinPer100g ?: fallback.proteinPer100g,
            kcalPer100g = primary.kcalPer100g ?: fallback.kcalPer100g,
            portionName = primary.portionName.ifBlank { fallback.portionName },
            portionGrams = primary.portionGrams ?: fallback.portionGrams,
            rawText = primary.rawText.ifBlank { fallback.rawText },
            usedAi = primary.usedAi
        )
    }

    fun parseProductQuery(aiText: String, ocrFallback: String = ""): String {
        for (raw in aiText.lines()) {
            val m = KV_LINE.find(raw)
            if (m != null && FoodSearch.fold(m.groupValues[1]) in setOf("produkt", "name", "product")) {
                val cand = m.groupValues[2].trim().trim('"', '\'', '„', '“')
                if (cand.lowercase() !in NO_VAL && cand.any { it.isLetter() }) return cand.take(60)
            }
        }
        val cleanAi = aiText.lines().firstOrNull { it.isNotBlank() && it.lowercase() !in NO_VAL }
            ?.replace(Regex("""^(produkt|name)\s*[:=]\s*""", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?.takeIf { it.length in 2..60 && it.lowercase() !in NO_VAL && it.any(Char::isLetter) }
        if (cleanAi != null) return cleanAi
        // Fallback: typische aussagekraeftige Zeilen aus Front-OCR kombinieren (ohne reine Gewichtszahlen/Preise).
        return ocrFallback.lines()
            .map { it.trim() }
            .filter { line ->
                line.length in 3..40 &&
                    line.count(Char::isLetter) >= 3 &&
                    !Regex("""^\d+\s*(?:g|kg|ml|l|€|eur)\b""", RegexOption.IGNORE_CASE).matches(line)
            }
            .take(3)
            .joinToString(" ")
            .take(60)
    }

    /** Plausibilitaetspruefung gegen Zahlendreher und Spaltenverwechslung (pro Portion statt pro 100 g). */
    fun validate(
        carbs: Double?,
        sugar: Double? = null,
        fiber: Double? = null,
        fat: Double? = null,
        protein: Double? = null,
        kcal: Double? = null
    ): NutritionValidation {
        val warnings = ArrayList<String>()
        val errors = ArrayList<String>()

        if (carbs != null && (carbs < 0.0 || carbs > 100.0)) {
            errors.add("Kohlenhydrate je 100 g müssen zwischen 0 und 100 g liegen.")
        }
        if ((sugar != null && sugar < 0.0) || (fiber != null && fiber < 0.0) ||
            (fat != null && fat < 0.0) || (protein != null && protein < 0.0) || (kcal != null && kcal < 0.0)
        ) {
            errors.add("Negative Nährwerte sind nicht möglich.")
        }
        if (carbs != null && sugar != null && sugar > carbs + 0.5) {
            warnings.add("Zucker (${sugar} g) ist höher als Kohlenhydrate (${carbs} g) – Zahlendreher oder Spalte prüfen.")
        }
        if (carbs != null && fat != null && protein != null && (carbs + fat + protein) > 105.0) {
            warnings.add("Summe aus KH + Fett + Eiweiß (> 105 g je 100 g) ist unplausibel.")
        } else if ((carbs ?: 0.0) + (fat ?: 0.0) + (protein ?: 0.0) + (fiber ?: 0.0) > 115.0) {
            warnings.add("Summe der Makronährstoffe je 100 g übersteigt 100 g – Werte bitte prüfen.")
        }
        if (kcal != null && kcal > 10.0 && (carbs != null || fat != null || protein != null)) {
            val expected = 4.0 * (carbs ?: 0.0) + 4.0 * (protein ?: 0.0) + 9.0 * (fat ?: 0.0)
            val diff = abs(kcal - expected)
            if (diff > max(40.0, 0.25 * kcal)) {
                warnings.add("Energie (${kcal.roundToInt()} kcal) weicht von Makros ab (~${expected.roundToInt()} kcal) – ggf. Zahlendreher oder Portionsspalte?")
            }
        }
        return NutritionValidation(warnings = warnings, errors = errors)
    }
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
