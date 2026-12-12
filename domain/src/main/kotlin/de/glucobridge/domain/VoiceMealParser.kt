package de.glucobridge.domain

import kotlin.math.roundToInt

data class VoiceMealParseResult(
    val title: String,
    val items: List<MealItem>,
    val totalCarbs: Double,
    val templateId: String = "",
    val defaultSeaMin: Int? = null,
    val defaultSplitSpec: String = "",
    val matchedCount: Int = 0,
    val estimated: Boolean = false
)

/**
 * Regelbasierter Parser fuer gesprochene Mahlzeiten auf Deutsch (inkl. direkter KH-Ansage,
 * Favoriten-/Gericht-Erkennung, mehrteiliger Eingaben mit Mengenangaben und optionaler KI-Nachlieferung).
 */
object VoiceMealParser {
    private val INTRO_PREFIX = Regex(
        """^\s*(?:ich\s+esse(?:\s+gerade|\s+jetzt)?|ich\s+habe\s+(?:gerade\s+|eben\s+)?gegessen|es\s+gibt|mahlzeit|essen)\s*[:,-]?\s*""",
        RegexOption.IGNORE_CASE
    )
    private val DIRECT_CARBS = Regex(
        """^\s*(\d+(?:[.,]\d+)?)\s*(?:g|gramm)?\s*(?:kh|kohlenhydrate(?:n)?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DIRECT_CARBS_PREFIX = Regex(
        """^\s*(?:kh|kohlenhydrate(?:n)?)\s*[:=]?\s*(\d+(?:[.,]\d+)?)\s*(?:g|gramm)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val SEGMENT_SPLIT = Regex("""\s*(?:,|;|\+|\bund\b|\bmit\b|\bsowie\b|\bdazu\b)\s*""", RegexOption.IGNORE_CASE)
    private val QTY_BOUNDARY = Regex(
        """(?<=\p{L})\s+(?=\d+(?:[.,]\d+)?\s*(?:g|gr|gramm|ml|milliliter|kh|scheiben?|stück|stueck|becher|gläser|glaeser|glas|tassen?|el|tl|löffel|loeffel|portion(?:en)?|\p{L}+)\b)""",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_GRAMS = Regex("""\b(\d+(?:[.,]\d+)?)\s*(g|gr|gramm|ml|milliliter)(?:\b|\.)""", RegexOption.IGNORE_CASE)
    private val SPOKEN_UNIT_NUMBERS = mapOf(
        "zehn" to "10", "elf" to "11", "zwölf" to "12", "zwoelf" to "12",
        "dreizehn" to "13", "vierzehn" to "14", "fünfzehn" to "15", "fuenfzehn" to "15",
        "sechzehn" to "16", "siebzehn" to "17", "achtzehn" to "18", "neunzehn" to "19",
        "zwanzig" to "20", "fünfundzwanzig" to "25", "fuenfundzwanzig" to "25",
        "dreißig" to "30", "dreissig" to "30", "fünfunddreißig" to "35", "fuenfunddreissig" to "35",
        "vierzig" to "40", "fünfundvierzig" to "45", "fuenfundvierzig" to "45",
        "fünfzig" to "50", "fuenfzig" to "50", "sechzig" to "60", "siebzig" to "70",
        "fünfundsiebzig" to "75", "fuenfundsiebzig" to "75",
        "achtzig" to "80", "neunzig" to "90",
        "hundert" to "100", "einhundert" to "100",
        "hundertzwanzig" to "120", "einhundertzwanzig" to "120",
        "hundertfünfzig" to "150", "einhundertfünfzig" to "150", "hundertfuenfzig" to "150", "einhundertfuenfzig" to "150",
        "zweihundert" to "200", "dreihundert" to "300"
    )
    private val SPOKEN_NUMBER_BEFORE_UNIT = Regex(
        """\b(${SPOKEN_UNIT_NUMBERS.keys.joinToString("|") { Regex.escape(it) }})\s+(?=(?:g|gr|gramm|ml|milliliter|kh|kohlenhydrate(?:n)?)\b)""",
        RegexOption.IGNORE_CASE
    )
    private val COUNT_AND_UNIT = Regex(
        """^\s*(\d+(?:[.,]\d+)?|ein(?:e[mnrs]?)?|zwei|drei|vier|fünf|fuenf|sechs|sieben|acht|halb(?:e[rs]?)?)\s*(?:(scheiben?|stück(?:e)?|stueck(?:e)?|becher|gläser|glaeser|glas|tassen?|portion(?:en)?|teller|kugeln?|löffel|loeffel|el|tl)\s+)?(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val WORD_NUMBERS = mapOf(
        "ein" to 1.0, "eine" to 1.0, "einen" to 1.0, "einem" to 1.0, "einer" to 1.0, "eines" to 1.0,
        "halb" to 0.5, "halbe" to 0.5, "halben" to 0.5, "halber" to 0.5, "halbes" to 0.5,
        "zwei" to 2.0, "drei" to 3.0, "vier" to 4.0, "fünf" to 5.0, "fuenf" to 5.0,
        "sechs" to 6.0, "sieben" to 7.0, "acht" to 8.0
    )

    internal data class ParsedSegment(
        val foodPhrase: String,
        val explicitGrams: Double?,
        val count: Double?,
        val unitWord: String,
        val directCarbs: Double?,
        val isWithout: Boolean,
        val isAdditive: Boolean = false
    )

    internal val UNIT_PORTION_GRAMS = mapOf(
        "scheibe" to 45.0, "scheiben" to 45.0,
        "glas" to 250.0, "gläser" to 250.0, "glaeser" to 250.0,
        "tasse" to 200.0, "tassen" to 200.0,
        "becher" to 150.0,
        "kugel" to 60.0, "kugeln" to 60.0,
        "löffel" to 15.0, "loeffel" to 15.0, "el" to 15.0, "tl" to 5.0,
        "teller" to 250.0, "portion" to 150.0, "portionen" to 150.0
    )

    internal fun normalizeSpokenNumbers(raw: String): String =
        SPOKEN_NUMBER_BEFORE_UNIT.replace(raw) { m ->
            val num = SPOKEN_UNIT_NUMBERS[m.groupValues[1].lowercase()] ?: return@replace m.value
            "$num "
        }

    internal fun splitAndParseSegments(raw: String): List<ParsedSegment> {
        val cleaned = normalizeSpokenNumbers(raw.trim()).replace(INTRO_PREFIX, "").trim()
        if (cleaned.isBlank()) return emptyList()
        return cleaned.split(SEGMENT_SPLIT)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .flatMap { splitAdjacentQuantities(it) }
            .mapNotNull { parseSegmentFields(it) }
    }

    private fun splitAdjacentQuantities(chunk: String): List<String> {
        val boundaries = QTY_BOUNDARY.findAll(chunk).toList()
        if (boundaries.isEmpty()) return listOf(chunk)
        val out = ArrayList<String>(boundaries.size + 1)
        var start = 0
        for (m in boundaries) {
            val prefix = chunk.substring(start, m.range.first)
            if (prefix.any { it.isDigit() } && prefix.any { it.isLetter() }) {
                val part = prefix.trim()
                if (part.isNotBlank()) out += part
                start = m.range.last + 1
            }
        }
        val tail = chunk.substring(start).trim()
        if (tail.isNotBlank()) out += tail
        return if (out.isEmpty()) listOf(chunk) else out
    }

    internal fun parseSegmentFields(segmentRaw: String): ParsedSegment? {
        var seg = segmentRaw.trim()
        if (seg.isBlank()) return null
        val isWithout = seg.startsWith("ohne ", ignoreCase = true)
        if (isWithout) seg = seg.drop(5).trim()
        val isAdditive = !isWithout && Regex(
            """(?:^(?:noch(?:\s+ein(?:e[nr]?)?|\s+mal)?|plus|weitere[ns]?|dazu|extra)\b|\bdazu$)""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(seg)
        seg = seg.replace(
            Regex("""^(?:noch(?:\s+ein(?:e[nr]?)?|\s+mal)?|bitte|dazu|etwas|plus|weitere[ns]?|extra)\s+""", RegexOption.IGNORE_CASE),
            ""
        ).replace(Regex("""\s+(?:dazu|extra|plus)$""", RegexOption.IGNORE_CASE), "").trim()
        if (seg.isBlank()) return null

        val khMatch = DIRECT_CARBS.find(seg) ?: DIRECT_CARBS_PREFIX.find(seg)
        if (khMatch != null) {
            val kh = parseNum(khMatch.groupValues[1])
            if (kh != null && kh > 0.0) {
                val label = seg.removeRange(khMatch.range).trim().ifBlank { "Sprach-KH" }
                return ParsedSegment(label, explicitGrams = null, count = null, unitWord = "", directCarbs = kh, isWithout = isWithout, isAdditive = isAdditive)
            }
        }

        val gramsMatch = EXPLICIT_GRAMS.find(seg)
        if (gramsMatch != null) {
            val g = parseNum(gramsMatch.groupValues[1])
            val nameQuery = seg.removeRange(gramsMatch.range)
                .replace(Regex("""^\s*(?:ca\.?|circa|etwa)\s*""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (g != null && g > 0.0 && nameQuery.isNotBlank()) {
                return ParsedSegment(nameQuery, explicitGrams = g, count = null, unitWord = gramsMatch.groupValues[2].lowercase(), directCarbs = null, isWithout = isWithout, isAdditive = isAdditive)
            }
        }

        val parsedCount = COUNT_AND_UNIT.find(seg)
        return if (parsedCount != null) {
            val rawNum = parsedCount.groupValues[1].lowercase()
            val count = WORD_NUMBERS[rawNum] ?: parseNum(rawNum) ?: 1.0
            val unitWord = parsedCount.groupValues[2].lowercase()
            val foodPhrase = parsedCount.groupValues[3].trim()
            if (foodPhrase.isBlank()) null
            else ParsedSegment(foodPhrase, explicitGrams = null, count = count, unitWord = unitWord, directCarbs = null, isWithout = isWithout, isAdditive = isAdditive)
        } else {
            ParsedSegment(seg, explicitGrams = null, count = null, unitWord = "", directCarbs = null, isWithout = isWithout, isAdditive = isAdditive)
        }
    }

    internal fun unitMatches(portionName: String, spokenUnit: String): Boolean {
        val p = FoodSearch.fold(portionName).trim()
        val u = FoodSearch.fold(spokenUnit).trim()
        if (p.isEmpty() || u.isEmpty()) return false
        return p == u || p.startsWith(u) || u.startsWith(p) ||
            (p.length >= 4 && u.startsWith(p.take(4)))
    }

    fun parse(
        spokenText: String,
        journal: Journal,
        blsFoods: List<BlsFood> = emptyList(),
        aiFoods: List<RecognizedFood> = emptyList()
    ): VoiceMealParseResult {
        val cleaned = spokenText.trim().replace(INTRO_PREFIX, "").trim()
        if (cleaned.isBlank()) {
            return VoiceMealParseResult(title = "Spracheingabe", items = emptyList(), totalCarbs = 0.0)
        }

        // 1. Direkte KH-Ansage ("45 Gramm Kohlenhydrate", "KH 30")
        val directMatch = DIRECT_CARBS.find(cleaned) ?: DIRECT_CARBS_PREFIX.find(cleaned)
        if (directMatch != null && directMatch.range.last >= cleaned.length - 4) {
            val carbs = parseNum(directMatch.groupValues[1]) ?: 0.0
            if (carbs > 0.0) {
                return VoiceMealParseResult(
                    title = "Schnell-KH",
                    items = listOf(MealItem.namedCarbs("Sprach-KH", carbs)),
                    totalCarbs = roundCarbs(carbs),
                    matchedCount = 1
                )
            }
        }

        // 2. Direkter Treffer auf gespeicherte Favoriten / Gerichte / Lebensmittel
        val hasSplit = SEGMENT_SPLIT.containsMatchIn(cleaned)
        if (!hasSplit) {
            findExactTemplate(cleaned, journal.templates)?.let { tpl ->
                val carbs = if (tpl.isPotRecipe) tpl.displayCarbs else tpl.carbs
                return VoiceMealParseResult(
                    title = tpl.name,
                    items = tpl.items,
                    totalCarbs = roundCarbs(carbs),
                    templateId = tpl.id,
                    defaultSeaMin = tpl.defaultSeaMin,
                    defaultSplitSpec = tpl.defaultSplitSpec,
                    matchedCount = 1
                )
            }
        }

        // 3. Mehrteilige deutsche Spracheingabe zerlegen
        val blsIndex = BlsIndex.of(blsFoods)
        val segments = cleaned.split(SEGMENT_SPLIT).map { it.trim() }.filter { it.isNotBlank() }
        val resolvedItems = ArrayList<MealItem>()
        val titleParts = ArrayList<String>()
        var singleTemplate: MealTemplate? = null

        for (seg in segments) {
            val item = parseSegment(seg, journal, blsIndex)
            if (item != null) {
                resolvedItems += item
                titleParts += item.name
                if (segments.size == 1) {
                    singleTemplate = findExactTemplate(seg, journal.templates)
                }
            }
        }

        if (resolvedItems.isNotEmpty()) {
            val total = roundCarbs(resolvedItems.sumOf { it.carbs })
            val title = singleTemplate?.name ?: titleParts.distinct().joinToString(" & ").take(42)
            return VoiceMealParseResult(
                title = title.ifBlank { cleaned.take(40) },
                items = resolvedItems,
                totalCarbs = total,
                templateId = singleTemplate?.id.orEmpty(),
                defaultSeaMin = singleTemplate?.defaultSeaMin,
                defaultSplitSpec = singleTemplate?.defaultSplitSpec.orEmpty(),
                matchedCount = resolvedItems.size,
                estimated = resolvedItems.any { it.isEstimated }
            )
        }

        // 4. Optionales KI-Fallback-Ergebnis (z. B. Gemini Nano Textanalyse)
        if (aiFoods.isNotEmpty()) {
            val aiItems = aiFoods.map { FoodMatcher.itemFor(it, journal.foods, blsIndex) }
            val total = roundCarbs(aiItems.sumOf { it.carbs })
            return VoiceMealParseResult(
                title = aiItems.joinToString(" & ") { it.name }.take(42).ifBlank { cleaned.take(40) },
                items = aiItems,
                totalCarbs = total,
                matchedCount = aiItems.size,
                estimated = aiItems.any { it.isEstimated }
            )
        }

        return VoiceMealParseResult(
            title = cleaned.take(42),
            items = emptyList(),
            totalCarbs = 0.0,
            matchedCount = 0
        )
    }

    /** Skaliert alle Positionen proportional auf die gewaehlten Ziel-KH. */
    fun scaleItemsToCarbs(items: List<MealItem>, targetCarbs: Double): List<MealItem> {
        if (targetCarbs <= 0.0 || items.isEmpty()) return items
        val cur = items.sumOf { it.carbs }
        if (cur <= 0.0) return items
        val factor = (targetCarbs / cur).coerceIn(0.05, 20.0)
        return items.map { it.copy(grams = roundGrams(it.grams * factor)) }
    }

    private fun parseSegment(segment: String, journal: Journal, blsIndex: BlsIndex): MealItem? {
        // Inline KH in einem Segment ("30 g KH Vollkornbrot" oder "Snack 20g KH")
        val khMatch = DIRECT_CARBS.find(segment)
        if (khMatch != null) {
            val kh = parseNum(khMatch.groupValues[1])
            if (kh != null && kh > 0.0) {
                val label = segment.removeRange(khMatch.range).trim().ifBlank { "Sprach-KH" }
                return MealItem.namedCarbs(label, kh)
            }
        }

        // Direkte Grammangabe + Lebensmittelname ("150 g Reis", "250 ml Milch")
        val gramsMatch = EXPLICIT_GRAMS.find(segment)
        if (gramsMatch != null) {
            val g = parseNum(gramsMatch.groupValues[1])
            val nameQuery = segment.removeRange(gramsMatch.range)
                .replace(Regex("""^\s*(?:ca\.?|circa|etwa)\s*""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (g != null && g > 0.0 && nameQuery.isNotBlank()) {
                val matched = FoodMatcher.match(nameQuery, null, journal.foods, blsIndex).best
                if (matched != null) {
                    val useCooked = matched.food.hasCookConversion() && matched.food.defaultCooked
                    return MealItem(
                        name = matched.food.name,
                        grams = g,
                        carbsPer100g = matched.food.effectiveCarbsPer100g(useCooked),
                        foodId = matched.food.id,
                        cooked = useCooked
                    )
                }
            }
        }

        // Stueck- / Portionen-Muster ("2 Scheiben Vollkornbrot", "eine Banane")
        val parsedCount = COUNT_AND_UNIT.find(segment)
        val count: Double
        val unitWord: String
        val foodPhrase: String
        if (parsedCount != null) {
            val rawNum = parsedCount.groupValues[1].lowercase()
            count = WORD_NUMBERS[rawNum] ?: parseNum(rawNum) ?: 1.0
            unitWord = parsedCount.groupValues[2].lowercase()
            foodPhrase = parsedCount.groupValues[3].trim()
        } else {
            count = 1.0
            unitWord = ""
            foodPhrase = segment.trim()
        }
        if (foodPhrase.isBlank()) return null

        // Erst eigenes Gericht pruefen
        val tpl = findExactTemplate(foodPhrase, journal.templates)
        if (tpl != null) {
            val c = (if (tpl.isPotRecipe) tpl.displayCarbs else tpl.carbs) * count
            return MealItem.namedCarbs(tpl.name, c)
        }

        val best = FoodMatcher.match(foodPhrase, null, journal.foods, blsIndex).best ?: return null
        val useCooked = best.food.hasCookConversion() && best.food.defaultCooked
        val basePortion = when {
            unitWord.isNotBlank() && best.food.portionGrams > 0.0 && unitMatches(best.food.portionName, unitWord) ->
                best.food.portionGrams
            unitWord.isNotBlank() && unitWord in UNIT_PORTION_GRAMS ->
                UNIT_PORTION_GRAMS[unitWord]!!
            best.food.portionGrams > 0.0 -> best.food.portionGrams
            else -> DefaultPortions.gramsFor(foodPhrase) ?: DefaultPortions.gramsFor(best.food.name) ?: 100.0
        }
        return MealItem(
            name = best.food.name,
            grams = roundGrams(count * basePortion),
            carbsPer100g = best.food.effectiveCarbsPer100g(useCooked),
            foodId = best.food.id,
            cooked = useCooked
        )
    }

    private fun findExactTemplate(query: String, templates: List<MealTemplate>): MealTemplate? {
        val qFold = FoodSearch.fold(query)
        if (qFold.isBlank()) return null
        val exact = templates.firstOrNull { FoodSearch.fold(it.name) == qFold }
        if (exact != null) return exact
        return templates.filter { FoodSearch.matches(it.name, query) }
            .maxByOrNull { (if (it.favorite) 1000 else 0) + it.uses * 10 - it.name.length }
            ?.takeIf { FoodSearch.fold(it.name).contains(qFold) || qFold.contains(FoodSearch.fold(it.name)) }
    }

    private fun parseNum(raw: String): Double? = raw.trim().replace(',', '.').toDoubleOrNull()
    private fun roundCarbs(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    private fun roundGrams(v: Double): Double = (v * 10.0).roundToInt() / 10.0
}
