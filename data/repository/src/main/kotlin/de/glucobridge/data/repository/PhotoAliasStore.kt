package de.glucobridge.data.repository

import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.PhotoAlias
import de.glucobridge.domain.PhotoAliasCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Persoenliches Alias-Gedaechtnis fuer die Foto-Erkennung: ordnet der Nutzer einen erkannten Namen
 * um (z. B. "Nudeln" -> "Spaghetti Vollkorn"), merkt sich die App diese Zuordnung lokal.
 */
class PhotoAliasStore(private val dir: File) {
    private val file get() = File(dir, "photo_aliases.tsv")
    private val mutex = Mutex()
    @Volatile private var cache: Map<String, PhotoAlias>? = null

    private suspend fun loadLocked(): Map<String, PhotoAlias> {
        cache?.let { return it }
        return mutex.withLock {
            cache?.let { return@withLock it }
            val loaded = withContext(Dispatchers.IO) {
                runCatching { file.takeIf { it.exists() }?.readLines(Charsets.UTF_8) }
                    .getOrNull().orEmpty()
                    .mapNotNull { PhotoAliasCodec.parseLine(it) }
                    .associateBy { it.key }
            }
            cache = loaded
            loaded
        }
    }

    suspend fun all(): List<PhotoAlias> = loadLocked().values.toList()

    suspend fun mergeAll(aliases: List<PhotoAlias>): Int {
        if (aliases.isEmpty()) return 0
        var added = 0
        mutex.withLock {
            val current = cache ?: withContext(Dispatchers.IO) {
                runCatching { file.takeIf { it.exists() }?.readLines(Charsets.UTF_8) }
                    .getOrNull().orEmpty()
                    .mapNotNull { PhotoAliasCodec.parseLine(it) }
                    .associateBy { it.key }
            }
            val next = current.toMutableMap()
            for (a in aliases) {
                if (a.key.isNotEmpty() && a.name.isNotBlank() && a.key !in next) {
                    next[a.key] = a
                    added++
                }
            }
            if (added > 0) {
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    val tmp = File(dir, "photo_aliases.tsv.tmp")
                    tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                        for (a in next.values) { w.write(PhotoAliasCodec.line(a)); w.write("\n") }
                    }
                    if (!tmp.renameTo(file)) {
                        file.delete()
                        if (!tmp.renameTo(file)) throw IOException("photo_aliases.tsv konnte nicht gespeichert werden")
                    }
                }
                cache = next.toMap()
            }
        }
        return added
    }

    suspend fun lookup(recognizedName: String): PhotoAlias? {
        val key = FoodSearch.fold(recognizedName).trim()
        if (key.isEmpty()) return null
        return loadLocked()[key]
    }

    suspend fun remember(recognizedName: String, chosen: Food) {
        val key = FoodSearch.fold(recognizedName).trim()
        if (key.isEmpty() || chosen.name.isBlank()) return
        val alias = PhotoAlias(key, chosen.id, chosen.name.trim())
        mutex.withLock {
            val current = cache ?: withContext(Dispatchers.IO) {
                runCatching { file.takeIf { it.exists() }?.readLines(Charsets.UTF_8) }
                    .getOrNull().orEmpty()
                    .mapNotNull { PhotoAliasCodec.parseLine(it) }
                    .associateBy { it.key }
            }
            val next = current + (key to alias)
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                val tmp = File(dir, "photo_aliases.tsv.tmp")
                tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                    for (a in next.values) { w.write(PhotoAliasCodec.line(a)); w.write("\n") }
                }
                if (!tmp.renameTo(file)) {
                    file.delete()
                    if (!tmp.renameTo(file)) throw IOException("photo_aliases.tsv konnte nicht gespeichert werden")
                }
            }
            cache = next
        }
    }
}
