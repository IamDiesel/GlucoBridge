package de.glucobridge.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import de.glucobridge.app.wear.OpenPot
import de.glucobridge.app.wear.PotVessel
import de.glucobridge.app.wear.WatchDraftStore
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.BlsFile
import de.glucobridge.data.repository.SwissFile
import de.glucobridge.data.repository.XlsxReader
import de.glucobridge.domain.Bls
import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.BlsParse
import de.glucobridge.domain.ImportBatch
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalCodec
import de.glucobridge.domain.JournalExport
import de.glucobridge.domain.JournalImport
import de.glucobridge.domain.LowDecision
import de.glucobridge.domain.LowVerdict
import de.glucobridge.domain.PhotoAlias
import de.glucobridge.domain.PhotoAliasCodec
import de.glucobridge.domain.SwissDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Dateien des Tagebuchs: Fremddateien lesen (Uebernahme) und den Bestand als CSV zum Teilen schreiben. */
class JournalFiles(
    private val appContext: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) {

    /**
     * Liest eine vom Nutzer gewaehlte Datei: Snaq-Bericht (.xlsx) oder LibreView-Export (.csv). Welche es
     * ist, zeigt der Dateianfang. Gespeichert wird hier nichts - das Ergebnis geht erst in die Vorschau.
     */
    suspend fun read(uri: Uri): ImportBatch = withContext(Dispatchers.IO) {
        val stream = appContext.contentResolver.openInputStream(uri) ?: throw IOException("Datei lässt sich nicht öffnen")
        BufferedInputStream(stream).use { input ->
            input.mark(8)
            val head = ByteArray(4)
            val n = input.read(head)
            input.reset()
            if (n >= 2 && XlsxReader.isZip(head)) JournalImport.snaq(XlsxReader.firstSheet(input))
            else input.bufferedReader(Charsets.UTF_8).useLines { JournalImport.libreView(it) }
        }
    }

    private val blsWork get() = File(appContext.cacheDir, "bls")

    private fun openHttp(address: String, hostLabel: String): okhttp3.Response {
        val req = Request.Builder().url(address).header("User-Agent", "GlucoBridge (Android)").get().build()
        val resp = client.newCall(req).execute()
        val status = resp.code
        log("GET ${address.substringBefore('?')} -> $status")
        if (!resp.isSuccessful) { resp.close(); throw IOException("$hostLabel antwortet mit $status") }
        return resp
    }

    private fun readHtml(address: String, hostLabel: String): String =
        openHttp(address, hostLabel).use { resp ->
            val reader = resp.body?.charStream() ?: throw IOException("Leere Antwort von $hostLabel")
            reader.buffered().use { r ->
                val buf = CharArray(8192)
                val sb = StringBuilder()
                while (sb.length < 2_000_000) {
                    val n = r.read(buf, 0, minOf(buf.size, 2_000_000 - sb.length))
                    if (n < 0) break
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
        }

    private fun copyBounded(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        maxBytes: Long,
        onBytes: ((Long) -> Unit)? = null
    ) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Datei unerwartet groß")
            output.write(buf, 0, n)
            if (onBytes != null && total / 1_000_000L != (total - n) / 1_000_000L) {
                onBytes(total)
            }
        }
    }

    private fun downloadToFile(address: String, target: File, maxBytes: Long, hostLabel: String, onStatus: (String) -> Unit) {
        openHttp(address, hostLabel).use { resp ->
            val body = resp.body ?: throw IOException("Leere Antwort von $hostLabel")
            val expected = body.contentLength()
            onStatus("Lade den Datensatz …")
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    copyBounded(input, output, maxBytes) { total ->
                        val of = if (expected > 0) " von ${expected / 1_000_000L}" else ""
                        onStatus("Lade den Datensatz … ${total / 1_000_000L}$of MB")
                    }
                }
            }
        }
    }

    /**
     * Vom Nutzer gewaehlte BLS-Datei lesen - das ZIP des Datensatzes oder die Excel-Datei daraus. Sie wird dafuer
     * kurz in den Zwischenspeicher der App kopiert (die Tabelle ist gross und wird zeilenweise gelesen).
     * Gespeichert wird hier nichts.
     */
    suspend fun readBls(uri: Uri, onStatus: (String) -> Unit = {}): BlsParse = withContext(Dispatchers.IO) {
        blsWork.mkdirs()
        val copy = File(blsWork, "bls_pick.tmp")
        try {
            (appContext.contentResolver.openInputStream(uri) ?: throw IOException("Datei lässt sich nicht öffnen")).use { input ->
                copy.outputStream().use { copyBounded(input, it, MAX_BLS_DOWNLOAD) }
            }
            log("Datei gewählt: ${copy.length()} Bytes")
            onStatus("Lese die Tabelle …")
            BlsFile.parse(copy, blsWork) { rows -> onStatus("Lese die Tabelle … $rows Zeilen") }.also { log("gelesen: ${it.foods.size} Lebensmittel; ${it.info}") }
        } finally {
            copy.delete()
        }
    }

    /**
     * Den BLS selbst holen: die Download-Seite des Max Rubner-Instituts lesen, den dort verlinkten Datensatz
     * laden und lesen. [onStatus] meldet den Fortschritt. Gespeichert wird hier nichts; die geladene
     * Datei wird danach wieder entfernt.
     */
    suspend fun downloadBls(onStatus: (String) -> Unit): BlsParse = withContext(Dispatchers.IO) {
        val page = readHtml(BlsFile.DOWNLOAD_PAGE, "blsdb.de")
        log("Download-Seite: ${page.length} Zeichen")
        val link = BlsFile.findLink(page)
            ?: throw IOException("Auf der Download-Seite des BLS steht kein Verweis auf den Datensatz (Seite geändert?). Bitte die Datei von Hand laden und wählen.")
        blsWork.mkdirs()
        val zip = File(blsWork, "bls_download.zip")
        try {
            downloadToFile(link, zip, MAX_BLS_DOWNLOAD, "blsdb.de", onStatus)
            log("geladen: ${zip.length()} Bytes")
            val head = ByteArray(4)
            zip.inputStream().use { it.read(head) }
            if (!XlsxReader.isZip(head)) throw IOException("blsdb.de hat keine ZIP-Datei geliefert (${zip.length()} Bytes). Bitte die Datei von Hand laden und wählen.")
            onStatus("Lese die Tabelle … das dauert einen Moment.")
            BlsFile.parse(zip, blsWork) { rows -> onStatus("Lese die Tabelle … $rows Zeilen") }.also { log("gelesen: ${it.foods.size} Lebensmittel; ${it.info}") }
        } finally {
            zip.delete()
        }
    }

    /** Vom Nutzer gewaehlte Schweizer Naehrwertdatenbank (.xlsx) lesen. */
    suspend fun readSwiss(uri: Uri, onStatus: (String) -> Unit = {}): BlsParse = withContext(Dispatchers.IO) {
        blsWork.mkdirs()
        val copy = File(blsWork, "swiss_pick.xlsx")
        try {
            (appContext.contentResolver.openInputStream(uri) ?: throw IOException("Datei lässt sich nicht öffnen")).use { input ->
                copy.outputStream().use { copyBounded(input, it, MAX_SWISS_DOWNLOAD) }
            }
            onStatus("Lese Schweizer Nährwertdatenbank …")
            SwissFile.parse(copy) { rows -> onStatus("Lese Schweizer Datenbank … $rows Zeilen") }
        } finally {
            copy.delete()
        }
    }

    /** Schweizer Naehrwertdatenbank direkt bei naehrwertdaten.ch laden und lesen (BLV). */
    suspend fun downloadSwiss(onStatus: (String) -> Unit): BlsParse = withContext(Dispatchers.IO) {
        val page = readHtml(SwissDb.DOWNLOAD_PAGE, "naehrwertdaten.ch")
        val link = SwissFile.findLink(page)
            ?: throw IOException("Auf naehrwertdaten.ch wurde kein Excel-Download gefunden. Bitte die XLSX-Datei von Hand laden und wählen.")
        blsWork.mkdirs()
        val xlsx = File(blsWork, "swiss_download.xlsx")
        try {
            downloadToFile(link, xlsx, MAX_SWISS_DOWNLOAD, "naehrwertdaten.ch", onStatus)
            val head = ByteArray(4)
            xlsx.inputStream().use { it.read(head) }
            if (!XlsxReader.isZip(head)) throw IOException("naehrwertdaten.ch hat keine XLSX-Datei geliefert. Bitte die Datei von Hand laden und wählen.")
            onStatus("Lese Schweizer Nährwertdatenbank …")
            SwissFile.parse(xlsx) { rows -> onStatus("Lese Schweizer Datenbank … $rows Zeilen") }
        } finally {
            xlsx.delete()
        }
    }

    /** Spur im Geraeteprotokoll - damit sich ein Fehlschlag beim Einlesen nachvollziehen laesst. */
    private fun log(text: String) = println("[GlucoBridge][BLS] $text")

    /** Tagebuch als Nightscout-Behandlungen (JSON) zum Teilen. */
    suspend fun shareTreatments(journal: Journal): Intent = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "glucobridge_tagebuch_${stamp}_nightscout.json")
        file.writeText(JournalExport.nightscoutTreatments(journal), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Schreibt das Tagebuch als CSV in cache/exports und liefert einen ACTION_SEND-Intent (FileProvider). */
    suspend fun shareIntent(journal: Journal): Intent = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        // Alte Exporte aufraeumen: sie enthalten Gesundheitsdaten und werden nach dem Teilen nicht mehr gebraucht.
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "glucobridge_tagebuch_$stamp.csv")
        file.bufferedWriter(Charsets.UTF_8).use { JournalExport.writeCsv(it, journal) }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Eigene Lebensmittel-Datenbank (inkl. Garfaktoren & Makros) als CSV zum Teilen. */
    suspend fun shareFoodsCsv(journal: Journal): Intent = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "glucobridge_lebensmittel_$stamp.csv")
        file.bufferedWriter(Charsets.UTF_8).use { JournalExport.writeFoodsCsv(it, journal.foods) }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    data class FullBackupData(
        val journal: Journal,
        val photoAliases: List<PhotoAlias> = emptyList(),
        val bls: List<BlsFood> = emptyList(),
        val swiss: List<BlsFood> = emptyList(),
        val searchCacheJson: String? = null,
        val glucoseReadings: List<GlucoseReading> = emptyList(),
        val lowDecisions: List<LowDecision> = emptyList(),
        val appSettingsLines: List<String> = emptyList(),
        val exportSettingsLines: List<String> = emptyList(),
        val vessels: List<PotVessel> = emptyList(),
        val openPots: List<OpenPot> = emptyList(),
        val watchActivityLines: List<String> = emptyList(),
        val libreSentText: String? = null,
        val photoFiles: List<File> = emptyList(),
        val photoCount: Int = 0,
        val photoBytes: Long = 0L,
        val formatVersion: Int = 2
    )

    private val libreSentFile get() = File(File(appContext.filesDir, "journal"), "libre_sent.txt")

    fun readLibreSentText(): String? = runCatching {
        libreSentFile.takeIf { it.exists() && it.length() > 0L }?.readText(Charsets.UTF_8)
    }.getOrNull()

    fun mergeLibreSentText(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val existing = readLibreSentText()
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toMutableSet()
            ?: LinkedHashSet()
        var added = 0
        for (line in raw.lineSequence()) {
            val clean = line.trim()
            if (clean.isNotEmpty() && existing.add(clean)) added++
        }
        if (added > 0) {
            libreSentFile.parentFile?.mkdirs()
            libreSentFile.writeText(existing.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        }
        return added
    }

    /** Vollstaendige Gesamtsicherung aller lokalen Daten als ZIP zum Teilen. */
    suspend fun shareFullBackupZip(data: FullBackupData): Intent = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "glucobridge_gesamtsicherung_$stamp.zip")
        file.outputStream().use { writeBackupZip(it, data) }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Schreibt die Gesamtsicherung direkt in eine vom Nutzer gewaehlte Zieldatei (CreateDocument). */
    suspend fun writeFullBackupToUri(uri: Uri, data: FullBackupData) = withContext(Dispatchers.IO) {
        val stream = appContext.contentResolver.openOutputStream(uri) ?: throw IOException("Zieldatei lässt sich nicht schreiben")
        stream.use { writeBackupZip(it, data) }
    }

    /** Liest ein zuvor exportiertes GlucoBridge-Backup (.zip v1 oder v2) ein, ohne Fotos in den RAM zu laden. */
    suspend fun readFullBackupZip(uri: Uri): FullBackupData = withContext(Dispatchers.IO) {
        val stream = appContext.contentResolver.openInputStream(uri) ?: throw IOException("Datei lässt sich nicht öffnen")
        BufferedInputStream(stream).use { readBackupZipStream(it) }
    }

    /** Uebernimmt Foto-Dateien aus dem Backup streamend in den privaten App-Speicher. */
    suspend fun restorePhotosFromBackupZip(uri: Uri, mealPhotos: MealPhotos): Int = withContext(Dispatchers.IO) {
        val stream = appContext.contentResolver.openInputStream(uri) ?: throw IOException("Datei lässt sich nicht öffnen")
        var imported = 0
        BufferedInputStream(stream).use { input ->
            val zip = ZipInputStream(input)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (!entry.isDirectory && ".." !in name.split('/') && name.startsWith("photos/") && name.endsWith(".jpg")) {
                    val fileName = name.removePrefix("photos/")
                    if ('/' !in fileName && mealPhotos.importPhotoStream(fileName, zip)) {
                        imported++
                    }
                }
                zip.closeEntry()
            }
        }
        imported
    }

    companion object {
        private const val MAX_BLS_DOWNLOAD = 300L * 1024 * 1024
        private const val MAX_SWISS_DOWNLOAD = 50L * 1024 * 1024
        private const val MAX_ZIP_ENTRY_BYTES = 150L * 1024 * 1024
        private const val MAX_ZIP_TOTAL_BYTES = 512L * 1024 * 1024

        internal fun writeBackupZip(out: OutputStream, data: FullBackupData) {
            ZipOutputStream(out).use { zip ->
                fun putText(name: String, content: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                fun putLines(name: String, lines: List<String>) {
                    val content = if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")
                    putText(name, content)
                }

                val j = data.journal
                val validPhotos = data.photoFiles.filter {
                    it.isFile && it.length() > 0L && it.name.endsWith(".jpg") && !it.name.endsWith("_scan.jpg")
                }
                putText(
                    "manifest.txt",
                    buildString {
                        append("format=glucobridge-backup-v2\n")
                        append("exported_at=${System.currentTimeMillis()}\n")
                        append("foods=${j.foods.size}\n")
                        append("templates=${j.templates.size}\n")
                        append("meals=${j.meals.size}\n")
                        append("doses=${j.doses.size}\n")
                        append("activities=${j.activities.size}\n")
                        append("episodes=${j.episodes.size}\n")
                        append("notes=${j.notes.size}\n")
                        append("planned_boluses=${j.plannedBoluses.size}\n")
                        append("photo_aliases=${data.photoAliases.size}\n")
                        append("bls=${data.bls.size}\n")
                        append("swiss=${data.swiss.size}\n")
                        append("glucose_readings=${data.glucoseReadings.size}\n")
                        append("low_decisions=${data.lowDecisions.size}\n")
                        append("vessels=${data.vessels.size}\n")
                        append("open_pots=${data.openPots.size}\n")
                        append("photos=${validPhotos.size}\n")
                        append("app_settings=${data.appSettingsLines.size}\n")
                        append("export_settings=${data.exportSettingsLines.size}\n")
                        append("watch_activity=${data.watchActivityLines.size}\n")
                        append("libre_sent=${if (data.libreSentText.isNullOrBlank()) 0 else 1}\n")
                        append("notes_scope=no_credentials_no_ai_model\n")
                    }
                )
                putLines("journal/foods.tsv", j.foods.map { JournalCodec.foodLine(it) })
                putLines("journal/templates.tsv", j.templates.map { JournalCodec.templateLine(it) })
                putLines("journal/meals.tsv", j.meals.map { JournalCodec.mealLine(it) })
                putLines("journal/doses.tsv", j.doses.map { JournalCodec.doseLine(it) })
                putLines("journal/activities.tsv", j.activities.map { JournalCodec.activityLine(it) })
                putLines("journal/episodes.tsv", j.episodes.map { JournalCodec.episodeLine(it) })
                putLines("journal/notes.tsv", j.notes.map { JournalCodec.noteLine(it) })
                if (j.plannedBoluses.isNotEmpty()) {
                    putLines("journal/planned.tsv", j.plannedBoluses.map { JournalCodec.plannedLine(it) })
                }
                putLines("journal/therapy.txt", JournalCodec.therapyLines(j.therapy))
                if (data.photoAliases.isNotEmpty()) {
                    putLines("journal/photo_aliases.tsv", data.photoAliases.map { PhotoAliasCodec.line(it) })
                }
                if (!data.libreSentText.isNullOrBlank()) {
                    putText("journal/libre_sent.txt", data.libreSentText)
                }
                if (data.vessels.isNotEmpty()) {
                    putText("journal/watch_vessels.tsv", WatchDraftStore.encodeVessels(data.vessels))
                }
                if (data.openPots.isNotEmpty()) {
                    putText("journal/watch_open_pots.tsv", WatchDraftStore.encodeOpenPots(data.openPots))
                }
                if (data.bls.isNotEmpty()) {
                    putLines("reference/bls.tsv", data.bls.map { Bls.line(it) })
                }
                if (data.swiss.isNotEmpty()) {
                    putLines("reference/swiss.tsv", data.swiss.map { Bls.line(it) })
                }
                data.searchCacheJson?.takeIf { it.isNotBlank() }?.let { json ->
                    putText("cache/food_lookup_cache.json", json)
                }
                if (data.glucoseReadings.isNotEmpty()) {
                    zip.putNextEntry(ZipEntry("glucose/readings.tsv"))
                    val writer = zip.bufferedWriter(Charsets.UTF_8)
                    for (r in data.glucoseReadings) {
                        writer.write("${r.timestampEpochMillis}\t${r.valueMgDl}\t${r.trend.name}\n")
                    }
                    writer.flush()
                    zip.closeEntry()
                }
                if (data.lowDecisions.isNotEmpty()) {
                    putLines(
                        "glucose/low_decisions.tsv",
                        data.lowDecisions.map { "${it.startTs}\t${it.endTs}\t${it.verdict.name}" }
                    )
                }
                if (data.watchActivityLines.isNotEmpty()) {
                    putLines("health/watch_activity.txt", data.watchActivityLines)
                }
                if (data.appSettingsLines.isNotEmpty()) {
                    putLines("settings/app_settings.txt", data.appSettingsLines)
                }
                if (data.exportSettingsLines.isNotEmpty()) {
                    putLines("settings/export_settings.txt", data.exportSettingsLines)
                }
                val ioBuf = ByteArray(16 * 1024)
                for (photo in validPhotos) {
                    zip.putNextEntry(ZipEntry("photos/${photo.name}"))
                    photo.inputStream().use { src ->
                        while (true) {
                            val n = src.read(ioBuf)
                            if (n < 0) break
                            zip.write(ioBuf, 0, n)
                        }
                    }
                    zip.closeEntry()
                }
            }
        }

        internal fun readBackupZipStream(input: InputStream): FullBackupData {
            val zip = ZipInputStream(input)
            var totalRead = 0L
            var recognized = false
            val texts = HashMap<String, String>()
            val buf = ByteArray(32 * 1024)
            var photoCount = 0
            var photoBytes = 0L

            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (entry.isDirectory || ".." in name.split('/')) {
                    zip.closeEntry()
                    continue
                }
                val isPhoto = name.startsWith("photos/") && name.endsWith(".jpg")
                val isTextEntry = name == "manifest.txt" ||
                    name.startsWith("journal/") ||
                    name.startsWith("reference/") ||
                    name.startsWith("cache/") ||
                    name.startsWith("glucose/") ||
                    name.startsWith("health/") ||
                    name.startsWith("settings/")
                if (isPhoto) {
                    recognized = true
                    var entryBytes = 0L
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        entryBytes += n
                        totalRead += n
                        if (entryBytes > MAX_ZIP_ENTRY_BYTES || totalRead > MAX_ZIP_TOTAL_BYTES) {
                            throw IOException("Backup-Datei überschreitet die maximale Größe.")
                        }
                    }
                    if (entryBytes > 0L) {
                        photoCount++
                        photoBytes += entryBytes
                    }
                } else if (isTextEntry) {
                    recognized = true
                    val out = ByteArrayOutputStream()
                    var entryBytes = 0L
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        entryBytes += n
                        totalRead += n
                        if (entryBytes > MAX_ZIP_ENTRY_BYTES || totalRead > MAX_ZIP_TOTAL_BYTES) {
                            throw IOException("Backup-Datei überschreitet die maximale Größe.")
                        }
                        out.write(buf, 0, n)
                    }
                    texts[name] = out.toString(Charsets.UTF_8.name())
                }
                zip.closeEntry()
            }

            if (!recognized || ("manifest.txt" !in texts && "journal/foods.tsv" !in texts && "journal/meals.tsv" !in texts && "glucose/readings.tsv" !in texts)) {
                throw IOException("Kein gültiges GlucoBridge-Backup (.zip).")
            }

            fun linesOf(key: String): List<String> =
                texts[key]?.lineSequence()?.filter { it.isNotBlank() }?.toList().orEmpty()

            val manifestFormat = linesOf("manifest.txt")
                .firstOrNull { it.startsWith("format=") }
                ?.substringAfter('=')
                ?.trim()
                .orEmpty()
            val fmtVer = if (manifestFormat.endsWith("-v2") || "glucose/readings.tsv" in texts || "settings/app_settings.txt" in texts || photoCount > 0) 2 else 1

            val journal = Journal(
                foods = linesOf("journal/foods.tsv").mapNotNull { JournalCodec.parseFood(it) },
                templates = linesOf("journal/templates.tsv").mapNotNull { JournalCodec.parseTemplate(it) },
                meals = linesOf("journal/meals.tsv").mapNotNull { JournalCodec.parseMeal(it) },
                doses = linesOf("journal/doses.tsv").mapNotNull { JournalCodec.parseDose(it) },
                activities = linesOf("journal/activities.tsv").mapNotNull { JournalCodec.parseActivity(it) },
                therapy = JournalCodec.parseTherapy(linesOf("journal/therapy.txt")),
                episodes = linesOf("journal/episodes.tsv").mapNotNull { JournalCodec.parseEpisode(it) },
                notes = linesOf("journal/notes.tsv").mapNotNull { JournalCodec.parseNote(it) },
                plannedBoluses = linesOf("journal/planned.tsv").mapNotNull { JournalCodec.parsePlanned(it) }
            )
            val aliases = linesOf("journal/photo_aliases.tsv").mapNotNull { PhotoAliasCodec.parseLine(it) }
            val bls = linesOf("reference/bls.tsv").mapNotNull { Bls.parseLine(it) }
            val swiss = linesOf("reference/swiss.tsv").mapNotNull { Bls.parseLine(it) }
            val cacheJson = texts["cache/food_lookup_cache.json"]?.takeIf { it.isNotBlank() }

            val readings = linesOf("glucose/readings.tsv").mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 2) return@mapNotNull null
                val ts = p[0].toLongOrNull() ?: return@mapNotNull null
                val valMg = p[1].toIntOrNull() ?: return@mapNotNull null
                val tr = p.getOrNull(2)?.let { raw -> runCatching { Trend.valueOf(raw) }.getOrNull() } ?: Trend.UNKNOWN
                GlucoseReading(valueMgDl = valMg, trend = tr, timestampEpochMillis = ts)
            }
            val decisions = linesOf("glucose/low_decisions.tsv").mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 3) return@mapNotNull null
                val s = p[0].toLongOrNull() ?: return@mapNotNull null
                val e = p[1].toLongOrNull() ?: return@mapNotNull null
                val v = runCatching { LowVerdict.valueOf(p[2]) }.getOrNull() ?: return@mapNotNull null
                LowDecision(s, e, v)
            }

            return FullBackupData(
                journal = journal,
                photoAliases = aliases,
                bls = bls,
                swiss = swiss,
                searchCacheJson = cacheJson,
                glucoseReadings = readings,
                lowDecisions = decisions,
                appSettingsLines = linesOf("settings/app_settings.txt"),
                exportSettingsLines = linesOf("settings/export_settings.txt"),
                vessels = WatchDraftStore.decodeVessels(texts["journal/watch_vessels.tsv"].orEmpty()),
                openPots = WatchDraftStore.decodeOpenPots(texts["journal/watch_open_pots.tsv"].orEmpty()),
                watchActivityLines = linesOf("health/watch_activity.txt"),
                libreSentText = texts["journal/libre_sent.txt"]?.takeIf { it.isNotBlank() },
                photoCount = photoCount,
                photoBytes = photoBytes,
                formatVersion = fmtVer
            )
        }
    }
}
