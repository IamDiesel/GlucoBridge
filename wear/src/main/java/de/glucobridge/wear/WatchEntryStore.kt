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
import java.util.concurrent.CopyOnWriteArraySet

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
    val lastUsed: Long = 0L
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
    val source: String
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
    val saveAsFavorite: Boolean = false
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

    private const val PREFS = "glucose_wear_catalog"
    const val MAX_PINNED_SLOTS = 3
    private const val KEY_FAVORITES_TSV = "catalog_tsv"
    private const val KEY_RECENTS_TSV = "recents_tsv"
    private const val KEY_PINNED_SLOTS = "pinned_slots_tsv"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val doseReplyListeners = CopyOnWriteArraySet<(WatchDoseReply) -> Unit>()
    private val voiceReplyListeners = CopyOnWriteArraySet<(WatchVoiceReply) -> Unit>()
    private val voiceSessionListeners = CopyOnWriteArraySet<(WatchVoiceSessionState) -> Unit>()
    private val entryAckListeners = CopyOnWriteArraySet<(String) -> Unit>()
    @Volatile private var lastDeliveredSessionRev: Pair<String, Int>? = null

    fun addDoseReplyListener(l: (WatchDoseReply) -> Unit) { doseReplyListeners.add(l) }
    fun removeDoseReplyListener(l: (WatchDoseReply) -> Unit) { doseReplyListeners.remove(l) }
    fun addVoiceReplyListener(l: (WatchVoiceReply) -> Unit) { voiceReplyListeners.add(l) }
    fun removeVoiceReplyListener(l: (WatchVoiceReply) -> Unit) { voiceReplyListeners.remove(l) }
    fun addVoiceSessionListener(l: (WatchVoiceSessionState) -> Unit) { voiceSessionListeners.add(l) }
    fun removeVoiceSessionListener(l: (WatchVoiceSessionState) -> Unit) { voiceSessionListeners.remove(l) }
    fun addEntryAckListener(l: (String) -> Unit) { entryAckListeners.add(l) }
    fun removeEntryAckListener(l: (String) -> Unit) { entryAckListeners.remove(l) }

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
                lastUsed = lastUsed.getOrElse(i) { "0" }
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
                lastUsed = rTimes.getOrElse(i) { "0" }
            )
        }

        prefs(context).edit()
            .putString(KEY_FAVORITES_TSV, favTsv)
            .putString(KEY_RECENTS_TSV, recTsv)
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
        lastUsed: String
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
        clean(lastUsed)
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
                lastUsed = p.getOrNull(9)?.toLongOrNull() ?: 0L
            )
        }.toList()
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
                lastUsed = item.lastUsed.toString()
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
                    source = p[4]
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

    fun startVoiceSession(context: Context, sessionId: String, spokenText: String) {
        sendVoiceRpc(context, sessionId, PATH_VOICE_START, listOf("sessionId=$sessionId", "text=${clean(spokenText)}"))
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
                "saveAsFavorite=${entry.saveAsFavorite}"
            ).joinToString("\n").toByteArray(Charsets.UTF_8)
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, "$PATH_WATCH_ENTRY/${entry.entryId}", payload) }
            }
        }
    }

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
