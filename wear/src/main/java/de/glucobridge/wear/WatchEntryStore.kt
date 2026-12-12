package de.glucobridge.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import de.glucobridge.wear.tile.QuickEntryTileService
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs
import kotlin.math.roundToInt

data class WatchDraftItem(
    val id: String,
    val name: String,
    val grams: Double,
    val carbsPer100g: Double,
    val foodId: String = "",
    val source: String = "WEIGHED",
    val cooked: Boolean = false,
    val altCarbsPer100g: Double = 0.0
) {
    val carbs: Double
        get() = ((grams * carbsPer100g / 100.0) * 10.0).roundToInt() / 10.0
}

data class WatchDraftState(
    val draftId: String,
    val rev: Int = 1,
    val updatedAt: Long = System.currentTimeMillis(),
    val mode: String = "PLATE",
    val title: String = "",
    val templateId: String = "",
    val saveAsFavorite: Boolean = false,
    val defaultSeaMin: Int? = null,
    val defaultSplitSpec: String = "",
    val items: List<WatchDraftItem> = emptyList()
) {
    val totalCarbs: Double
        get() = ((items.sumOf { it.carbs }) * 10.0).roundToInt() / 10.0

    fun isStale(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (updatedAt <= 0L) return false
        val ttl = if (mode == "POT") 48L * 3_600_000L else 3L * 3_600_000L
        return nowMs - updatedAt > ttl
    }
}

data class WatchFoodQuick(
    val id: String,
    val name: String,
    val carbsPer100g: Double,
    val portionGrams: Double,
    val cookedCarbsPer100g: Double = 0.0,
    val defaultCooked: Boolean = false
)

data class WatchPotVessel(
    val id: String,
    val name: String,
    val tareGrams: Double
)

data class WatchOpenPot(
    val id: String,
    val name: String,
    val carbsPer100g: Double,
    val netGrams: Double,
    val remainingGrams: Double,
    val createdAt: Long,
    val templateId: String = ""
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAt > 48L * 3_600_000L || remainingGrams < 10.0
}

data class WatchCatalogItem(
    val id: String,
    val kind: String,
    val name: String,
    val carbs: Double,
    val tags: String,
    val templateId: String,
    val defaultSeaMin: Int?,
    val defaultSplitSpec: String,
    val uses: Int = 0,
    val lastUsed: Long = 0L,
    val items: List<WatchDraftItem> = emptyList()
)

data class WatchCatalogMeta(
    val penStep: Double = 1.0,
    val suggestionEnabled: Boolean = false,
    val iob: Double = 0.0,
    val morningStart: Int = 5 * 60,
    val noonStart: Int = 11 * 60,
    val eveningStart: Int = 17 * 60
)

data class WatchDoseReply(
    val reqId: String,
    val available: Boolean,
    val total: Double?,
    val rounded: Double?,
    val summary: String,
    val note: String,
    val iob: Double
)

data class WatchVoiceReply(
    val reqId: String,
    val title: String,
    val carbs: Double,
    val templateId: String,
    val defaultSeaMin: Int?,
    val defaultSplitSpec: String,
    val matchedCount: Int,
    val estimated: Boolean,
    val suggestedUnits: Double?,
    val doseSummary: String,
    val doseNote: String,
    val iob: Double,
    val offline: Boolean = false
)

data class WatchVoiceItem(
    val id: String,
    val name: String,
    val grams: Double,
    val carbs: Double,
    val source: String,
    val cooked: Boolean = false,
    val altCarbsPer100g: Double = 0.0,
    val foodId: String = "",
    val carbsPer100g: Double = -1.0
)

data class WatchVoiceOption(
    val id: String,
    val label: String,
    val detail: String,
    val grams: Double?
)

data class WatchVoiceQuestion(
    val id: String,
    val kind: String,
    val title: String,
    val subtitle: String,
    val remainingCount: Int,
    val gramsHint: Double?,
    val options: List<WatchVoiceOption>
)

data class WatchVoiceSessionState(
    val sessionId: String,
    val rev: Int,
    val title: String,
    val mealTag: String,
    val baseTemplateId: String,
    val baseTemplateName: String,
    val saveAsFavorite: Boolean,
    val totalCarbs: Double,
    val items: List<WatchVoiceItem>,
    val question: WatchVoiceQuestion?,
    val defaultSeaMin: Int?,
    val defaultSplitSpec: String,
    val suggestedUnits: Double?,
    val doseSummary: String,
    val doseNote: String,
    val iob: Double,
    val note: String,
    val offline: Boolean = false
)

data class WatchEntryPayload(
    val entryId: String,
    val mealTitle: String,
    val carbs: Double,
    val templateId: String,
    val voiceText: String,
    val bolusUnits: Double,
    val calculatedUnits: Double?,
    val entryTimeMs: Long,
    val seaMin: Int,
    val forwardSea: Boolean,
    val splitSpec: String,
    val voiceSessionId: String = "",
    val saveAsFavorite: Boolean = false,
    val items: List<WatchDraftItem> = emptyList(),
    val potId: String = "",
    val potScoopGrams: Double = 0.0,
    val clearDraft: Boolean = false
)

object WatchEntryStore {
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

    private const val PREFS = "glucose_wear_catalog"
    const val MAX_PINNED_SLOTS = 3
    private const val KEY_FAVORITES_TSV = "catalog_tsv"
    private const val KEY_RECENTS_TSV = "recents_tsv"
    private const val KEY_PINNED_SLOTS = "pinned_slots_tsv"
    private const val KEY_ACTIVE_DRAFT = "active_draft_v1"
    private const val KEY_LAST_CLEARED_AT = "draft_last_cleared_at"
    private const val KEY_QUICK_FOODS = "quick_foods_tsv"
    private const val KEY_VESSELS = "vessels_encoded"
    private const val KEY_OPEN_POTS = "open_pots_encoded"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val doseReplyListeners = CopyOnWriteArraySet<(WatchDoseReply) -> Unit>()
    private val voiceReplyListeners = CopyOnWriteArraySet<(WatchVoiceReply) -> Unit>()
    private val voiceSessionListeners = CopyOnWriteArraySet<(WatchVoiceSessionState) -> Unit>()
    private val entryAckListeners = CopyOnWriteArraySet<(String) -> Unit>()
    private val draftListeners = CopyOnWriteArraySet<(WatchDraftState?) -> Unit>()
    @Volatile private var lastDeliveredSessionRev: Pair<String, Int>? = null

    fun addDoseReplyListener(l: (WatchDoseReply) -> Unit) { doseReplyListeners.add(l) }
    fun removeDoseReplyListener(l: (WatchDoseReply) -> Unit) { doseReplyListeners.remove(l) }
    fun addVoiceReplyListener(l: (WatchVoiceReply) -> Unit) { voiceReplyListeners.add(l) }
    fun removeVoiceReplyListener(l: (WatchVoiceReply) -> Unit) { voiceReplyListeners.remove(l) }
    fun addVoiceSessionListener(l: (WatchVoiceSessionState) -> Unit) { voiceSessionListeners.add(l) }
    fun removeVoiceSessionListener(l: (WatchVoiceSessionState) -> Unit) { voiceSessionListeners.remove(l) }
    fun addEntryAckListener(l: (String) -> Unit) { entryAckListeners.add(l) }
    fun removeEntryAckListener(l: (String) -> Unit) { entryAckListeners.remove(l) }
    fun addDraftListener(l: (WatchDraftState?) -> Unit) { draftListeners.add(l) }
    fun removeDraftListener(l: (WatchDraftState?) -> Unit) { draftListeners.remove(l) }

    fun saveCatalog(context: Context, m: DataMap) {
        val ids = m.getStringArrayList("ids") ?: ArrayList()
        val kinds = m.getStringArrayList("kinds") ?: ArrayList()
        val names = m.getStringArrayList("names") ?: ArrayList()
        val carbs = m.getStringArrayList("carbs") ?: ArrayList()
        val tags = m.getStringArrayList("tags") ?: ArrayList()
        val tplIds = m.getStringArrayList("templateIds") ?: ArrayList()
        val seaMins = m.getIntegerArrayList("seaMins") ?: ArrayList()
        val splits = m.getStringArrayList("splitSpecs") ?: ArrayList()
        val uses = m.getIntegerArrayList("uses") ?: ArrayList()
        val lastUsed = m.getStringArrayList("lastUsed") ?: ArrayList()
        val favItems = m.getStringArrayList("favItems") ?: ArrayList()

        val favTsv = ids.indices.joinToString("\n") { i ->
            encodeCatalogLine(
                id = ids[i],
                kind = kinds.getOrElse(i) { "FOOD" },
                name = names.getOrElse(i) { "" },
                carbs = carbs.getOrElse(i) { "0.0" },
                tags = tags.getOrElse(i) { "" },
                templateId = tplIds.getOrElse(i) { "" },
                seaMin = seaMins.getOrElse(i) { -1 },
                splitSpec = splits.getOrElse(i) { "" },
                uses = uses.getOrElse(i) { 0 },
                lastUsed = lastUsed.getOrElse(i) { "0" },
                itemsEncoded = favItems.getOrElse(i) { "" }
            )
        }

        val rIds = m.getStringArrayList("rIds") ?: ArrayList()
        val rNames = m.getStringArrayList("rNames") ?: ArrayList()
        val rCarbs = m.getStringArrayList("rCarbs") ?: ArrayList()
        val rTags = m.getStringArrayList("rTags") ?: ArrayList()
        val rTplIds = m.getStringArrayList("rTemplateIds") ?: ArrayList()
        val rSeaMins = m.getIntegerArrayList("rSeaMins") ?: ArrayList()
        val rSplits = m.getStringArrayList("rSplitSpecs") ?: ArrayList()
        val rUses = m.getIntegerArrayList("rUses") ?: ArrayList()
        val rTimes = m.getStringArrayList("rTimes") ?: ArrayList()
        val rItems = m.getStringArrayList("rItems") ?: ArrayList()

        val recTsv = rIds.indices.joinToString("\n") { i ->
            encodeCatalogLine(
                id = rIds[i],
                kind = "RECENT",
                name = rNames.getOrElse(i) { "" },
                carbs = rCarbs.getOrElse(i) { "0.0" },
                tags = rTags.getOrElse(i) { "" },
                templateId = rTplIds.getOrElse(i) { "" },
                seaMin = rSeaMins.getOrElse(i) { -1 },
                splitSpec = rSplits.getOrElse(i) { "" },
                uses = rUses.getOrElse(i) { 1 },
                lastUsed = rTimes.getOrElse(i) { "0" },
                itemsEncoded = rItems.getOrElse(i) { "" }
            )
        }

        val fIds = m.getStringArrayList("foodIds") ?: ArrayList()
        val fNames = m.getStringArrayList("foodNames") ?: ArrayList()
        val fCarbs = m.getStringArrayList("foodCarbs100") ?: ArrayList()
        val fPortions = m.getStringArrayList("foodPortions") ?: ArrayList()
        val fCookedCarbs = m.getStringArrayList("foodCookedCarbs100") ?: ArrayList()
        val fDefCooked = m.getIntegerArrayList("foodDefaultCooked") ?: ArrayList()
        val foodsTsv = fIds.indices.joinToString("\n") { i ->
            listOf(
                clean(fIds[i]),
                clean(fNames.getOrElse(i) { "" }),
                fCarbs.getOrElse(i) { "0" },
                fPortions.getOrElse(i) { "0" },
                fCookedCarbs.getOrElse(i) { "0" },
                fDefCooked.getOrElse(i) { 0 }.toString()
            ).joinToString("\t")
        }

        prefs(context).edit()
            .putString(KEY_FAVORITES_TSV, favTsv)
            .putString(KEY_RECENTS_TSV, recTsv)
            .putString(KEY_QUICK_FOODS, foodsTsv)
            .apply {
                if (m.containsKey("vesselsEncoded")) putString(KEY_VESSELS, m.getString("vesselsEncoded").orEmpty())
                if (m.containsKey("openPotsEncoded")) putString(KEY_OPEN_POTS, m.getString("openPotsEncoded").orEmpty())
            }
            .putFloat("pen_step", m.getDouble("penStep", 1.0).toFloat())
            .putBoolean("suggestion_enabled", m.getBoolean("suggestionEnabled", false))
            .putFloat("iob", m.getDouble("iob", 0.0).toFloat())
            .putInt("morning_start", m.getInt("morningStart", 5 * 60))
            .putInt("noon_start", m.getInt("noonStart", 11 * 60))
            .putInt("evening_start", m.getInt("eveningStart", 17 * 60))
            .apply()

        refreshPinnedSnapshots(context)
        runCatching { TileService.getUpdater(context).requestUpdate(QuickEntryTileService::class.java) }
    }

    private fun encodeCatalogLine(
        id: String,
        kind: String,
        name: String,
        carbs: String,
        tags: String,
        templateId: String,
        seaMin: Int,
        splitSpec: String,
        uses: Int,
        lastUsed: String,
        itemsEncoded: String = ""
    ): String = listOf(
        clean(id),
        clean(kind),
        clean(name),
        carbs,
        clean(tags),
        clean(templateId),
        seaMin.toString(),
        clean(splitSpec),
        uses.toString(),
        clean(lastUsed),
        clean(itemsEncoded)
    ).joinToString("\t")

    private fun parseCatalogLines(raw: String): List<WatchCatalogItem> {
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 8 || p[0].isBlank() || p[2].isBlank()) return@mapNotNull null
            WatchCatalogItem(
                id = p[0],
                kind = p[1],
                name = p[2],
                carbs = p[3].toDoubleOrNull() ?: 0.0,
                tags = p[4],
                templateId = p[5],
                defaultSeaMin = p[6].toIntOrNull()?.takeIf { it > 0 },
                defaultSplitSpec = p[7],
                uses = p.getOrNull(8)?.toIntOrNull() ?: 0,
                lastUsed = p.getOrNull(9)?.toLongOrNull() ?: 0L,
                items = decodeDraftItems(p.getOrNull(10).orEmpty())
            )
        }.toList()
    }

    fun loadQuickFoods(context: Context): List<WatchFoodQuick> {
        val raw = prefs(context).getString(KEY_QUICK_FOODS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 4 || p[1].isBlank()) return@mapNotNull null
            WatchFoodQuick(
                id = p[0],
                name = p[1],
                carbsPer100g = p[2].toDoubleOrNull() ?: 0.0,
                portionGrams = p[3].toDoubleOrNull() ?: 0.0,
                cookedCarbsPer100g = p.getOrElse(4) { "0" }.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 0.0,
                defaultCooked = p.getOrElse(5) { "0" } == "1"
            )
        }.toList()
    }

    fun loadVessels(context: Context): List<WatchPotVessel> =
        decodeVessels(prefs(context).getString(KEY_VESSELS, "").orEmpty())

    fun saveVesselLocally(context: Context, name: String, tareGrams: Double) {
        val cleanName = cleanCell(name).ifBlank { "Topf" }
        val cleanTare = ((tareGrams * 10.0).roundToInt() / 10.0).coerceIn(10.0, 10_000.0)
        val cur = loadVessels(context).toMutableList()
        val idx = cur.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) || abs(it.tareGrams - cleanTare) < 1.0 }
        if (idx >= 0) {
            cur[idx] = cur[idx].copy(name = cleanName, tareGrams = cleanTare)
        } else {
            cur.add(0, WatchPotVessel("v_${cleanTare.toInt()}", cleanName, cleanTare))
        }
        prefs(context).edit().putString(KEY_VESSELS, encodeVessels(cur.take(16))).apply()
    }

    fun loadOpenPots(context: Context): List<WatchOpenPot> {
        val now = System.currentTimeMillis()
        return decodeOpenPots(prefs(context).getString(KEY_OPEN_POTS, "").orEmpty())
            .filter { !it.isExpired(now) }
    }

    fun recordLocalOpenPot(
        context: Context,
        name: String,
        carbsPer100g: Double,
        netGrams: Double,
        scoopedGrams: Double = 0.0,
        templateId: String = ""
    ) {
        val remaining = (netGrams - scoopedGrams).coerceAtLeast(0.0)
        if (remaining < 10.0) return
        val cur = loadOpenPots(context).toMutableList()
        cur.add(
            0,
            WatchOpenPot(
                id = "pot_${UUID.randomUUID().toString().take(8)}",
                name = cleanCell(name).ifBlank { "Topf" },
                carbsPer100g = ((carbsPer100g.coerceIn(0.0, 100.0)) * 10.0).roundToInt() / 10.0,
                netGrams = netGrams,
                remainingGrams = remaining,
                createdAt = System.currentTimeMillis(),
                templateId = templateId
            )
        )
        prefs(context).edit().putString(KEY_OPEN_POTS, encodeOpenPots(cur.take(8))).apply()
    }

    fun consumeLocalOpenPot(context: Context, potId: String, scoopedGrams: Double) {
        if (potId.isBlank() || scoopedGrams <= 0.0) return
        val next = loadOpenPots(context).mapNotNull { pot ->
            if (pot.id != potId) pot
            else {
                val rem = pot.remainingGrams - scoopedGrams
                if (rem < 10.0) null else pot.copy(remainingGrams = ((rem * 10.0).roundToInt() / 10.0))
            }
        }
        prefs(context).edit().putString(KEY_OPEN_POTS, encodeOpenPots(next)).apply()
        val app = context.applicationContext
        val bytes = "potId=${clean(potId)}\ngrams=${String.format(Locale.US, "%.1f", scoopedGrams)}"
            .toByteArray(Charsets.UTF_8)
        runCatching {
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_POT_SCOOP, bytes) }
            }
        }
    }

    fun loadDraft(context: Context): WatchDraftState? {
        val raw = prefs(context).getString(KEY_ACTIVE_DRAFT, "").orEmpty()
        if (raw.isBlank()) return null
        val p = raw.split('\t')
        if (p.size < 10 || p[0].isBlank()) return null
        val items = decodeDraftItems(p[9])
        if (items.isEmpty()) return null
        return WatchDraftState(
            draftId = p[0],
            rev = p[1].toIntOrNull() ?: 1,
            updatedAt = p[2].toLongOrNull() ?: 0L,
            mode = p[3].ifBlank { "PLATE" },
            title = p[4],
            templateId = p[5],
            saveAsFavorite = p[6] == "1",
            defaultSeaMin = p[7].toIntOrNull()?.takeIf { it > 0 },
            defaultSplitSpec = p[8],
            items = items
        )
    }

    private fun lastClearedAt(context: Context): Long =
        prefs(context).getLong(KEY_LAST_CLEARED_AT, 0L)

    fun saveLocalDraft(context: Context, draft: WatchDraftState, syncToPhone: Boolean = true) {
        if (draft.items.isEmpty()) {
            clearLocalDraft(context, syncToPhone)
            return
        }
        val serialized = listOf(
            clean(draft.draftId),
            draft.rev.toString(),
            draft.updatedAt.toString(),
            clean(draft.mode),
            clean(draft.title),
            clean(draft.templateId),
            if (draft.saveAsFavorite) "1" else "0",
            (draft.defaultSeaMin ?: -1).toString(),
            clean(draft.defaultSplitSpec),
            encodeDraftItems(draft.items)
        ).joinToString("\t")
        prefs(context).edit().putString(KEY_ACTIVE_DRAFT, serialized).apply()
        mainHandler.post { draftListeners.forEach { runCatching { it(draft) } } }
        runCatching { TileService.getUpdater(context).requestUpdate(QuickEntryTileService::class.java) }
        if (syncToPhone) pushDraftToPhone(context, draft, cleared = false)
    }

    fun clearLocalDraft(
        context: Context,
        syncToPhone: Boolean = true,
        clearedAtMs: Long = System.currentTimeMillis()
    ) {
        val prev = loadDraft(context)
        val nextCleared = maxOf(lastClearedAt(context), clearedAtMs)
        prefs(context).edit()
            .remove(KEY_ACTIVE_DRAFT)
            .putLong(KEY_LAST_CLEARED_AT, nextCleared)
            .apply()
        mainHandler.post { draftListeners.forEach { runCatching { it(null) } } }
        runCatching { TileService.getUpdater(context).requestUpdate(QuickEntryTileService::class.java) }
        if (syncToPhone) pushDraftClearedToPhone(context, draftId = prev?.draftId.orEmpty(), clearedAtMs = clearedAtMs)
    }

    private fun pushDraftClearedToPhone(context: Context, draftId: String, clearedAtMs: Long) {
        val app = context.applicationContext
        runCatching {
            val req = PutDataMapRequest.create(PATH_DRAFT_SYNC).apply {
                dataMap.putBoolean("cleared", true)
                dataMap.putString("origin", "WATCH")
                dataMap.putString("draftId", draftId)
                dataMap.putLong("updatedAt", clearedAtMs)
                dataMap.putLong("nonce", clearedAtMs)
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req)
        }
        val lines = "cleared=true\norigin=WATCH\ndraftId=${clean(draftId)}\nupdatedAt=$clearedAtMs"
            .toByteArray(Charsets.UTF_8)
        runCatching {
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_DRAFT_SYNC, lines) }
            }
        }
    }

    private fun pushDraftToPhone(context: Context, draft: WatchDraftState, cleared: Boolean) {
        if (cleared) {
            pushDraftClearedToPhone(context, draft.draftId, System.currentTimeMillis())
            return
        }
        val app = context.applicationContext
        val encoded = encodeDraftItems(draft.items)
        runCatching {
            val req = PutDataMapRequest.create(PATH_DRAFT_SYNC).apply {
                dataMap.putBoolean("cleared", false)
                dataMap.putString("origin", "WATCH")
                dataMap.putString("draftId", draft.draftId)
                dataMap.putInt("rev", draft.rev)
                dataMap.putLong("updatedAt", draft.updatedAt)
                dataMap.putString("mode", draft.mode)
                dataMap.putString("title", clean(draft.title))
                dataMap.putString("templateId", draft.templateId)
                dataMap.putBoolean("saveAsFavorite", draft.saveAsFavorite)
                dataMap.putInt("defaultSeaMin", draft.defaultSeaMin ?: -1)
                dataMap.putString("defaultSplitSpec", draft.defaultSplitSpec)
                dataMap.putString("items", encoded)
                dataMap.putLong("nonce", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req)
        }
        val lines = listOf(
            "cleared=false",
            "origin=WATCH",
            "draftId=${clean(draft.draftId)}",
            "rev=${draft.rev}",
            "updatedAt=${draft.updatedAt}",
            "mode=${clean(draft.mode)}",
            "title=${clean(draft.title)}",
            "templateId=${clean(draft.templateId)}",
            "saveAsFavorite=${draft.saveAsFavorite}",
            "defaultSeaMin=${draft.defaultSeaMin ?: -1}",
            "defaultSplitSpec=${clean(draft.defaultSplitSpec)}",
            "items=$encoded"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
        runCatching {
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_DRAFT_SYNC, lines) }
            }
        }
    }

    fun handleRemoteDraftDataMap(context: Context, m: DataMap) {
        val map = hashMapOf<String, String>()
        for (k in m.keySet()) map[k] = m.get<Any>(k)?.toString().orEmpty()
        handleRemoteDraftMap(context, map)
    }

    private fun handleRemoteDraftMap(context: Context, map: Map<String, String>) {
        if (map["origin"] == "WATCH") return
        if (map["cleared"] == "true") {
            val clearedAt = map["updatedAt"]?.toLongOrNull() ?: System.currentTimeMillis()
            clearLocalDraft(context, syncToPhone = false, clearedAtMs = clearedAt)
            return
        }
        val draftId = map["draftId"].orEmpty().trim().ifBlank { return }
        val items = decodeDraftItems(map["items"].orEmpty())
        if (items.isEmpty()) return
        val incomingUpdatedAt = map["updatedAt"]?.toLongOrNull() ?: 0L
        if (incomingUpdatedAt <= lastClearedAt(context)) return
        val incoming = WatchDraftState(
            draftId = draftId,
            rev = map["rev"]?.toIntOrNull() ?: 1,
            updatedAt = incomingUpdatedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
            mode = map["mode"].orEmpty().ifBlank { "PLATE" },
            title = map["title"].orEmpty(),
            templateId = map["templateId"].orEmpty(),
            saveAsFavorite = map["saveAsFavorite"] == "true",
            defaultSeaMin = map["defaultSeaMin"]?.toIntOrNull()?.takeIf { it > 0 },
            defaultSplitSpec = map["defaultSplitSpec"].orEmpty(),
            items = items
        )
        val cur = loadDraft(context)
        if (cur != null && cur.draftId == incoming.draftId && incoming.rev <= cur.rev) return
        saveLocalDraft(context, incoming, syncToPhone = false)
    }

    fun loadFavorites(context: Context): List<WatchCatalogItem> =
        parseCatalogLines(prefs(context).getString(KEY_FAVORITES_TSV, "").orEmpty())
            .filter { it.kind != "RECENT" }
            .sortedWith(
                compareByDescending<WatchCatalogItem> { it.uses }
                    .thenByDescending { it.lastUsed }
                    .thenBy { it.name.lowercase(Locale.GERMAN) }
            )

    fun loadRecents(context: Context): List<WatchCatalogItem> {
        val dedicated = parseCatalogLines(prefs(context).getString(KEY_RECENTS_TSV, "").orEmpty())
        if (dedicated.isNotEmpty()) {
            return dedicated.sortedByDescending { it.lastUsed }
        }
        // Fallback falls aelterer Phone-Build noch gemischte RECENT-Zeilen im Katalog gesendet hat
        return parseCatalogLines(prefs(context).getString(KEY_FAVORITES_TSV, "").orEmpty())
            .filter { it.kind == "RECENT" }
    }

    fun loadCatalog(context: Context): List<WatchCatalogItem> =
        loadFavorites(context) + loadRecents(context)

    fun findCatalogItemById(context: Context, id: String): WatchCatalogItem? =
        loadFavorites(context).firstOrNull { it.id == id }
            ?: loadRecents(context).firstOrNull { it.id == id }
            ?: loadPinnedSlots(context).firstOrNull { it.id == id }

    fun loadMeta(context: Context): WatchCatalogMeta {
        val sp = prefs(context)
        return WatchCatalogMeta(
            penStep = sp.getFloat("pen_step", 1.0f).toDouble().takeIf { it > 0.0 } ?: 1.0,
            suggestionEnabled = sp.getBoolean("suggestion_enabled", false),
            iob = sp.getFloat("iob", 0.0f).toDouble().coerceAtLeast(0.0),
            morningStart = sp.getInt("morning_start", 5 * 60),
            noonStart = sp.getInt("noon_start", 11 * 60),
            eveningStart = sp.getInt("evening_start", 17 * 60)
        )
    }

    /** Favoriten strikt nach Haeufigkeit (und Aktualitaet bei Gleichstand) sortiert. */
    fun sortedForNow(context: Context, @Suppress("UNUSED_PARAMETER") nowMs: Long = System.currentTimeMillis()): List<WatchCatalogItem> =
        loadFavorites(context)

    fun loadPinnedSlots(context: Context): List<WatchCatalogItem> {
        val stored = parseCatalogLines(prefs(context).getString(KEY_PINNED_SLOTS, "").orEmpty())
        if (stored.isEmpty()) return emptyList()
        val liveById = (loadFavorites(context) + loadRecents(context)).associateBy { it.id }
        return stored.take(MAX_PINNED_SLOTS).map { saved -> liveById[saved.id] ?: saved }
    }

    fun isPinnedSlot(context: Context, id: String): Boolean =
        loadPinnedSlots(context).any { it.id == id }

    fun addPinnedSlot(context: Context, item: WatchCatalogItem): Boolean {
        val current = loadPinnedSlots(context).toMutableList()
        if (current.any { it.id == item.id } || current.size >= MAX_PINNED_SLOTS) return false
        current += item
        savePinnedSlots(context, current)
        return true
    }

    fun removePinnedSlot(context: Context, id: String) {
        val next = loadPinnedSlots(context).filterNot { it.id == id }
        savePinnedSlots(context, next)
    }

    private fun refreshPinnedSnapshots(context: Context) {
        val stored = parseCatalogLines(prefs(context).getString(KEY_PINNED_SLOTS, "").orEmpty())
        if (stored.isEmpty()) return
        val liveById = (loadFavorites(context) + loadRecents(context)).associateBy { it.id }
        val updated = stored.take(MAX_PINNED_SLOTS).map { liveById[it.id] ?: it }
        prefs(context).edit().putString(KEY_PINNED_SLOTS, serializeCatalogList(updated)).apply()
    }

    private fun savePinnedSlots(context: Context, items: List<WatchCatalogItem>) {
        prefs(context).edit().putString(KEY_PINNED_SLOTS, serializeCatalogList(items.take(MAX_PINNED_SLOTS))).apply()
        runCatching { TileService.getUpdater(context).requestUpdate(QuickEntryTileService::class.java) }
    }

    private fun serializeCatalogList(items: List<WatchCatalogItem>): String =
        items.joinToString("\n") { item ->
            encodeCatalogLine(
                id = item.id,
                kind = item.kind,
                name = item.name,
                carbs = String.format(Locale.US, "%.1f", item.carbs),
                tags = item.tags,
                templateId = item.templateId,
                seaMin = item.defaultSeaMin ?: -1,
                splitSpec = item.defaultSplitSpec,
                uses = item.uses,
                lastUsed = item.lastUsed.toString(),
                itemsEncoded = encodeDraftItems(item.items)
            )
        }

    fun handleMessage(context: Context, path: String, data: ByteArray) {
        val map = runCatching { String(data, Charsets.UTF_8) }.getOrDefault("")
            .lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
            }.toMap()
        when (path) {
            PATH_DOSE_REPLY -> {
                val reply = WatchDoseReply(
                    reqId = map["reqId"].orEmpty(),
                    available = map["available"] == "true",
                    total = map["total"]?.toDoubleOrNull()?.takeIf { it >= 0.0 },
                    rounded = map["rounded"]?.toDoubleOrNull()?.takeIf { it >= 0.0 },
                    summary = map["summary"].orEmpty(),
                    note = map["note"].orEmpty(),
                    iob = map["iob"]?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: loadMeta(context).iob
                )
                mainHandler.post { doseReplyListeners.forEach { runCatching { it(reply) } } }
            }
            PATH_VOICE_REPLY -> {
                val reply = WatchVoiceReply(
                    reqId = map["reqId"].orEmpty(),
                    title = map["title"].orEmpty(),
                    carbs = map["carbs"]?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
                    templateId = map["templateId"].orEmpty(),
                    defaultSeaMin = map["defaultSeaMin"]?.toIntOrNull()?.takeIf { it > 0 },
                    defaultSplitSpec = map["defaultSplitSpec"].orEmpty(),
                    matchedCount = map["matchedCount"]?.toIntOrNull() ?: 0,
                    estimated = map["estimated"] == "true",
                    suggestedUnits = map["suggestedUnits"]?.toDoubleOrNull()?.takeIf { it >= 0.0 },
                    doseSummary = map["doseSummary"].orEmpty(),
                    doseNote = map["doseNote"].orEmpty(),
                    iob = map["iob"]?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: loadMeta(context).iob,
                    offline = false
                )
                mainHandler.post { voiceReplyListeners.forEach { runCatching { it(reply) } } }
            }
            PATH_VOICE_STATE -> {
                parseVoiceSessionMap(context, map)?.let { dispatchVoiceSession(it) }
            }
            PATH_WATCH_ENTRY_ACK -> {
                val entryId = map["entryId"].orEmpty()
                if (entryId.isNotBlank()) {
                    mainHandler.post { entryAckListeners.forEach { runCatching { it(entryId) } } }
                }
            }
            PATH_DRAFT_SYNC -> {
                handleRemoteDraftMap(context, map)
            }
        }
    }

    fun handleVoiceStateDataMap(context: Context, m: DataMap) {
        val map = hashMapOf<String, String>()
        for (k in m.keySet()) {
            map[k] = m.get<Any>(k)?.toString().orEmpty()
        }
        parseVoiceSessionMap(context, map)?.let { dispatchVoiceSession(it) }
    }

    private fun dispatchVoiceSession(state: WatchVoiceSessionState) {
        val prev = lastDeliveredSessionRev
        if (prev != null && prev.first == state.sessionId && state.rev <= prev.second) return
        lastDeliveredSessionRev = state.sessionId to state.rev
        mainHandler.post { voiceSessionListeners.forEach { runCatching { it(state) } } }
    }

    private fun parseVoiceSessionMap(context: Context, map: Map<String, String>): WatchVoiceSessionState? {
        val sessionId = map["sessionId"].orEmpty()
        if (sessionId.isBlank()) return null
        val rev = map["rev"]?.toIntOrNull() ?: 1
        val items = map["items"].orEmpty()
            .split(";;")
            .filter { it.isNotBlank() }
            .mapNotNull { row ->
                val p = row.split('|')
                if (p.size < 5) null else WatchVoiceItem(
                    id = p[0],
                    name = p[1],
                    grams = p[2].toDoubleOrNull() ?: 0.0,
                    carbs = p[3].toDoubleOrNull() ?: 0.0,
                    source = p[4],
                    cooked = p.getOrElse(5) { "0" } == "1",
                    altCarbsPer100g = p.getOrElse(6) { "0" }.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 0.0,
                    foodId = p.getOrElse(7) { "" },
                    carbsPer100g = p.getOrElse(8) { "-1" }.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: -1.0
                )
            }
        val qId = map["qId"].orEmpty()
        val q = if (qId.isNotBlank()) {
            val opts = map["qOptions"].orEmpty()
                .split(";;")
                .filter { it.isNotBlank() }
                .mapNotNull { row ->
                    val p = row.split('|')
                    if (p.size < 2) null else WatchVoiceOption(
                        id = p[0],
                        label = p[1],
                        detail = p.getOrElse(2) { "" },
                        grams = p.getOrElse(3) { "" }.toDoubleOrNull()
                    )
                }
            WatchVoiceQuestion(
                id = qId,
                kind = map["qKind"].orEmpty(),
                title = map["qTitle"].orEmpty(),
                subtitle = map["qSub"].orEmpty(),
                remainingCount = map["qRemaining"]?.toIntOrNull() ?: 1,
                gramsHint = map["qGramsHint"]?.toDoubleOrNull()?.takeIf { it > 0.0 },
                options = opts
            )
        } else null

        return WatchVoiceSessionState(
            sessionId = sessionId,
            rev = rev,
            title = map["title"].orEmpty(),
            mealTag = map["mealTag"].orEmpty(),
            baseTemplateId = map["baseTemplateId"].orEmpty(),
            baseTemplateName = map["baseTemplateName"].orEmpty(),
            saveAsFavorite = map["saveAsFavorite"] == "true",
            totalCarbs = map["totalCarbs"]?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0,
            items = items,
            question = q,
            defaultSeaMin = map["defaultSeaMin"]?.toIntOrNull()?.takeIf { it > 0 },
            defaultSplitSpec = map["defaultSplitSpec"].orEmpty(),
            suggestedUnits = map["suggestedUnits"]?.toDoubleOrNull()?.takeIf { it >= 0.0 },
            doseSummary = map["doseSummary"].orEmpty(),
            doseNote = map["doseNote"].orEmpty(),
            iob = map["iob"]?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: loadMeta(context).iob,
            note = map["note"].orEmpty(),
            offline = false
        )
    }

    fun requestDoseSuggestion(context: Context, reqId: String, carbs: Double?, timeMs: Long) {
        val app = context.applicationContext
        val payload = listOf(
            "reqId=$reqId",
            "carbs=${carbs?.let { String.format(Locale.US, "%.1f", it) } ?: "-1"}",
            "time=$timeMs"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)

        runCatching {
            Wearable.getNodeClient(app).connectedNodes
                .addOnSuccessListener { nodes ->
                    if (nodes.isEmpty()) {
                        val offlineReply = WatchDoseReply(
                            reqId = reqId,
                            available = false,
                            total = null,
                            rounded = null,
                            summary = "",
                            note = "Handy nicht verbunden",
                            iob = loadMeta(app).iob
                        )
                        mainHandler.post { doseReplyListeners.forEach { runCatching { it(offlineReply) } } }
                    } else {
                        val mc = Wearable.getMessageClient(app)
                        for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_DOSE_SUGGEST, payload) }
                    }
                }
                .addOnFailureListener {
                    val errReply = WatchDoseReply(reqId, false, null, null, "", "", loadMeta(app).iob)
                    mainHandler.post { doseReplyListeners.forEach { runCatching { it(errReply) } } }
                }
        }
    }

    fun requestVoiceMeal(context: Context, reqId: String, spokenText: String) {
        val app = context.applicationContext
        val payload = listOf(
            "reqId=$reqId",
            "text=${clean(spokenText)}"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)

        runCatching {
            Wearable.getNodeClient(app).connectedNodes
                .addOnSuccessListener { nodes ->
                    if (nodes.isEmpty()) {
                        val offline = WatchVoiceReply(
                            reqId = reqId,
                            title = spokenText.take(36),
                            carbs = 0.0,
                            templateId = "",
                            defaultSeaMin = null,
                            defaultSplitSpec = "",
                            matchedCount = 0,
                            estimated = false,
                            suggestedUnits = null,
                            doseSummary = "",
                            doseNote = "Handy nicht verbunden",
                            iob = loadMeta(app).iob,
                            offline = true
                        )
                        mainHandler.post { voiceReplyListeners.forEach { runCatching { it(offline) } } }
                    } else {
                        val mc = Wearable.getMessageClient(app)
                        for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_VOICE_MEAL, payload) }
                    }
                }
        }
    }

    fun startVoiceSession(context: Context, sessionId: String, spokenText: String, alts: List<String> = emptyList()) {
        val lines = buildList {
            add("sessionId=$sessionId")
            add("text=${clean(spokenText)}")
            if (alts.isNotEmpty()) {
                add("alts=${alts.joinToString("||") { clean(it).replace("||", " ") }}")
            }
        }
        sendVoiceRpc(context, sessionId, PATH_VOICE_START, lines)
    }

    fun sendVoiceAnswer(
        context: Context,
        sessionId: String,
        questionId: String,
        optionId: String,
        customGrams: Double? = null,
        spokenAnswer: String = ""
    ) {
        val lines = buildList {
            add("sessionId=$sessionId")
            add("questionId=${clean(questionId)}")
            add("optionId=${clean(optionId)}")
            if (customGrams != null && customGrams > 0.0) {
                add("customGrams=${String.format(Locale.US, "%.1f", customGrams)}")
            }
            if (spokenAnswer.isNotBlank()) {
                add("spokenAnswer=${clean(spokenAnswer)}")
            }
        }
        sendVoiceRpc(context, sessionId, PATH_VOICE_ANSWER, lines)
    }

    fun sendDraftVoice(context: Context, sessionId: String, draft: WatchDraftState, spokenText: String, alts: List<String> = emptyList()) {
        val lines = buildList {
            add("sessionId=$sessionId")
            add("draftId=${clean(draft.draftId)}")
            add("mode=${clean(draft.mode)}")
            add("title=${clean(draft.title)}")
            add("templateId=${clean(draft.templateId)}")
            add("items=${encodeDraftItems(draft.items)}")
            add("text=${clean(spokenText)}")
            if (alts.isNotEmpty()) {
                add("alts=${alts.joinToString("||") { clean(it).replace("||", " ") }}")
            }
        }
        sendVoiceRpc(context, sessionId, PATH_DRAFT_VOICE, lines)
    }

    fun sendPotFinish(
        context: Context,
        potName: String,
        totalCarbs: Double,
        netGrams: Double,
        tareGrams: Double,
        saveVesselName: String,
        scoopGrams: Double,
        saveAsRecipe: Boolean,
        templateId: String,
        items: List<WatchDraftItem>,
        clearDraft: Boolean = false
    ) {
        val app = context.applicationContext
        val bytes = listOf(
            "potName=${clean(potName)}",
            "totalCarbs=${String.format(Locale.US, "%.1f", totalCarbs)}",
            "netGrams=${String.format(Locale.US, "%.1f", netGrams)}",
            "tareGrams=${String.format(Locale.US, "%.1f", tareGrams)}",
            "saveVesselName=${clean(saveVesselName)}",
            "scoopGrams=${String.format(Locale.US, "%.1f", scoopGrams)}",
            "saveAsRecipe=$saveAsRecipe",
            "templateId=${clean(templateId)}",
            "itemsEncoded=${encodeDraftItems(items)}",
            "clearDraft=$clearDraft"
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
        runCatching {
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_POT_FINISH, bytes) }
            }
        }
    }

    fun sendVoiceModify(context: Context, sessionId: String, spokenMod: String) {
        sendVoiceRpc(context, sessionId, PATH_VOICE_MODIFY, listOf("sessionId=$sessionId", "text=${clean(spokenMod)}"))
    }

    fun sendVoiceEdit(context: Context, sessionId: String, itemId: String, grams: Double) {
        sendVoiceRpc(
            context,
            sessionId,
            PATH_VOICE_EDIT,
            listOf(
                "sessionId=$sessionId",
                "itemId=${clean(itemId)}",
                "grams=${String.format(Locale.US, "%.1f", grams)}"
            )
        )
    }

    private fun sendVoiceRpc(context: Context, sessionId: String, path: String, lines: List<String>) {
        val app = context.applicationContext
        val bytes = lines.joinToString("\n").toByteArray(Charsets.UTF_8)
        runCatching {
            Wearable.getNodeClient(app).connectedNodes
                .addOnSuccessListener { nodes ->
                    if (nodes.isEmpty()) {
                        val offlineState = WatchVoiceSessionState(
                            sessionId = sessionId,
                            rev = 0,
                            title = "",
                            mealTag = "",
                            baseTemplateId = "",
                            baseTemplateName = "",
                            saveAsFavorite = false,
                            totalCarbs = 0.0,
                            items = emptyList(),
                            question = null,
                            defaultSeaMin = null,
                            defaultSplitSpec = "",
                            suggestedUnits = null,
                            doseSummary = "",
                            doseNote = "",
                            iob = loadMeta(app).iob,
                            note = "Handy nicht verbunden",
                            offline = true
                        )
                        mainHandler.post { voiceSessionListeners.forEach { runCatching { it(offlineState) } } }
                    } else {
                        val mc = Wearable.getMessageClient(app)
                        for (n in nodes) runCatching { mc.sendMessage(n.id, path, bytes) }
                    }
                }
                .addOnFailureListener {
                    val offlineState = WatchVoiceSessionState(
                        sessionId = sessionId,
                        rev = 0,
                        title = "",
                        mealTag = "",
                        baseTemplateId = "",
                        baseTemplateName = "",
                        saveAsFavorite = false,
                        totalCarbs = 0.0,
                        items = emptyList(),
                        question = null,
                        defaultSeaMin = null,
                        defaultSplitSpec = "",
                        suggestedUnits = null,
                        doseSummary = "",
                        doseNote = "",
                        iob = loadMeta(app).iob,
                        note = "Verbindungsfehler zum Handy",
                        offline = true
                    )
                    mainHandler.post { voiceSessionListeners.forEach { runCatching { it(offlineState) } } }
                }
        }
    }

    fun submitEntry(context: Context, entry: WatchEntryPayload) {
        val app = context.applicationContext
        val itemsEnc = encodeDraftItems(entry.items)
        runCatching {
            val req = PutDataMapRequest.create("$PATH_WATCH_ENTRY/${entry.entryId}").apply {
                dataMap.putString("entryId", entry.entryId)
                dataMap.putString("mealTitle", clean(entry.mealTitle))
                dataMap.putDouble("carbs", entry.carbs)
                dataMap.putString("templateId", entry.templateId)
                dataMap.putString("voiceText", clean(entry.voiceText))
                dataMap.putDouble("bolusUnits", entry.bolusUnits)
                dataMap.putDouble("calculatedUnits", entry.calculatedUnits ?: -1.0)
                dataMap.putLong("entryTimeMs", entry.entryTimeMs)
                dataMap.putInt("seaMin", entry.seaMin)
                dataMap.putBoolean("forwardSea", entry.forwardSea)
                dataMap.putString("splitSpec", entry.splitSpec)
                dataMap.putString("voiceSessionId", entry.voiceSessionId)
                dataMap.putBoolean("saveAsFavorite", entry.saveAsFavorite)
                dataMap.putString("itemsEncoded", itemsEnc)
                dataMap.putString("potId", entry.potId)
                dataMap.putDouble("potScoopGrams", entry.potScoopGrams)
                dataMap.putBoolean("clearDraft", entry.clearDraft)
                dataMap.putLong("ts", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req)
        }
        runCatching {
            val payload = listOf(
                "entryId=${entry.entryId}",
                "mealTitle=${clean(entry.mealTitle)}",
                "carbs=${String.format(Locale.US, "%.1f", entry.carbs)}",
                "templateId=${clean(entry.templateId)}",
                "voiceText=${clean(entry.voiceText)}",
                "bolusUnits=${String.format(Locale.US, "%.2f", entry.bolusUnits)}",
                "calculatedUnits=${entry.calculatedUnits?.let { String.format(Locale.US, "%.2f", it) } ?: "-1"}",
                "entryTimeMs=${entry.entryTimeMs}",
                "seaMin=${entry.seaMin}",
                "forwardSea=${entry.forwardSea}",
                "splitSpec=${clean(entry.splitSpec)}",
                "voiceSessionId=${clean(entry.voiceSessionId)}",
                "saveAsFavorite=${entry.saveAsFavorite}",
                "itemsEncoded=$itemsEnc",
                "potId=${clean(entry.potId)}",
                "potScoopGrams=${String.format(Locale.US, "%.1f", entry.potScoopGrams)}",
                "clearDraft=${entry.clearDraft}"
            ).joinToString("\n").toByteArray(Charsets.UTF_8)
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, "$PATH_WATCH_ENTRY/${entry.entryId}", payload) }
            }
        }
    }

    fun encodeDraftItems(items: List<WatchDraftItem>): String =
        items.joinToString(";;") { item ->
            listOf(
                cleanCell(item.id),
                cleanCell(item.name),
                String.format(Locale.US, "%.1f", item.grams),
                String.format(Locale.US, "%.2f", item.carbsPer100g),
                cleanCell(item.foodId),
                cleanCell(item.source),
                if (item.cooked) "1" else "0",
                String.format(Locale.US, "%.2f", item.altCarbsPer100g)
            ).joinToString("|")
        }

    fun decodeDraftItems(raw: String): List<WatchDraftItem> {
        if (raw.isBlank()) return emptyList()
        return raw.split(";;").mapNotNull { row ->
            if (row.isBlank()) return@mapNotNull null
            val p = row.split('|')
            if (p.size < 4) return@mapNotNull null
            val name = p[1].ifBlank { return@mapNotNull null }
            val grams = p[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return@mapNotNull null
            val carbs100 = p[3].toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 0.0
            WatchDraftItem(
                id = p[0].ifBlank { "di_${UUID.randomUUID().toString().take(6)}" },
                name = name,
                grams = grams,
                carbsPer100g = carbs100,
                foodId = p.getOrElse(4) { "" },
                source = p.getOrElse(5) { "WEIGHED" },
                cooked = p.getOrElse(6) { "0" } == "1",
                altCarbsPer100g = p.getOrElse(7) { "0" }.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 0.0
            )
        }
    }

    private fun encodeVessels(list: List<WatchPotVessel>): String =
        list.joinToString(";;") { v ->
            listOf(cleanCell(v.id), cleanCell(v.name), String.format(Locale.US, "%.1f", v.tareGrams)).joinToString("|")
        }

    private fun decodeVessels(raw: String): List<WatchPotVessel> =
        raw.split(";;").mapNotNull { row ->
            val p = row.split('|')
            if (p.size < 3 || p[1].isBlank()) return@mapNotNull null
            val tare = p[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return@mapNotNull null
            WatchPotVessel(id = p[0].ifBlank { "v_${tare.toInt()}" }, name = p[1], tareGrams = tare)
        }

    private fun encodeOpenPots(list: List<WatchOpenPot>): String =
        list.joinToString(";;") { p ->
            listOf(
                cleanCell(p.id),
                cleanCell(p.name),
                String.format(Locale.US, "%.2f", p.carbsPer100g),
                String.format(Locale.US, "%.1f", p.netGrams),
                String.format(Locale.US, "%.1f", p.remainingGrams),
                p.createdAt.toString(),
                cleanCell(p.templateId)
            ).joinToString("|")
        }

    private fun decodeOpenPots(raw: String): List<WatchOpenPot> =
        raw.split(";;").mapNotNull { row ->
            val p = row.split('|')
            if (p.size < 6 || p[0].isBlank() || p[1].isBlank()) return@mapNotNull null
            WatchOpenPot(
                id = p[0],
                name = p[1],
                carbsPer100g = p[2].toDoubleOrNull() ?: 0.0,
                netGrams = p[3].toDoubleOrNull() ?: 0.0,
                remainingGrams = p[4].toDoubleOrNull() ?: 0.0,
                createdAt = p[5].toLongOrNull() ?: 0L,
                templateId = p.getOrElse(6) { "" }
            )
        }

    private fun cleanCell(s: String): String =
        clean(s).replace('|', '/').replace(';', ',')

    fun undoEntry(context: Context, entryId: String) {
        val app = context.applicationContext
        runCatching {
            val req = PutDataMapRequest.create("$PATH_WATCH_UNDO/$entryId").apply {
                dataMap.putString("entryId", entryId)
                dataMap.putLong("ts", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req)
        }
        runCatching {
            val bytes = "entryId=$entryId".toByteArray(Charsets.UTF_8)
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, "$PATH_WATCH_UNDO/$entryId", bytes) }
            }
        }
    }

    private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
