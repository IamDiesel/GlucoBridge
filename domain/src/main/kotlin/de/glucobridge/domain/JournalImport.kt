package de.glucobridge.domain

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max

/*
 * TAGEBUCH: Uebernahme aus anderen Apps, Marken fuers Glukose-Diagramm, Export. Reine Logik - das Oeffnen
 * der Dateien (xlsx, csv) liegt ausserhalb; hier kommen Zellen bzw. Textzeilen an.
 *
 * Grundsatz der Uebernahme: nichts raten. Was nicht eindeutig lesbar ist, wird dem Nutzer gezeigt und
 * nicht eingetragen. Ein zweites Einlesen derselben Datei aendert nichts (feste Kennungen je Eintrag).
 */

/** Gelesener Inhalt einer Fremddatei - noch nichts gespeichert. */
data class ImportBatch(
    val source: String,
    val meals: List<Meal>,
    val doses: List<InsulinDose>,
    /** Angaben, die nicht eindeutig lesbar waren. */
    val unclear: List<String> = emptyList(),
    /**
     * Glukoseverlauf aus der Datei (zeitlich sortiert) - wird NICHT in den Glukose-Verlauf der App uebernommen,
     * sondern nur benutzt, um zu den Mahlzeiten den Verlauf danach festzuhalten (Episoden).
     */
    val glucoseTimes: LongArray = LongArray(0),
    val glucoseValues: IntArray = IntArray(0),
    /** Freie Notizen aus der Datei (LibreView: Notizen ohne Mengenangabe). */
    val notes: List<JournalNote> = emptyList()
)

/** Ergebnis des Zusammenfuehrens. [journal] ist der neue Bestand; "updated" = vorhandener Eintrag ergaenzt. */
data class ImportResult(
    val journal: Journal,
    val mealsAdded: Int,
    val mealsUpdated: Int,
    val mealsKnown: Int,
    val dosesAdded: Int,
    val dosesUpdated: Int,
    val dosesKnown: Int,
    val from: Long?,
    val to: Long?,
    /** Widersprueche zwischen den Quellen, die der Nutzer pruefen sollte. */
    val conflicts: List<String> = emptyList(),
    /** Mahlzeiten, zu denen der Glukoseverlauf neu festgehalten wurde. */
    val episodesAdded: Int = 0,
    val notesAdded: Int = 0
) {
    val changes: Int get() = mealsAdded + mealsUpdated + dosesAdded + dosesUpdated + episodesAdded + notesAdded
}

object JournalImport {
    /** Kennungen uebernommener Eintraege beginnen mit der Quelle - daran sind sie wiederzuerkennen. */
    const val SNAQ = "snaq-"
    const val LIBREVIEW = "lv-"

    /** Derselbe Eintrag in zwei Quellen: so weit duerfen die Zeiten auseinanderliegen. */
    const val TWIN_NEAR_MS = 20L * 60_000L
    const val TWIN_FAR_MS = 45L * 60_000L
    /** Eine uebernommene Bolusgabe gehoert zu einer Mahlzeit, wenn sie hoechstens so weit entfernt liegt. */
    const val LINK_MS = 45L * 60_000L
    private const val MAX_UNITS = 60.0
    private const val MAX_CARBS = 500.0
    private const val SHORT_NOTE = 40

    fun isImported(id: String): Boolean = id.startsWith(SNAQ) || id.startsWith(LIBREVIEW)

    private fun sourceOf(id: String): String = when {
        id.startsWith(SNAQ) -> SNAQ
        id.startsWith(LIBREVIEW) -> LIBREVIEW
        else -> ""
    }

    private fun millis(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId): Long? =
        runCatching { LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli() }.getOrNull()

    private fun dec(s: String?): Double? = s?.trim()?.replace(',', '.')?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()

    private fun short(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()

    // ---------------------------------------------------------------- Snaq-Bericht (Tabelle)

    private val SNAQ_DATE = Regex("""^\s*(\d{1,2})\.(\d{1,2})\.(\d{4}|\d{2}),?\s+(\d{1,2}):(\d{2})\s*$""")
    private val NOTE = Regex("""^\s*(\d{1,2}):(\d{2})\s*[-–]\s*(.+?)\s*$""")
    private val UNITS = Regex("""^(\d{1,2}(?:[.,]\d)?)(?:IE|I\.E\.|E|U)$""", RegexOption.IGNORE_CASE)

    /**
     * Snaq-Bericht: [rows] sind die Zeilen des Tabellenblatts, jede Zeile die Zellen als Text. Eine Zeile
     * mit Datum beginnt eine Mahlzeit, die Zeilen darunter (ohne Datum) sind ihre Positionen. Bekannt sind
     * je Position nur die Kohlenhydrate, kein Gewicht. Notizen der Form "09:36 - 6IE" werden zu einer
     * Bolusgabe; alles andere bleibt als Notiz an der Mahlzeit und wird als unklar gemeldet.
     */
    fun snaq(rows: List<List<String>>, zone: ZoneId = ZoneId.systemDefault()): ImportBatch {
        // Spalten ueber die Kopfzeile finden; ohne Kopfzeile gilt der bekannte Aufbau des Berichts.
        var cDate = 0; var cName = 2; var cBrand = 3; var cCarbs = 4; var cFat = 6; var cProtein = 7; var cKcal = 8; var cNote = 16
        val header = rows.indexOfFirst { r -> r.any { it.trim().equals("Datum", true) || it.trim().equals("Date", true) } }
        if (header >= 0) {
            fun find(vararg starts: String): Int? = rows[header].indexOfFirst { cell ->
                starts.any { cell.trim().startsWith(it, ignoreCase = true) }
            }.takeIf { it >= 0 }
            cDate = find("Datum", "Date") ?: cDate
            cName = find("Name") ?: cName
            cBrand = find("Marke", "Brand") ?: cBrand
            cCarbs = find("Kohlenhydrate", "Carb") ?: cCarbs
            cFat = find("Fett", "Fat") ?: cFat
            cProtein = find("Protein", "Eiwei") ?: cProtein
            cKcal = find("Kalorien", "Calorie", "Energie") ?: cKcal
            cNote = find("Notiz", "Note") ?: cNote
        }
        fun List<String>.cell(i: Int): String = getOrNull(i) ?: ""

        val meals = ArrayList<Meal>()
        val doses = ArrayList<InsulinDose>()
        val unclear = ArrayList<String>()

        var time = 0L
        var name = ""
        var total: Double? = null
        var fat: Double? = null
        var protein: Double? = null
        var kcal: Double? = null
        var notes = ""
        var label = ""
        var items = ArrayList<MealItem>()
        var open = false

        fun flush() {
            if (!open) return
            open = false
            val t = total
            if (items.isEmpty()) {
                if (t == null || t < 0.0 || t > MAX_CARBS) { unclear += "$label $name: keine Kohlenhydrate lesbar"; return }
                items.add(MealItem.namedCarbs(name.ifBlank { "Mahlzeit" }, t))
            }
            val id = SNAQ + "m-" + (time / 60_000L) + "-" + Integer.toHexString(name.hashCode())
            val keptNotes = ArrayList<String>()
            var linked = false
            for (part in notes.split('\n').map { it.trim() }.filter { it.isNotEmpty() }) {
                val m = NOTE.matchEntire(part)
                val units = m?.let { UNITS.matchEntire(it.groupValues[3].replace(" ", "")) }?.let { dec(it.groupValues[1]) }
                val doseTime = if (m != null) nearSameDay(time, m.groupValues[1].toInt(), m.groupValues[2].toInt(), zone) else null
                if (units != null && units > 0.0 && units <= MAX_UNITS && doseTime != null) {
                    doses.add(
                        InsulinDose(
                            SNAQ + "d-" + (doseTime / 60_000L) + "-" + short(units), doseTime, units, InsulinKind.BOLUS,
                            mealId = if (linked) "" else id
                        )
                    )
                    linked = true
                } else {
                    keptNotes.add(part)
                    unclear += "$label: Notiz „$part“ nicht als Insulin gelesen"
                }
            }
            meals.add(Meal(id, time, items, name, note = keptNotes.joinToString("; "), fat = fat, protein = protein, kcal = kcal))
        }

        for (i in (header + 1).coerceAtLeast(0) until rows.size) {
            val row = rows[i]
            val first = row.cell(cDate)
            val m = SNAQ_DATE.matchEntire(first)
            if (m != null) {
                flush()
                val (d, mo, y, h, mi) = m.destructured
                val year = y.toInt().let { if (it < 100) 2000 + it else it }
                val t = millis(year, mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), zone)
                if (t == null) { unclear += "Zeile ${i + 1}: Datum „$first“ nicht lesbar"; continue }
                time = t
                name = row.cell(cName).trim()
                total = dec(row.cell(cCarbs))
                fat = dec(row.cell(cFat))
                protein = dec(row.cell(cProtein))
                kcal = dec(row.cell(cKcal))
                notes = row.cell(cNote)
                label = first.trim()
                items = ArrayList()
                open = true
            } else if (open && first.isBlank()) {
                val itemName = row.cell(cName).trim()
                val carbs = dec(row.cell(cCarbs))
                if (itemName.isEmpty() || carbs == null || carbs < 0.0 || carbs > MAX_CARBS) continue
                val brand = row.cell(cBrand).trim()
                items.add(MealItem.namedCarbs(if (brand.isEmpty()) itemName else "$itemName ($brand)", carbs))
            }
        }
        flush()
        return ImportBatch("Snaq", meals.distinctBy { it.id }.sortedBy { it.time }, doses.distinctBy { it.id }.sortedBy { it.time }, unclear)
    }

    /** Uhrzeit [h]:[mi] am Tag von [ref] - oder am Tag davor/danach, falls das naeher an [ref] liegt (Mitternacht). */
    private fun nearSameDay(ref: Long, h: Int, mi: Int, zone: ZoneId): Long? {
        if (h !in 0..23 || mi !in 0..59) return null
        val day = Instant.ofEpochMilli(ref).atZone(zone).toLocalDate()
        return (-1L..1L).mapNotNull { off ->
            runCatching { day.plusDays(off).atTime(h, mi).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        }.minByOrNull { abs(it - ref) }
    }

    // ---------------------------------------------------------------- LibreView-Export (CSV)

    private val LV_TIME = Regex("""^\s*(\d{1,2})-(\d{1,2})-(\d{4})\s+(\d{1,2}):(\d{2})\s*([AaPp][Mm])?\s*$""")

    private fun lvTime(s: String, zone: ZoneId): Long? {
        val m = LV_TIME.matchEntire(s) ?: return null
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].toInt()
        val y = m.groupValues[3].toInt()
        var h = m.groupValues[4].toInt()
        val mi = m.groupValues[5].toInt()
        val ampm = m.groupValues[6].lowercase()
        // Mit AM/PM ist es die US-Schreibweise (Monat zuerst), sonst Tag zuerst.
        val day: Int
        val month: Int
        if (ampm.isEmpty()) { day = a; month = b } else {
            month = a; day = b
            if (h == 12) h = 0
            if (ampm == "pm") h += 12
        }
        return millis(y, month, day, h, mi, zone)
    }

    /** Eine CSV-Zeile in Felder zerlegen (Komma als Trenner, Anfuehrungszeichen um Texte moeglich). */
    internal fun csvFields(line: String): List<String> {
        if (!line.contains('"')) return line.split(',')
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out.add(cur.toString()); cur.setLength(0) }
                else -> cur.append(c)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    /**
     * LibreView-Export: uebernommen werden nur die selbst eingetragenen Zeilen - Insulin (Aufzeichnungstyp 4:
     * schnellwirkend = Bolus, Depot = Basal) und Kohlenhydrate (Typ 5). Der Glukoseverlauf (Typ 0) wird nur
     * mitgelesen, um zu den Mahlzeiten den Verlauf danach festzuhalten; in den Glukose-Verlauf der App kommt
     * er nicht. Freie Notizen (Typ 6 und Nahrungs-Eintraege ohne Menge) werden als Notizen uebernommen.
     * Die erste Zeile der Datei (mit dem Namen) wird gar nicht ausgewertet.
     * Spalten nach festem Aufbau des Exports: 2 Zeit, 3 Typ, 4 Glukose, 7 schnelles Insulin, 9 KH in Gramm,
     * 12 Depotinsulin, 13 Notiz.
     */
    fun libreView(lines: Sequence<String>, zone: ZoneId = ZoneId.systemDefault()): ImportBatch {
        val meals = ArrayList<Meal>()
        val doses = ArrayList<InsulinDose>()
        val unclear = ArrayList<String>()
        val glucose = ArrayList<Pair<Long, Int>>()
        val notes = ArrayList<JournalNote>()
        fun addNote(t: Long, text: String) {
            notes.add(JournalNote(LIBREVIEW + "n-" + (t / 60_000L) + "-" + Integer.toHexString(text.hashCode()), t, text))
        }
        for (line in lines) {
            if (line.length < 16) continue
            val f = csvFields(line)
            if (f.size < 5) continue
            val type = f[3].trim()
            if (type == "0") {
                val v = f[4].trim().toIntOrNull()
                if (v != null && v in 20..600) lvTime(f[2], zone)?.let { glucose.add(it to v) }
                continue
            }
            if (type == "6") {
                val text = f.getOrNull(13)?.trim().orEmpty()
                if (text.isNotEmpty()) lvTime(f[2], zone)?.let { addNote(it, text) }
                continue
            }
            if (f.size < 10) continue
            if (type != "4" && type != "5") continue
            val t = lvTime(f[2], zone)
            if (t == null) { unclear += "Zeit „${f[2]}“ nicht lesbar"; continue }
            val minute = t / 60_000L
            val note = f.getOrNull(13)?.trim().orEmpty()
            if (type == "4") {
                val rapid = dec(f.getOrNull(7))
                val depot = dec(f.getOrNull(12))
                if (rapid != null && rapid > 0.0 && rapid <= MAX_UNITS) {
                    doses.add(InsulinDose(LIBREVIEW + "b-" + minute + "-" + short(rapid), t, rapid, InsulinKind.BOLUS, note = note))
                }
                if (depot != null && depot > 0.0 && depot <= MAX_UNITS) {
                    doses.add(InsulinDose(LIBREVIEW + "l-" + minute + "-" + short(depot), t, depot, InsulinKind.BASAL, note = note))
                }
            } else {
                val carbs = dec(f.getOrNull(9))
                if (carbs == null || carbs <= 0.0 || carbs > MAX_CARBS) {
                    if (note.isNotEmpty()) addNote(t, note)                         // Eintrag ohne Menge: als Notiz
                    continue
                }
                meals.add(
                    Meal(
                        LIBREVIEW + "m-" + minute + "-" + short(carbs), t, listOf(MealItem.plainCarbs(carbs)),
                        name = if (note.length <= SHORT_NOTE) note else "", note = if (note.length > SHORT_NOTE) note else ""
                    )
                )
            }
        }
        val series = glucose.sortedBy { it.first }.distinctBy { it.first }
        return ImportBatch(
            "LibreView", meals.distinctBy { it.id }.sortedBy { it.time }, doses.distinctBy { it.id }.sortedBy { it.time }, unclear,
            LongArray(series.size) { series[it].first }, IntArray(series.size) { series[it].second },
            notes.distinctBy { it.id }.sortedBy { it.time }
        )
    }

    // ---------------------------------------------------------------- Zusammenfuehren

    /** Dieselbe Mahlzeit in zwei Quellen: fast gleiche Zeit - oder aehnliche Zeit und aehnliche Menge. */
    private fun sameMeal(a: Meal, b: Meal): Boolean {
        val dt = abs(a.time - b.time)
        if (dt <= TWIN_NEAR_MS) return true
        if (dt > TWIN_FAR_MS) return false
        return abs(a.carbs - b.carbs) <= max(10.0, 0.2 * max(a.carbs, b.carbs))
    }

    private fun sameUnits(a: InsulinDose, b: InsulinDose): Boolean = abs(a.units - b.units) < 0.05

    /**
     * Dieselbe Gabe in zwei Quellen: gleiche Menge und aehnliche Zeit - oder fast gleiche Zeit; dann gilt sie
     * auch bei abweichender Menge als eine Gabe (zweimal notiert), und der Widerspruch wird gemeldet.
     */
    private fun sameDose(a: InsulinDose, b: InsulinDose): Boolean {
        if (a.kind != b.kind) return false
        val dt = abs(a.time - b.time)
        return dt <= TWIN_NEAR_MS || (dt <= TWIN_FAR_MS && sameUnits(a, b))
    }

    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yy HH:mm")

    private fun joinNotes(a: String, b: String): String = when {
        a.isBlank() -> b
        b.isBlank() || a.contains(b) -> a
        else -> "$a; $b"
    }

    /**
     * [batch] in den Bestand einarbeiten. Regeln:
     *  - Schon uebernommene Eintraege (gleiche Kennung) bleiben, wie sie sind - auch wenn sie inzwischen
     *    bearbeitet wurden.
     *  - Steht derselbe Eintrag schon aus einer anderen Quelle da (oder von Hand), kommt er nicht doppelt.
     *    Ausnahme: der genauere ersetzt den groeberen - eine Snaq-Mahlzeit (mit Positionen) eine
     *    LibreView-Mahlzeit (nur KH), eine LibreView-Gabe (eigene Uhrzeit) eine aus einer Snaq-Notiz.
     *  - Uebernommene Bolusgaben ohne Mahlzeit werden der zeitlich naechsten Mahlzeit ohne Gabe zugeordnet.
     */
    fun merge(journal: Journal, batch: ImportBatch, zone: ZoneId = ZoneId.systemDefault()): ImportResult {
        val conflicts = ArrayList<String>()
        fun stamp(ms: Long): String = STAMP.format(Instant.ofEpochMilli(ms).atZone(zone))
        val meals = journal.meals.toMutableList()
        val doses = journal.doses.toMutableList()
        val idMap = HashMap<String, String>()          // Kennung im Stapel -> Kennung der Mahlzeit im Bestand
        var mealsAdded = 0; var mealsUpdated = 0; var mealsKnown = 0
        var dosesAdded = 0; var dosesUpdated = 0; var dosesKnown = 0

        for (m in batch.meals) {
            if (meals.any { it.id == m.id }) { mealsKnown++; continue }
            val src = sourceOf(m.id)
            val twin = meals.indexOfFirst { sourceOf(it.id) != src && sameMeal(it, m) }
            if (twin < 0) { meals.add(m); mealsAdded++; continue }
            val old = meals[twin]
            val twins = meals.filter { sourceOf(it.id) != src && sameMeal(it, m) }
            if (src == SNAQ && twins.all { sourceOf(it.id) == LIBREVIEW }) {
                // Die genauere Mahlzeit ersetzt alle groeberen Eintraege derselben Mahlzeit (in LibreView
                // steht eine Mahlzeit manchmal als zwei Teilmengen).
                var note = m.note
                for (t in twins) note = joinNotes(note, joinNotes(t.name, t.note))
                val gone = twins.map { it.id }.toHashSet()
                var kept = false
                for (i in doses.indices) if (doses[i].mealId in gone) {
                    doses[i] = doses[i].copy(mealId = if (kept) "" else m.id)
                    kept = true
                }
                meals[twin] = m.copy(note = note)
                meals.removeAll { it.id in gone }
                mealsUpdated++
            } else {
                // Umgekehrte Reihenfolge der Dateien: die genauere Mahlzeit steht schon da - nur die Notiz uebernehmen.
                if (sourceOf(old.id) == SNAQ && src == LIBREVIEW) {
                    val note = joinNotes(old.note, joinNotes(m.name, m.note))
                    if (note != old.note) meals[twin] = old.copy(note = note)
                }
                idMap[m.id] = old.id
                mealsKnown++
            }
        }

        val linked = doses.map { it.mealId }.filter { it.isNotEmpty() }.toHashSet()
        for (d0 in batch.doses) {
            if (doses.any { it.id == d0.id }) { dosesKnown++; continue }
            // Bezug zur Mahlzeit: auf den Bestand umsetzen; je Mahlzeit nur eine zugeordnete Gabe.
            val target = d0.mealId.let { idMap[it] ?: it }
            val d = d0.copy(mealId = if (target.isNotEmpty() && target !in linked && meals.any { it.id == target }) target else "")
            val src = sourceOf(d.id)
            val twin = doses.indexOfFirst { sourceOf(it.id) != src && sameDose(it, d) }
            if (twin < 0) {
                doses.add(d); dosesAdded++
                if (d.mealId.isNotEmpty()) linked.add(d.mealId)
                continue
            }
            val old = doses[twin]
            val replace = sourceOf(old.id) == SNAQ && src == LIBREVIEW
            if (!sameUnits(old, d)) {
                val kept = if (replace) d else old
                conflicts.add(
                    "${stamp(old.time)}: ${short(old.units)} IE und ${stamp(d.time)}: ${short(d.units)} IE liegen dicht beieinander – " +
                        "als eine Gabe gewertet, eingetragen sind ${short(kept.units)} IE"
                )
            }
            if (replace) {
                doses[twin] = d.copy(mealId = old.mealId, note = joinNotes(d.note, old.note))
                dosesUpdated++
            } else dosesKnown++
        }

        // Uebernommene Bolusgaben ohne Mahlzeit zuordnen - die engsten Paare zuerst.
        val mealIds = meals.map { it.id }.toHashSet()
        for (i in doses.indices) if (doses[i].mealId.isNotEmpty() && doses[i].mealId !in mealIds) doses[i] = doses[i].copy(mealId = "")
        linked.clear()
        doses.forEach { if (it.mealId.isNotEmpty()) linked.add(it.mealId) }
        val sortedMeals = meals.sortedBy { it.time }
        val mealTimes = LongArray(sortedMeals.size) { sortedMeals[it].time }
        val pairs = ArrayList<Triple<Long, Int, Meal>>()
        for (i in doses.indices) {
            val d = doses[i]
            if (d.kind != InsulinKind.BOLUS || d.mealId.isNotEmpty() || !isImported(d.id)) continue
            var k = mealTimes.binarySearch(d.time - LINK_MS).let { if (it < 0) -it - 1 else it }
            while (k > 0 && mealTimes[k - 1] >= d.time - LINK_MS) k--
            while (k < sortedMeals.size && mealTimes[k] <= d.time + LINK_MS) {
                pairs.add(Triple(abs(mealTimes[k] - d.time), i, sortedMeals[k]))
                k++
            }
        }
        pairs.sortBy { it.first }
        val done = HashSet<Int>()
        for ((_, i, m) in pairs) {
            if (i in done || m.id in linked) continue
            doses[i] = doses[i].copy(mealId = m.id)
            done.add(i); linked.add(m.id)
        }

        val times = batch.meals.map { it.time } + batch.doses.map { it.time }
        val sortedAll = meals.sortedBy { it.time }
        val haveNotes = journal.notes.map { it.id }.toHashSet()
        val newNotes = batch.notes.filter { it.id !in haveNotes }
        // Glukoseverlauf der Datei: zu jeder Mahlzeit ohne Episode den Verlauf festhalten.
        val (episodes, episodesAdded) = Episodes.fill(sortedAll, journal.episodes, batch.glucoseTimes, batch.glucoseValues)
        return ImportResult(
            journal.copy(meals = sortedAll, doses = doses.sortedBy { it.time }, episodes = episodes, notes = if (newNotes.isEmpty()) journal.notes else (journal.notes + newNotes).sortedBy { it.time }),
            mealsAdded, mealsUpdated, mealsKnown, dosesAdded, dosesUpdated, dosesKnown,
            times.minOrNull(), times.maxOrNull(), conflicts, episodesAdded, newNotes.size
        )
    }

    /** Alle uebernommenen Eintraege wieder entfernen; von Hand Eingetragenes bleibt. */
    fun removeImported(journal: Journal): Journal {
        val gone = journal.meals.filter { isImported(it.id) }.map { it.id }.toHashSet()
        return journal.copy(
            meals = journal.meals.filter { it.id !in gone },
            doses = journal.doses.filter { !isImported(it.id) }.map { if (it.mealId in gone) it.copy(mealId = "") else it },
            episodes = journal.episodes.filter { it.mealId !in gone },
            notes = journal.notes.filter { !isImported(it.id) }
        )
    }

    fun importedCount(journal: Journal): Int =
        journal.meals.count { isImported(it.id) } + journal.doses.count { isImported(it.id) } + journal.notes.count { isImported(it.id) }
}

/** Eine Marke im Glukose-Diagramm: was um [time] herum gegessen und gespritzt wurde (0 = nichts davon). */
data class ChartMark(val time: Long, val carbs: Double, val bolus: Double, val basal: Double) {
    val hasMeal: Boolean get() = carbs > 0.0
}

/** Ein Punkt der Bolus- und Basal-Kurven im Glukose-Diagramm. */
data class InsulinCurvePoint(
    val time: Long,
    val bolusIob: Double,
    val basalIob: Double,
    val basalRatePerHour: Double = 0.0
)

/** Ein Maximum auf einer Kurve (zur direkten Anzeige im Graphen). */
data class InsulinPeak(
    val time: Long,
    val value: Double,
    val kind: InsulinKind,
    val isRatePerHour: Boolean = false
)

/** Spritzzeitpunkt einer Basaldosis zur Markierung unten am Diagramm. */
data class BasalMarker(val time: Long, val units: Double)

/** Zeitreihe, Maxima und Marker fuer Bolus- und Basalkurven im Glukose-Diagramm. */
data class InsulinChartData(
    val points: List<InsulinCurvePoint>,
    val peaks: List<InsulinPeak>,
    val maxUnits: Double,
    val maxBasalRate: Double = 0.0,
    val basalMarkers: List<BasalMarker> = emptyList(),
    val basalMode: BasalChartMode = BasalChartMode.OFF
)

object JournalMarks {
    /** Eintraege, die so dicht beieinander liegen, bilden eine Marke (Mahlzeit und ihr Bolus). */
    const val JOIN_MS = 20L * 60_000L

    /** Bewegungs-Abschnitte im Zeitraum; laufende reichen bis zur letzten Meldung bzw. [now]. */
    fun spans(journal: Journal, from: Long, to: Long, now: Long): List<ChartSpan> =
        journal.activities.mapNotNull { a ->
            val end = ActivityTracker.endOf(a, now)
            if (end < from || a.start > to || end <= a.start) null else ChartSpan(a.start, end, ActivityTracker.isSleep(a))
        }

    fun between(
        journal: Journal,
        from: Long,
        to: Long,
        includeMeals: Boolean = true,
        includeBolus: Boolean = true,
        includeBasal: Boolean = true
    ): List<ChartMark> {
        class Ev(val time: Long, val carbs: Double, val bolus: Double, val basal: Double, val meal: Boolean)
        val evs = ArrayList<Ev>()
        if (includeMeals) {
            for (m in journal.meals) if (m.time in from..to) evs.add(Ev(m.time, m.carbs, 0.0, 0.0, true))
        }
        for (d in journal.doses) if (d.time in from..to) {
            if (d.kind == InsulinKind.BOLUS && includeBolus) evs.add(Ev(d.time, 0.0, d.units, 0.0, false))
            else if (d.kind == InsulinKind.BASAL && includeBasal) evs.add(Ev(d.time, 0.0, 0.0, d.units, false))
        }
        evs.sortBy { it.time }
        val out = ArrayList<ChartMark>()
        var i = 0
        while (i < evs.size) {
            val start = evs[i].time
            var carbs = 0.0; var bolus = 0.0; var basal = 0.0
            var time = start
            var mealSeen = false
            while (i < evs.size && evs[i].time - start <= JOIN_MS) {
                val e = evs[i]
                carbs += e.carbs; bolus += e.bolus; basal += e.basal
                if (e.meal && !mealSeen) { time = e.time; mealSeen = true }
                i++
            }
            out.add(ChartMark(time, carbs, bolus, basal))
        }
        return out
    }

    /**
     * Berechnet aktive Bolus- und Basal-Verlaeufe ueber [[from], [to]] abhaengig vom gewaehlten [basalMode]
     * inklusive Stuetzstellen kurz vor/an jeder Gabe sowie Peak-Positionen und Spritzmarkern.
     */
    fun insulinSeries(
        journal: Journal,
        from: Long,
        to: Long,
        includeBolus: Boolean = true,
        includeBasal: Boolean,
        stepCount: Int = 180
    ): InsulinChartData = insulinSeries(
        journal = journal,
        from = from,
        to = to,
        includeBolus = includeBolus,
        basalMode = if (includeBasal) BasalChartMode.REMAINING_DEPOT else BasalChartMode.OFF,
        stepCount = stepCount
    )

    fun insulinSeries(
        journal: Journal,
        from: Long,
        to: Long,
        includeBolus: Boolean = true,
        basalMode: BasalChartMode = BasalChartMode.ACTIVITY_RATE,
        stepCount: Int = 180
    ): InsulinChartData {
        val wantBasal = basalMode != BasalChartMode.OFF
        if ((!includeBolus && !wantBasal) || to <= from || stepCount <= 0) {
            return InsulinChartData(emptyList(), emptyList(), 0.0, 0.0, emptyList(), basalMode)
        }
        val bolusCurve = journal.therapy.bolusCurve()
        val basalCurve = journal.therapy.basalCurve()
        val span = to - from

        val sampleTimes = sortedSetOf<Long>()
        for (s in 0..stepCount) {
            sampleTimes.add(from + (span * s) / stepCount)
        }
        val inWindowBolus = ArrayList<InsulinDose>()
        val inWindowBasal = ArrayList<InsulinDose>()
        for (d in journal.doses) {
            if (d.units <= 0.0 || d.time !in from..to) continue
            when (d.kind) {
                InsulinKind.BOLUS -> if (includeBolus) {
                    inWindowBolus.add(d)
                    sampleTimes.add((d.time - 1_000L).coerceAtLeast(from))
                    sampleTimes.add(d.time)
                }
                InsulinKind.BASAL -> if (wantBasal) {
                    inWindowBasal.add(d)
                    sampleTimes.add((d.time - 1_000L).coerceAtLeast(from))
                    sampleTimes.add(d.time)
                }
            }
        }

        val bolusDoses = if (includeBolus) journal.doses.filter { it.kind == InsulinKind.BOLUS && it.units > 0.0 } else emptyList()
        val basalDoses = if (wantBasal) journal.doses.filter { it.kind == InsulinKind.BASAL && it.units > 0.0 } else emptyList()
        val computeRate = basalMode == BasalChartMode.ACTIVITY_RATE || basalMode == BasalChartMode.MARKER_ONLY
        val computeDepot = basalMode == BasalChartMode.REMAINING_DEPOT

        val points = ArrayList<InsulinCurvePoint>(sampleTimes.size)
        var maxUnits = 0.0
        var maxBasalRate = 0.0
        var maxBolusPt: InsulinCurvePoint? = null
        var maxBasalPt: InsulinCurvePoint? = null
        var maxBasalRatePt: InsulinCurvePoint? = null

        for (t in sampleTimes) {
            val b = if (includeBolus) bolusCurve.active(bolusDoses, t) else 0.0
            val l = if (computeDepot) basalCurve.active(basalDoses, t) else 0.0
            val rate = if (computeRate) basalCurve.activityPerHour(basalDoses, t) else 0.0
            val pt = InsulinCurvePoint(t, b, l, rate)
            points.add(pt)
            if (b > maxUnits) maxUnits = b
            if (l > maxUnits) maxUnits = l
            if (rate > maxBasalRate) maxBasalRate = rate
            if (includeBolus && (maxBolusPt == null || b > maxBolusPt!!.bolusIob)) maxBolusPt = pt
            if (computeDepot && (maxBasalPt == null || l > maxBasalPt!!.basalIob)) maxBasalPt = pt
            if (basalMode == BasalChartMode.ACTIVITY_RATE && (maxBasalRatePt == null || rate > maxBasalRatePt!!.basalRatePerHour)) {
                maxBasalRatePt = pt
            }
        }

        val peaks = ArrayList<InsulinPeak>()
        if (includeBolus) {
            if (inWindowBolus.isNotEmpty()) {
                for (d in inWindowBolus) {
                    peaks.add(InsulinPeak(d.time, bolusCurve.active(bolusDoses, d.time), InsulinKind.BOLUS, isRatePerHour = false))
                }
            } else if (maxBolusPt != null && maxBolusPt!!.bolusIob > 0.1) {
                peaks.add(InsulinPeak(maxBolusPt!!.time, maxBolusPt!!.bolusIob, InsulinKind.BOLUS, isRatePerHour = false))
            }
        }
        when (basalMode) {
            BasalChartMode.REMAINING_DEPOT -> {
                if (inWindowBasal.isNotEmpty()) {
                    for (d in inWindowBasal) {
                        peaks.add(InsulinPeak(d.time, basalCurve.active(basalDoses, d.time), InsulinKind.BASAL, isRatePerHour = false))
                    }
                } else if (maxBasalPt != null && maxBasalPt!!.basalIob > 0.1) {
                    peaks.add(InsulinPeak(maxBasalPt!!.time, maxBasalPt!!.basalIob, InsulinKind.BASAL, isRatePerHour = false))
                }
            }
            BasalChartMode.ACTIVITY_RATE -> {
                val rPt = maxBasalRatePt
                if (rPt != null && rPt.basalRatePerHour > 0.02) {
                    peaks.add(InsulinPeak(rPt.time, rPt.basalRatePerHour, InsulinKind.BASAL, isRatePerHour = true))
                }
            }
            BasalChartMode.MARKER_ONLY, BasalChartMode.OFF -> Unit
        }
        peaks.sortBy { it.time }
        val markers = if (wantBasal) {
            inWindowBasal.sortedBy { it.time }.map { BasalMarker(it.time, it.units) }
        } else emptyList()

        return InsulinChartData(points, peaks, maxUnits, maxBasalRate, markers, basalMode)
    }

    /** Linear interpoliertes (Bolus-IOB, Basal-IOB) zu einem Zeitpunkt [time] aus [points]. */
    fun insulinAt(points: List<InsulinCurvePoint>, time: Long): Pair<Double, Double> {
        if (points.isEmpty()) return 0.0 to 0.0
        if (time <= points.first().time) return points.first().let { it.bolusIob to it.basalIob }
        if (time >= points.last().time) return points.last().let { it.bolusIob to it.basalIob }
        var lo = 0
        var hi = points.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (points[mid].time <= time) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val span = b.time - a.time
        if (span <= 0L) return a.bolusIob to a.basalIob
        val frac = (time - a.time).toDouble() / span.toDouble()
        return (a.bolusIob + (b.bolusIob - a.bolusIob) * frac) to (a.basalIob + (b.basalIob - a.basalIob) * frac)
    }

    /** Linear interpolierte Basal-Wirkrate (IE/h) zum Zeitpunkt [time] aus [points]. */
    fun basalRateAt(points: List<InsulinCurvePoint>, time: Long): Double {
        if (points.isEmpty()) return 0.0
        if (time <= points.first().time) return points.first().basalRatePerHour
        if (time >= points.last().time) return points.last().basalRatePerHour
        var lo = 0
        var hi = points.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (points[mid].time <= time) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val span = b.time - a.time
        if (span <= 0L) return a.basalRatePerHour
        val frac = (time - a.time).toDouble() / span.toDouble()
        return a.basalRatePerHour + (b.basalRatePerHour - a.basalRatePerHour) * frac
    }
}

/** Tagebuch als CSV: eine Zeile je Mahlzeit, Gabe und Bewegung, zeitlich sortiert. Zahlen mit Punkt. */
object JournalExport {
    private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    const val HEADER = "timestamp_iso,epoch_ms,local_time,type,name,carbs_g,units,insulin,calculated_units,note,items,fat_g,protein_g,kcal"

    private fun q(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"").replace("\r", " ").replace("\n", " ") + "\"" else s

    private fun n(v: Double?): String = when {
        v == null -> ""
        v == Math.rint(v) && abs(v) < 1e9 -> v.toLong().toString()
        else -> (Math.round(v * 100.0) / 100.0).toString()
    }

    private fun itemText(i: MealItem): String =
        if (i.isPlainCarbs) "${n(i.carbs)} g KH" else if (i.carbsOnly) "${i.name} ${n(i.carbs)} g KH" else "${i.name} ${n(i.grams)} g (${n(i.carbsPer100g)}/100 g)"

    fun writeCsv(out: Appendable, journal: Journal, zone: ZoneId = ZoneId.systemDefault()) {
        out.append(HEADER).append('\n')
        val rows = ArrayList<Pair<Long, String>>()
        fun head(ts: Long) = Instant.ofEpochMilli(ts).toString() + "," + ts + "," + LOCAL.format(Instant.ofEpochMilli(ts).atZone(zone))
        for (m in journal.meals) {
            rows.add(m.time to listOf(
                head(m.time), "MEAL", q(m.name), n(m.carbs), "", "", "", q(m.note),
                q(m.items.joinToString(" | ") { itemText(it) }), n(m.fat), n(m.protein), n(m.kcal)
            ).joinToString(","))
        }
        for (d in journal.doses) {
            val basal = d.kind == InsulinKind.BASAL
            rows.add(d.time to listOf(
                head(d.time), d.kind.name, "", "", n(d.units), q(if (basal) journal.therapy.basalName else journal.therapy.bolusName),
                n(d.calculated), q(d.note), "", "", "", ""
            ).joinToString(","))
        }
        for (a in journal.activities) {
            // Laufende Eintraege: Dauer bis zur letzten Meldung.
            val end = if (a.end > 0L) a.end else maxOf(a.lastAt, a.start)
            val minutes = ((end - a.start) / 60_000L).coerceAtLeast(0L)
            rows.add(a.start to listOf(
                head(a.start), "ACTIVITY", q(a.type), "", "", "", "",
                q("$minutes min" + (if (a.ongoing) ", läuft" else "") + (if (a.avgHr > 0) ", Puls ${a.avgHr}" else "") + (if (a.maxHr > 0) " (max ${a.maxHr})" else "")),
                "", "", "", ""
            ).joinToString(","))
        }
        for (note in journal.notes) {
            rows.add(note.time to listOf(head(note.time), "NOTE", "", "", "", "", "", q(note.text), "", "", "", "").joinToString(","))
        }
        rows.sortBy { it.first }
        for (r in rows) out.append(r.second).append('\n')
    }

    private fun json(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> {}
            '\t' -> append(' ')
            else -> if (c < ' ') append(' ') else append(c)
        }
        append('"')
    }

    /**
     * Tagebuch als Nightscout-Behandlungen (JSON-Feld fuer /api/v1/treatments): Mahlzeit = "Carb Correction"
     * (KH zur Essenszeit), Bolus zur Mahlzeit = "Meal Bolus", Bolus ohne Mahlzeit = "Correction Bolus" (je zur
     * Spritzzeit), Bewegung = "Exercise" mit Dauer; Basal und freie Notizen = "Note" (Nightscout kennt fuer
     * Basal-Spritzen keine eigene Art).
     */
    fun nightscoutTreatments(journal: Journal): String {
        val rows = ArrayList<Pair<Long, String>>()
        fun obj(ts: Long, type: String, vararg fields: String) = rows.add(
            ts to (listOf("\"eventType\":" + json(type), "\"created_at\":" + json(Instant.ofEpochMilli(ts).toString()), "\"enteredBy\":\"GlucoBridge\"") + fields)
                .joinToString(",", "{", "}")
        )
        for (m in journal.meals) {
            val notes = listOf(m.name, m.note).filter { it.isNotBlank() }.joinToString(" – ")
            obj(m.time, "Carb Correction", "\"carbs\":" + n(m.carbs), "\"notes\":" + json(notes))
        }
        for (d in journal.doses) {
            if (d.kind == InsulinKind.BASAL) {
                obj(d.time, "Note", "\"notes\":" + json("Basal ${journal.therapy.basalName} ${n(d.units)} IE" + (if (d.note.isBlank()) "" else " – ${d.note}")))
            } else {
                obj(d.time, if (d.mealId.isEmpty()) "Correction Bolus" else "Meal Bolus", "\"insulin\":" + n(d.units), "\"notes\":" + json(d.note))
            }
        }
        for (a in journal.activities) {
            if (ActivityTracker.isSleep(a)) continue
            val end = if (a.end > 0L) a.end else maxOf(a.lastAt, a.start)
            obj(a.start, "Exercise", "\"duration\":" + ((end - a.start) / 60_000L).coerceAtLeast(0L), "\"notes\":" + json(a.type))
        }
        for (note in journal.notes) obj(note.time, "Note", "\"notes\":" + json(note.text))
        rows.sortBy { it.first }
        return rows.joinToString(",\n", "[\n", "\n]") { it.second }
    }

    fun csv(journal: Journal, zone: ZoneId = ZoneId.systemDefault()): String = buildString { writeCsv(this, journal, zone) }

    const val FOODS_HEADER =
        "id,name,source,barcode,carbs_per_100g,cooked_carbs_per_100g,cook_factor,cook_raw_g,cook_cooked_g,cook_source,default_cooked," +
            "sugar_per_100g,fiber_per_100g,fat_per_100g,protein_per_100g,kcal_per_100g,portion_name,portion_grams,favorite,tags,uses"

    /** Eigene Lebensmittel-Datenbank (inkl. Garfaktoren und Makronaehrwerte) als CSV. Zahlen mit Punkt. */
    fun writeFoodsCsv(out: Appendable, foods: List<Food>) {
        out.append(FOODS_HEADER).append('\n')
        for (f in foods.sortedBy { it.name.lowercase() }) {
            out.append(
                listOf(
                    q(f.id),
                    q(f.name),
                    q(f.source.name),
                    q(f.barcode),
                    n(f.carbsPer100g),
                    n(f.cookedCarbsPer100g()),
                    n(f.cookFactor),
                    n(f.cookRawGrams),
                    n(f.cookPreparedGrams),
                    q(f.cookFactorSource?.name ?: ""),
                    if (f.defaultCooked) "1" else "0",
                    n(f.sugarPer100g),
                    n(f.fiberPer100g),
                    n(f.fatPer100g),
                    n(f.proteinPer100g),
                    n(f.kcalPer100g),
                    q(f.portionName),
                    n(f.portionGrams),
                    if (f.favorite) "1" else "0",
                    q(MealTag.text(f.tags)),
                    f.uses.toString()
                ).joinToString(",")
            ).append('\n')
        }
    }

    fun foodsCsv(foods: List<Food>): String = buildString { writeFoodsCsv(this, foods) }
}
