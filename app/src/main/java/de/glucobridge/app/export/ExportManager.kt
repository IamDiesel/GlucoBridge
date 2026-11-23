package de.glucobridge.app.export

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import de.glucobridge.app.data.ExportSettings
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.domain.HistoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Liest den Verlauf, schreibt eine Export-Datei in den Cache und baut einen Share-Intent. */
class ExportManager(
    private val appContext: Context,
    private val historyStore: HistoryStore
) {
    enum class Format(val ext: String, val mime: String) {
        CSV("csv", "text/csv"),
        FHIR("json", "application/fhir+json"),
        NIGHTSCOUT("json", "application/json")
    }

    /** Was ueberhaupt gespeichert ist: Anzahl und aeltester Zeitstempel (null = leer). */
    class Stored(val count: Int, val oldestEpochMillis: Long?)

    /** Zeitfenster [von, bis] der Export-Einstellung: Stunden zurueck, alles oder eigener Zeitraum. */
    fun window(cfg: ExportSettings, now: Long = System.currentTimeMillis()): Pair<Long, Long> = when {
        cfg.rangeHours == ExportSettings.RANGE_ALL -> Pair(0L, Long.MAX_VALUE)
        cfg.rangeHours == ExportSettings.RANGE_CUSTOM -> {
            val first = minOf(cfg.customFromMs, cfg.customToMs)
            val last = maxOf(cfg.customFromMs, cfg.customToMs)
            Pair(first, last + DAY_MS - 1)     // "bis" meint den ganzen Tag
        }
        else -> Pair(now - cfg.rangeHours * 3_600_000L, Long.MAX_VALUE)
    }

    suspend fun readings(cfg: ExportSettings): List<GlucoseReading> {
        val (from, to) = window(cfg)
        return historyStore.between(from, to)
    }

    suspend fun count(cfg: ExportSettings): Int {
        val (from, to) = window(cfg)
        return historyStore.countBetween(from, to)
    }

    suspend fun stored(): Stored =
        Stored(historyStore.countBetween(0L, Long.MAX_VALUE), historyStore.oldestTimestamp())

    fun format(fmt: Format, readings: List<GlucoseReading>): String = when (fmt) {
        Format.CSV -> GlucoseExporters.csv(readings)
        Format.FHIR -> GlucoseExporters.fhirBundle(readings)
        Format.NIGHTSCOUT -> GlucoseExporters.nightscoutEntries(readings)
    }

    /**
     * Schreibt die Werte direkt in cache/exports (ohne Zwischen-String -> auch fuer den kompletten
     * Verlauf geeignet) und liefert einen ACTION_SEND-Intent (FileProvider).
     */
    suspend fun shareIntent(fmt: Format, readings: List<GlucoseReading>): Intent = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        // Alte Exporte aufraeumen: sie enthalten Gesundheitsdaten und werden nach dem Teilen nicht mehr gebraucht.
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val suffix = if (fmt == Format.NIGHTSCOUT) "nightscout" else fmt.name.lowercase()
        val file = File(dir, "glucobridge_${stamp}_$suffix.${fmt.ext}")
        file.bufferedWriter().use { w ->
            when (fmt) {
                Format.CSV -> GlucoseExporters.writeCsv(w, readings)
                Format.FHIR -> GlucoseExporters.writeFhirBundle(w, readings)
                Format.NIGHTSCOUT -> GlucoseExporters.writeNightscoutEntries(w, readings)
            }
        }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = fmt.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private companion object { const val DAY_MS = 24L * 60 * 60 * 1000 }
}
