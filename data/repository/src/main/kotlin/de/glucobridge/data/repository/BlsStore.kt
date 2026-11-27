package de.glucobridge.data.repository

import de.glucobridge.domain.Bls
import de.glucobridge.domain.BlsFood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Nachschlagetabelle des Bundeslebensmittelschluessels: eine Datei im App-Speicher (eine Zeile je
 * Lebensmittel), beim ersten Zugriff in den Speicher geladen. Leer, solange der Nutzer die BLS-Datei nicht
 * eingelesen hat.
 */
class BlsStore(private val dir: File) {
    private val file get() = File(dir, "bls.tsv")
    @Volatile private var cache: List<BlsFood>? = null

    suspend fun foods(): List<BlsFood> = cache ?: withContext(Dispatchers.IO) {
        val loaded = runCatching { file.takeIf { it.exists() }?.readLines(Charsets.UTF_8) }.getOrNull().orEmpty().mapNotNull { Bls.parseLine(it) }
        cache = loaded
        loaded
    }

    suspend fun save(foods: List<BlsFood>) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "bls.tsv.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { w -> for (f in foods) { w.write(Bls.line(f)); w.write("\n") } }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        cache = foods
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        runCatching { file.delete() }
        cache = emptyList()
    }

    suspend fun search(query: String, limit: Int = 8): List<BlsFood> {
        val all = foods()
        return withContext(Dispatchers.Default) { Bls.search(all, query, limit) }
    }
}
