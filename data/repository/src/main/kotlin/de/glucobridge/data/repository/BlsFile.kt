package de.glucobridge.data.repository

import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.BlsParse
import de.glucobridge.domain.BlsParser
import de.glucobridge.domain.SwissFoodParser
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Der Datensatz des Bundeslebensmittelschluessels, wie ihn das Max Rubner-Institut bereitstellt: ein ZIP mit
 * mehreren Dateien, darin die Hauptdatei als Excel-Tabelle ("...Daten...xlsx"). Gelesen wird wahlweise das ZIP
 * oder die Excel-Datei selbst.
 */
object BlsFile {
    const val DOWNLOAD_PAGE = "https://blsdb.de/download"
    private const val HOST = "https://blsdb.de"
    private const val MAX_XLSX_BYTES = 300L * 1024 * 1024

    // Verweis auf den Datensatz auf der Download-Seite: /assets/uploads/<Name>.zip?token=<Kennung>
    private val LINK = Regex("""(?:https://blsdb\.de|(?<![A-Za-z0-9.\-]))/assets/uploads/[A-Za-z0-9_.\-]+\.zip\?token=[A-Za-z0-9\-]+""")

    // Die Seite schreibt ihre Verweise mit Zeichenangaben: "&#47;assets&#47;uploads&#47;BLS&#95;4&#95;0 ..."
    private val ENTITY = Regex("""&#(?:[xX]([0-9A-Fa-f]{1,6})|([0-9]{1,7}));""")

    /** Zeichenangaben (&#47; &#x2F; &amp;) aufloesen - nur druckbare ASCII-Zeichen, mehr braucht eine Adresse nicht. */
    internal fun decodeEntities(html: String): String =
        ENTITY.replace(html) { m ->
            val code = m.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull(16) ?: m.groupValues[2].toIntOrNull()
            if (code != null && code in 0x20..0x7E) code.toChar().toString() else m.value
        }.replace("&amp;", "&")

    /**
     * Adresse des Datensatzes aus dem Text der Download-Seite. Angenommen wird nur ein Verweis auf blsdb.de
     * unter /assets/uploads - nichts anderes, was auf der Seite stehen mag.
     */
    fun findLink(html: String): String? {
        val hits = LINK.findAll(decodeEntities(html)).map { it.value }.toList()
        val best = hits.firstOrNull { it.contains("_DE") } ?: hits.firstOrNull() ?: return null
        return if (best.startsWith("https://")) best else HOST + best
    }

    /**
     * [file] lesen (ZIP des Datensatzes oder die Excel-Datei); Zwischendateien kommen nach [workDir] und werden
     * entfernt. [onRows] meldet zwischendurch die Zahl der gelesenen Zeilen.
     */
    fun parse(file: File, workDir: File, onRows: (Int) -> Unit = {}): BlsParse {
        var xlsx = file
        var temp: File? = null
        ZipFile(file).use { zip ->
            val entries = zip.entries().toList().filter { !it.isDirectory }
            if (entries.none { it.name.startsWith("xl/worksheets/") }) {
                // Kein Tabellenblatt direkt darin: es ist das ZIP des Datensatzes - die Hauptdatei suchen.
                val sheets = entries.filter { it.name.endsWith(".xlsx", ignoreCase = true) && !it.name.contains("__MACOSX") }
                val main = sheets.firstOrNull { it.name.substringAfterLast('/').contains("Daten", ignoreCase = true) }
                    ?: sheets.maxByOrNull { it.size }
                    ?: throw IOException("In der Datei steckt keine Excel-Tabelle.")
                workDir.mkdirs()
                val out = File(workDir, "bls_main.xlsx")
                temp = out
                zip.getInputStream(main).use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_XLSX_BYTES) throw IOException("Datei zu gross")
                            output.write(buf, 0, n)
                        }
                    }
                }
                xlsx = out
            }
        }
        try {
            val parser = BlsParser()
            var rows = 0
            XlsxReader.streamFirstSheet(xlsx) {
                parser.row(it)
                rows++
                if (rows % 500 == 0) onRows(rows)
            }
            return parser.result()
        } finally {
            temp?.delete()
        }
    }
}

/**
 * Schweizer Naehrwertdatenbank (BLV): Excel-Datei (.xlsx) mit zwei relevanten Blaettern
 * ("Generische Lebensmittel" und "Markenprodukte").
 */
object SwissFile {
    private val XLSX_LINK = Regex("""(?:https://naehrwertdaten\.ch|(?<![A-Za-z0-9.\-]))/[^\s"'<>]+\.xlsx(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)

    fun findLink(html: String): String? {
        val hits = XLSX_LINK.findAll(BlsFile.decodeEntities(html)).map { it.value }.toList()
        val best = hits.firstOrNull {
            it.contains("Schweizer", ignoreCase = true) || it.contains("Nahrwert", ignoreCase = true) || it.contains("Swiss", ignoreCase = true)
        } ?: hits.firstOrNull() ?: return null
        return if (best.startsWith("https://")) best else "https://naehrwertdaten.ch" + best
    }

    fun parse(file: File, onRows: (Int) -> Unit = {}): BlsParse {
        val parsers = arrayOf(SwissFoodParser(), SwissFoodParser())
        var rows = 0
        XlsxReader.streamSheets(file, maxSheets = 2) { idx, row ->
            parsers.getOrNull(idx)?.row(row)
            rows++
            if (rows % 250 == 0) onRows(rows)
        }
        val r0 = parsers[0].result()
        val r1 = parsers[1].result()
        if (r0.foods.isEmpty() && r1.foods.isEmpty()) return r0
        val seen = HashSet<String>()
        val merged = ArrayList<BlsFood>(r0.foods.size + r1.foods.size)
        for (f in r0.foods) if (seen.add(f.code)) merged.add(f)
        for (f in r1.foods) if (seen.add(f.code)) merged.add(f)
        val info = listOf(r0.info, r1.info).filter { it.isNotBlank() && !it.startsWith("Keine") }.joinToString(" | ")
        return BlsParse(merged, info.ifBlank { r0.info })
    }
}
