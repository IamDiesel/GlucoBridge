package de.glucobridge.data.repository

import de.glucobridge.domain.Bls
import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.BlsIndex
import de.glucobridge.domain.FoodDedupe
import de.glucobridge.domain.FoodSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Lokale Referenz-Naehrwerttabellen (BLS 4.0 + Schweizer Naehrwertdatenbank): liegen als TSV-Dateien im
 * App-Speicher, werden einmalig vorindexiert und bei Bedarf automatisch dedupliziert zusammengefuehrt.
 */
class BlsStore(private val dir: File) {
    private data class Loaded(
        val bls: List<BlsFood>,
        val swiss: List<BlsFood>,
        val merged: List<BlsFood>,
        val index: BlsIndex
    )

    private val file get() = File(dir, "bls.tsv")
    private val swissFile get() = File(dir, "swiss.tsv")
    private val mutex = Mutex()
    @Volatile private var cache: Loaded? = null

    private fun readFile(f: File): List<BlsFood> =
        runCatching { f.takeIf { it.exists() }?.readLines(Charsets.UTF_8) }
            .getOrNull().orEmpty().mapNotNull { Bls.parseLine(it) }

    private fun writeFile(f: File, foods: List<BlsFood>) {
        dir.mkdirs()
        val tmp = File(dir, "${f.name}.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { w -> for (item in foods) { w.write(Bls.line(item)); w.write("\n") } }
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("${f.name} konnte nicht gespeichert werden")
        }
    }

    private fun build(bls: List<BlsFood>, swiss: List<BlsFood>): Loaded {
        val merged = FoodDedupe.mergeReferences(bls, swiss)
        return Loaded(bls, swiss, merged, BlsIndex.of(merged))
    }

    private suspend fun loadLocked(): Loaded {
        cache?.let { return it }
        return mutex.withLock {
            cache?.let { return@withLock it }
            val bls = withContext(Dispatchers.IO) { readFile(file) }
            val swiss = withContext(Dispatchers.IO) { readFile(swissFile) }
            val built = withContext(Dispatchers.Default) { build(bls, swiss) }
            cache = built
            built
        }
    }

    suspend fun foods(): List<BlsFood> = loadLocked().merged

    suspend fun blsFoods(): List<BlsFood> = loadLocked().bls

    suspend fun swissFoods(): List<BlsFood> = loadLocked().swiss

    suspend fun index(): BlsIndex = loadLocked().index

    suspend fun blsCount(): Int = loadLocked().bls.size

    suspend fun swissCount(): Int = loadLocked().swiss.size

    suspend fun save(foods: List<BlsFood>) = mutex.withLock {
        val currentSwiss = cache?.swiss ?: withContext(Dispatchers.IO) { readFile(swissFile) }
        val normalized = foods.map { if (it.origin == FoodSource.BLS) it else it.copy(origin = FoodSource.BLS) }
        withContext(Dispatchers.IO) { writeFile(file, normalized) }
        cache = withContext(Dispatchers.Default) { build(normalized, currentSwiss) }
    }

    suspend fun saveSwiss(foods: List<BlsFood>) = mutex.withLock {
        val currentBls = cache?.bls ?: withContext(Dispatchers.IO) { readFile(file) }
        val normalized = foods.map { if (it.origin == FoodSource.SWISS) it else it.copy(origin = FoodSource.SWISS) }
        withContext(Dispatchers.IO) { writeFile(swissFile, normalized) }
        cache = withContext(Dispatchers.Default) { build(currentBls, normalized) }
    }

    suspend fun clear() = mutex.withLock {
        val currentSwiss = cache?.swiss ?: withContext(Dispatchers.IO) { readFile(swissFile) }
        withContext(Dispatchers.IO) { runCatching { file.delete() } }
        cache = withContext(Dispatchers.Default) { build(emptyList(), currentSwiss) }
    }

    suspend fun clearSwiss() = mutex.withLock {
        val currentBls = cache?.bls ?: withContext(Dispatchers.IO) { readFile(file) }
        withContext(Dispatchers.IO) { runCatching { swissFile.delete() } }
        cache = withContext(Dispatchers.Default) { build(currentBls, emptyList()) }
    }

    suspend fun search(query: String, limit: Int = 8): List<BlsFood> {
        val idx = index()
        return withContext(Dispatchers.Default) { Bls.search(idx, query, limit) }
    }
}
