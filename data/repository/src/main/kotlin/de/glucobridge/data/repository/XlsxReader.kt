package de.glucobridge.data.repository

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Liest das erste Tabellenblatt einer .xlsx-Datei als Zeilen von Textzellen - ohne Fremdbibliothek.
 * Eine .xlsx ist ein Zip-Archiv mit XML-Dateien: die Texte stehen gesammelt in sharedStrings.xml, das
 * Blatt verweist per Nummer darauf. Zahlen kommen als Text zurueck ("11.0"), leere Zellen als "".
 * Gedacht fuer kleine Berichte; zu grosse Dateien werden abgelehnt.
 */
object XlsxReader {
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
    private const val MAX_COLUMNS = 1024
    /** Obergrenze fuer die gesammelten Texte einer Tabelle (Zeichen) - schuetzt den Arbeitsspeicher. */
    private const val MAX_SHARED_CHARS = 40_000_000
    private val SHEET_NUM = Regex("""sheet(\d+)\.xml$""", RegexOption.IGNORE_CASE)

    private fun sheetOrder(name: String): Int = SHEET_NUM.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
    private fun isBetterSheet(candidate: String, current: String): Boolean {
        if (current.isEmpty()) return true
        val a = sheetOrder(candidate)
        val b = sheetOrder(current)
        return a < b || (a == b && candidate < current)
    }

    fun isZip(head: ByteArray): Boolean = head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()

    fun firstSheet(input: InputStream): List<List<String>> {
        var shared: ByteArray? = null
        var sheet: ByteArray? = null
        var sheetName = ""
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                when {
                    name == "xl/sharedStrings.xml" -> shared = readLimited(zip)
                    name.startsWith("xl/worksheets/") && name.endsWith(".xml") && !name.contains("_rels") ->
                        if (sheet == null || isBetterSheet(name, sheetName)) { sheet = readLimited(zip); sheetName = name }
                }
            }
        }
        val sheetBytes = sheet ?: throw IOException("Kein Tabellenblatt gefunden")
        val strings = shared?.let { parseShared(InputSource(ByteArrayInputStream(it))) } ?: StringTable()
        val rows = ArrayList<List<String>>()
        parseSheet(InputSource(ByteArrayInputStream(sheetBytes)), strings) { rows.add(it) }
        return rows
    }

    /**
     * Grosses Tabellenblatt zeilenweise lesen, ohne es ganz im Speicher zu halten: der erste Durchgang holt
     * die gesammelten Texte und den Namen des ersten Blatts, der zweite liest das Blatt direkt aus dem Archiv
     * und meldet jede Zeile an [onRow]. [open] muss die Datei zweimal oeffnen koennen.
     */
    fun streamFirstSheet(open: () -> InputStream, onRow: (List<String>) -> Unit) {
        var strings = StringTable()
        var sheetName = ""
        ZipInputStream(open()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                when {
                    // Direkt aus dem Archiv lesen - ohne die (moeglicherweise sehr grosse) Datei erst ganz zu kopieren.
                    name == "xl/sharedStrings.xml" -> strings = parseShared(InputSource(KeepOpen(zip)))
                    name.startsWith("xl/worksheets/") && name.endsWith(".xml") && !name.contains("_rels") ->
                        if (isBetterSheet(name, sheetName)) sheetName = name
                }
            }
        }
        if (sheetName.isEmpty()) throw IOException("Kein Tabellenblatt gefunden")
        ZipInputStream(open()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == sheetName) {
                    parseSheet(InputSource(KeepOpen(zip)), strings, onRow)
                    return
                }
            }
        }
    }

    /**
     * Dasselbe aus einer Datei: Texte und Blatt werden gezielt geoeffnet - das (beim BLS rund 100 MB grosse)
     * Blatt wird so nur einmal entpackt.
     */
    fun streamFirstSheet(file: File, onRow: (List<String>) -> Unit) {
        streamSheets(file, maxSheets = 1) { _, row -> onRow(row) }
    }

    /** Liest bis zu [maxSheets] Blaetter in numerischer Blatt-Reihenfolge und teilt sich die String-Tabelle. */
    fun streamSheets(file: File, maxSheets: Int = 2, onRow: (sheetIndex: Int, row: List<String>) -> Unit) {
        ZipFile(file).use { zip ->
            val sheets = zip.entries().asSequence()
                .filter { it.name.startsWith("xl/worksheets/") && it.name.endsWith(".xml") && !it.name.contains("_rels") }
                .sortedWith(compareBy<java.util.zip.ZipEntry> { sheetOrder(it.name) }.thenBy { it.name })
                .take(maxSheets)
                .toList()
            if (sheets.isEmpty()) throw IOException("Kein Tabellenblatt gefunden")
            val strings = zip.getEntry("xl/sharedStrings.xml")
                ?.let { entry -> zip.getInputStream(entry).use { parseShared(InputSource(it)) } } ?: StringTable()
            sheets.forEachIndexed { idx, sheet ->
                zip.getInputStream(sheet).use { parseSheet(InputSource(it), strings) { row -> onRow(idx, row) } }
            }
        }
    }

    /** Der XML-Leser schliesst seinen Datenstrom am Ende - das Archiv muss aber offen bleiben. */
    private class KeepOpen(input: InputStream) : java.io.FilterInputStream(input) {
        override fun close() {}
    }

    /**
     * Gesammelte Texte platzsparend: ein Zeichenpuffer und die Anfangsstellen - statt hunderttausender
     * einzelner Strings (grosse Tabellen legen jeden Zellwert als Text ab).
     */
    private class StringTable {
        private val text = StringBuilder()
        private var starts = IntArray(1024)
        var size = 0
            private set

        fun begin() {
            if (size + 2 > starts.size) starts = starts.copyOf(starts.size * 2)
            starts[size] = text.length
        }
        fun append(ch: CharArray, start: Int, length: Int) {
            if (text.length + length > MAX_SHARED_CHARS) throw IOException("Datei zu gross")
            text.append(ch, start, length)
        }
        fun end() { size++; starts[size] = text.length }
        fun get(i: Int): String = if (i < 0 || i >= size) "" else text.substring(starts[i], starts[i + 1])
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_ENTRY_BYTES) throw IOException("Datei zu gross")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray, handler: DefaultHandler) = parse(InputSource(ByteArrayInputStream(bytes)), handler)

    private fun parse(source: InputSource, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance()
        // Keine Dokumenttyp-Angaben und keine fremden Bezuege aufloesen (nicht jeder Parser kennt die Schalter).
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        factory.newSAXParser().parse(source, handler)
    }

    /** Elementname ohne Vorsilbe - je nach Parser steht er in qName oder localName. */
    private fun tag(localName: String?, qName: String?): String =
        (if (qName.isNullOrEmpty()) localName.orEmpty() else qName).substringAfterLast(':')

    private fun parseShared(source: InputSource): StringTable {
        val out = StringTable()
        parse(source, object : DefaultHandler() {
            var inText = false
            var skip = 0            // Lautschrift-Angaben (rPh) gehoeren nicht zum Text
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (tag(localName, qName)) {
                    "si" -> out.begin()
                    "rPh" -> skip++
                    "t" -> inText = skip == 0
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (tag(localName, qName)) {
                    "si" -> out.end()
                    "rPh" -> skip--
                    "t" -> inText = false
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inText) out.append(ch, start, length) }
        })
        return out
    }

    /** Spalte aus einem Zellbezug wie "C7" oder "AB12" (A = 0). */
    private fun column(ref: String?): Int? {
        if (ref.isNullOrEmpty()) return null
        var col = 0
        var seen = false
        for (c in ref) {
            if (c in 'A'..'Z') { col = col * 26 + (c - 'A' + 1); seen = true } else if (c in 'a'..'z') { col = col * 26 + (c - 'a' + 1); seen = true } else break
        }
        return if (seen) col - 1 else null
    }

    private fun parseSheet(source: InputSource, strings: StringTable, onRow: (List<String>) -> Unit) {
        parse(source, object : DefaultHandler() {
            var row: ArrayList<String>? = null
            var col = 0
            var type = ""
            val value = StringBuilder()
            var inValue = false
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (tag(localName, qName)) {
                    "row" -> row = ArrayList()
                    "c" -> {
                        col = column(attributes?.getValue("r")) ?: (row?.size ?: 0)
                        type = attributes?.getValue("t") ?: ""
                        value.setLength(0)
                    }
                    "v", "t" -> inValue = true
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (tag(localName, qName)) {
                    "v", "t" -> inValue = false
                    "c" -> {
                        val r = row ?: return
                        if (col < 0 || col >= MAX_COLUMNS) return
                        val raw = value.toString()
                        val text = if (type == "s") strings.get(raw.trim().toIntOrNull() ?: -1) else raw
                        while (r.size < col) r.add("")
                        if (r.size == col) r.add(text) else r[col] = text
                    }
                    "row" -> { row?.let { onRow(it) }; row = null }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inValue) value.append(ch, start, length) }
        })
    }
}
