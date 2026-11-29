package de.glucobridge.data.repository

import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.Food
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class XlsxReaderTest {
    private fun xlsx(sheet: String, shared: String?): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            // Blatt bewusst VOR den Texten: die Reihenfolge im Archiv darf keine Rolle spielen.
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml")); zip.write(sheet.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/worksheets/_rels/sheet1.xml.rels")); zip.write("<Relationships/>".toByteArray()); zip.closeEntry()
            if (shared != null) {
                zip.putNextEntry(ZipEntry("xl/sharedStrings.xml")); zip.write(shared.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun reads_shared_strings_numbers_and_gaps() {
        val shared = """<?xml version="1.0" encoding="UTF-8"?><sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<si><t>Datum</t></si><si><t>Müsli &amp; Obst</t></si><si><r><t>zwei</t></r><r><t xml:space="preserve"> Teile</t></r></si></sst>"""
        val sheet = """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""" +
            """<row r="1"><c r="A1" t="s"><v>0</v></c></row>""" +
            """<row r="2"><c r="A2" t="s"><v>1</v></c><c r="C2"><v>11.0</v></c><c r="E2" t="inlineStr"><is><t>direkt</t></is></c></row>""" +
            """<row r="3"><c r="B3" t="s"><v>2</v></c></row></sheetData></worksheet>"""
        val rows = XlsxReader.firstSheet(ByteArrayInputStream(xlsx(sheet, shared)))
        assertEquals(listOf("Datum"), rows[0])
        assertEquals(listOf("Müsli & Obst", "", "11.0", "", "direkt"), rows[1])
        assertEquals(listOf("", "zwei Teile"), rows[2])
    }

    @Test fun streams_rows_without_holding_the_sheet() {
        val shared = "<sst><si><t>Code</t></si><si><t>Name</t></si><si><t>Banane roh</t></si></sst>"
        val sheet = "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>F503100</t></is></c><c r=\"B2\" t=\"s\"><v>2</v></c><c r=\"C2\"><v>20</v></c></row></sheetData></worksheet>"
        val bytes = xlsx(sheet, shared)
        var opened = 0
        val rows = ArrayList<List<String>>()
        XlsxReader.streamFirstSheet({ opened++; ByteArrayInputStream(bytes) }) { rows.add(it) }
        assertEquals(2, opened)
        assertEquals(listOf(listOf("Code", "Name"), listOf("F503100", "Banane roh", "20")), rows)
    }

    @Test fun bls_dataset_as_zip_or_as_xlsx() {
        val shared = "<sst><si><t>BLS Code</t></si><si><t>Lebensmittelbezeichnung</t></si><si><t>Food name</t></si>" +
            "<si><t>Kohlenhydrate, verfügbar [g/100g]</t></si><si><t>Banane roh</t></si><si><t>Banana raw</t></si></sst>"
        val sheet = "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"C1\" t=\"s\"><v>2</v></c><c r=\"D1\" t=\"s\"><v>3</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>F503100</t></is></c><c r=\"B2\" t=\"s\"><v>4</v></c><c r=\"C2\" t=\"s\"><v>5</v></c><c r=\"D2\"><v>20.03</v></c></row></sheetData></worksheet>"
        val main = xlsx(sheet, shared)
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "blsfile-test-" + System.nanoTime()).apply { mkdirs() }
        try {
            // 1) die Excel-Datei selbst
            val plain = java.io.File(dir, "plain.xlsx").apply { writeBytes(main) }
            assertEquals("Banane roh", BlsFile.parse(plain, dir).foods.single().name)
            // 2) das ZIP des Datensatzes: Hauptdatei neben einer Begleitdatei und einem PDF
            val outer = ByteArrayOutputStream()
            ZipOutputStream(outer).use { zip ->
                zip.putNextEntry(ZipEntry("BLS_4_0_Components_DE_EN.xlsx")); zip.write(xlsx("<worksheet><sheetData/></worksheet>", null)); zip.closeEntry()
                zip.putNextEntry(ZipEntry("BLS_4_0_Daten_2025_DE.xlsx")); zip.write(main); zip.closeEntry()
                zip.putNextEntry(ZipEntry("BLS_4_0_Dokumentation_DE.pdf")); zip.write(ByteArray(10)); zip.closeEntry()
            }
            val packed = java.io.File(dir, "BLS_4_0_2025_DE.zip").apply { writeBytes(outer.toByteArray()) }
            val food = BlsFile.parse(packed, dir).foods.single()
            assertEquals(20.03, food.carbsPer100g, 1e-9)
            assertFalse(java.io.File(dir, "bls_main.xlsx").exists())          // Zwischendatei ist wieder weg
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test fun bls_link_is_taken_only_from_the_expected_place() {
        val page = "<a href=\"https://blsdb.de/search?token=AAAA-BBBB\">Suche</a> <a href=\"https://example.org/assets/uploads/x.zip?token=1\">x</a> " +
            "<a href=\"https://blsdb.de/assets/uploads/BLS_4_0_2025_DE.zip?token=NHPV-IKQE-N784\">Download</a>"
        assertEquals("https://blsdb.de/assets/uploads/BLS_4_0_2025_DE.zip?token=NHPV-IKQE-N784", BlsFile.findLink(page))
        assertEquals("https://blsdb.de/assets/uploads/BLS_4_0_2025_DE.zip?token=A1", BlsFile.findLink("href='/assets/uploads/BLS_4_0_2025_DE.zip?token=A1'"))
        assertEquals(null, BlsFile.findLink("<a href=\"https://example.org/assets/uploads/x.zip?token=1\">x</a>"))
    }

    /** So steht der Verweis wirklich auf der Seite: Schraegstriche, Unterstriche und Punkt als Zeichenangaben. */
    @Test fun bls_link_written_with_character_references_is_found() {
        val page = "<a href=\"&#47;search?token=AAAA-BBBB\" class=\"list&#45;group&#45;item\" > Suche </a> " +
            "<a href=\"&#47;download?token=AAAA-BBBB\" >Download BLS-Daten</a> <br /> " +
            "<a href=\"&#47;assets&#47;uploads&#47;BLS&#95;4&#95;0&#95;2025&#95;DE&#46;zip?token=AAAA-BBBB-C123\" >Download BLS-Daten</a>"
        assertEquals("https://blsdb.de/assets/uploads/BLS_4_0_2025_DE.zip?token=AAAA-BBBB-C123", BlsFile.findLink(page))
        assertEquals("https://blsdb.de/assets/uploads/x.zip?token=A1", BlsFile.findLink("&#x2F;assets&#x2f;uploads&#47;x.zip?token=A1"))
        assertEquals(null, BlsFile.findLink("https:&#47;&#47;example.org&#47;assets&#47;uploads&#47;x.zip?token=1"))
    }

    /** Aufbau der echten Tabelle: 418 Spalten, je Naehrstoff Wert + Datenherkunft + Referenz; Zahlen mit Punkt. */
    @Test fun bls_real_layout_is_read() {
        val heads = mutableListOf("BLS Code", "Lebensmittelbezeichnung", "Food name")
        listOf("ENERCJ Energie (Kilojoule) [kJ/100g]", "ENERCC Energie (Kilokalorien) [kcal/100g]", "WATER Wasser [g/100g]",
            "PROT625 Protein (Nx6,25) [g/100g]", "FAT Fett [g/100g]", "CHO Kohlenhydrate, verfügbar [g/100g]", "FIBT Ballaststoffe, gesamt [g/100g]")
            .forEach { heads += it; heads += it.substringBefore(' ') + " Datenherkunft"; heads += it.substringBefore(' ') + " Referenz" }
        while (heads.size < 418) heads += "X${heads.size} Fettsäure [g/100g]"
        fun col(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { sb.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }; return sb.toString() }
        val shared = ArrayList<String>()
        fun s(c: Int, r: Int, text: String): String { shared += text; return "<c r=\"${col(c)}$r\" t=\"s\"><v>${shared.size - 1}</v></c>" }
        fun n(c: Int, r: Int, v: String) = "<c r=\"${col(c)}$r\"><v>$v</v></c>"
        val sb = StringBuilder("<worksheet><sheetData><row r=\"1\" spans=\"1:418\">")
        heads.forEachIndexed { c, h -> sb.append(s(c, 1, h)) }
        sb.append("</row><row r=\"2\" spans=\"1:418\">")
        sb.append(s(0, 2, "C131000")).append(s(1, 2, "Hafer ganzes Korn, roh")).append(s(2, 2, "Oat whole grain, raw"))
        val values = listOf("1443", "343", "11.45", "11.375", "7.09", "55.7", "9.7")
        values.forEachIndexed { k, v -> val c = 3 + 3 * k; sb.append(n(c, 2, v)).append(s(c + 1, 2, "Literatur")).append(s(c + 2, 2, "Quelle; 2009; 49; 3")) }
        for (c in 24 until 417) sb.append(n(c, 2, "0.5"))
        sb.append("</row></sheetData></worksheet>")
        val sst = "<sst>" + shared.joinToString("") { "<si><t>" + it.replace("&", "&amp;").replace("<", "&lt;") + "</t></si>" } + "</sst>"
        val dir = File(System.getProperty("java.io.tmpdir"), "gb_bls_real_" + System.nanoTime()).apply { mkdirs() }
        try {
            val file = File(dir, "BLS_4_0_Daten_2025_DE.xlsx").apply { writeBytes(xlsx(sb.toString(), sst)) }
            val parsed = BlsFile.parse(file, dir)
            val food = parsed.foods.single()
            assertEquals("C131000", food.code)
            assertEquals("Hafer ganzes Korn, roh", food.name)
            assertEquals(55.7, food.carbsPer100g, 1e-9)
            assertEquals(7.09, food.fatPer100g!!, 1e-9)
            assertEquals(11.375, food.proteinPer100g!!, 1e-9)
            assertEquals(343.0, food.kcalPer100g!!, 1e-9)
            assertTrue(parsed.info.contains("Spalte S"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun recognises_zip() {
        assertTrue(XlsxReader.isZip(xlsx("<worksheet/>", null)))
        assertFalse(XlsxReader.isZip("Glukose".toByteArray()))
    }

    @Test fun prefers_numerically_lowest_worksheet_over_lexicographic() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet10.xml"))
            zip.write("""<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Zehntes</t></is></c></row></sheetData></worksheet>""".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet2.xml"))
            zip.write("""<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Zweites</t></is></c></row></sheetData></worksheet>""".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        assertEquals(listOf(listOf("Zweites")), XlsxReader.firstSheet(ByteArrayInputStream(bytes)))
        val streamed = ArrayList<List<String>>()
        XlsxReader.streamFirstSheet({ ByteArrayInputStream(bytes) }) { streamed.add(it) }
        assertEquals(listOf(listOf("Zweites")), streamed)
    }

    @Test fun bls_store_saves_indexes_searches_and_clears() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "gb_blsstore_" + System.nanoTime()).apply { mkdirs() }
        try {
            val store = BlsStore(dir)
            val entries = listOf(
                BlsFood("F1", "Apfel roh", 11.4, fiberPer100g = 2.0, sugarPer100g = 10.3),
                BlsFood("R1", "Reis poliert, gekocht", 26.0)
            )
            store.save(entries)
            val reopened = BlsStore(dir)
            assertEquals(2, reopened.foods().size)
            assertEquals(2, reopened.index().entries.size)
            assertEquals("F1", reopened.search("Äpfel").single().code)
            reopened.clear()
            assertTrue(reopened.foods().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun photo_alias_store_persists_aliases() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "gb_aliasstore_" + System.nanoTime()).apply { mkdirs() }
        try {
            PhotoAliasStore(dir).remember("Nudeln", Food("id-42", "Vollkornspaghetti", 65.0))
            val hit = PhotoAliasStore(dir).lookup("nudeln")!!
            assertEquals("id-42", hit.foodId)
            assertEquals("Vollkornspaghetti", hit.name)
            assertNull(PhotoAliasStore(dir).lookup("unbekannt"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun streams_multiple_sheets_and_parses_swiss_xlsx() {
        assertEquals(
            "https://naehrwertdaten.ch/wp-content/uploads/2026/07/Schweizer_Nahrwertdatenbank.xlsx",
            SwissFile.findLink("""<a href="/wp-content/uploads/2026/07/Schweizer_Nahrwertdatenbank.xlsx">Download</a>""")
        )
        val shared = "<sst>" +
            "<si><t>ID</t></si><si><t>Name</t></si><si><t>Synonyme</t></si>" +
            "<si><t>Kohlenhydrate, verfügbar (g)</t></si><si><t>Agavensirup</t></si>" +
            "<si><t>Agavendicksaft</t></si><si><t>Zweifel Chips</t></si></sst>"
        val sheet1 = "<worksheet><sheetData>" +
            "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"C1\" t=\"s\"><v>2</v></c><c r=\"D1\" t=\"s\"><v>3</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>10536</t></is></c><c r=\"B2\" t=\"s\"><v>4</v></c><c r=\"C2\" t=\"s\"><v>5</v></c><c r=\"D2\"><v>75</v></c></row>" +
            "</sheetData></worksheet>"
        val sheet2 = "<worksheet><sheetData>" +
            "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"D1\" t=\"s\"><v>3</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>538</t></is></c><c r=\"B2\" t=\"s\"><v>6</v></c><c r=\"D2\"><v>52</v></c></row>" +
            "</sheetData></worksheet>"
        val dir = File(System.getProperty("java.io.tmpdir"), "gb_swiss_" + System.nanoTime()).apply { mkdirs() }
        try {
            val file = File(dir, "swiss.xlsx")
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml")); zip.write(sheet1.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet2.xml")); zip.write(sheet2.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                zip.putNextEntry(ZipEntry("xl/sharedStrings.xml")); zip.write(shared.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            val parsed = SwissFile.parse(file)
            assertEquals(listOf("CH10536", "CH538"), parsed.foods.map { it.code })
            assertTrue(parsed.foods.all { it.origin == de.glucobridge.domain.FoodSource.SWISS })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun bls_store_combines_bls_and_swiss_deduped() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "gb_comb_" + System.nanoTime()).apply { mkdirs() }
        try {
            val store = BlsStore(dir)
            store.save(listOf(BlsFood("F1", "Apfel roh", 11.4)))
            store.saveSwiss(
                listOf(
                    BlsFood("CH1", "Apfel, roh", 11.4, synonyms = "Tafelapfel"),
                    BlsFood("CH2", "Birne roh", 12.4)
                )
            )
            val reopened = BlsStore(dir)
            assertEquals(1, reopened.blsCount())
            assertEquals(2, reopened.swissCount())
            assertEquals(2, reopened.foods().size)
            assertEquals("Apfel roh", reopened.search("Tafelapfel").single().name)
            reopened.clearSwiss()
            assertEquals(1, reopened.foods().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun journal_repository_deduplicates_foods_and_remaps_meals_and_templates() = runBlocking {
        val f1 = Food("f1", "Apfel, roh", 11.4, source = de.glucobridge.domain.FoodSource.OWN, uses = 1)
        val f2 = Food("f2", "Apfel roh", 11.4, source = de.glucobridge.domain.FoodSource.BLS, favorite = true, uses = 2)
        val item = de.glucobridge.domain.MealItem("Apfel, roh", 150.0, 11.4, "f1")
        val j = de.glucobridge.domain.Journal(
            foods = listOf(f1, f2),
            meals = listOf(de.glucobridge.domain.Meal("m1", 1000L, listOf(item))),
            templates = listOf(de.glucobridge.domain.MealTemplate("t1", "Apfel", listOf(item)))
        )
        val repo = JournalRepository(de.glucobridge.domain.MemoryJournalStore(j))
        val removed = repo.deduplicateFoods()
        assertEquals(1, removed)
        val updated = repo.journal.value!!
        assertEquals(1, updated.foods.size)
        assertEquals("f2", updated.meals.single().items.single().foodId)
        assertEquals("f2", updated.templates.single().items.single().foodId)
    }
}
