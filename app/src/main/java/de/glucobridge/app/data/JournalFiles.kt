package de.glucobridge.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import de.glucobridge.data.repository.BlsFile
import de.glucobridge.data.repository.XlsxReader
import de.glucobridge.domain.BlsParse
import de.glucobridge.domain.ImportBatch
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalExport
import de.glucobridge.domain.JournalImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Dateien des Tagebuchs: Fremddateien lesen (Uebernahme) und den Bestand als CSV zum Teilen schreiben. */
class JournalFiles(private val appContext: Context) {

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
                copy.outputStream().use { input.copyTo(it) }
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
     * laden und lesen. [onProgress] meldet die geladenen Bytes. Gespeichert wird hier nichts; die geladene
     * Datei wird danach wieder entfernt.
     */
    suspend fun downloadBls(onStatus: (String) -> Unit): BlsParse = withContext(Dispatchers.IO) {
        val agent = "GlucoBridge (Android)"
        fun open(address: String): HttpURLConnection {
            val c = URL(address).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", agent)
            val status = c.responseCode
            log("GET ${address.substringBefore('?')} -> $status")
            if (status !in 200..299) { c.disconnect(); throw IOException("blsdb.de antwortet mit $status") }
            return c
        }
        val pageConnection = open(BlsFile.DOWNLOAD_PAGE)
        val page = try { pageConnection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(2_000_000) } } finally { pageConnection.disconnect() }
        log("Download-Seite: ${page.length} Zeichen")
        val link = BlsFile.findLink(page)
            ?: throw IOException("Auf der Download-Seite des BLS steht kein Verweis auf den Datensatz (Seite geändert?). Bitte die Datei von Hand laden und wählen.")
        blsWork.mkdirs()
        val zip = File(blsWork, "bls_download.zip")
        try {
            val c = open(link)
            val expected = c.contentLengthLong
            onStatus("Lade den Datensatz …")
            try {
                c.inputStream.use { input ->
                    zip.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BLS_DOWNLOAD) throw IOException("Datensatz unerwartet groß")
                            output.write(buf, 0, n)
                            if (total / 1_000_000L != (total - n) / 1_000_000L) {   // je Megabyte einmal
                                val of = if (expected > 0) " von ${expected / 1_000_000L}" else ""
                                onStatus("Lade den Datensatz … ${total / 1_000_000L}$of MB")
                            }
                        }
                    }
                }
            } finally {
                c.disconnect()
            }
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
        file.bufferedWriter().use { JournalExport.writeCsv(it, journal) }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private companion object {
        const val MAX_BLS_DOWNLOAD = 300L * 1024 * 1024
    }
}
