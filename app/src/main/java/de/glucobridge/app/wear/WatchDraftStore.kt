package de.glucobridge.app.wear

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

data class SharedDraftItem(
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

data class SharedDraftSnapshot(
    val draftId: String,
    val rev: Int,
    val updatedAt: Long,
    val origin: String,
    val mode: String,
    val title: String,
    val templateId: String,
    val saveAsFavorite: Boolean,
    val defaultSeaMin: Int?,
    val defaultSplitSpec: String,
    val items: List<SharedDraftItem>
) {
    val totalCarbs: Double
        get() = ((items.sumOf { it.carbs }) * 10.0).roundToInt() / 10.0
}

data class PotVessel(
    val id: String,
    val name: String,
    val tareGrams: Double
)

data class OpenPot(
    val id: String,
    val name: String,
    val carbsPer100g: Double,
    val netGrams: Double,
    val remainingGrams: Double,
    val createdAt: Long,
    val templateId: String = ""
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAt > OPEN_POT_TTL_MS

    companion object {
        const val OPEN_POT_TTL_MS = 48L * 3_600_000L
    }
}

/**
 * Persistenter Entwurfs-Speicher fuer den gemeinsamen Teller-/Topf-Workflow (Uhr <-> Handy),
 * inklusive gespeicherter Topf-Taras und offener Toepfe fuer Nachschlag/Reste (48 h).
 */
class WatchDraftStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _draft = MutableStateFlow(loadDraft())
    val draft: StateFlow<SharedDraftSnapshot?> = _draft.asStateFlow()

    /** Signal an Sync-Listener: (origin, snapshotOrNull). */
    private val _draftSyncEvent = MutableStateFlow("" to _draft.value)
    val draftSyncEvent: StateFlow<Pair<String, SharedDraftSnapshot?>> = _draftSyncEvent.asStateFlow()

    private val _vessels = MutableStateFlow(loadVessels())
    val vessels: StateFlow<List<PotVessel>> = _vessels.asStateFlow()

    private val _openPots = MutableStateFlow(pruneExpired(loadOpenPots()))
    val openPots: StateFlow<List<OpenPot>> = _openPots.asStateFlow()

    @Synchronized
    fun updateDraft(snapshot: SharedDraftSnapshot) {
        val lastCleared = prefs.getLong(KEY_LAST_CLEARED_AT, 0L)
        if (snapshot.updatedAt > 0L && snapshot.updatedAt <= lastCleared) {
            return
        }
        val cur = _draft.value
        if (cur != null && cur.draftId == snapshot.draftId && snapshot.rev < cur.rev && cur.origin == snapshot.origin) {
            return
        }
        prefs.edit().putString(KEY_DRAFT, serializeDraft(snapshot)).apply()
        _draft.value = snapshot
        _draftSyncEvent.value = snapshot.origin to snapshot
    }

    @Synchronized
    fun clearDraft(origin: String = "PHONE", clearedAtMs: Long = System.currentTimeMillis()) {
        val nextCleared = maxOf(prefs.getLong(KEY_LAST_CLEARED_AT, 0L), clearedAtMs)
        prefs.edit()
            .remove(KEY_DRAFT)
            .putLong(KEY_LAST_CLEARED_AT, nextCleared)
            .apply()
        _draft.value = null
        _draftSyncEvent.value = origin to null
    }

    @Synchronized
    fun saveVessel(name: String, tareGrams: Double): PotVessel {
        val cleanName = cleanCell(name).ifBlank { "Topf" }
        val cleanTare = ((tareGrams * 10.0).roundToInt() / 10.0).coerceIn(10.0, 10_000.0)
        val cur = _vessels.value.toMutableList()
        val existingIdx = cur.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) || abs(it.tareGrams - cleanTare) < 1.0 }
        val saved = if (existingIdx >= 0) {
            cur[existingIdx].copy(name = cleanName, tareGrams = cleanTare).also { cur[existingIdx] = it }
        } else {
            PotVessel("v_${UUID.randomUUID().toString().take(8)}", cleanName, cleanTare).also { cur.add(0, it) }
        }
        val trimmed = cur.take(16)
        prefs.edit().putString(KEY_VESSELS, encodeVessels(trimmed)).apply()
        _vessels.value = trimmed
        return saved
    }

    @Synchronized
    fun removeVessel(id: String) {
        val next = _vessels.value.filterNot { it.id == id }
        prefs.edit().putString(KEY_VESSELS, encodeVessels(next)).apply()
        _vessels.value = next
    }

    @Synchronized
    fun recordOpenPot(
        name: String,
        carbsPer100g: Double,
        netGrams: Double,
        scoopedGrams: Double = 0.0,
        templateId: String = ""
    ): OpenPot {
        val now = System.currentTimeMillis()
        val remaining = (netGrams - scoopedGrams).coerceAtLeast(0.0)
        val pot = OpenPot(
            id = "pot_${UUID.randomUUID().toString().take(8)}",
            name = cleanCell(name).ifBlank { "Topf" },
            carbsPer100g = ((carbsPer100g.coerceIn(0.0, 100.0)) * 10.0).roundToInt() / 10.0,
            netGrams = netGrams.coerceAtLeast(1.0),
            remainingGrams = remaining,
            createdAt = now,
            templateId = templateId
        )
        val cur = pruneExpired(_openPots.value).toMutableList()
        if (pot.remainingGrams >= 10.0) {
            cur.add(0, pot)
        }
        val trimmed = cur.take(8)
        prefs.edit().putString(KEY_OPEN_POTS, encodeOpenPots(trimmed)).apply()
        _openPots.value = trimmed
        return pot
    }

    @Synchronized
    fun consumeOpenPot(id: String, scoopedGrams: Double) {
        if (id.isBlank() || scoopedGrams <= 0.0) return
        val next = pruneExpired(_openPots.value).mapNotNull { pot ->
            if (pot.id != id) pot
            else {
                val rem = pot.remainingGrams - scoopedGrams
                if (rem < 10.0) null else pot.copy(remainingGrams = ((rem * 10.0).roundToInt() / 10.0))
            }
        }
        prefs.edit().putString(KEY_OPEN_POTS, encodeOpenPots(next)).apply()
        _openPots.value = next
    }

    @Synchronized
    fun removeOpenPot(id: String) {
        val next = _openPots.value.filterNot { it.id == id }
        prefs.edit().putString(KEY_OPEN_POTS, encodeOpenPots(next)).apply()
        _openPots.value = next
    }

    @Synchronized
    fun mergeVessels(incoming: List<PotVessel>): Int {
        if (incoming.isEmpty()) return 0
        val cur = _vessels.value.toMutableList()
        var added = 0
        for (v in incoming) {
            if (v.tareGrams <= 0.0 || v.name.isBlank()) continue
            val exists = cur.any { it.name.equals(v.name, ignoreCase = true) || abs(it.tareGrams - v.tareGrams) < 1.0 }
            if (!exists) {
                cur.add(v.copy(id = v.id.ifBlank { "v_${UUID.randomUUID().toString().take(8)}" }, name = cleanCell(v.name)))
                added++
            }
        }
        if (added > 0) {
            val trimmed = cur.take(16)
            prefs.edit().putString(KEY_VESSELS, encodeVessels(trimmed)).apply()
            _vessels.value = trimmed
        }
        return added
    }

    @Synchronized
    fun mergeOpenPots(incoming: List<OpenPot>): Int {
        if (incoming.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val cur = pruneExpired(_openPots.value).toMutableList()
        var added = 0
        for (p in incoming) {
            if (p.id.isBlank() || p.isExpired(now) || p.remainingGrams < 10.0) continue
            if (cur.none { it.id == p.id }) {
                cur.add(p)
                added++
            }
        }
        if (added > 0) {
            val trimmed = cur.sortedByDescending { it.createdAt }.take(8)
            prefs.edit().putString(KEY_OPEN_POTS, encodeOpenPots(trimmed)).apply()
            _openPots.value = trimmed
        }
        return added
    }

    private fun pruneExpired(list: List<OpenPot>): List<OpenPot> {
        val now = System.currentTimeMillis()
        return list.filter { !it.isExpired(now) && it.remainingGrams >= 10.0 }
    }

    private fun loadDraft(): SharedDraftSnapshot? {
        val raw = prefs.getString(KEY_DRAFT, "").orEmpty()
        if (raw.isBlank()) return null
        val p = raw.split('\t')
        if (p.size < 11 || p[0].isBlank()) return null
        return SharedDraftSnapshot(
            draftId = p[0],
            rev = p[1].toIntOrNull() ?: 1,
            updatedAt = p[2].toLongOrNull() ?: 0L,
            origin = p[3],
            mode = p[4].ifBlank { "PLATE" },
            title = p[5],
            templateId = p[6],
            saveAsFavorite = p[7] == "1",
            defaultSeaMin = p[8].toIntOrNull()?.takeIf { it > 0 },
            defaultSplitSpec = p[9],
            items = decodeItems(p[10])
        )
    }

    private fun serializeDraft(s: SharedDraftSnapshot): String = listOf(
        cleanCell(s.draftId),
        s.rev.toString(),
        s.updatedAt.toString(),
        cleanCell(s.origin),
        cleanCell(s.mode),
        cleanCell(s.title),
        cleanCell(s.templateId),
        if (s.saveAsFavorite) "1" else "0",
        (s.defaultSeaMin ?: -1).toString(),
        cleanCell(s.defaultSplitSpec),
        encodeItems(s.items)
    ).joinToString("\t")

    private fun loadVessels(): List<PotVessel> =
        decodeVessels(prefs.getString(KEY_VESSELS, "").orEmpty())

    private fun loadOpenPots(): List<OpenPot> =
        decodeOpenPots(prefs.getString(KEY_OPEN_POTS, "").orEmpty())

    companion object {
        private const val PREFS = "glucobridge_shared_draft"
        private const val KEY_DRAFT = "draft_v1"
        private const val KEY_LAST_CLEARED_AT = "draft_last_cleared_at"
        private const val KEY_VESSELS = "vessels_v1"
        private const val KEY_OPEN_POTS = "open_pots_v1"

        private fun cleanCell(s: String): String =
            s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').replace('|', '/').replace(';', ',')

        fun encodeItems(items: List<SharedDraftItem>): String =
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

        fun decodeItems(raw: String): List<SharedDraftItem> {
            if (raw.isBlank()) return emptyList()
            return raw.split(";;").mapNotNull { row ->
                if (row.isBlank()) return@mapNotNull null
                val p = row.split('|')
                if (p.size < 4) return@mapNotNull null
                val name = p[1].ifBlank { return@mapNotNull null }
                val grams = p[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return@mapNotNull null
                val carbs100 = p[3].toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 0.0
                SharedDraftItem(
                    id = p[0].ifBlank { "it_${UUID.randomUUID().toString().take(6)}" },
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

        fun encodeVessels(list: List<PotVessel>): String =
            list.joinToString(";;") { v ->
                listOf(cleanCell(v.id), cleanCell(v.name), String.format(Locale.US, "%.1f", v.tareGrams)).joinToString("|")
            }

        fun decodeVessels(raw: String): List<PotVessel> =
            raw.split(";;").mapNotNull { row ->
                val p = row.split('|')
                if (p.size < 3 || p[1].isBlank()) return@mapNotNull null
                val tare = p[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return@mapNotNull null
                PotVessel(id = p[0].ifBlank { "v_${tare.toInt()}" }, name = p[1], tareGrams = tare)
            }

        fun encodeOpenPots(list: List<OpenPot>): String =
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

        fun decodeOpenPots(raw: String): List<OpenPot> =
            raw.split(";;").mapNotNull { row ->
                val p = row.split('|')
                if (p.size < 6 || p[0].isBlank() || p[1].isBlank()) return@mapNotNull null
                OpenPot(
                    id = p[0],
                    name = p[1],
                    carbsPer100g = p[2].toDoubleOrNull() ?: 0.0,
                    netGrams = p[3].toDoubleOrNull() ?: 0.0,
                    remainingGrams = p[4].toDoubleOrNull() ?: 0.0,
                    createdAt = p[5].toLongOrNull() ?: 0L,
                    templateId = p.getOrElse(6) { "" }
                )
            }
    }
}
