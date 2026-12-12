package de.glucobridge.domain

import java.text.Normalizer

/*
 * BUNDESLEBENSMITTELSCHLUESSEL (BLS) als Nachschlagetabelle fuer unverpackte Lebensmittel und Gerichte.
 * Die App holt den Datensatz auf Wunsch selbst beim Max Rubner-Institut (blsdb.de) oder liest eine vom Nutzer
 * geladene Datei - er liegt nicht im Repo und steckt nicht in der App. Aus der Tabelle bleiben nur Name und die
 * Hauptnaehrwerte je 100 g. Ein gewaehlter Treffer wird wie jeder andere ins eigene Lebensmittel-Verzeichnis
 * uebernommen.
 * Quelle der Daten: Max Rubner-Institut, Bundeslebensmittelschluessel (BLS).
 */

data class BlsFood(
    val code: String,
    val name: String,
    val carbsPer100g: Double,
    val fatPer100g: Double? = null,
    val proteinPer100g: Double? = null,
    val kcalPer100g: Double? = null,
    val fiberPer100g: Double? = null,
    val sugarPer100g: Double? = null,
    val origin: FoodSource = FoodSource.BLS,
    val synonyms: String = ""
) {
    /** Hauptgruppe aus dem BLS-Code (z. B. B Brot, C Getreide/Nudeln, F Obst, G Gemuese, K Kartoffeln, M Milch). */
    val group: Char get() = code.firstOrNull()?.uppercaseChar() ?: ' '

    fun toFood(): Food = Food(
        id = "", name = name, carbsPer100g = carbsPer100g, source = origin,
        fatPer100g = fatPer100g, proteinPer100g = proteinPer100g, kcalPer100g = kcalPer100g,
        sugarPer100g = sugarPer100g, fiberPer100g = fiberPer100g
    )
}

/** Vorberechneter Eintrag fuer schnelle Suche ohne wiederholtes Falten. */
class BlsEntry(
    val food: BlsFood,
    val folded: String,
    val words: List<String>,
    val synFolded: String = "",
    val synWords: List<String> = emptyList()
)

/** Vorindexierte Referenztabelle (BLS + optional Schweizer DB) im Speicher. */
class BlsIndex(val entries: List<BlsEntry>) {
    companion object {
        private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
        fun of(foods: List<BlsFood>): BlsIndex = BlsIndex(
            foods.map { f ->
                val folded = FoodSearch.fold(f.name)
                val synFolded = if (f.synonyms.isBlank()) "" else FoodSearch.fold(f.synonyms)
                val synWords = if (synFolded.isEmpty()) emptyList() else synFolded.split(SPLIT).filter { it.isNotEmpty() }
                BlsEntry(f, folded, folded.split(SPLIT).filter { it.isNotEmpty() }, synFolded, synWords)
            }
        )
    }
}

/** Ergebnis des Einlesens: die Lebensmittel und was als Spalten erkannt wurde ([info], zum Pruefen). */
class BlsParse(val foods: List<BlsFood>, val info: String)

/**
 * Liest die BLS-Tabelle zeilenweise. Die Spalten werden an den Ueberschriften erkannt (nicht an festen
 * Positionen): Name = zweite Spalte bzw. "Bezeichnung", Kohlenhydrate = "verfuegbare Kohlenhydrate", sonst
 * "Kohlenhydrate". Wird keine Kohlenhydrat-Spalte gefunden, bleibt das Ergebnis leer und [BlsParse.info]
 * nennt die gefundenen Ueberschriften.
 */
class BlsParser {
    private val headerRows = ArrayList<List<String>>()
    private val foods = ArrayList<BlsFood>()
    private var started = false
    private var cName = 1
    private var cCarbs = -1
    private var cFat = -1
    private var cProtein = -1
    private var cKcal = -1
    private var cFiber = -1
    private var cSugar = -1
    private var info = ""

    private fun num(s: String?): Double? = s?.trim()?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun isData(row: List<String>): Boolean =
        row.size >= 3 && CODE.matches(row[0].trim()) && row[1].isNotBlank() && row.drop(2).any { num(it) != null }

    private fun columnName(i: Int): String {
        var n = i + 1
        val sb = StringBuilder()
        while (n > 0) { sb.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }
        return sb.toString()
    }

    private fun detect() {
        val width = headerRows.maxOfOrNull { it.size } ?: 0
        val head = List(width) { c -> headerRows.joinToString(" | ") { it.getOrNull(c)?.trim().orEmpty() }.lowercase() }
        fun find(test: (String) -> Boolean): Int = head.indexOfFirst { it.isNotBlank() && test(it) }
        fun words(h: String): List<String> = h.split(' ', '|', ',', '(', ')', '/', '[', ']').filter { it.isNotBlank() }

        find { (it.contains("bezeichnung") || it.contains("lebensmittel") || it.contains("name")) && !it.contains("engl") && !it.contains("code") }
            .let { if (it >= 0) cName = it }
        cCarbs = find { it.contains("kohlenhydrat") && it.contains("verf") }
        if (cCarbs < 0) cCarbs = find { h -> words(h).any { it == "choavl" || it == "zk" } }
        if (cCarbs < 0) cCarbs = find { it.contains("kohlenhydrat") && !it.contains("davon") && !it.contains("energie") }
        if (cCarbs < 0) cCarbs = find { h -> words(h).any { it == "cho" } }
        cFat = find { h -> (h.contains("fett") && !h.contains("fetts") && !h.contains("energie")) || words(h).any { it == "fat" || it == "zf" } }
        cProtein = find { h -> ((h.contains("protein") || h.contains("eiwei")) && !h.contains("energie")) || words(h).any { it == "prot625" || it == "ze" } }
        cKcal = find { h -> h.contains("kcal") || h.contains("kilokalorie") || words(h).any { it == "gcal" || it == "enercc" } }
        cFiber = find { h -> (h.contains("ballaststoff") && !h.contains("energie")) || words(h).any { it == "fibt" || it == "fb" } }
        cSugar = find { h ->
            (h.contains("zucker") && !h.contains("alkohol") && !h.contains("energie") && !h.contains("zusatz") && !h.contains("austausch")) ||
                words(h).any { it == "sugar" || it == "sugars" || it == "zs" }
        }
        info = if (cCarbs < 0) {
            "Keine Spalte für Kohlenhydrate erkannt. Überschriften: " + head.filter { it.isNotBlank() }.take(14).joinToString("; ") { it.take(40) }
        } else {
            "Name: Spalte ${columnName(cName)} · Kohlenhydrate: Spalte ${columnName(cCarbs)} („${head[cCarbs].take(60)}“)"
        }
    }

    fun row(cells: List<String>) {
        if (!started) {
            if (!isData(cells)) {
                if (headerRows.size < MAX_HEADER_ROWS) headerRows.add(cells)
                return
            }
            started = true
            detect()
        }
        if (cCarbs < 0 || !isData(cells)) return
        val carbs = num(cells.getOrNull(cCarbs)) ?: return
        if (carbs !in 0.0..100.0) return
        val name = cells.getOrNull(cName)?.trim().orEmpty()
        if (name.isEmpty()) return
        fun opt(c: Int): Double? = if (c < 0) null else num(cells.getOrNull(c))?.takeIf { it >= 0.0 }
        foods.add(BlsFood(cells[0].trim(), name, carbs, opt(cFat), opt(cProtein), opt(cKcal), opt(cFiber), opt(cSugar)))
    }

    fun result(): BlsParse {
        if (!started) return BlsParse(emptyList(), "In der Datei wurden keine Zeilen mit BLS-Code gefunden.")
        return BlsParse(foods, info)
    }

    private companion object {
        val CODE = Regex("^[A-Za-z][0-9A-Za-z]{5,7}$")
        const val MAX_HEADER_ROWS = 15
    }
}

object Bls {
    /** Die Daten stehen unter CC BY 4.0; der Herausgeber ist zu nennen. */
    const val CITATION = "Max Rubner-Institut (2025): Bundeslebensmittelschlüssel (BLS), Version 4.0. Karlsruhe. " +
        "DOI: 10.25826/Data20251217-134202-0. Lizenz: CC BY 4.0"

    private fun n(v: Double?): String = v?.toString() ?: ""

    fun line(f: BlsFood): String = listOf(
        f.code,
        f.name.replace('\r', ' ').replace('\t', ' ').replace('\n', ' '),
        f.carbsPer100g.toString(),
        n(f.fatPer100g),
        n(f.proteinPer100g),
        n(f.kcalPer100g),
        n(f.fiberPer100g),
        n(f.sugarPer100g),
        f.origin.name,
        f.synonyms.replace('\r', ' ').replace('\t', ' ').replace('\n', ' ')
    ).joinToString("\t")

    fun parseLine(line: String): BlsFood? {
        val p = line.split('\t')
        if (p.size < 3 || p[0].isEmpty()) return null
        val origin = p.getOrNull(8)?.takeIf { it.isNotBlank() }
            ?.let { s -> runCatching { FoodSource.valueOf(s) }.getOrNull() }
            ?: FoodSource.BLS
        return BlsFood(
            p[0], p[1], p[2].toDoubleOrNull() ?: return null,
            p.getOrNull(3)?.toDoubleOrNull(), p.getOrNull(4)?.toDoubleOrNull(), p.getOrNull(5)?.toDoubleOrNull(),
            p.getOrNull(6)?.toDoubleOrNull(), p.getOrNull(7)?.toDoubleOrNull(),
            origin, p.getOrNull(9) ?: ""
        )
    }

    /** Suche auf einer noch nicht vorindexierten Liste. */
    fun search(foods: List<BlsFood>, query: String, limit: Int = 8): List<BlsFood> =
        search(BlsIndex.of(foods), query, limit)

    /**
     * Suche im vorindexierten BLS: alle Suchwoerter muessen vorkommen (Schreibweise, Mehrzahl und gelaeufige
     * Synonyme werden beruecksichtigt). Ganzwort-Treffer am Anfang stehen vor Komposita (Broccoli roh vor
     * Broccoliauflauf). Passt kein Name auf alle Woerter, zaehlt das Hauptnomen ([FoodSearch.headToken]).
     */
    fun search(index: BlsIndex, query: String, limit: Int = 8): List<BlsFood> {
        val tokens = FoodSearch.tokens(query)
        if (tokens.isEmpty()) return emptyList()

        fun matchWordInEntry(entry: BlsEntry, token: String): Int {
            if (entry.folded.contains(token)) return 0
            if (FoodSearch.stems(token).any { s -> if (s != token && s.length < 3) s in entry.words else entry.folded.contains(s) }) return 1
            if (FoodSearch.synonyms(token).any { syn -> syn.split(' ').all { part -> entry.folded.contains(part) } }) return 2
            if (entry.synFolded.isNotEmpty() && (
                    entry.synFolded.contains(token) ||
                        FoodSearch.stems(token).any { s -> if (s != token && s.length < 3) s in entry.synWords else entry.synFolded.contains(s) }
                    )
            ) return 2
            return -1
        }

        fun matchesAnchor(word: String, anchor: String, viaSyn: Boolean): Boolean {
            if (FoodSearch.stems(anchor).any { word == it || (it.length >= 4 && word.startsWith(it)) }) return true
            if (viaSyn) {
                val syns = FoodSearch.synonyms(anchor)
                if (syns.any { syn -> val head = syn.substringBefore(' '); word == head || word.startsWith(head) }) return true
            }
            return false
        }

        fun match(words: List<String>): List<Pair<Int, BlsFood>> {
            val hits = ArrayList<Pair<Int, BlsFood>>()
            val anchor = if (words.size > 1) FoodSearch.headToken(words) else words[0]
            val anchorStems = FoodSearch.stems(anchor)
            for (entry in index.entries) {
                var tier = 0
                var ok = true
                for (w in words) {
                    val t = matchWordInEntry(entry, w)
                    if (t < 0) { ok = false; break }
                    if (t > tier) tier = t
                }
                if (!ok) continue
                val firstWord = entry.words.firstOrNull().orEmpty()
                val viaSyn = tier == 2
                val rank = when {
                    anchorStems.any { firstWord == it } || (viaSyn && matchesAnchor(firstWord, anchor, true)) -> 0
                    anchorStems.any { entry.folded.startsWith(it) } -> 1
                    entry.words.any { w -> matchesAnchor(w, anchor, viaSyn) } ||
                        (viaSyn && entry.synWords.any { w -> anchorStems.any { s -> w == s || (s.length >= 4 && w.startsWith(s)) } }) -> 2
                    else -> 3
                }
                hits.add(tier * 10_000 + rank * 1000 + minOf(entry.folded.length, 999) to entry.food)
            }
            return hits
        }

        val all = match(tokens)
        val hits = if (all.isEmpty() && tokens.size > 1) match(listOf(FoodSearch.headToken(tokens))) else all
        return hits.sortedBy { it.first }.take(limit).map { it.second }
    }
}

object SwissDb {
    const val CITATION = "Bundesamt für Lebensmittelsicherheit und Veterinärwesen (BLV): Schweizer Nährwertdatenbank"
    const val DOWNLOAD_PAGE = "https://naehrwertdaten.ch/de/downloads/"
}

/** Liest eine Tabelle der Schweizer Naehrwertdatenbank (Generische Lebensmittel / Markenprodukte). */
class SwissFoodParser {
    private val headerRows = ArrayList<List<String>>()
    private val foods = ArrayList<BlsFood>()
    private var started = false
    private var cId = 0
    private var cName = 1
    private var cSyn = -1
    private var cCarbs = -1
    private var cFat = -1
    private var cProtein = -1
    private var cKcal = -1
    private var cFiber = -1
    private var cSugar = -1
    private var info = ""

    private fun num(s: String?): Double? {
        val t = s?.trim().orEmpty()
        if (t.isEmpty() || t.equals("k.a.", true) || t.equals("n.a.", true) || t == "-") return null
        if (t.equals("spuren", true) || t.equals("spur", true) || t.equals("tr", true)) return 0.0
        val parsed = if (t.startsWith("<")) t.drop(1).trim().replace(',', '.').toDoubleOrNull()?.div(2.0)
        else t.replace(',', '.').toDoubleOrNull()
        return parsed?.takeIf { it.isFinite() }
    }

    private fun isData(row: List<String>): Boolean =
        row.size >= 4 && ID.matches(row[0].trim()) && row.drop(1).any { it.isNotBlank() }

    private fun detect() {
        val width = headerRows.maxOfOrNull { it.size } ?: 0
        val head = List(width) { c -> headerRows.joinToString(" | ") { it.getOrNull(c)?.trim().orEmpty() }.lowercase() }
        fun find(test: (String) -> Boolean): Int = head.indexOfFirst { it.isNotBlank() && test(it) }
        fun words(h: String): List<String> = h.split(' ', '|', ',', '(', ')', '/', '[', ']').filter { it.isNotBlank() }

        find { words(it).any { w -> w == "id" } }.let { if (it >= 0) cId = it }
        find { words(it).any { w -> w == "name" || w == "bezeichnung" } }.let { if (it >= 0) cName = it }
        cSyn = find { it.contains("synonym") }
        cCarbs = find { it.contains("kohlenhydrat") && it.contains("verf") }
        if (cCarbs < 0) cCarbs = find { it.contains("kohlenhydrat") && !it.contains("davon") && !it.contains("energie") }
        if (cCarbs < 0) cCarbs = find { h -> words(h).any { it == "choavl" || it == "cho" } }
        cFat = find { h -> (h.contains("fett") && !h.contains("fetts") && !h.contains("energie")) || words(h).any { it == "fat" } }
        cProtein = find { h -> ((h.contains("protein") || h.contains("eiwei")) && !h.contains("energie")) || words(h).any { it == "prot" } }
        cKcal = find { h -> h.contains("kcal") || h.contains("kilokalorie") }
        cFiber = find { h -> h.contains("nahrungsfaser") || h.contains("ballaststoff") }
        cSugar = find { h -> h.contains("zucker") && !h.contains("alkohol") && !h.contains("zusatz") }
        info = if (cCarbs < 0) {
            "Keine Spalte für Kohlenhydrate in Schweizer DB erkannt."
        } else {
            "Schweizer DB: ${head.getOrElse(cName) { "" }} / ${head[cCarbs].take(40)}"
        }
    }

    fun row(cells: List<String>) {
        if (!started) {
            if (!isData(cells)) {
                if (headerRows.size < MAX_HEADER_ROWS && cells.any { it.isNotBlank() }) headerRows.add(cells)
                return
            }
            started = true
            detect()
        }
        if (cCarbs < 0 || !isData(cells)) return
        val carbs = num(cells.getOrNull(cCarbs)) ?: return
        if (carbs !in 0.0..100.0) return
        val name = cells.getOrNull(cName)?.trim().orEmpty()
        if (name.isEmpty()) return
        val syn = if (cSyn >= 0) cells.getOrNull(cSyn)?.trim().orEmpty() else ""
        fun opt(c: Int): Double? = if (c < 0) null else num(cells.getOrNull(c))?.takeIf { it >= 0.0 }
        foods.add(
            BlsFood(
                code = "CH" + cells.getOrNull(cId)?.trim().orEmpty(),
                name = name,
                carbsPer100g = carbs,
                fatPer100g = opt(cFat),
                proteinPer100g = opt(cProtein),
                kcalPer100g = opt(cKcal),
                fiberPer100g = opt(cFiber),
                sugarPer100g = opt(cSugar),
                origin = FoodSource.SWISS,
                synonyms = syn
            )
        )
    }

    fun result(): BlsParse {
        if (!started) return BlsParse(emptyList(), "In der Datei wurden keine Zeilen der Schweizer Nährwertdatenbank gefunden.")
        return BlsParse(foods, info)
    }

    private companion object {
        val ID = Regex("""^\d{1,7}$""")
        const val MAX_HEADER_ROWS = 15
    }
}

/** Einheitliche Deduplizierung ueber lokale Referenz-DBs, Online-Treffer und eigene Lebensmittel. */
object FoodDedupe {
    private val CANON_SEP = Regex("[^\\p{L}\\p{N}]+")
    private const val REF_CARB_TOL = 2.5
    private const val OWN_CARB_TOL = 0.1

    fun canonicalKey(name: String): String = FoodSearch.fold(name).replace(CANON_SEP, " ").trim()

    fun sameBarcode(a: String, b: String): Boolean {
        val da = a.filter { it.isDigit() }
        val db = b.filter { it.isDigit() }
        if (da.isEmpty() || db.isEmpty()) return false
        return da == db || da.trimStart('0') == db.trimStart('0')
    }

    fun sourcePriority(s: FoodSource): Int = when (s) {
        FoodSource.OWN -> 0
        FoodSource.BLS -> 1
        FoodSource.SWISS -> 2
        FoodSource.BARCODE -> 3
        FoodSource.USDA -> 4
        FoodSource.PHOTO -> 5
        FoodSource.IMPORT -> 6
    }

    private fun combineSynonyms(a: String, b: String): String {
        if (b.isBlank()) return a
        if (a.isBlank()) return b
        return (a.split(';', ',') + b.split(';', ','))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { FoodSearch.fold(it) }
            .joinToString("; ")
    }

    /** Fuehrt BLS und Schweizer DB zusammen; bei gleichem Grundnamen und aehnlichen KH bleibt der BLS-Eintrag erhalten. */
    fun mergeReferences(bls: List<BlsFood>, swiss: List<BlsFood>): List<BlsFood> {
        if (swiss.isEmpty()) return bls
        val out = ArrayList<BlsFood>(bls.size + swiss.size)
        val byKey = HashMap<String, MutableList<Int>>(bls.size + swiss.size)
        for (f in bls) {
            val key = canonicalKey(f.name)
            byKey.getOrPut(key) { ArrayList(2) }.add(out.size)
            out.add(f)
        }
        for (s in swiss) {
            val key = canonicalKey(s.name)
            val matchIdx = byKey[key]?.firstOrNull { idx ->
                kotlin.math.abs(out[idx].carbsPer100g - s.carbsPer100g) <= REF_CARB_TOL
            }
            if (matchIdx != null) {
                val cur = out[matchIdx]
                out[matchIdx] = cur.copy(
                    fatPer100g = cur.fatPer100g ?: s.fatPer100g,
                    proteinPer100g = cur.proteinPer100g ?: s.proteinPer100g,
                    kcalPer100g = cur.kcalPer100g ?: s.kcalPer100g,
                    fiberPer100g = cur.fiberPer100g ?: s.fiberPer100g,
                    sugarPer100g = cur.sugarPer100g ?: s.sugarPer100g,
                    synonyms = combineSynonyms(cur.synonyms, s.synonyms)
                )
            } else {
                byKey.getOrPut(key) { ArrayList(2) }.add(out.size)
                out.add(s)
            }
        }
        return out
    }

    /** Dedupliziert Online-Ergebnisse (Open Food Facts + USDA) anhand Barcode oder Grundname + KH. */
    fun dedupeOnline(foods: List<Food>): List<Food> {
        val out = ArrayList<Food>(foods.size)
        for (f in foods) {
            val key = canonicalKey(f.name)
            val idx = out.indexOfFirst { old ->
                (f.barcode.isNotEmpty() && sameBarcode(old.barcode, f.barcode)) ||
                    (canonicalKey(old.name) == key && kotlin.math.abs(old.carbsPer100g - f.carbsPer100g) <= REF_CARB_TOL)
            }
            if (idx < 0) {
                out.add(f)
            } else {
                val cur = out[idx]
                val preferNew = sourcePriority(f.source) < sourcePriority(cur.source)
                val primary = if (preferNew) f else cur
                val secondary = if (preferNew) cur else f
                out[idx] = primary.copy(
                    portionName = primary.portionName.ifBlank { secondary.portionName },
                    portionGrams = if (primary.portionGrams > 0.0) primary.portionGrams else secondary.portionGrams,
                    barcode = primary.barcode.ifEmpty { secondary.barcode },
                    fatPer100g = primary.fatPer100g ?: secondary.fatPer100g,
                    proteinPer100g = primary.proteinPer100g ?: secondary.proteinPer100g,
                    kcalPer100g = primary.kcalPer100g ?: secondary.kcalPer100g,
                    sugarPer100g = primary.sugarPer100g ?: secondary.sugarPer100g,
                    fiberPer100g = primary.fiberPer100g ?: secondary.fiberPer100g
                )
            }
        }
        return out
    }

    data class MergeResult(val foods: List<Food>, val idMap: Map<String, String>, val removed: Int)

    /** Fuehrt doppelte Eintraege in "Meine Lebensmittel" zusammen (Barcode oder Grundname + gleiche KH). */
    fun mergeOwnFoods(foods: List<Food>): MergeResult {
        val groups = ArrayList<MutableList<Food>>()
        for (f in foods) {
            val key = canonicalKey(f.name)
            val matches = groups.filter { list ->
                list.any { old ->
                    (f.barcode.isNotEmpty() && sameBarcode(old.barcode, f.barcode)) ||
                        (canonicalKey(old.name) == key && kotlin.math.abs(old.carbsPer100g - f.carbsPer100g) < OWN_CARB_TOL)
                }
            }
            when (matches.size) {
                0 -> groups.add(mutableListOf(f))
                1 -> matches[0].add(f)
                else -> {
                    val primary = matches[0]
                    for (i in 1 until matches.size) {
                        primary.addAll(matches[i])
                        groups.remove(matches[i])
                    }
                    primary.add(f)
                }
            }
        }
        val merged = ArrayList<Food>(groups.size)
        val idMap = HashMap<String, String>()
        var removed = 0
        fun macroScore(f: Food): Int =
            (if (f.fatPer100g != null) 1 else 0) + (if (f.proteinPer100g != null) 1 else 0) +
                (if (f.kcalPer100g != null) 1 else 0) + (if (f.sugarPer100g != null) 1 else 0) +
                (if (f.fiberPer100g != null) 1 else 0) + (if (f.portionGrams > 0.0) 1 else 0)
        val foodOrder = compareByDescending<Food> { it.favorite }
            .thenByDescending { it.uses }
            .thenByDescending { it.verifiedAt }
            .thenBy { if (it.source == FoodSource.OWN) 1 else 0 }
            .thenByDescending { macroScore(it) }
            .thenBy { sourcePriority(it.source) }
        for (g in groups) {
            if (g.size == 1) {
                merged.add(g[0])
                continue
            }
            val ordered = g.sortedWith(foodOrder)
            val winner = ordered.first()
            val bestSource = ordered.map { it.source }.filter { it != FoodSource.OWN }
                .minByOrNull { sourcePriority(it) } ?: FoodSource.OWN
            val portionDonor = ordered.firstOrNull { it.portionGrams > 0.0 && it.portionName.isNotBlank() }
                ?: ordered.firstOrNull { it.portionGrams > 0.0 }
            val portionName = portionDonor?.portionName?.takeIf { it.isNotBlank() }
                ?: ordered.firstNotNullOfOrNull { it.portionName.takeIf(String::isNotBlank) } ?: ""
            val portionGrams = portionDonor?.portionGrams ?: 0.0
            val cookDonor = ordered.firstOrNull { it.cookFactorSource == CookFactorSource.USER && it.hasCookConversion() }
                ?: ordered.firstOrNull { it.hasCookConversion() }
            val combined = winner.copy(
                favorite = ordered.any { it.favorite },
                uses = ordered.sumOf { it.uses },
                lastUsed = ordered.maxOf { it.lastUsed },
                source = if (winner.source == FoodSource.OWN) bestSource else winner.source,
                barcode = ordered.firstOrNull { it.barcode.isNotEmpty() }?.barcode ?: "",
                portionName = portionName,
                portionGrams = portionGrams,
                fatPer100g = ordered.firstNotNullOfOrNull { it.fatPer100g },
                proteinPer100g = ordered.firstNotNullOfOrNull { it.proteinPer100g },
                kcalPer100g = ordered.firstNotNullOfOrNull { it.kcalPer100g },
                sugarPer100g = ordered.firstNotNullOfOrNull { it.sugarPer100g },
                fiberPer100g = ordered.firstNotNullOfOrNull { it.fiberPer100g },
                tags = ordered.flatMap { it.tags }.toSet(),
                verifiedAt = ordered.maxOf { it.verifiedAt },
                cookFactor = cookDonor?.cookFactor,
                cookRawGrams = cookDonor?.cookRawGrams,
                cookPreparedGrams = cookDonor?.cookPreparedGrams,
                preparedCarbsPer100g = cookDonor?.preparedCarbsPer100g,
                cookFactorSource = cookDonor?.cookFactorSource,
                defaultCooked = ordered.any { it.defaultCooked },
                pendingRawGrams = ordered.firstNotNullOfOrNull { it.pendingRawGrams }
            )
            merged.add(combined)
            for (f in ordered) {
                if (f.id != combined.id && f.id.isNotEmpty()) idMap[f.id] = combined.id
            }
            removed += ordered.size - 1
        }
        return MergeResult(merged, idMap, removed)
    }

    fun duplicateCount(foods: List<Food>): Int = mergeOwnFoods(foods).removed
}

/** Ordnen und Angleichen von Suchtreffern. */
object FoodSearch {
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val DIACRITICS = Regex("\\p{Mn}+")

    /** Deutsche Adjektive, Zustands- und Fuellwoerter, die nicht das Hauptnomen einer Suche sind. */
    val MODIFIERS: Set<String> = setOf(
        "gruen", "gruener", "gruene", "gruenes", "rot", "roter", "rote", "rotes",
        "gelb", "gelber", "gelbe", "gelbes", "weis", "weiser", "weise", "weises",
        "schwarz", "schwarzer", "schwarze", "schwarzes", "braun", "brauner", "braune", "braunes",
        "frisch", "frischer", "frische", "frisches", "klein", "kleiner", "kleine", "kleines",
        "gros", "groser", "grose", "groses", "heis", "heiser", "heise", "heises",
        "kalt", "kalter", "kalte", "kaltes", "warm", "warmer", "warme", "warmes",
        "sues", "sueser", "suese", "sueses", "sauer", "saurer", "saure", "saures",
        "scharf", "scharfer", "scharfe", "scharfes", "mild", "milder", "milde", "mildes",
        "bunt", "bunter", "bunte", "buntes", "gemischt", "gemischter", "gemischte", "gemischtes",
        "hausgemacht", "hausgemachte", "selbstgemacht", "selbstgemachte",
        "bio", "natur", "leicht", "fetarm", "fetarme", "volfet", "halbfet",
        "tiefgefroren", "tiefgekuehlt", "geschaelt", "geschniten", "gerieben", "gehakt", "gewuerfelt",
        "paniert", "panierte", "mariniert", "marinierte", "ueberbaken", "ueberbakene",
        "mit", "ohne", "und", "oder", "aus", "in", "auf", "vom", "zur", "zum",
        "gekocht", "gekochter", "gekochte", "gegart", "gegarte", "gebraten", "gebratener", "gebratene",
        "geduenstet", "geduenstete", "gedaempft", "gedaempfte", "gebaken", "gebakene",
        "gegrilt", "gegrilte", "geschmort", "geschmorte", "fritiert", "fritierte",
        "blanchiert", "pochiert", "geroestet", "geroestete", "roh", "rohe", "roher", "rohes", "rohen"
    )

    private val SYNONYMS: Map<String, List<String>> = mapOf(
        "nudeln" to listOf("teigware", "nudel"),
        "nudel" to listOf("teigware"),
        "pasta" to listOf("teigware", "nudel"),
        "spageti" to listOf("teigware"),
        "broetchen" to listOf("weizenbroetchen"),
        "semel" to listOf("weizenbroetchen", "broetchen"),
        "schripe" to listOf("weizenbroetchen", "broetchen"),
        "weken" to listOf("weizenbroetchen", "broetchen"),
        "haehnchen" to listOf("huhn", "brathaehnchen"),
        "huehnchen" to listOf("huhn", "brathaehnchen", "haehnchen"),
        "poulet" to listOf("huhn", "brathaehnchen"),
        "pomes" to listOf("kartofel fritiert"),
        "kartofelbrei" to listOf("kartofelpueree"),
        "kartofelpueree" to listOf("kartofelbrei"),
        "sose" to listOf("sauke"),
        "sauke" to listOf("sose"),
        "paprika" to listOf("gemuesepaprika"),
        "gemuesepaprika" to listOf("paprika"),
        "salat" to listOf("kopfsalat", "blatsalat"),
        "hakfleisch" to listOf("schabefleisch"),
        "faschiertes" to listOf("hakfleisch"),
        "marmelade" to listOf("konfituere", "fruchtaufstrich"),
        "konfituere" to listOf("marmelade", "fruchtaufstrich"),
        "fruchtaufstrich" to listOf("marmelade", "konfituere"),
        "moehre" to listOf("karote"),
        "moehren" to listOf("karote"),
        "karote" to listOf("moehre"),
        "karoten" to listOf("moehre"),
        "quark" to listOf("speisequark"),
        "topfen" to listOf("speisequark", "quark"),
        "sahne" to listOf("schlagsahne"),
        "obers" to listOf("schlagsahne", "sahne"),
        "rahm" to listOf("schlagsahne", "sahne"),
        "erdapfel" to listOf("kartofel"),
        "erdaepfel" to listOf("kartofel"),
        "paradeiser" to listOf("tomate"),
        "eier" to listOf("huehnerei", "volei", "ruehrei", "spiegelei"),
        "ei" to listOf("huehnerei", "volei", "ruehrei", "spiegelei"),
        "eierkuchen" to listOf("pfankuchen"),
        "palatschinken" to listOf("pfankuchen"),
        "pfankuchen" to listOf("eierkuchen")
    )

    fun synonyms(token: String): List<String> = SYNONYMS[token].orEmpty()

    /** Hauptnomen einer Wortfolge (im Deutschen bei "Adjektiv + Nomen" hinten, sonst erstes Wort). */
    fun headToken(tokens: List<String>): String = tokens.lastOrNull { it !in MODIFIERS } ?: tokens.first()

    /**
     * Schreibweisen angleichen, damit die Suche nicht an ihnen scheitert: klein, Umlaute und ß aufgeloest,
     * uebrige Akzente entfernt (Crème fraîche), Yoghurt = Joghurt, c/k/ck gleich (Brokkoli = Broccoli),
     * gh/th/ph vereinfacht (Spagetti = Spaghetti), doppelte Mitlaute einfach. "ch" bleibt stehen (Milch, Lachs).
     */
    fun fold(text: String): String {
        val pre = buildString(text.length + 4) {
            for (c in text.lowercase()) when (c) {
                'ä' -> append("ae")
                'ö' -> append("oe")
                'ü' -> append("ue")
                'ß' -> append("ss")
                else -> append(c)
            }
        }
        val s = DIACRITICS.replace(Normalizer.normalize(pre, Normalizer.Form.NFD), "")
        val sb = StringBuilder(s.length + 2)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val prev = if (i > 0) s[i - 1] else ' '
            val next = if (i + 1 < s.length) s[i + 1] else ' '
            when {
                c == 'y' && !prev.isLetter() && next in "aeiou" -> sb.append('j')
                c == 'c' && next == 'h' -> { sb.append("ch"); i++ }
                c == 'c' && next == 'k' -> { sb.append('k'); i++ }
                c == 'c' -> sb.append('k')
                (c == 'g' || c == 't') && next == 'h' -> { sb.append(c); i++ }
                c == 'p' && next == 'h' -> { sb.append('f'); i++ }
                else -> sb.append(c)
            }
            i++
        }
        // Doppelte Mitlaute einfach (Brokoli, Zuchini); Selbstlaute bleiben (Tee, Beere).
        val out = StringBuilder(sb.length)
        for (ch in sb) {
            if (out.isNotEmpty() && out[out.length - 1] == ch && ch.isLetter() && ch !in "aeiou") continue
            out.append(ch)
        }
        return out.toString()
    }

    /** Suchwoerter eines Suchtexts, angeglichen ([fold]); einzelne Buchstaben zaehlen nicht. */
    fun tokens(query: String): List<String> = fold(query).split(SPLIT).filter { it.length >= 2 }

    /** Das Wort und seine Grundformen (Mehrzahl-Endungen, Umlaut-Rueckfuehrung bei Aepfel/Nuesse/Eier). */
    fun stems(token: String): List<String> {
        if (token == "eier") return listOf("eier", "ei")
        if (token.length < 5) return listOf(token)
        val out = LinkedHashSet<String>(8)
        fun addForms(t: String) {
            out.add(t)
            if (t.endsWith("en") && t.length >= 5) out.add(t.dropLast(2))
            if (t.endsWith("er") && t.length >= 6) out.add(t.dropLast(2))
            if ((t.endsWith("n") || t.endsWith("e") || t.endsWith("s")) && t.length >= 5) out.add(t.dropLast(1))
        }
        addForms(token)
        for (f in out.toList()) {
            val u = f.replace("ae", "a").replace("oe", "o").replace("ue", "u")
            if (u != f && u.length >= 3) out.add(u)
        }
        return out.filter { it.length >= 2 }
    }

    /** Passt [name] zum Suchtext? Alle Suchwoerter muessen vorkommen, Schreibweise und Mehrzahl sind egal. */
    fun matches(name: String, query: String): Boolean {
        val tokens = tokens(query)
        if (tokens.isEmpty()) return name.contains(query.trim(), ignoreCase = true)
        val folded = fold(name)
        val words = folded.split(SPLIT)
        return tokens.all { t -> stems(t).any { s -> if (s != t && s.length < 3) s in words else folded.contains(s) } }
    }

    /**
     * Was am ehesten gemeint ist, nach oben: das Suchwort ist das erste Wort des Namens, dann Suchwort als ganzes Wort im
     * Namen, dann als Wortteil, dann der Rest (Treffer, die nur ueber Zutaten oder Kategorie passen). Innerhalb
     * einer Gruppe bleibt die Reihenfolge der Quelle (dort: meist gesehene zuerst). Doppelte entfallen.
     */
    fun rank(foods: List<Food>, query: String): List<Food> {
        val tokens = tokens(query)
        val seen = HashSet<String>()
        val unique = foods.filter { seen.add(if (it.barcode.isNotEmpty()) it.barcode.trimStart('0').ifEmpty { it.barcode } else it.name.lowercase()) }
        if (tokens.isEmpty()) return unique
        fun group(f: Food): Int {
            val name = fold(f.name)
            val words = name.split(SPLIT).filter { it.isNotEmpty() }
            val exactAll = tokens.all { name.contains(it) }
            val stemAll = tokens.all { t -> stems(t).any { s -> if (s != t && s.length < 3) s in words else name.contains(s) } }
            return when {
                words.firstOrNull() == tokens[0] && exactAll -> 0
                tokens.all { t -> words.any { it == t } } -> 1
                exactAll -> 2
                words.firstOrNull()?.let { w -> stems(tokens[0]).any { it == w } } == true && stemAll -> 3
                stemAll -> 4
                else -> 5
            }
        }
        return unique.withIndex().sortedWith(compareBy({ group(it.value) }, { it.index })).map { it.value }
    }
}
