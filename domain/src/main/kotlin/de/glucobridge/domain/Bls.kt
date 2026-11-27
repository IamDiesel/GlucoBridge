package de.glucobridge.domain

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
    val kcalPer100g: Double? = null
) {
    fun toFood(): Food = Food(
        id = "", name = name, carbsPer100g = carbsPer100g, source = FoodSource.BLS,
        fatPer100g = fatPer100g, proteinPer100g = proteinPer100g, kcalPer100g = kcalPer100g
    )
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
    private var info = ""

    private fun num(s: String?): Double? = s?.trim()?.replace(',', '.')?.toDoubleOrNull()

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
        if (carbs < 0.0 || carbs > 100.0) return
        val name = cells.getOrNull(cName)?.trim().orEmpty()
        if (name.isEmpty()) return
        fun opt(c: Int): Double? = if (c < 0) null else num(cells.getOrNull(c))?.takeIf { it >= 0.0 }
        foods.add(BlsFood(cells[0].trim(), name, carbs, opt(cFat), opt(cProtein), opt(cKcal)))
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

    fun line(f: BlsFood): String =
        listOf(f.code, f.name.replace('\t', ' ').replace('\n', ' '), f.carbsPer100g.toString(), n(f.fatPer100g), n(f.proteinPer100g), n(f.kcalPer100g)).joinToString("\t")

    fun parseLine(line: String): BlsFood? {
        val p = line.split('\t')
        if (p.size < 3 || p[0].isEmpty()) return null
        return BlsFood(p[0], p[1], p[2].toDoubleOrNull() ?: return null, p.getOrNull(3)?.toDoubleOrNull(), p.getOrNull(4)?.toDoubleOrNull(), p.getOrNull(5)?.toDoubleOrNull())
    }

    /**
     * Suche im Namen: alle Suchwoerter muessen vorkommen - verglichen wird ohne Ruecksicht auf die Schreibweise
     * ([FoodSearch.fold]: "Brokkoli" findet "Broccoli") und auf die Mehrzahl ("Kartoffeln" findet "Kartoffel").
     * Zuerst Namen, die mit dem Suchwort beginnen, dann solche, in denen es ein Wortanfang ist, dann der Rest -
     * jeweils die kuerzeren Namen zuerst; Treffer nur ueber die Grundform stehen dahinter. Passt kein Name auf
     * alle Woerter ("Brokkoli gedaempft"), zaehlt das erste Wort allein.
     */
    fun search(foods: List<BlsFood>, query: String, limit: Int = 8): List<BlsFood> {
        val tokens = FoodSearch.tokens(query)
        if (tokens.isEmpty()) return emptyList()
        val folded = foods.map { FoodSearch.fold(it.name) }
        fun match(words: List<String>): List<Pair<Int, BlsFood>> {
            val hits = ArrayList<Pair<Int, BlsFood>>()
            val first = words[0]
            val firstStems = FoodSearch.stems(first)
            for (i in foods.indices) {
                val name = folded[i]
                var viaStem = 0
                var ok = true
                for (w in words) {
                    if (name.contains(w)) continue
                    if (FoodSearch.stems(w).any { name.contains(it) }) viaStem = 1 else { ok = false; break }
                }
                if (!ok) continue
                val rank = when {
                    firstStems.any { name.startsWith(it) } -> 0
                    firstStems.any { name.contains(" $it") || name.contains("($it") || name.contains("-$it") } -> 1
                    else -> 2
                }
                hits.add(viaStem * 10_000 + rank * 1000 + minOf(name.length, 999) to foods[i])
            }
            return hits
        }
        val all = match(tokens)
        val hits = if (all.isEmpty() && tokens.size > 1) match(tokens.take(1)) else all
        return hits.sortedBy { it.first }.take(limit).map { it.second }
    }
}

/** Ordnen von Suchtreffern aus einer Online-Abfrage. */
object FoodSearch {
    /**
     * Schreibweisen angleichen, damit die Suche nicht an ihnen scheitert: klein, Umlaute und ß aufgeloest,
     * c/k/ck gleich (Brokkoli = Broccoli), gh/th/ph vereinfacht (Spagetti = Spaghetti), doppelte Mitlaute
     * einfach. "ch" bleibt stehen (Milch, Lachs). Nur zum Vergleichen - angezeigt wird der Name unveraendert.
     */
    fun fold(text: String): String {
        val s = text.lowercase()
        val sb = StringBuilder(s.length + 4)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val next = if (i + 1 < s.length) s[i + 1] else ' '
            when {
                c == 'ä' -> sb.append("ae")
                c == 'ö' -> sb.append("oe")
                c == 'ü' -> sb.append("ue")
                c == 'ß' -> sb.append("ss")
                c == 'é' || c == 'è' || c == 'ê' -> sb.append('e')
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
    fun tokens(query: String): List<String> = fold(query).split(' ', ',').filter { it.length >= 2 }

    /** Das Wort und - bei laengeren Woertern - seine Grundform ohne Mehrzahl-Endung (kartoffeln -> kartoffel). */
    fun stems(token: String): List<String> {
        if (token.length < 5) return listOf(token)
        val out = ArrayList<String>(3)
        out.add(token)
        if (token.endsWith("en")) out.add(token.dropLast(2))
        if (token.endsWith("n") || token.endsWith("e") || token.endsWith("s")) out.add(token.dropLast(1))
        return out
    }

    /** Passt [name] zum Suchtext? Alle Suchwoerter muessen vorkommen, Schreibweise und Mehrzahl sind egal. */
    fun matches(name: String, query: String): Boolean {
        val tokens = tokens(query)
        if (tokens.isEmpty()) return name.contains(query.trim(), ignoreCase = true)
        val folded = fold(name)
        return tokens.all { t -> stems(t).any { folded.contains(it) } }
    }

    /**
     * Was am ehesten gemeint ist, nach oben: das Suchwort ist das erste Wort des Namens, dann Suchwort als ganzes Wort im
     * Namen, dann als Wortteil, dann der Rest (Treffer, die nur ueber Zutaten oder Kategorie passen). Innerhalb
     * einer Gruppe bleibt die Reihenfolge der Quelle (dort: meist gesehene zuerst). Doppelte entfallen.
     */
    fun rank(foods: List<Food>, query: String): List<Food> {
        val tokens = tokens(query)
        val seen = HashSet<String>()
        val unique = foods.filter { seen.add(if (it.barcode.isNotEmpty()) it.barcode else it.name.lowercase()) }
        if (tokens.isEmpty()) return unique
        fun group(f: Food): Int {
            val name = fold(f.name)
            val words = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            return when {
                words.firstOrNull() == tokens[0] && tokens.all { name.contains(it) } -> 0
                tokens.all { t -> words.any { it == t } } -> 1
                tokens.all { name.contains(it) } -> 2
                else -> 3
            }
        }
        return unique.withIndex().sortedWith(compareBy({ group(it.value) }, { it.index })).map { it.value }
    }
}
