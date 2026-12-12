package de.glucobridge.domain

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class VoiceItemSource { FAVORITE_DEFAULT, FAVORITE_OVERRIDE, SPOKEN_MATCH, AI_ESTIMATED }

data class VoiceResolvedItem(
    val id: String,
    val item: MealItem,
    val source: VoiceItemSource,
    val portionGrams: Double? = null,
    val portionName: String = ""
)

enum class VoiceQuestionKind { PICK_FAVORITE, PICK_FOOD, PICK_AMOUNT }

data class VoiceQuestionOption(
    val id: String,
    val label: String,
    val detail: String = "",
    val grams: Double? = null,
    val food: Food? = null,
    val templateId: String = ""
)

data class VoiceQuestion(
    val id: String,
    val kind: VoiceQuestionKind,
    val title: String,
    val subtitle: String = "",
    val targetItemId: String = "",
    val spokenPhrase: String = "",
    val gramsHint: Double? = null,
    val countHint: Double? = null,
    val unitWord: String = "",
    val options: List<VoiceQuestionOption> = emptyList()
)

data class VoiceAssistantState(
    val sessionId: String,
    val rev: Int = 1,
    val title: String = "",
    val mealTag: MealTag? = null,
    val baseTemplateId: String = "",
    val baseTemplateName: String = "",
    val saveAsFavorite: Boolean = false,
    val items: List<VoiceResolvedItem> = emptyList(),
    val questions: List<VoiceQuestion> = emptyList(),
    val pendingOverridesRaw: String = "",
    val defaultSeaMin: Int? = null,
    val defaultSplitSpec: String = "",
    val rawUtterance: String = "",
    val note: String = ""
) {
    val totalCarbs: Double
        get() = ((items.sumOf { it.item.carbs }) * 10.0).roundToInt() / 10.0

    val currentQuestion: VoiceQuestion?
        get() = questions.firstOrNull()
}

/**
 * Interaktive Sprach-Zustandsmaschine fuer die Smartwatch:
 *  - Erkennt Tageszeit-Tags, bestehende Favoriten-Vorlagen + Teil-Abweichungen ("darin ...", "ohne ...")
 *  - Behaelt nicht erwaehnte Zutaten des Favoriten mit ihren Standardwerten bei
 *  - Erzeugt bei Mehrdeutigkeiten oder fehlenden Mengen kompakte Rueckfragen statt blind zu raten
 *  - Unterstuetzt punktuelle Nachbearbeitung per Sprache ("ohne ...", "120 g Banane") oder Krone
 */
object VoiceMealAssistant {
    private val TAG_TOKENS = listOf(
        Regex("""\b(?:frühstück|fruehstueck|morgens)\b""", RegexOption.IGNORE_CASE) to MealTag.MORNING,
        Regex("""\b(?:mittagessen|mittags|mittag)\b""", RegexOption.IGNORE_CASE) to MealTag.NOON,
        Regex("""\b(?:abendessen|abendbrot|abends|abend)\b""", RegexOption.IGNORE_CASE) to MealTag.EVENING,
        Regex("""\b(?:snacks?|zwischendurch)\b""", RegexOption.IGNORE_CASE) to MealTag.SNACK,
        Regex("""\b(?:getränke?|getraenke?)\b""", RegexOption.IGNORE_CASE) to MealTag.DRINK
    )
    private val FAVORITE_WORD = Regex("""\b(?:favorit(?:en?)?|gericht|als\s+favorit)\b""", RegexOption.IGNORE_CASE)
    private val OVERRIDE_SPLIT = Regex(
        """\s+(?:mit\s+darin|darin|davon|aber\s+mit|aber\s+nur|heute\s+mit|allerdings|zutaten)\b\s*[:,-]?|\s*:\s*""",
        RegexOption.IGNORE_CASE
    )
    private val FIRST_OVERRIDE_BOUNDARY = Regex(
        """\s+(?=(?:\d+(?:[.,]\d+)?\s*(?:g|gr|gramm|ml|milliliter|l|kh|stk|stück|stueck|scheiben?|el|tl|löffel|loeffel|tassen?|becher|glas|gläser|glaeser|portion(?:en)?|\p{L}+)\b|ohne\b))""",
        RegexOption.IGNORE_CASE
    )
    private val SPLIT_TOKENS = Regex("""[^\p{L}\p{N}]+""")
    private val TEMPLATE_STOP_WORDS = setOf(
        "mit", "und", "oder", "im", "in", "am", "an", "auf",
        "der", "die", "das", "ein", "eine", "einen", "einem", "einer",
        "zum", "zur", "zu", "fuer", "aus", "von", "vom", "als", "beim", "bei"
    )
    private val HEADER_TRAILING_FILLERS = setOf(
        "mit", "und", "oder", "nur", "heute", "aber", "davon", "darin", "plus", "dazu", "bitte", "noch"
    )
    private val BARE_QUANTITY_ONLY = Regex(
        """^\s*(?:ca\.?|circa|etwa|nur)?\s*(?:\d+(?:[.,]\d+)?|ein(?:e[mnrs]?)?|zwei|drei|vier|fünf|fuenf|sechs|sieben|acht|halb(?:e[rs]?)?)\s*(?:g|gr|gramm|ml|milliliter|l|kh|kohlenhydrate|scheiben?|stück(?:e)?|stueck(?:e)?|becher|gläser|glaeser|glas|tassen?|portion(?:en)?|teller|kugeln?|el|tl|löffel|loeffel)?\s*$""",
        RegexOption.IGNORE_CASE
    )
    private const val MAX_QUESTIONS = 4
    private const val AMBIGUOUS_CARB_SPREAD = 8.0

    private data class TemplateScore(
        val tpl: MealTemplate,
        val score: Int,
        val tMatched: Int,
        val qMatched: Int,
        val exact: Boolean,
        val contentExact: Boolean,
        val allQueryInTemplate: Boolean,
        val allTemplateInQuery: Boolean
    ) {
        val isFullCoverage: Boolean
            get() = exact || contentExact || (allQueryInTemplate && allTemplateInQuery)
    }

    private fun extractTagsAndFavorite(spokenText: String): Triple<String, MealTag?, Boolean> {
        var work = VoiceMealParser.normalizeSpokenNumbers(spokenText.trim())
        var detectedTag: MealTag? = null
        for ((rx, tag) in TAG_TOKENS) {
            if (rx.containsMatchIn(work)) {
                detectedTag = detectedTag ?: tag
                work = work.replace(rx, " ")
            }
        }
        val explicitFavorite = FAVORITE_WORD.containsMatchIn(work)
        if (explicitFavorite) {
            work = work.replace(FAVORITE_WORD, " ")
        }
        work = work.replace(Regex("""\s+"""), " ").trim().trim(',', ';', ':')
        return Triple(work, detectedTag, explicitFavorite)
    }

    fun startSession(
        sessionId: String,
        spokenText: String,
        journal: Journal,
        blsFoods: List<BlsFood> = emptyList(),
        aiFoods: List<RecognizedFood> = emptyList()
    ): VoiceAssistantState {
        if (spokenText.isBlank()) {
            return VoiceAssistantState(sessionId = sessionId, title = "Spracheingabe", rawUtterance = spokenText)
        }

        // 1. Tageszeit & expliziten Favoriten-Wunsch aus der Sprache loesen
        val (work, detectedTag, explicitFavorite) = extractTagsAndFavorite(spokenText)

        // 2. Trenner ("darin", ":", ...) oder natuerlicher Uebergang zu Mengen/Zutaten -> Kopf + Aenderungen
        val (headerPart, overridesRaw) = splitHeaderAndOverrides(work, detectedTag, explicitFavorite, journal.templates)

        // 3. Favoriten-Abgleich anhand headerPart
        val tplCandidates = if (headerPart.isNotBlank()) {
            scoreTemplateCandidates(headerPart, detectedTag, journal.templates)
        } else emptyList()

        if (tplCandidates.size >= 2) {
            val top = tplCandidates[0].second
            val second = tplCandidates[1].second
            val topName = tplCandidates[0].first.name
            val qContent = contentTokens(headerPart)
            val qPlain = plainContentTokens(headerPart)
            val tPlain = plainContentTokens(topName)
            val mutualCoverage = qPlain.isNotEmpty() && tPlain.isNotEmpty() &&
                qPlain.all { q -> tPlain.any { t -> tokenMatches(q, t) } } &&
                tPlain.all { t -> qPlain.any { q -> tokenMatches(t, q) } }
            val exactTop = FoodSearch.fold(topName) == FoodSearch.fold(headerPart) ||
                (qContent.isNotEmpty() && contentTokens(topName) == qContent) ||
                (qPlain.isNotEmpty() && (tPlain == qPlain || tPlain.joinToString("") == qPlain.joinToString(""))) ||
                mutualCoverage
            if (!exactTop && top - second < 400) {
                val q = VoiceQuestion(
                    id = "q_fav",
                    kind = VoiceQuestionKind.PICK_FAVORITE,
                    title = "Welcher Favorit?",
                    subtitle = headerPart,
                    spokenPhrase = headerPart,
                    options = tplCandidates.take(3).map { (tpl, _) ->
                        val c = if (tpl.isPotRecipe) tpl.displayCarbs else tpl.carbs
                        VoiceQuestionOption(
                            id = "tpl_${tpl.id}",
                            label = tpl.name,
                            detail = "${fmt(c)} g KH",
                            templateId = tpl.id
                        )
                    } + VoiceQuestionOption(
                        id = "__new__",
                        label = "Neu anlegen",
                        detail = headerPart
                    )
                )
                return VoiceAssistantState(
                    sessionId = sessionId,
                    rev = 1,
                    title = headerPart.ifBlank { "Mahlzeit" },
                    mealTag = detectedTag,
                    saveAsFavorite = explicitFavorite,
                    questions = listOf(q),
                    pendingOverridesRaw = overridesRaw,
                    rawUtterance = spokenText
                )
            }
        }

        val chosenTpl = tplCandidates.firstOrNull()?.first
        val blsIndex = BlsIndex.of(blsFoods)
        if (chosenTpl != null) {
            val baseItems = itemsFromTemplate(chosenTpl, journal)
            val initial = VoiceAssistantState(
                sessionId = sessionId,
                rev = 1,
                title = chosenTpl.name,
                mealTag = detectedTag ?: chosenTpl.tags.firstOrNull(),
                baseTemplateId = chosenTpl.id,
                baseTemplateName = chosenTpl.name,
                saveAsFavorite = false,
                items = baseItems,
                defaultSeaMin = chosenTpl.defaultSeaMin,
                defaultSplitSpec = chosenTpl.defaultSplitSpec,
                rawUtterance = spokenText
            )
            return applySpokenClauses(initial, overridesRaw, journal, blsIndex, aiFoods)
        }

        val baseState = VoiceAssistantState(
            sessionId = sessionId,
            rev = 1,
            title = headerPart.ifBlank { "Sprach-Mahlzeit" },
            mealTag = detectedTag,
            saveAsFavorite = explicitFavorite,
            rawUtterance = spokenText
        )
        val after = applySpokenClauses(baseState, overridesRaw, journal, blsIndex, aiFoods)
        return if (headerPart.isBlank() && after.items.isNotEmpty()) {
            after.copy(title = after.items.joinToString(" & ") { it.item.name }.take(40))
        } else {
            after
        }
    }

    fun applyAnswer(
        state: VoiceAssistantState,
        questionId: String,
        optionId: String,
        customGrams: Double? = null,
        spokenAnswer: String = "",
        journal: Journal,
        blsFoods: List<BlsFood> = emptyList()
    ): VoiceAssistantState {
        val q = state.questions.firstOrNull { it.id == questionId } ?: return state
        val remaining = state.questions.filterNot { it.id == questionId }
        val blsIndex = BlsIndex.of(blsFoods)

        if (optionId == "__skip__") {
            return state.copy(rev = state.rev + 1, questions = remaining)
        }

        when (q.kind) {
            VoiceQuestionKind.PICK_FAVORITE -> {
                val chosenOpt = q.options.firstOrNull { it.id == optionId }
                val tpl = chosenOpt?.templateId?.takeIf { it.isNotBlank() }?.let { tid ->
                    journal.templates.firstOrNull { it.id == tid }
                }
                val nextBase = if (tpl != null) {
                    state.copy(
                        rev = state.rev + 1,
                        title = tpl.name,
                        mealTag = state.mealTag ?: tpl.tags.firstOrNull(),
                        baseTemplateId = tpl.id,
                        baseTemplateName = tpl.name,
                        saveAsFavorite = false,
                        items = itemsFromTemplate(tpl, journal),
                        questions = remaining,
                        pendingOverridesRaw = "",
                        defaultSeaMin = tpl.defaultSeaMin,
                        defaultSplitSpec = tpl.defaultSplitSpec
                    )
                } else {
                    state.copy(
                        rev = state.rev + 1,
                        baseTemplateId = "",
                        baseTemplateName = "",
                        questions = remaining,
                        pendingOverridesRaw = ""
                    )
                }
                return applySpokenClauses(nextBase, state.pendingOverridesRaw, journal, blsIndex, emptyList())
            }

            VoiceQuestionKind.PICK_FOOD -> {
                val selectedFood: Food? = if (spokenAnswer.isNotBlank()) {
                    FoodMatcher.match(spokenAnswer.trim(), null, journal.foods, blsIndex).best?.food
                } else {
                    q.options.firstOrNull { it.id == optionId }?.food
                }
                if (selectedFood == null) {
                    return state.copy(rev = state.rev + 1, questions = remaining)
                }
                val useCooked = selectedFood.hasCookConversion() && selectedFood.defaultCooked
                val resolvedGrams = resolveGramsForFood(
                    food = selectedFood,
                    explicitGrams = q.gramsHint,
                    count = q.countHint,
                    unitWord = q.unitWord,
                    foodPhrase = q.spokenPhrase
                )
                val newItemId = nextItemId(state.items)
                val grams = resolvedGrams ?: 100.0
                val entry = VoiceResolvedItem(
                    id = newItemId,
                    item = MealItem(
                        name = selectedFood.name,
                        grams = roundGrams(grams),
                        carbsPer100g = selectedFood.effectiveCarbsPer100g(useCooked),
                        foodId = selectedFood.id,
                        cooked = useCooked
                    ),
                    source = VoiceItemSource.SPOKEN_MATCH,
                    portionGrams = selectedFood.portionGrams.takeIf { it > 0.0 },
                    portionName = selectedFood.portionName
                )
                val extraQuestion = if (resolvedGrams == null) {
                    amountQuestion(newItemId, selectedFood.name, grams)
                } else null
                val nextQuestions = (remaining + listOfNotNull(extraQuestion)).take(MAX_QUESTIONS)
                return state.copy(
                    rev = state.rev + 1,
                    items = state.items + entry,
                    questions = nextQuestions
                )
            }

            VoiceQuestionKind.PICK_AMOUNT -> {
                val chosenGrams = (customGrams ?: q.options.firstOrNull { it.id == optionId }?.grams)
                    ?.coerceIn(1.0, 1500.0)
                    ?: return state.copy(rev = state.rev + 1, questions = remaining)
                val nextItems = state.items.map { entry ->
                    if (entry.id == q.targetItemId) {
                        val nextSource = if (entry.source == VoiceItemSource.FAVORITE_DEFAULT) {
                            VoiceItemSource.FAVORITE_OVERRIDE
                        } else entry.source
                        entry.copy(item = entry.item.copy(grams = roundGrams(chosenGrams)), source = nextSource)
                    } else entry
                }
                return state.copy(rev = state.rev + 1, items = nextItems, questions = remaining)
            }
        }
    }

    fun applyFollowUpVoice(
        state: VoiceAssistantState,
        spokenMod: String,
        journal: Journal,
        blsFoods: List<BlsFood> = emptyList(),
        aiFoods: List<RecognizedFood> = emptyList()
    ): VoiceAssistantState = applySpokenClauses(state, spokenMod, journal, BlsIndex.of(blsFoods), aiFoods)

    fun applyFollowUpToItems(
        baseState: VoiceAssistantState,
        spokenText: String,
        journal: Journal,
        blsFoods: List<BlsFood> = emptyList(),
        aiFoods: List<RecognizedFood> = emptyList()
    ): VoiceAssistantState {
        if (baseState.items.isEmpty() && baseState.baseTemplateId.isBlank()) {
            return startSession(baseState.sessionId, spokenText, journal, blsFoods, aiFoods)
        }
        val (work, detectedTag, explicitFavorite) = extractTagsAndFavorite(spokenText)
        val (headerPart, overridesRaw) = splitHeaderAndOverrides(work, detectedTag, explicitFavorite, journal.templates)
        val topMatch = if (headerPart.isNotBlank()) {
            scoreTemplateMatches(headerPart, detectedTag, journal.templates).firstOrNull()
        } else null

        val existingMatchIdx = if (headerPart.isNotBlank()) {
            findMatchingItemIndex(headerPart, baseState.items, journal.foods)
        } else -1
        val overridesIsBareQuantity = overridesRaw.isNotBlank() && BARE_QUANTITY_ONLY.matches(overridesRaw)
        val isExistingItemQuantityEdit = !explicitFavorite && existingMatchIdx >= 0 && (
            overridesIsBareQuantity ||
                (baseState.baseTemplateId.isNotBlank() && topMatch?.tpl?.id != baseState.baseTemplateId && (topMatch?.tpl?.items?.size ?: 0) <= baseState.items.size)
            )

        if (!isExistingItemQuantityEdit && topMatch != null && topMatch.isFullCoverage && (
                explicitFavorite ||
                    topMatch.tpl.items.size >= 2 ||
                    existingMatchIdx < 0
                )
        ) {
            val tpl = topMatch.tpl
            val blsIndex = BlsIndex.of(blsFoods)
            if (baseState.baseTemplateId == tpl.id) {
                return applySpokenClauses(baseState, overridesRaw, journal, blsIndex, aiFoods)
            }
            val mergedItems = baseState.items.toMutableList()
            for (tplEntry in itemsFromTemplate(tpl, journal)) {
                if (findMatchingItemIndex(tplEntry.item.name, mergedItems, journal.foods) < 0) {
                    mergedItems += tplEntry.copy(id = nextItemId(mergedItems))
                }
            }
            val preferTemplateMeta = baseState.baseTemplateId.isBlank() || tpl.items.size > baseState.items.size
            val nextBase = baseState.copy(
                rev = baseState.rev + 1,
                title = if (preferTemplateMeta) tpl.name else baseState.title,
                mealTag = baseState.mealTag ?: detectedTag ?: tpl.tags.firstOrNull(),
                baseTemplateId = if (preferTemplateMeta) tpl.id else baseState.baseTemplateId,
                baseTemplateName = if (preferTemplateMeta) tpl.name else baseState.baseTemplateName,
                items = mergedItems,
                defaultSeaMin = baseState.defaultSeaMin ?: tpl.defaultSeaMin,
                defaultSplitSpec = baseState.defaultSplitSpec.ifBlank { tpl.defaultSplitSpec }
            )
            return applySpokenClauses(nextBase, overridesRaw, journal, blsIndex, aiFoods)
        }

        return applyFollowUpVoice(baseState, VoiceMealParser.normalizeSpokenNumbers(spokenText), journal, blsFoods, aiFoods)
    }

    fun updateItemGrams(state: VoiceAssistantState, itemId: String, newGrams: Double): VoiceAssistantState {
        if (newGrams <= 0.0) return removeItem(state, itemId)
        val clamped = roundGrams(newGrams.coerceIn(1.0, 1500.0))
        val nextItems = state.items.map { entry ->
            if (entry.id == itemId) {
                val src = if (entry.source == VoiceItemSource.FAVORITE_DEFAULT) VoiceItemSource.FAVORITE_OVERRIDE else entry.source
                entry.copy(item = entry.item.copy(grams = clamped), source = src)
            } else entry
        }
        return state.copy(rev = state.rev + 1, items = nextItems)
    }

    fun removeItem(state: VoiceAssistantState, itemId: String): VoiceAssistantState =
        state.copy(rev = state.rev + 1, items = state.items.filterNot { it.id == itemId })

    private fun applySpokenClauses(
        state: VoiceAssistantState,
        rawText: String,
        journal: Journal,
        blsIndex: BlsIndex,
        aiFoods: List<RecognizedFood>
    ): VoiceAssistantState {
        if (rawText.isBlank() && aiFoods.isEmpty()) return state

        val items = state.items.toMutableList()
        val questions = state.questions.toMutableList()
        val segments = VoiceMealParser.splitAndParseSegments(rawText)
        var addedAny = false

        for (seg in segments) {
            if (seg.isWithout) {
                val matchIdx = findMatchingItemIndex(seg.foodPhrase, items, journal.foods)
                if (matchIdx >= 0) items.removeAt(matchIdx)
                continue
            }

            if (seg.directCarbs != null) {
                val id = nextItemId(items)
                items += VoiceResolvedItem(
                    id = id,
                    item = MealItem.namedCarbs(seg.foodPhrase, seg.directCarbs),
                    source = VoiceItemSource.SPOKEN_MATCH
                )
                addedAny = true
                continue
            }

            // Gegen bereits vorhandene Zutaten auf Teller/Topf/Favorit abgleichen ("100g Banane" ersetzt, "noch 15g Müsli dazu" addiert)
            if (items.isNotEmpty()) {
                val idx = findMatchingItemIndex(seg.foodPhrase, items, journal.foods)
                if (idx >= 0) {
                    val existing = items[idx]
                    val linkedFood = existing.item.foodId.takeIf { it.isNotBlank() }?.let { fid ->
                        journal.foods.firstOrNull { it.id == fid }
                    }
                    val parsedGrams = when {
                        seg.explicitGrams != null -> seg.explicitGrams
                        seg.count != null -> {
                            if (seg.unitWord.isBlank() && seg.count >= 15.0) {
                                // z. B. "80 Banane" nach verschlucktem "g" -> direkt als Gramm uebernehmen
                                seg.count
                            } else {
                                val unitBase = when {
                                    linkedFood != null && linkedFood.portionGrams > 0.0 &&
                                        (seg.unitWord.isBlank() || linkedFood.portionName.isBlank() || VoiceMealParser.unitMatches(linkedFood.portionName, seg.unitWord) || seg.unitWord.startsWith("scheib")) ->
                                        linkedFood.portionGrams
                                    seg.unitWord.isNotBlank() && seg.unitWord in VoiceMealParser.UNIT_PORTION_GRAMS ->
                                        VoiceMealParser.UNIT_PORTION_GRAMS[seg.unitWord]!!
                                    else -> existing.item.grams
                                }
                                seg.count * unitBase
                            }
                        }
                        else -> existing.item.grams
                    }
                    val hasDelta = seg.explicitGrams != null || seg.count != null
                    val finalGrams = if (seg.isAdditive && hasDelta && parsedGrams > 0.0) {
                        existing.item.grams + parsedGrams
                    } else {
                        parsedGrams
                    }
                    val nextSrc = if (state.baseTemplateId.isNotBlank()) VoiceItemSource.FAVORITE_OVERRIDE else VoiceItemSource.SPOKEN_MATCH
                    items[idx] = existing.copy(
                        item = existing.item.copy(grams = roundGrams(finalGrams.coerceIn(1.0, 1500.0))),
                        source = nextSrc
                    )
                    addedAny = true
                    continue
                }
            }

            // Neues Lebensmittel aufloesen (eigene Lebensmittel + BLS)
            val match = FoodMatcher.match(seg.foodPhrase, null, journal.foods, blsIndex)
            val candidates = match.all
                .distinctBy { FoodSearch.fold(it.food.name) }
                .take(3)
            if (candidates.isEmpty()) continue

            val best = match.best ?: candidates.first()
            val exactOwn = best.own && FoodSearch.fold(best.food.name) == FoodSearch.fold(seg.foodPhrase)
            val minC = candidates.minOf { it.food.carbsPer100g }
            val maxC = candidates.maxOf { it.food.carbsPer100g }
            val ambiguous = !exactOwn && candidates.size >= 2 && (match.best == null || (maxC - minC) > AMBIGUOUS_CARB_SPREAD)

            if (ambiguous && questions.size < MAX_QUESTIONS) {
                questions += VoiceQuestion(
                    id = "q_food_${questions.size + 1}_${seg.foodPhrase.hashCode().and(0xFFF)}",
                    kind = VoiceQuestionKind.PICK_FOOD,
                    title = "Welches „${seg.foodPhrase}“?",
                    subtitle = buildFoodHint(seg),
                    spokenPhrase = seg.foodPhrase,
                    gramsHint = seg.explicitGrams,
                    countHint = seg.count,
                    unitWord = seg.unitWord,
                    options = candidates.mapIndexed { idx, c ->
                        VoiceQuestionOption(
                            id = "opt_$idx",
                            label = c.food.name,
                            detail = "${fmt(c.food.carbsPer100g)} g KH/100 g" + if (c.own) " · eigen" else "",
                            food = c.food
                        )
                    }
                )
                addedAny = true
                continue
            }

            val food = best.food
            val useCooked = food.hasCookConversion() && food.defaultCooked
            val resolvedGrams = resolveGramsForFood(food, seg.explicitGrams, seg.count, seg.unitWord, seg.foodPhrase)
            val grams = resolvedGrams ?: 100.0
            val itemId = nextItemId(items)
            items += VoiceResolvedItem(
                id = itemId,
                item = MealItem(
                    name = food.name,
                    grams = roundGrams(grams),
                    carbsPer100g = food.effectiveCarbsPer100g(useCooked),
                    foodId = food.id,
                    cooked = useCooked
                ),
                source = VoiceItemSource.SPOKEN_MATCH,
                portionGrams = food.portionGrams.takeIf { it > 0.0 },
                portionName = food.portionName
            )
            addedAny = true

            if (resolvedGrams == null && questions.size < MAX_QUESTIONS) {
                questions += amountQuestion(itemId, food.name, grams)
            }
        }

        // Optionales KI-Fallback, falls weder Favoriten noch eigene/BLS-Regeln etwas fanden
        if (!addedAny && items.isEmpty() && aiFoods.isNotEmpty()) {
            aiFoods.forEach { af ->
                val resolved = FoodMatcher.itemFor(af, journal.foods, blsIndex)
                items += VoiceResolvedItem(
                    id = nextItemId(items),
                    item = resolved,
                    source = if (resolved.isEstimated) VoiceItemSource.AI_ESTIMATED else VoiceItemSource.SPOKEN_MATCH
                )
            }
        }

        val sortedQuestions = questions
            .sortedBy { it.kind.ordinal }
            .take(MAX_QUESTIONS)

        return state.copy(
            rev = state.rev + 1,
            items = items,
            questions = sortedQuestions
        )
    }

    private fun itemsFromTemplate(tpl: MealTemplate, journal: Journal): List<VoiceResolvedItem> {
        val rawItems = if (tpl.isPotRecipe && tpl.carbs > 0.0 && tpl.displayCarbs > 0.0) {
            VoiceMealParser.scaleItemsToCarbs(tpl.items, tpl.displayCarbs)
        } else {
            tpl.items
        }
        return rawItems.mapIndexed { idx, mi ->
            val f = mi.foodId.takeIf { it.isNotBlank() }?.let { fid -> journal.foods.firstOrNull { it.id == fid } }
            VoiceResolvedItem(
                id = "it_${idx + 1}",
                item = mi,
                source = VoiceItemSource.FAVORITE_DEFAULT,
                portionGrams = f?.portionGrams?.takeIf { it > 0.0 },
                portionName = f?.portionName.orEmpty()
            )
        }
    }

    private fun stripTrailingHeaderFillers(raw: String): String {
        var cur = raw.trim().trim(',', ';', ':', '.', '-')
        while (cur.isNotEmpty()) {
            val parts = cur.split(Regex("""\s+"""))
            val lastWord = parts.lastOrNull()?.lowercase(Locale.GERMAN)?.trim(',', ';', ':', '.', '-') ?: break
            if (lastWord in HEADER_TRAILING_FILLERS && parts.size >= 2) {
                cur = cur.substring(0, cur.length - parts.last().length).trim().trim(',', ';', ':', '.', '-')
            } else {
                break
            }
        }
        return cur
    }

    private fun splitHeaderAndOverrides(
        work: String,
        detectedTag: MealTag?,
        explicitFavorite: Boolean,
        templates: List<MealTemplate>
    ): Pair<String, String> {
        if (work.isBlank()) return "" to ""

        val splitMatch = OVERRIDE_SPLIT.find(work)
        if (splitMatch != null) {
            val header = stripTrailingHeaderFillers(work.substring(0, splitMatch.range.first))
            val overrides = work.substring(splitMatch.range.last + 1).trim()
            return header to overrides
        }

        // Alle natuerlichen Grenzen (Mengenangaben, Interpunktion, Wortgrenzen) sammeln und den besten Split waehlen
        val explicitSplits = LinkedHashSet<Int>()
        for (m in FIRST_OVERRIDE_BOUNDARY.findAll(work)) {
            if (m.range.first > 0) explicitSplits += m.range.first
        }
        for (i in work.indices) {
            val c = work[i]
            if (c == ',' || c == ';' || c == '.') {
                val betweenDigits = i > 0 && i + 1 < work.length && work[i - 1].isDigit() && work[i + 1].isDigit()
                if (!betweenDigits && i > 0) explicitSplits += i
            }
        }

        val candidatePositions = LinkedHashMap<Int, Boolean>() // pos -> isWordBoundaryOnly
        for (pos in explicitSplits) {
            candidatePositions[pos] = false
        }
        val wordStarts = Regex("""\S+""").findAll(work).toList()
        if (wordStarts.size >= 2) {
            val maxWords = minOf(6, wordStarts.size - 1)
            for (len in 1..maxWords) {
                val endPos = wordStarts[len - 1].range.last + 1
                candidatePositions.putIfAbsent(endPos, true)
            }
        }

        var bestSplit: Pair<String, String>? = null
        var bestSplitScore = Int.MIN_VALUE

        for ((idx, isWordBoundaryOnly) in candidatePositions) {
            val prefix = stripTrailingHeaderFillers(work.substring(0, idx))
            val rest = work.substring(idx).trim().trimStart(',', ';', ':', '.', ' ')
            if (prefix.isBlank() || rest.isBlank()) continue
            val top = scoreTemplateMatches(prefix, detectedTag, templates).firstOrNull() ?: continue
            if (isWordBoundaryOnly && !top.isFullCoverage) continue
            val splitScore = top.score +
                (if (top.isFullCoverage) 400 else 0) +
                top.tMatched * 600 +
                prefix.length.coerceAtMost(60)
            if (splitScore > bestSplitScore) {
                bestSplitScore = splitScore
                bestSplit = prefix to rest
            }
        }

        val fullPrefix = stripTrailingHeaderFillers(work)
        val fullTop = if (fullPrefix.isNotBlank()) {
            scoreTemplateMatches(fullPrefix, detectedTag, templates).firstOrNull()
        } else null
        if (fullTop != null) {
            val fullScore = fullTop.score +
                (if (fullTop.isFullCoverage) 400 else 0) +
                fullTop.tMatched * 600 +
                fullPrefix.length.coerceAtMost(60)
            if (bestSplit == null || fullScore > bestSplitScore) {
                return fullPrefix to ""
            }
        }

        if (bestSplit != null) {
            return bestSplit
        }

        if (explicitFavorite) {
            val firstNumOrOhne = explicitSplits.minOrNull()
            if (firstNumOrOhne != null && firstNumOrOhne > 0) {
                val prefix = stripTrailingHeaderFillers(work.substring(0, firstNumOrOhne))
                val rest = work.substring(firstNumOrOhne).trim().trimStart(',', ';', ':', '.', ' ')
                if (prefix.isNotBlank()) return prefix to rest
            }
            if (!work.contains(',') && !work.contains(" und ", ignoreCase = true)) {
                return work to ""
            }
        }

        return "" to work
    }

    private fun plainFold(raw: String): String =
        FoodSearch.fold(raw).replace("ae", "a").replace("oe", "o").replace("ue", "u")

    private fun contentTokens(raw: String): List<String> =
        FoodSearch.tokens(FoodSearch.fold(raw)).filter { it !in TEMPLATE_STOP_WORDS }

    private fun plainContentTokens(raw: String): List<String> =
        plainFold(raw).split(SPLIT_TOKENS).filter { it.length >= 2 && it !in TEMPLATE_STOP_WORDS }

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }

    private fun tokenMatches(a: String, b: String): Boolean {
        val pa = plainFold(a)
        val pb = plainFold(b)
        if (a == b || pa == pb) return true
        if ((pa.length >= 4 && pb.contains(pa)) || (pb.length >= 4 && pa.contains(pb))) return true
        val minLen = minOf(pa.length, pb.length)
        if (minLen >= 5 && abs(pa.length - pb.length) <= 2) {
            val maxDist = if (minLen >= 9) 2 else 1
            if (editDistance(pa, pb) <= maxDist) return true
        }
        val aStems = (FoodSearch.stems(a) + FoodSearch.stems(pa)).distinct()
        val bStems = (FoodSearch.stems(b) + FoodSearch.stems(pb)).distinct()
        return aStems.any { s1 ->
            bStems.any { s2 ->
                s1 == s2 || (s1.length >= 4 && s2.length >= 4 && (s1.startsWith(s2) || s2.startsWith(s1)))
            }
        }
    }

    private fun scoreTemplateCandidates(
        query: String,
        preferredTag: MealTag?,
        templates: List<MealTemplate>
    ): List<Pair<MealTemplate, Int>> =
        scoreTemplateMatches(query, preferredTag, templates).map { it.tpl to it.score }

    private fun scoreTemplateMatches(
        query: String,
        preferredTag: MealTag?,
        templates: List<MealTemplate>
    ): List<TemplateScore> {
        val qFold = FoodSearch.fold(query)
        val qPlainFold = plainFold(query)
        val qContent = contentTokens(query).ifEmpty { FoodSearch.tokens(qFold) }
        val qPlain = plainContentTokens(query).ifEmpty { qContent.map(::plainFold) }
        val qJoined = qPlain.joinToString("")
        if (qFold.isBlank() || qPlain.isEmpty()) return emptyList()

        return templates.mapNotNull { tpl ->
            val tFold = FoodSearch.fold(tpl.name)
            val tPlainFold = plainFold(tpl.name)
            val tContent = contentTokens(tpl.name).ifEmpty { FoodSearch.tokens(tFold) }
            val tPlain = plainContentTokens(tpl.name).ifEmpty { tContent.map(::plainFold) }
            val tJoined = tPlain.joinToString("")
            val exact = tFold == qFold || tPlainFold == qPlainFold
            val contentExact = (tContent.isNotEmpty() && tContent == qContent) ||
                (tPlain.isNotEmpty() && (tPlain == qPlain || (qJoined.length >= 5 && tJoined == qJoined)))
            val qMatched = qPlain.count { q -> tPlain.any { t -> tokenMatches(q, t) } }
            val tMatched = tPlain.count { t -> qPlain.any { q -> tokenMatches(t, q) } }
            val allQueryInTemplate = qMatched == qPlain.size
            val allTemplateInQuery = tPlain.isNotEmpty() && tMatched == tPlain.size
            val highOverlap = qMatched >= 2 &&
                qMatched * 100 >= qPlain.size * 75 &&
                tMatched * 100 >= tPlain.size * 75
            val queryInTemplate = tFold.contains(qFold) || tPlainFold.contains(qPlainFold)
            val templateInQuery = tPlain.size >= 2 && allTemplateInQuery &&
                (qFold.contains(tFold) || qPlainFold.contains(tPlainFold)) &&
                qPlain.size <= tPlain.size + 1
            val substringMatch = queryInTemplate || templateInQuery
            val matches = exact || contentExact || allQueryInTemplate || highOverlap || substringMatch
            if (!matches) return@mapNotNull null

            var score = 0
            if (exact) score += 5000
            else if (contentExact) score += 4800
            else if (allQueryInTemplate && allTemplateInQuery) score += 4500
            else if (allQueryInTemplate) score += 2500
            if (allTemplateInQuery) score += 900
            if (tpl.favorite) score += 800
            if (preferredTag != null && preferredTag in tpl.tags) score += 400
            score += (tpl.uses * 10).coerceAtMost(300)
            score += (qMatched + tMatched) * 120
            score -= (qPlain.size - qMatched) * 600
            score -= abs(tPlain.size - qPlain.size) * 150
            score -= abs(tFold.length - qFold.length)
            TemplateScore(
                tpl = tpl,
                score = score,
                tMatched = tMatched,
                qMatched = qMatched,
                exact = exact,
                contentExact = contentExact,
                allQueryInTemplate = allQueryInTemplate,
                allTemplateInQuery = allTemplateInQuery
            )
        }.sortedByDescending { it.score }
    }

    private fun findMatchingItemIndex(phrase: String, items: List<VoiceResolvedItem>, foods: List<Food>): Int {
        val pFold = FoodSearch.fold(phrase)
        val pPlain = plainFold(phrase)
        if (pFold.isBlank() || pPlain.isBlank()) return -1
        val rawPTokens = pPlain.split(SPLIT_TOKENS).filter { it.length >= 2 }
        val pTokens = rawPTokens
            .filter { it !in TEMPLATE_STOP_WORDS && it !in FoodSearch.MODIFIERS && it.any(Char::isLetter) }
            .ifEmpty { rawPTokens }
        val pExpandedTokens = pTokens.flatMap { pt ->
            listOf(pt) + FoodSearch.synonyms(pt).flatMap { syn ->
                plainFold(syn).split(SPLIT_TOKENS).filter { it.length >= 2 && it !in FoodSearch.MODIFIERS }
            }
        }.distinct()

        var bestIdx = -1
        var bestScore = Int.MIN_VALUE
        items.forEachIndexed { idx, entry ->
            val name = entry.item.name
            val nFold = FoodSearch.fold(name)
            val nPlain = plainFold(name)
            val rawNWords = nPlain.split(SPLIT_TOKENS).filter { it.length >= 2 }
            val nWords = rawNWords
                .filter { it !in TEMPLATE_STOP_WORDS && it !in FoodSearch.MODIFIERS && it.any(Char::isLetter) }
                .ifEmpty { rawNWords }
            val foodName = entry.item.foodId.takeIf { it.isNotBlank() }?.let { fid ->
                foods.firstOrNull { it.id == fid }?.name
            }.orEmpty()
            val fnFold = FoodSearch.fold(foodName)
            val fnPlain = plainFold(foodName)

            val baseScore = when {
                nFold == pFold || nPlain == pPlain ||
                    (fnFold.isNotEmpty() && fnFold == pFold) ||
                    (fnPlain.isNotEmpty() && fnPlain == pPlain) -> 1000
                rawNWords.any { it == pPlain } ||
                    (pPlain.length >= 5 && (nPlain.endsWith(pPlain) || pPlain.endsWith(nPlain))) -> 900
                FoodSearch.matches(name, phrase) || (foodName.isNotBlank() && FoodSearch.matches(foodName, phrase)) -> 800
                nPlain.contains(pPlain) || pPlain.contains(nPlain) ||
                    (fnPlain.isNotEmpty() && (fnPlain.contains(pPlain) || pPlain.contains(fnPlain))) -> 700
                pExpandedTokens.any { pt ->
                    nWords.any { nw -> tokenMatches(pt, nw) } ||
                        (pt.length >= 4 && (nPlain.contains(pt) || (fnPlain.isNotEmpty() && fnPlain.contains(pt))))
                } -> 550
                else -> 0
            }
            if (baseScore > 0) {
                val lenPenalty = abs(nPlain.length - pPlain.length).coerceAtMost(40)
                val totalScore = baseScore - lenPenalty
                if (totalScore > bestScore) {
                    bestScore = totalScore
                    bestIdx = idx
                }
            }
        }
        return bestIdx
    }

    private fun resolveGramsForFood(
        food: Food,
        explicitGrams: Double?,
        count: Double?,
        unitWord: String,
        foodPhrase: String
    ): Double? {
        if (explicitGrams != null && explicitGrams > 0.0) return explicitGrams
        if (count != null && count > 0.0) {
            val base = when {
                unitWord.isNotBlank() && food.portionGrams > 0.0 && VoiceMealParser.unitMatches(food.portionName, unitWord) ->
                    food.portionGrams
                unitWord.isNotBlank() && unitWord in VoiceMealParser.UNIT_PORTION_GRAMS ->
                    VoiceMealParser.UNIT_PORTION_GRAMS[unitWord]!!
                food.portionGrams > 0.0 -> food.portionGrams
                else -> DefaultPortions.gramsFor(foodPhrase) ?: DefaultPortions.gramsFor(food.name) ?: 100.0
            }
            return count * base
        }
        if (food.portionGrams > 0.0) return food.portionGrams
        return DefaultPortions.gramsFor(foodPhrase) ?: DefaultPortions.gramsFor(food.name)
    }

    private fun amountQuestion(targetItemId: String, foodName: String, defaultGrams: Double): VoiceQuestion =
        VoiceQuestion(
            id = "q_amt_$targetItemId",
            kind = VoiceQuestionKind.PICK_AMOUNT,
            title = "Wie viel ${foodName.take(24)}?",
            subtitle = "Gramm / ml per Krone oder Auswahl",
            targetItemId = targetItemId,
            gramsHint = defaultGrams,
            options = listOf(50.0, 100.0, 150.0, 200.0).map { g ->
                VoiceQuestionOption(id = "amt_${g.toInt()}", label = "${g.toInt()} g", grams = g)
            }
        )

    private fun buildFoodHint(seg: VoiceMealParser.ParsedSegment): String = buildList {
        seg.explicitGrams?.let { add("${fmt(it)} g") }
        if (seg.explicitGrams == null && seg.count != null) {
            val cStr = fmt(seg.count)
            add(if (seg.unitWord.isNotBlank()) "$cStr ${seg.unitWord}" else "${cStr}×")
        }
    }.joinToString(" ")

    private fun nextItemId(items: List<VoiceResolvedItem>): String {
        var n = items.size + 1
        val used = items.mapTo(HashSet()) { it.id }
        while ("it_$n" in used) n++
        return "it_$n"
    }

    private fun fmt(v: Double): String =
        String.format(Locale.GERMANY, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

    private fun roundGrams(v: Double): Double = (v * 10.0).roundToInt() / 10.0
}
