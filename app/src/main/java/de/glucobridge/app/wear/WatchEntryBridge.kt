package de.glucobridge.app.wear

import android.content.Context
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import de.glucobridge.app.alarm.BolusTimerManager
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.BlsStore
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.domain.BolusSplitSpec
import de.glucobridge.domain.DoseInput
import de.glucobridge.domain.DoseSuggester
import de.glucobridge.domain.DoseSuggestion
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PhotoRecognizer
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.VoiceAssistantState
import de.glucobridge.domain.VoiceItemSource
import de.glucobridge.domain.VoiceMealAssistant
import de.glucobridge.domain.VoiceMealParser
import de.glucobridge.domain.VoiceResolvedItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Handy-Bruecke fuer die Mahlzeiten- & Bolus-Eingabe von der Pixel Watch:
 *  - Spiegelt Top-Favoriten/Zuletzt-Eintraege, Therapie-Parameter & aktuelles IOB via /watch-catalog
 *  - Berechnet exakte Dosisvorschlaege ueber [DoseSuggester] (/watch-dose-suggest -> /watch-dose-reply)
 *  - Loest Spracheingaben ueber [VoiceMealParser] + optionales Gemini Nano auf (/watch-voice-meal -> /watch-voice-reply)
 *  - Uebernimmt abgeschlossene Eingaben & 5s-Undo idempotent ins Tagebuch (/watch-entry, /watch-entry-undo)
 */
class WatchEntryBridge(
    context: Context,
    private val journalRepo: JournalRepository,
    private val glucoseRepo: GlucoseRepository,
    private val doseSuggester: DoseSuggester?,
    private val blsStore: BlsStore,
    private val photoRecognizer: PhotoRecognizer?,
    private val bolusTimerManager: BolusTimerManager,
    private val draftStore: WatchDraftStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val app = context.applicationContext
    private val dataClient = Wearable.getDataClient(app)
    private val messageClient = Wearable.getMessageClient(app)
    private val nodeClient = Wearable.getNodeClient(app)
    private val entryMutex = Mutex()
    private val voiceMutex = Mutex()
    private val voiceSessions = LinkedHashMap<String, Pair<Long, VoiceAssistantState>>()
    private val undoIds = LinkedHashSet<String>()

    init {
        scope.launch {
            var lastHash = 0
            combine(
                journalRepo.journal.filterNotNull(),
                glucoseRepo.state,
                draftStore.vessels,
                draftStore.openPots
            ) { j, st, vessels, openPots -> Triple(j, st, vessels to openPots) }
                .collect { (j, st, potState) ->
                    val hash = pushCatalogIfChanged(j, lastHash, st, potState.first, potState.second)
                    lastHash = hash
                }
        }
        scope.launch {
            draftStore.draftSyncEvent.collect { (origin, snapshot) ->
                if (origin == "PHONE") {
                    pushDraftToWatch(snapshot)
                }
            }
        }
    }

    private fun pushCatalogIfChanged(
        j: Journal,
        prevHash: Int,
        @Suppress("UNUSED_PARAMETER") st: GlucoseState,
        storedVessels: List<PotVessel>,
        openPots: List<OpenPot>
    ): Int {
        val favs = collectFavorites(j)
        val recs = collectRecents(j)
        val quickFoods = collectQuickFoods(j)
        val vessels = mergeVessels(storedVessels, j)
        val pots = openPots.filterNot { it.isExpired() }
        val suggestionOn = doseSuggester != null && j.therapy.suggestionEnabled
        val iob = ((j.therapy.bolusCurve().active(j.doses, System.currentTimeMillis())) * 10.0).roundToInt() / 10.0
        val hash = favs.hashCode() * 31 +
            recs.hashCode() * 19 +
            quickFoods.hashCode() * 13 +
            vessels.hashCode() * 11 +
            pots.hashCode() * 7 +
            (j.therapy.penStep.hashCode() * 17) +
            (if (suggestionOn) 7 else 0) +
            iob.hashCode() +
            j.therapy.morningStartMin * 3 + j.therapy.noonStartMin * 5 + j.therapy.eveningStartMin * 7
        if (hash == prevHash) return hash

        runCatching {
            val req = PutDataMapRequest.create(PATH_CATALOG).apply {
                dataMap.putDouble("penStep", j.therapy.penStep)
                dataMap.putBoolean("suggestionEnabled", suggestionOn)
                dataMap.putDouble("iob", iob)
                dataMap.putInt("morningStart", j.therapy.morningStartMin)
                dataMap.putInt("noonStart", j.therapy.noonStartMin)
                dataMap.putInt("eveningStart", j.therapy.eveningStartMin)

                dataMap.putStringArrayList("ids", ArrayList(favs.map { it.id }))
                dataMap.putStringArrayList("kinds", ArrayList(favs.map { it.kind }))
                dataMap.putStringArrayList("names", ArrayList(favs.map { it.name }))
                dataMap.putStringArrayList("carbs", ArrayList(favs.map { String.format(Locale.US, "%.1f", it.carbs) }))
                dataMap.putStringArrayList("tags", ArrayList(favs.map { it.tags }))
                dataMap.putStringArrayList("templateIds", ArrayList(favs.map { it.templateId }))
                dataMap.putIntegerArrayList("seaMins", ArrayList(favs.map { it.seaMin }))
                dataMap.putStringArrayList("splitSpecs", ArrayList(favs.map { it.splitSpec }))
                dataMap.putIntegerArrayList("uses", ArrayList(favs.map { it.uses }))
                dataMap.putStringArrayList("lastUsed", ArrayList(favs.map { it.lastUsed.toString() }))
                dataMap.putStringArrayList("favItems", ArrayList(favs.map { it.itemsEncoded }))

                dataMap.putStringArrayList("rIds", ArrayList(recs.map { it.id }))
                dataMap.putStringArrayList("rNames", ArrayList(recs.map { it.name }))
                dataMap.putStringArrayList("rCarbs", ArrayList(recs.map { String.format(Locale.US, "%.1f", it.carbs) }))
                dataMap.putStringArrayList("rTags", ArrayList(recs.map { it.tags }))
                dataMap.putStringArrayList("rTemplateIds", ArrayList(recs.map { it.templateId }))
                dataMap.putIntegerArrayList("rSeaMins", ArrayList(recs.map { it.seaMin }))
                dataMap.putStringArrayList("rSplitSpecs", ArrayList(recs.map { it.splitSpec }))
                dataMap.putIntegerArrayList("rUses", ArrayList(recs.map { it.uses }))
                dataMap.putStringArrayList("rTimes", ArrayList(recs.map { it.lastUsed.toString() }))
                dataMap.putStringArrayList("rItems", ArrayList(recs.map { it.itemsEncoded }))

                dataMap.putStringArrayList("foodIds", ArrayList(quickFoods.map { it.id }))
                dataMap.putStringArrayList("foodNames", ArrayList(quickFoods.map { it.name }))
                dataMap.putStringArrayList("foodCarbs100", ArrayList(quickFoods.map { String.format(Locale.US, "%.2f", it.carbsPer100g) }))
                dataMap.putStringArrayList("foodPortions", ArrayList(quickFoods.map { String.format(Locale.US, "%.1f", it.portionGrams) }))
                dataMap.putStringArrayList("foodCookedCarbs100", ArrayList(quickFoods.map {
                    if (it.hasCookConversion()) String.format(Locale.US, "%.2f", it.effectiveCarbsPer100g(cooked = true)) else "0"
                }))
                dataMap.putIntegerArrayList("foodDefaultCooked", ArrayList(quickFoods.map {
                    if (it.hasCookConversion() && it.defaultCooked) 1 else 0
                }))

                dataMap.putString("vesselsEncoded", WatchDraftStore.encodeVessels(vessels))
                dataMap.putString("openPotsEncoded", WatchDraftStore.encodeOpenPots(pots))
                dataMap.putLong("nonce", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(req)
        }
        return hash
    }

    private data class CompactCatalogRow(
        val id: String,
        val kind: String,
        val name: String,
        val carbs: Double,
        val tags: String,
        val templateId: String,
        val seaMin: Int,
        val splitSpec: String,
        val uses: Int,
        val lastUsed: Long,
        val itemsEncoded: String = ""
    )

    private fun altCarbsFor(food: de.glucobridge.domain.Food?, cooked: Boolean): Double =
        if (food != null && food.hasCookConversion()) {
            if (cooked) food.carbsPer100g else food.effectiveCarbsPer100g(cooked = true)
        } else 0.0

    private fun encodeMealItemsCompact(
        items: List<MealItem>,
        foodsById: Map<String, de.glucobridge.domain.Food> = emptyMap()
    ): String =
        items.take(14).mapIndexed { idx, mi ->
            SharedDraftItem(
                id = "fi_${idx + 1}",
                name = mi.name,
                grams = mi.grams,
                carbsPer100g = mi.carbsPer100g,
                foodId = mi.foodId,
                source = "FAVORITE_DEFAULT",
                cooked = mi.cooked,
                altCarbsPer100g = altCarbsFor(foodsById[mi.foodId], mi.cooked)
            )
        }.let { WatchDraftStore.encodeItems(it) }

    private fun collectFavorites(j: Journal): List<CompactCatalogRow> {
        val rows = ArrayList<CompactCatalogRow>(MAX_CATALOG_ITEMS)
        val seenKeys = HashSet<String>()
        val foodsById = j.foods.associateBy { it.id }

        for (fav in Favorites.all(j).sortedWith(
            compareByDescending<de.glucobridge.domain.FavoriteEntry> { it.dish?.uses ?: it.food?.uses ?: 0 }
                .thenByDescending { it.dish?.lastUsed ?: it.food?.lastUsed ?: 0L }
                .thenBy { it.name.lowercase(Locale.GERMAN) }
        )) {
            if (rows.size >= MAX_CATALOG_ITEMS) break
            val tpl = fav.dish
            val food = fav.food
            val id = if (tpl != null) "d:${tpl.id}" else "f:${food?.id.orEmpty()}"
            if (!seenKeys.add(id)) continue
            val uses = tpl?.uses ?: food?.uses ?: 0
            val lastUsed = tpl?.lastUsed ?: food?.lastUsed ?: 0L
            val itemsEnc = when {
                tpl != null && tpl.items.isNotEmpty() -> {
                    val base = if (tpl.isPotRecipe && tpl.carbs > 0.0 && tpl.displayCarbs > 0.0) {
                        VoiceMealParser.scaleItemsToCarbs(tpl.items, tpl.displayCarbs)
                    } else tpl.items
                    encodeMealItemsCompact(base, foodsById)
                }
                food != null -> {
                    val g = if (food.portionGrams > 0.0) food.portionGrams else 100.0
                    val useCooked = food.hasCookConversion() && food.defaultCooked
                    encodeMealItemsCompact(listOf(MealItem(food.name, g, food.effectiveCarbsPer100g(useCooked), food.id, cooked = useCooked)), foodsById)
                }
                else -> ""
            }
            rows += CompactCatalogRow(
                id = id,
                kind = if (tpl != null) "DISH" else "FOOD",
                name = fav.name,
                carbs = fav.carbs,
                tags = fav.tags.joinToString(",") { it.name },
                templateId = tpl?.id.orEmpty(),
                seaMin = tpl?.defaultSeaMin ?: -1,
                splitSpec = tpl?.defaultSplitSpec.orEmpty(),
                uses = uses,
                lastUsed = lastUsed,
                itemsEncoded = itemsEnc
            )
        }
        return rows
    }

    private fun collectRecents(j: Journal): List<CompactCatalogRow> {
        val rows = ArrayList<CompactCatalogRow>(MAX_RECENT_ITEMS)
        val seenKeys = HashSet<String>()
        val foodsById = j.foods.associateBy { it.id }
        for (rec in Favorites.recent(j, limit = MAX_RECENT_ITEMS)) {
            val sigKey = "r:${Favorites.signature(rec.meal.items)}"
            if (!seenKeys.add(sigKey)) continue
            val recDish = rec.dish
            rows += CompactCatalogRow(
                id = sigKey,
                kind = "RECENT",
                name = rec.name,
                carbs = rec.meal.carbs,
                tags = rec.tag.name,
                templateId = recDish?.id ?: rec.meal.templateId,
                seaMin = recDish?.defaultSeaMin ?: -1,
                splitSpec = recDish?.defaultSplitSpec.orEmpty(),
                uses = rec.times,
                lastUsed = rec.meal.time,
                itemsEncoded = encodeMealItemsCompact(rec.meal.items, foodsById)
            )
        }
        return rows
    }

    private fun collectQuickFoods(j: Journal): List<de.glucobridge.domain.Food> =
        j.foods
            .sortedWith(
                compareByDescending<de.glucobridge.domain.Food> { it.uses }
                    .thenByDescending { it.lastUsed }
                    .thenBy { it.name.lowercase(Locale.GERMAN) }
            )
            .take(MAX_QUICK_FOODS)

    private fun mergeVessels(stored: List<PotVessel>, j: Journal): List<PotVessel> {
        val out = ArrayList<PotVessel>(stored)
        for (tpl in j.templates) {
            val tare = tpl.potTareGrams ?: continue
            if (tare <= 0.0) continue
            if (out.none { abs(it.tareGrams - tare) < 1.0 }) {
                out += PotVessel("tpl_${tpl.id}", "Topf (${tpl.name.take(12)})", tare)
            }
        }
        return out.take(16)
    }

    private fun pushDraftToWatch(snapshot: SharedDraftSnapshot?) {
        val now = System.currentTimeMillis()
        runCatching {
            val req = PutDataMapRequest.create(PATH_DRAFT_SYNC).apply {
                if (snapshot == null) {
                    dataMap.putBoolean("cleared", true)
                    dataMap.putString("origin", "PHONE")
                    dataMap.putLong("updatedAt", now)
                    dataMap.putLong("nonce", now)
                } else {
                    dataMap.putBoolean("cleared", false)
                    dataMap.putString("draftId", snapshot.draftId)
                    dataMap.putInt("rev", snapshot.rev)
                    dataMap.putLong("updatedAt", snapshot.updatedAt)
                    dataMap.putString("origin", "PHONE")
                    dataMap.putString("mode", snapshot.mode)
                    dataMap.putString("title", snapshot.title)
                    dataMap.putString("templateId", snapshot.templateId)
                    dataMap.putBoolean("saveAsFavorite", snapshot.saveAsFavorite)
                    dataMap.putInt("defaultSeaMin", snapshot.defaultSeaMin ?: -1)
                    dataMap.putString("defaultSplitSpec", snapshot.defaultSplitSpec)
                    dataMap.putString("items", WatchDraftStore.encodeItems(snapshot.items))
                    dataMap.putLong("nonce", now)
                }
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(req)
        }
        val bytes = if (snapshot == null) {
            "cleared=true\norigin=PHONE\nupdatedAt=$now\nnonce=$now".toByteArray(Charsets.UTF_8)
        } else {
            listOf(
                "cleared=false",
                "draftId=${clean(snapshot.draftId)}",
                "rev=${snapshot.rev}",
                "updatedAt=${snapshot.updatedAt}",
                "origin=PHONE",
                "mode=${clean(snapshot.mode)}",
                "title=${clean(snapshot.title)}",
                "templateId=${clean(snapshot.templateId)}",
                "saveAsFavorite=${snapshot.saveAsFavorite}",
                "defaultSeaMin=${snapshot.defaultSeaMin ?: -1}",
                "defaultSplitSpec=${clean(snapshot.defaultSplitSpec)}",
                "items=${WatchDraftStore.encodeItems(snapshot.items)}"
            ).joinToString("\n").toByteArray(Charsets.UTF_8)
        }
        runCatching {
            nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                for (n in nodes) runCatching { messageClient.sendMessage(n.id, PATH_DRAFT_SYNC, bytes) }
            }
        }
    }

    suspend fun handleDoseSuggest(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val reqId = map["reqId"].orEmpty()
        val rawCarbs = map["carbs"]?.toDoubleOrNull()
        val carbs = rawCarbs?.takeIf { it > 0.0 }
        val time = map["time"]?.toLongOrNull()?.takeIf { it > 0L } ?: System.currentTimeMillis()
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val (sugg, iob, rounded) = computeSuggestion(j, carbs, time)

        val replyLines = listOf(
            "reqId=${clean(reqId)}",
            "available=${sugg != null}",
            "total=${sugg?.total?.let { String.format(Locale.US, "%.2f", it) } ?: "-1"}",
            "rounded=${rounded?.let { String.format(Locale.US, "%.2f", it) } ?: "-1"}",
            "summary=${clean(formatLines(sugg))}",
            "note=${clean(sugg?.notes?.firstOrNull().orEmpty())}",
            "iob=${String.format(Locale.US, "%.1f", iob)}"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
        runCatching { messageClient.sendMessage(nodeId, PATH_DOSE_REPLY, replyLines) }
    }

    suspend fun handleVoiceMeal(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val reqId = map["reqId"].orEmpty()
        val text = map["text"].orEmpty().trim()
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val bls = runCatching { blsStore.foods() }.getOrDefault(emptyList())

        var parsed = VoiceMealParser.parse(text, j, bls)
        val recognizer = photoRecognizer
        if (parsed.matchedCount == 0 && text.isNotBlank() && recognizer != null) {
            val aiRes = runCatching { recognizer.parseSpokenMeal(text) }.getOrNull()
            if (aiRes != null && aiRes.foods.isNotEmpty()) {
                parsed = VoiceMealParser.parse(text, j, bls, aiFoods = aiRes.foods)
            }
        }

        val now = System.currentTimeMillis()
        val (sugg, iob, rounded) = if (parsed.totalCarbs > 0.0) {
            computeSuggestion(j, parsed.totalCarbs, now)
        } else {
            Triple(null, j.therapy.bolusCurve().active(j.doses, now), null)
        }

        val replyLines = listOf(
            "reqId=${clean(reqId)}",
            "title=${clean(parsed.title)}",
            "carbs=${String.format(Locale.US, "%.1f", parsed.totalCarbs)}",
            "templateId=${clean(parsed.templateId)}",
            "defaultSeaMin=${parsed.defaultSeaMin ?: -1}",
            "defaultSplitSpec=${clean(parsed.defaultSplitSpec)}",
            "matchedCount=${parsed.matchedCount}",
            "estimated=${parsed.estimated}",
            "suggestedUnits=${rounded?.let { String.format(Locale.US, "%.2f", it) } ?: "-1"}",
            "doseSummary=${clean(formatLines(sugg))}",
            "doseNote=${clean(sugg?.notes?.firstOrNull().orEmpty())}",
            "iob=${String.format(Locale.US, "%.1f", iob)}"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
        runCatching { messageClient.sendMessage(nodeId, PATH_VOICE_REPLY, replyLines) }
    }

    suspend fun handleVoiceStart(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val sessionId = map["sessionId"].orEmpty().trim()
        val text = map["text"].orEmpty().trim()
        val alts = map["alts"].orEmpty().split("||").map { it.trim() }.filter { it.isNotBlank() }
        if (sessionId.isBlank()) return
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val bls = runCatching { blsStore.foods() }.getOrDefault(emptyList())

        var next = VoiceMealAssistant.startSession(sessionId, text, j, bls)
        if ((next.baseTemplateId.isBlank() || next.items.isEmpty()) && alts.isNotEmpty()) {
            for (alt in alts) {
                val altState = VoiceMealAssistant.startSession(sessionId, alt, j, bls)
                val betterTemplate = next.baseTemplateId.isBlank() &&
                    altState.baseTemplateId.isNotBlank() &&
                    altState.questions.isEmpty()
                val rescuesEmpty = next.items.isEmpty() && next.questions.isEmpty() &&
                    (altState.items.isNotEmpty() || altState.questions.isNotEmpty())
                if (betterTemplate || rescuesEmpty) {
                    next = altState
                    break
                }
            }
        }
        val recognizer = photoRecognizer
        if (next.items.isEmpty() && next.questions.isEmpty() && text.isNotBlank() && recognizer != null) {
            val aiRes = runCatching { recognizer.parseSpokenMeal(text) }.getOrNull()
            if (aiRes != null && aiRes.foods.isNotEmpty()) {
                next = VoiceMealAssistant.startSession(sessionId, text, j, bls, aiFoods = aiRes.foods)
            }
        }
        val stored = voiceMutex.withLock {
            putVoiceSession(sessionId, next)
            next
        }
        pushVoiceState(nodeId, stored, j)
    }

    suspend fun handleVoiceAnswer(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val sessionId = map["sessionId"].orEmpty().trim()
        val questionId = map["questionId"].orEmpty().trim()
        val optionId = map["optionId"].orEmpty().trim()
        val customGrams = map["customGrams"]?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val spokenAnswer = map["spokenAnswer"].orEmpty().trim()
        if (sessionId.isBlank() || questionId.isBlank()) return
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val bls = runCatching { blsStore.foods() }.getOrDefault(emptyList())

        val updated = voiceMutex.withLock {
            val cur = voiceSessions[sessionId]?.second ?: return@withLock null
            val next = VoiceMealAssistant.applyAnswer(
                state = cur,
                questionId = questionId,
                optionId = optionId,
                customGrams = customGrams,
                spokenAnswer = spokenAnswer,
                journal = j,
                blsFoods = bls
            )
            putVoiceSession(sessionId, next)
            next
        } ?: return
        pushVoiceState(nodeId, updated, j)
    }

    suspend fun handleVoiceModify(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val sessionId = map["sessionId"].orEmpty().trim()
        val text = map["text"].orEmpty().trim()
        if (sessionId.isBlank() || text.isBlank()) return
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val bls = runCatching { blsStore.foods() }.getOrDefault(emptyList())

        val cur = voiceMutex.withLock { voiceSessions[sessionId]?.second } ?: return
        var next = VoiceMealAssistant.applyFollowUpVoice(cur, text, j, bls)
        val recognizer = photoRecognizer
        if (next.items == cur.items && next.questions.size == cur.questions.size && recognizer != null) {
            val aiRes = runCatching { recognizer.parseSpokenMeal(text) }.getOrNull()
            if (aiRes != null && aiRes.foods.isNotEmpty()) {
                next = VoiceMealAssistant.applyFollowUpVoice(cur, text, j, bls, aiFoods = aiRes.foods)
            }
        }
        val stored = voiceMutex.withLock {
            putVoiceSession(sessionId, next)
            next
        }
        pushVoiceState(nodeId, stored, j)
    }

    suspend fun handleVoiceEdit(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val sessionId = map["sessionId"].orEmpty().trim()
        val itemId = map["itemId"].orEmpty().trim()
        val grams = map["grams"]?.toDoubleOrNull() ?: return
        if (sessionId.isBlank() || itemId.isBlank()) return
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return

        val updated = voiceMutex.withLock {
            val cur = voiceSessions[sessionId]?.second ?: return@withLock null
            val next = if (grams <= 0.0) VoiceMealAssistant.removeItem(cur, itemId)
            else VoiceMealAssistant.updateItemGrams(cur, itemId, grams)
            putVoiceSession(sessionId, next)
            next
        } ?: return
        pushVoiceState(nodeId, updated, j)
    }

    private fun putVoiceSession(sessionId: String, state: VoiceAssistantState) {
        val now = System.currentTimeMillis()
        voiceSessions[sessionId] = now to state
        val it = voiceSessions.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.first > 20L * 60_000L || voiceSessions.size > 12) {
                it.remove()
            } else {
                break
            }
        }
    }

    private fun pushVoiceState(nodeId: String, state: VoiceAssistantState, j: Journal) {
        val now = System.currentTimeMillis()
        val (sugg, iob, rounded) = if (state.questions.isEmpty() && state.totalCarbs > 0.0) {
            computeSuggestion(j, state.totalCarbs, now)
        } else {
            Triple(null, j.therapy.bolusCurve().active(j.doses, now), null)
        }

        val foodsById = j.foods.associateBy { it.id }
        val itemsEncoded = state.items.take(16).joinToString(";;") { vi ->
            listOf(
                cleanCell(vi.id),
                cleanCell(vi.item.name),
                String.format(Locale.US, "%.1f", vi.item.grams),
                String.format(Locale.US, "%.1f", vi.item.carbs),
                vi.source.name,
                if (vi.item.cooked) "1" else "0",
                String.format(Locale.US, "%.2f", altCarbsFor(foodsById[vi.item.foodId], vi.item.cooked)),
                cleanCell(vi.item.foodId),
                String.format(Locale.US, "%.2f", vi.item.carbsPer100g)
            ).joinToString("|")
        }
        val q = state.currentQuestion
        val qOptionsEncoded = q?.options?.take(4)?.joinToString(";;") { opt ->
            listOf(
                cleanCell(opt.id),
                cleanCell(opt.label),
                cleanCell(opt.detail),
                opt.grams?.let { String.format(Locale.US, "%.1f", it) } ?: ""
            ).joinToString("|")
        }.orEmpty()

        val suggestedStr = rounded?.let { String.format(Locale.US, "%.2f", it) } ?: "-1"
        val summaryStr = clean(formatLines(sugg))
        val noteStr = clean(sugg?.notes?.firstOrNull().orEmpty())
        val iobStr = String.format(Locale.US, "%.1f", iob)
        val totalCarbsStr = String.format(Locale.US, "%.1f", state.totalCarbs)
        val mealTagStr = state.mealTag?.name.orEmpty()
        val seaMinInt = state.defaultSeaMin ?: -1
        val qRemaining = state.questions.size
        val qGramsHintStr = q?.gramsHint?.let { String.format(Locale.US, "%.1f", it) } ?: "-1"

        val lines = listOf(
            "sessionId=${clean(state.sessionId)}",
            "rev=${state.rev}",
            "title=${clean(state.title)}",
            "mealTag=$mealTagStr",
            "baseTemplateId=${clean(state.baseTemplateId)}",
            "baseTemplateName=${clean(state.baseTemplateName)}",
            "saveAsFavorite=${state.saveAsFavorite}",
            "totalCarbs=$totalCarbsStr",
            "items=$itemsEncoded",
            "qId=${clean(q?.id.orEmpty())}",
            "qKind=${clean(q?.kind?.name.orEmpty())}",
            "qTitle=${clean(q?.title.orEmpty())}",
            "qSub=${clean(q?.subtitle.orEmpty())}",
            "qRemaining=$qRemaining",
            "qGramsHint=$qGramsHintStr",
            "qOptions=$qOptionsEncoded",
            "defaultSeaMin=$seaMinInt",
            "defaultSplitSpec=${clean(state.defaultSplitSpec)}",
            "suggestedUnits=$suggestedStr",
            "doseSummary=$summaryStr",
            "doseNote=$noteStr",
            "iob=$iobStr",
            "note=${clean(state.note)}"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
        runCatching { messageClient.sendMessage(nodeId, PATH_VOICE_STATE, lines) }

        // Zusaetzlich via DataClient spiegeln, falls Display auf der Uhr zwischenzeitlich abgedunkelt ist.
        runCatching {
            val req = PutDataMapRequest.create(PATH_VOICE_STATE).apply {
                dataMap.putString("sessionId", state.sessionId)
                dataMap.putInt("rev", state.rev)
                dataMap.putString("title", state.title)
                dataMap.putString("mealTag", mealTagStr)
                dataMap.putString("baseTemplateId", state.baseTemplateId)
                dataMap.putString("baseTemplateName", state.baseTemplateName)
                dataMap.putBoolean("saveAsFavorite", state.saveAsFavorite)
                dataMap.putString("totalCarbs", totalCarbsStr)
                dataMap.putString("items", itemsEncoded)
                dataMap.putString("qId", q?.id.orEmpty())
                dataMap.putString("qKind", q?.kind?.name.orEmpty())
                dataMap.putString("qTitle", q?.title.orEmpty())
                dataMap.putString("qSub", q?.subtitle.orEmpty())
                dataMap.putInt("qRemaining", qRemaining)
                dataMap.putString("qGramsHint", qGramsHintStr)
                dataMap.putString("qOptions", qOptionsEncoded)
                dataMap.putInt("defaultSeaMin", seaMinInt)
                dataMap.putString("defaultSplitSpec", state.defaultSplitSpec)
                dataMap.putString("suggestedUnits", suggestedStr)
                dataMap.putString("doseSummary", summaryStr)
                dataMap.putString("doseNote", noteStr)
                dataMap.putString("iob", iobStr)
                dataMap.putString("note", state.note)
                dataMap.putLong("nonce", now)
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(req)
        }
    }

    suspend fun handleWatchEntry(payload: ByteArray, replyNodeId: String? = null) {
        handleWatchEntryMap(parseLines(payload), replyNodeId)
    }

    suspend fun handleWatchEntry(m: DataMap) {
        val map = hashMapOf<String, String>()
        for (k in m.keySet()) {
            map[k] = when (val v = m.get<Any>(k)) {
                null -> ""
                else -> v.toString()
            }
        }
        handleWatchEntryMap(map, replyNodeId = null)
    }

    private suspend fun handleWatchEntryMap(map: Map<String, String>, replyNodeId: String?) {
        val entryId = map["entryId"].orEmpty().trim()
        if (entryId.isBlank()) return

        entryMutex.withLock {
            if (entryId in undoIds) {
                sendAck(entryId, replyNodeId)
                return@withLock
            }
            val j = withTimeoutOrNull(5_000L) { journalRepo.journal.filterNotNull().first() } ?: return@withLock
            val mealId = "wm_$entryId"
            val doseId = "wd_$entryId"
            if (j.meals.any { it.id == mealId } || j.doses.any { it.id == doseId }) {
                sendAck(entryId, replyNodeId)
                return@withLock
            }

            val mealTitle = map["mealTitle"].orEmpty().trim()
            val carbs = (map["carbs"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
            var templateId = map["templateId"].orEmpty().trim()
            val voiceText = map["voiceText"].orEmpty().trim()
            val voiceSessionId = map["voiceSessionId"].orEmpty().trim()
            val itemsEncoded = map["itemsEncoded"].orEmpty().trim()
            val consumedPotId = map["potId"].orEmpty().trim()
            val consumedPotGrams = (map["potScoopGrams"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
            val saveAsFavorite = map["saveAsFavorite"] == "true"
            val bolusUnits = (map["bolusUnits"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
            val calculatedUnits = map["calculatedUnits"]?.toDoubleOrNull()?.takeIf { it >= 0.0 }
            val entryTimeMs = map["entryTimeMs"]?.toLongOrNull()?.takeIf { it > 0L } ?: System.currentTimeMillis()
            val seaMin = map["seaMin"]?.toIntOrNull() ?: 0
            val forwardSea = map["forwardSea"]?.let { it == "true" } ?: true
            val splitSpec = map["splitSpec"].orEmpty().trim()

            val sessionState = if (voiceSessionId.isNotBlank()) {
                voiceMutex.withLock { voiceSessions[voiceSessionId]?.second }
            } else null

            val explicitWatchItems = WatchDraftStore.decodeItems(itemsEncoded)
            val hasMeal = carbs > 0.0 || mealTitle.isNotBlank() ||
                explicitWatchItems.isNotEmpty() || (sessionState?.items?.isNotEmpty() == true)
            val mealTimeMs = if (hasMeal && bolusUnits > 0.0 && seaMin > 0 && forwardSea) {
                entryTimeMs + seaMin * 60_000L
            } else {
                entryTimeMs
            }

            if (hasMeal) {
                val baseItems: List<MealItem> = when {
                    explicitWatchItems.isNotEmpty() -> {
                        val rawItems = explicitWatchItems.map {
                            MealItem(it.name, it.grams, it.carbsPer100g, it.foodId, cooked = it.cooked)
                        }
                        val rawSum = rawItems.sumOf { it.carbs }
                        if (carbs > 0.0 && rawSum > 0.0 && abs(carbs - rawSum) > 0.6) {
                            VoiceMealParser.scaleItemsToCarbs(rawItems, carbs)
                        } else {
                            rawItems
                        }
                    }
                    sessionState != null && sessionState.items.isNotEmpty() -> {
                        val sessionItems = sessionState.items.map { it.item }
                        if (carbs > 0.0 && abs(carbs - sessionState.totalCarbs) > 0.5) {
                            VoiceMealParser.scaleItemsToCarbs(sessionItems, carbs)
                        } else {
                            sessionItems
                        }
                    }
                    templateId.isNotBlank() -> {
                        val tpl = j.templates.firstOrNull { it.id == templateId }
                        if (tpl != null && tpl.items.isNotEmpty()) {
                            if (carbs > 0.0) VoiceMealParser.scaleItemsToCarbs(tpl.items, carbs) else tpl.items
                        } else {
                            listOf(MealItem.namedCarbs(mealTitle.ifBlank { "Uhr-Mahlzeit" }, carbs))
                        }
                    }
                    voiceText.isNotBlank() -> {
                        val parsed = VoiceMealParser.parse(voiceText, j, runCatching { blsStore.foods() }.getOrDefault(emptyList()))
                        if (parsed.items.isNotEmpty()) {
                            if (carbs > 0.0) VoiceMealParser.scaleItemsToCarbs(parsed.items, carbs) else parsed.items
                        } else {
                            listOf(MealItem.namedCarbs(mealTitle.ifBlank { voiceText.take(40) }, carbs))
                        }
                    }
                    else -> listOf(MealItem.namedCarbs(mealTitle.ifBlank { "Uhr-Mahlzeit" }, carbs))
                }
                val resolvedTitle = mealTitle.ifBlank {
                    sessionState?.title?.takeIf { it.isNotBlank() }
                        ?: if (voiceText.isNotBlank()) voiceText.take(40) else "Schnell-KH"
                }
                if (saveAsFavorite && baseItems.isNotEmpty()) {
                    val existingTpl = templateId.takeIf { it.isNotBlank() }?.let { tid ->
                        j.templates.firstOrNull { it.id == tid }
                    }
                    if (existingTpl != null) {
                        val nextTags = existingTpl.tags + setOfNotNull(sessionState?.mealTag)
                        journalRepo.saveTemplate(
                            existingTpl.copy(
                                items = baseItems,
                                tags = nextTags,
                                favorite = true,
                                lastUsed = System.currentTimeMillis()
                            )
                        )
                    } else {
                        val newTplId = journalRepo.newId()
                        val newTpl = MealTemplate(
                            id = newTplId,
                            name = resolvedTitle,
                            items = baseItems,
                            uses = 1,
                            lastUsed = System.currentTimeMillis(),
                            tags = setOfNotNull(sessionState?.mealTag),
                            favorite = true,
                            defaultSeaMin = seaMin.takeIf { it > 0 },
                            defaultSplitSpec = splitSpec
                        )
                        journalRepo.saveTemplate(newTpl)
                        templateId = newTplId
                    }
                }
                val meal = Meal(
                    id = mealId,
                    time = mealTimeMs,
                    items = baseItems,
                    name = resolvedTitle,
                    templateId = templateId
                )
                journalRepo.saveMeal(meal)
                if (consumedPotId.isNotBlank() && consumedPotGrams > 0.0) {
                    draftStore.consumeOpenPot(consumedPotId, consumedPotGrams)
                }
                if (map["clearDraft"] == "true" || explicitWatchItems.isNotEmpty()) {
                    draftStore.clearDraft(origin = "WATCH")
                    pushDraftToWatch(null)
                }
            }

            if (bolusUnits > 0.0) {
                val doseTimeMs = if (hasMeal && seaMin > 0 && !forwardSea) {
                    entryTimeMs - seaMin * 60_000L
                } else {
                    entryTimeMs
                }
                val step = j.therapy.penStep.takeIf { it > 0.0 } ?: 1.0
                val splitParts = BolusSplitSpec.parse(splitSpec)
                val plannedList = ArrayList<PlannedBolus>()
                val linkedMealId = if (hasMeal) mealId else ""
                val displayTitle = mealTitle.ifBlank { if (hasMeal) "Mahlzeit" else "Bolus (Uhr)" }

                if (splitParts.size >= 2) {
                    val unitParts = BolusSplitSpec.splitUnits(bolusUnits, splitParts.map { it.sharePct }, step)
                    val firstUnits = unitParts.firstOrNull()?.takeIf { it > 0.0 } ?: bolusUnits
                    journalRepo.saveDose(
                        InsulinDose(
                            id = doseId,
                            time = doseTimeMs,
                            units = firstUnits,
                            kind = InsulinKind.BOLUS,
                            mealId = linkedMealId,
                            calculated = calculatedUnits,
                            note = "Split 1/${splitParts.size}"
                        )
                    )
                    for (idx in 1 until splitParts.size) {
                        val u = unitParts.getOrElse(idx) { 0.0 }
                        if (u <= 0.0) continue
                        val delay = splitParts[idx].delayMin
                        plannedList += PlannedBolus(
                            id = "wsplit_${entryId}_${idx + 1}",
                            mealId = linkedMealId,
                            mealTitle = displayTitle,
                            kind = PlannedBolusKind.SPLIT_BOLUS,
                            plannedTime = mealTimeMs + delay * 60_000L,
                            units = u,
                            partIndex = idx + 1,
                            partTotal = splitParts.size,
                            createdAt = System.currentTimeMillis(),
                            penStep = step
                        )
                    }
                } else {
                    journalRepo.saveDose(
                        InsulinDose(
                            id = doseId,
                            time = doseTimeMs,
                            units = bolusUnits,
                            kind = InsulinKind.BOLUS,
                            mealId = linkedMealId,
                            calculated = calculatedUnits
                        )
                    )
                }

                if (hasMeal && seaMin > 0 && forwardSea) {
                    plannedList += PlannedBolus(
                        id = "wsea_$entryId",
                        mealId = mealId,
                        mealTitle = displayTitle,
                        kind = PlannedBolusKind.SEA_EAT,
                        plannedTime = mealTimeMs,
                        units = 0.0,
                        partIndex = 1,
                        partTotal = 1,
                        createdAt = System.currentTimeMillis(),
                        penStep = step
                    )
                }

                if (plannedList.isNotEmpty()) {
                    journalRepo.savePlannedBoluses(plannedList)
                    bolusTimerManager.scheduleAllPending()
                }
            }

            sendAck(entryId, replyNodeId)
        }
    }

    suspend fun handleDraftSync(payload: ByteArray) {
        handleDraftSyncMap(parseLines(payload))
    }

    fun handleDraftSync(m: DataMap) {
        val map = hashMapOf<String, String>()
        for (k in m.keySet()) {
            map[k] = m.get<Any>(k)?.toString().orEmpty()
        }
        handleDraftSyncMap(map)
    }

    private fun handleDraftSyncMap(map: Map<String, String>) {
        if (map["origin"] == "PHONE") return
        val cleared = map["cleared"] == "true"
        if (cleared) {
            val clearedAt = map["updatedAt"]?.toLongOrNull() ?: System.currentTimeMillis()
            draftStore.clearDraft(origin = "WATCH", clearedAtMs = clearedAt)
            // Phone-eigenes DataItem ebenfalls auf cleared=true setzen, damit es auf der Uhr nicht reaktiviert wird.
            pushDraftToWatch(null)
            return
        }
        val draftId = map["draftId"].orEmpty().trim().ifBlank { return }
        val snap = SharedDraftSnapshot(
            draftId = draftId,
            rev = map["rev"]?.toIntOrNull() ?: 1,
            updatedAt = map["updatedAt"]?.toLongOrNull() ?: System.currentTimeMillis(),
            origin = "WATCH",
            mode = map["mode"].orEmpty().ifBlank { "PLATE" },
            title = map["title"].orEmpty(),
            templateId = map["templateId"].orEmpty(),
            saveAsFavorite = map["saveAsFavorite"] == "true",
            defaultSeaMin = map["defaultSeaMin"]?.toIntOrNull()?.takeIf { it > 0 },
            defaultSplitSpec = map["defaultSplitSpec"].orEmpty(),
            items = WatchDraftStore.decodeItems(map["items"].orEmpty())
        )
        draftStore.updateDraft(snap)
    }

    suspend fun handleDraftVoice(nodeId: String, payload: ByteArray) {
        val map = parseLines(payload)
        val sessionId = map["sessionId"].orEmpty().trim()
        val draftId = map["draftId"].orEmpty().trim()
        val text = map["text"].orEmpty().trim()
        val alts = map["alts"].orEmpty().split("||").map { it.trim() }.filter { it.isNotBlank() }
        val mode = map["mode"].orEmpty().ifBlank { "PLATE" }
        if (sessionId.isBlank()) return
        val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val bls = runCatching { blsStore.foods() }.getOrDefault(emptyList())

        val incomingItems = WatchDraftStore.decodeItems(map["items"].orEmpty())
        val storedDraft = draftStore.draft.value?.takeIf { it.draftId == draftId }
        val baseItemsRaw = if (incomingItems.isNotEmpty()) incomingItems else storedDraft?.items.orEmpty()
        val existingVoiceItems = baseItemsRaw.mapIndexed { idx, it ->
            val src = when (it.source) {
                "FAVORITE_DEFAULT" -> VoiceItemSource.FAVORITE_DEFAULT
                "FAVORITE_OVERRIDE" -> VoiceItemSource.FAVORITE_OVERRIDE
                "AI_ESTIMATED" -> VoiceItemSource.AI_ESTIMATED
                else -> VoiceItemSource.SPOKEN_MATCH
            }
            VoiceResolvedItem(
                id = it.id.ifBlank { "it_${idx + 1}" },
                item = MealItem(
                    name = it.name,
                    grams = it.grams,
                    carbsPer100g = it.carbsPer100g,
                    foodId = it.foodId,
                    cooked = if (mode == "POT") false else it.cooked
                ),
                source = src
            )
        }
        val baseTitle = map["title"].orEmpty().ifBlank { storedDraft?.title.orEmpty() }
        val baseTplId = map["templateId"].orEmpty().ifBlank { storedDraft?.templateId.orEmpty() }
        val baseState = VoiceAssistantState(
            sessionId = sessionId,
            rev = storedDraft?.rev ?: 1,
            title = baseTitle.ifBlank { if (mode == "POT") "Topf" else "Teller" },
            baseTemplateId = baseTplId,
            baseTemplateName = baseTitle,
            saveAsFavorite = storedDraft?.saveAsFavorite ?: false,
            items = existingVoiceItems,
            defaultSeaMin = storedDraft?.defaultSeaMin,
            defaultSplitSpec = storedDraft?.defaultSplitSpec.orEmpty()
        )

        var next = VoiceMealAssistant.applyFollowUpToItems(baseState, text, j, bls)
        if ((next.baseTemplateId.isBlank() || next.items == baseState.items) && alts.isNotEmpty()) {
            for (alt in alts) {
                val altState = VoiceMealAssistant.applyFollowUpToItems(baseState, alt, j, bls)
                val betterTemplate = next.baseTemplateId.isBlank() &&
                    altState.baseTemplateId.isNotBlank() &&
                    altState.questions.isEmpty()
                val rescuesNoChange = next.items == baseState.items && next.questions.isEmpty() &&
                    (altState.items != baseState.items || altState.questions.isNotEmpty())
                if (betterTemplate || rescuesNoChange) {
                    next = altState
                    break
                }
            }
        }
        val recognizer = photoRecognizer
        if (next.items == baseState.items && next.questions.isEmpty() && text.isNotBlank() && recognizer != null) {
            val aiRes = runCatching { recognizer.parseSpokenMeal(text) }.getOrNull()
            if (aiRes != null && aiRes.foods.isNotEmpty()) {
                next = VoiceMealAssistant.applyFollowUpToItems(baseState, text, j, bls, aiFoods = aiRes.foods)
            }
        }

        val stored = voiceMutex.withLock {
            putVoiceSession(sessionId, next)
            next
        }
        if (stored.questions.isEmpty() && stored.items.isNotEmpty() && draftId.isNotBlank()) {
            val foodsById = j.foods.associateBy { it.id }
            val updatedSnap = SharedDraftSnapshot(
                draftId = draftId,
                rev = (storedDraft?.rev ?: 0) + 1,
                updatedAt = System.currentTimeMillis(),
                origin = "WATCH_VOICE",
                mode = mode,
                title = stored.title,
                templateId = stored.baseTemplateId,
                saveAsFavorite = stored.saveAsFavorite,
                defaultSeaMin = stored.defaultSeaMin,
                defaultSplitSpec = stored.defaultSplitSpec,
                items = stored.items.map { vi ->
                    SharedDraftItem(
                        id = vi.id,
                        name = vi.item.name,
                        grams = vi.item.grams,
                        carbsPer100g = vi.item.carbsPer100g,
                        foodId = vi.item.foodId,
                        source = vi.source.name,
                        cooked = vi.item.cooked,
                        altCarbsPer100g = altCarbsFor(foodsById[vi.item.foodId], vi.item.cooked)
                    )
                }
            )
            draftStore.updateDraft(updatedSnap)
        }
        pushVoiceState(nodeId, stored, j)
    }

    suspend fun handlePotFinish(payload: ByteArray) {
        val map = parseLines(payload)
        val potName = map["potName"].orEmpty().trim().ifBlank { "Topf" }
        val totalCarbs = (map["totalCarbs"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
        val netGrams = (map["netGrams"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(1.0)
        val tareGrams = (map["tareGrams"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
        val saveVesselName = map["saveVesselName"].orEmpty().trim()
        val scoopGrams = (map["scoopGrams"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
        val saveAsRecipe = map["saveAsRecipe"] == "true"
        val items = WatchDraftStore.decodeItems(map["itemsEncoded"].orEmpty())

        if (saveVesselName.isNotBlank() && tareGrams > 0.0) {
            draftStore.saveVessel(saveVesselName, tareGrams)
        }

        var savedTemplateId = map["templateId"].orEmpty().trim()
        if (saveAsRecipe && items.isNotEmpty()) {
            val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() }
            if (j != null) {
                val mealItems = items.map { MealItem(it.name, it.grams, it.carbsPer100g, it.foodId, cooked = it.cooked) }
                val existing = savedTemplateId.takeIf { it.isNotBlank() }?.let { tid ->
                    j.templates.firstOrNull { it.id == tid }
                }
                if (existing != null) {
                    journalRepo.saveTemplate(
                        existing.copy(
                            name = potName,
                            items = mealItems,
                            favorite = true,
                            yieldGrams = netGrams,
                            potTareGrams = tareGrams.takeIf { it > 0.0 } ?: existing.potTareGrams,
                            defaultPortionGrams = scoopGrams.takeIf { it > 0.0 } ?: existing.defaultPortionGrams,
                            lastUsed = System.currentTimeMillis()
                        )
                    )
                } else {
                    val newId = journalRepo.newId()
                    journalRepo.saveTemplate(
                        MealTemplate(
                            id = newId,
                            name = potName,
                            items = mealItems,
                            uses = 1,
                            lastUsed = System.currentTimeMillis(),
                            favorite = true,
                            yieldGrams = netGrams,
                            potTareGrams = tareGrams.takeIf { it > 0.0 },
                            defaultPortionGrams = scoopGrams.takeIf { it > 0.0 }
                        )
                    )
                    savedTemplateId = newId
                }
            }
        }

        val carbsPer100g = if (netGrams > 0.0) (totalCarbs / netGrams) * 100.0 else 0.0
        draftStore.recordOpenPot(
            name = potName,
            carbsPer100g = carbsPer100g,
            netGrams = netGrams,
            scoopedGrams = scoopGrams,
            templateId = savedTemplateId
        )
        if (map["clearDraft"] == "true") {
            draftStore.clearDraft(origin = "WATCH")
        }
    }

    fun handlePotScoop(payload: ByteArray) {
        val map = parseLines(payload)
        val potId = map["potId"].orEmpty().trim()
        val grams = (map["grams"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
        if (potId.isNotBlank() && grams > 0.0) {
            draftStore.consumeOpenPot(potId, grams)
        }
    }

    suspend fun handleWatchUndo(entryIdRaw: String) {
        val entryId = entryIdRaw.trim()
        if (entryId.isBlank()) return
        entryMutex.withLock {
            undoIds.add(entryId)
            if (undoIds.size > 80) {
                val it = undoIds.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            val j = withTimeoutOrNull(4_000L) { journalRepo.journal.filterNotNull().first() } ?: return@withLock
            val mealId = "wm_$entryId"
            val doseId = "wd_$entryId"
            if (j.meals.any { it.id == mealId }) {
                journalRepo.deleteMeal(mealId)
            }
            if (j.doses.any { it.id == doseId }) {
                journalRepo.deleteDose(doseId)
            }
            val relatedPlanned = j.plannedBoluses
                .filter { it.id == "wsea_$entryId" || it.id.startsWith("wsplit_${entryId}_") }
                .map { it.id }
            for (pid in relatedPlanned) {
                journalRepo.deletePlannedBolus(pid)
            }
            if (relatedPlanned.isNotEmpty()) {
                bolusTimerManager.scheduleAllPending()
            }
        }
    }

    private fun computeSuggestion(j: Journal, carbs: Double?, time: Long): Triple<DoseSuggestion?, Double, Double?> {
        val iob = j.therapy.bolusCurve().active(j.doses, time)
        val s = doseSuggester ?: return Triple(null, iob, null)
        if (!j.therapy.suggestionEnabled) return Triple(null, iob, null)

        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply { timeInMillis = time }
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val content = glucoseRepo.state.value as? GlucoseState.Content
        val reading = content?.reading
        val issue = when {
            abs(time - now) > NOW_WINDOW_MS -> "Eintrag gilt nicht für jetzt"
            reading == null -> "kein Messwert"
            now - reading.timestampEpochMillis > FRESH_MS || content.sensor.gap != null -> "Messwert ist nicht aktuell"
            content.sensor.suddenDrop != null -> "sehr schneller Abfall, Messwert unsicher"
            content.sensor.bridgedDip != null -> "gerade ein Einbruch im Sensorwert"
            else -> ""
        }
        val from = time - RECENT_DOSES_MS
        val sugg = s.suggest(
            DoseInput(
                carbs = carbs,
                time = time,
                minuteOfDay = minuteOfDay,
                glucose = reading?.valueMgDl,
                glucoseUsable = issue.isEmpty(),
                glucoseIssue = issue,
                falling = reading?.trend == Trend.FALLING || reading?.trend == Trend.FALLING_QUICK,
                doses = j.doses.filter { it.kind == InsulinKind.BOLUS && it.time in from..time }
            ),
            j.therapy
        )
        val step = j.therapy.penStep.takeIf { it > 0.0 } ?: 1.0
        val rounded = sugg.total?.let { t -> ((t / step).roundToInt() * step).coerceAtLeast(0.0) }
        return Triple(sugg, iob, rounded)
    }

    private fun formatLines(sugg: DoseSuggestion?): String {
        if (sugg == null) return ""
        return sugg.lines.joinToString(" · ") { l ->
            val u = l.units?.let { String.format(Locale.GERMANY, if (it % 1.0 == 0.0) "%.0f" else "%.1f", it) + " IE" } ?: l.detail
            "${l.label} $u".trim()
        }
    }

    private fun sendAck(entryId: String, replyNodeId: String?) {
        val bytes = "entryId=${clean(entryId)}\nok=true".toByteArray(Charsets.UTF_8)
        if (!replyNodeId.isNullOrBlank()) {
            runCatching { messageClient.sendMessage(replyNodeId, PATH_WATCH_ENTRY_ACK, bytes) }
        } else {
            runCatching {
                nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                    for (n in nodes) runCatching { messageClient.sendMessage(n.id, PATH_WATCH_ENTRY_ACK, bytes) }
                }
            }
        }
    }

    private fun parseLines(data: ByteArray): Map<String, String> =
        runCatching { String(data, Charsets.UTF_8) }.getOrDefault("")
            .lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
            }.toMap()

    private fun clean(s: String): String = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
    private fun cleanCell(s: String): String = clean(s).replace('|', '/').replace(';', ',')

    companion object {
        const val PATH_CATALOG = "/watch-catalog"
        const val PATH_DOSE_SUGGEST = "/watch-dose-suggest"
        const val PATH_DOSE_REPLY = "/watch-dose-reply"
        const val PATH_VOICE_MEAL = "/watch-voice-meal"
        const val PATH_VOICE_REPLY = "/watch-voice-reply"
        const val PATH_VOICE_START = "/watch-voice-start"
        const val PATH_VOICE_ANSWER = "/watch-voice-answer"
        const val PATH_VOICE_MODIFY = "/watch-voice-modify"
        const val PATH_VOICE_EDIT = "/watch-voice-edit"
        const val PATH_VOICE_STATE = "/watch-voice-state"
        const val PATH_WATCH_ENTRY = "/watch-entry"
        const val PATH_WATCH_UNDO = "/watch-entry-undo"
        const val PATH_WATCH_ENTRY_ACK = "/watch-entry-ack"
        const val PATH_DRAFT_SYNC = "/watch-draft-sync"
        const val PATH_DRAFT_VOICE = "/watch-draft-voice"
        const val PATH_POT_FINISH = "/watch-pot-finish"
        const val PATH_POT_SCOOP = "/watch-pot-scoop"

        private const val MAX_CATALOG_ITEMS = 24
        private const val MAX_RECENT_ITEMS = 16
        private const val MAX_QUICK_FOODS = 24
        private const val NOW_WINDOW_MS = 10L * 60_000L
        private const val FRESH_MS = 5L * 60_000L
        private const val RECENT_DOSES_MS = 8L * 60 * 60_000L
    }
}
