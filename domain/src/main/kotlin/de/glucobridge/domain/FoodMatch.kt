package de.glucobridge.domain

/*
 * ZUORDNUNG (reine Logik): zu einem Namen - getippt oder auf einem Foto erkannt - das passende Lebensmittel
 * finden, ohne dass der Nutzer suchen muss. Reihenfolge: eigenes Lebensmittel, dann Bundeslebensmittelschluessel
 * im passenden Zustand (roh/gegart). Selbst zugeordnet wird nur, was sicher passt; alles Weitere bleibt als
 * Auswahl an der Position. Findet sich nichts Sicheres, steht der Schaetzwert des Modells in der Position -
 * als Schaetzung gekennzeichnet ([MealItem.isEstimated]).
 */

enum class Prep { RAW, COOKED, NONE }

/** Ein moeglicher Treffer: eigenes Lebensmittel ([own], Kennung gesetzt) oder Eintrag des BLS (Kennung leer). */
data class FoodCandidate(val food: Food, val own: Boolean, val prep: Prep)

/** [best] = sicher genug zum Selbst-Zuordnen (oder null); [others] = weitere Moeglichkeiten zur Auswahl. */
data class FoodMatch(val best: FoodCandidate?, val others: List<FoodCandidate>) {
    val all: List<FoodCandidate> get() = listOfNotNull(best) + others
}

/** Uebliche Haushaltsportionen fuer unverpackte Standard-Lebensmittel, wenn kein Gewicht bekannt ist. */
object DefaultPortions {
    private val SINGLE_PIECE: List<Pair<String, Double>> = listOf(
        "apfel" to 150.0, "birne" to 150.0, "banane" to 120.0, "orange" to 160.0,
        "mandarine" to 70.0, "kiwi" to 75.0, "pfirsich" to 130.0, "nektarine" to 130.0,
        "pflaume" to 50.0, "tomate" to 100.0, "paprika" to 150.0, "gemuesepaprika" to 150.0,
        "karote" to 80.0, "moehre" to 80.0, "zwiebel" to 80.0, "avokado" to 150.0,
        "weizenbroetchen" to 60.0, "laugenbroetchen" to 70.0, "broetchen" to 60.0, "croisant" to 60.0,
        "toastbrot" to 25.0, "brot" to 45.0, "huehnerei" to 60.0, "ei" to 60.0,
        "pomes" to 150.0, "jogurt" to 150.0, "speisequark" to 150.0,
        "milch" to 250.0, "saft" to 250.0, "schorle" to 250.0, "bier" to 330.0, "wein" to 150.0
    )
    private val COMPOUND_SUFFIXES = setOf("broetchen", "brot", "milch", "saft", "schorle", "wein", "bier", "jogurt")
    private val COOKED_SIDE: List<Pair<String, Double>> = listOf(
        "reis" to 180.0, "teigware" to 180.0, "spageti" to 180.0, "nudel" to 180.0, "kartofel" to 180.0
    )

    fun gramsFor(foodName: String): Double? {
        val folded = FoodSearch.fold(foodName)
        val words = folded.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        for ((key, g) in SINGLE_PIECE) {
            if (words.any { w -> key in FoodSearch.stems(w) }) return g
        }
        for ((key, g) in SINGLE_PIECE) {
            if (key in COMPOUND_SUFFIXES && words.any { it.endsWith(key) }) return g
        }
        if (FoodMatcher.prepOf(foodName) != Prep.RAW) {
            for ((key, g) in COOKED_SIDE) {
                if (words.any { w -> key in FoodSearch.stems(w) || w.startsWith(key) }) return g
            }
        }
        return null
    }
}

object FoodMatcher {
    // Zubereitungen, in der Reihenfolge, in der sie als "gegart" gewaehlt werden (schlicht vor aufwendig).
    private val COOKED = listOf(
        "gekocht", "gegart", "gedünstet", "gedämpft", "gebraten", "gebacken", "gegrillt", "geschmort", "frittiert", "blanchiert", "pochiert"
    ).map { FoodSearch.fold(it) }
    private const val RAW = "roh"
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

    private fun words(name: String): List<String> = FoodSearch.fold(name).split(SPLIT).filter { it.isNotEmpty() }
    private fun singular(word: String): String = if (word.length >= 5 && word.endsWith("n")) word.dropLast(1) else word
    private fun isCooked(word: String): Boolean = COOKED.any { word == it || (word.startsWith(it) && word.length <= it.length + 2) }
    private fun isRaw(word: String): Boolean = word == RAW || word == "rohe" || word == "roher" || word == "rohes" || word == "rohen"

    /** Zustand, den der Name nennt ("Broccoli gekocht", "Kartoffel geschaelt, roh", "Gekochter Reis"). "roh gebraten" ist gegart. */
    fun prepOf(name: String): Prep {
        val w = words(name)
        return when {
            w.any { isCooked(it) } -> Prep.COOKED
            w.any { isRaw(it) } -> Prep.RAW
            else -> Prep.NONE
        }
    }

    /** Der Name ohne Zustand und was danach kommt: gleich fuer "Broccoli roh", "Broccoli gekocht" und "Gekochter Reis". */
    fun baseOf(name: String): String {
        val trimmed = words(name).dropWhile { isCooked(it) || isRaw(it) }
        val cut = trimmed.indexOfFirst { isCooked(it) || isRaw(it) }
        return (if (cut >= 0) trimmed.take(cut) else trimmed).joinToString(" ") { singular(it) }
    }

    private fun cookRank(name: String): Int {
        val w = words(name)
        val kind = COOKED.indexOfFirst { c ->
            w.any { it == c || (it.startsWith(c) && it.length <= c.length + 2) }
        }.let { if (it < 0) COOKED.size else it }
        // Zusammengesetztes ("... mit gerösteten Mandelblättchen") nach den schlichten Eintraegen.
        return kind + if ("mit" in w) 100 else 0
    }

    private fun penalty(prep: Prep, want: Prep): Int = when {
        want == Prep.NONE || prep == want -> 0
        prep == Prep.NONE -> 1
        else -> 2
    }

    fun sibling(name: String, bls: List<BlsFood>): BlsFood? = sibling(name, BlsIndex.of(bls))

    /**
     * Der Eintrag des BLS im anderen Zustand - zu "Broccoli gekocht" also "Broccoli roh" und umgekehrt; null, wenn
     * der Name keinen Zustand nennt oder es kein Gegenstueck gibt.
     */
    fun sibling(name: String, index: BlsIndex): BlsFood? {
        val prep = prepOf(name)
        if (prep == Prep.NONE) return null
        val base = baseOf(name)
        if (base.isEmpty()) return null
        val want = if (prep == Prep.RAW) Prep.COOKED else Prep.RAW
        val candidates = index.entries.asSequence()
            .map { it.food }
            .filter { prepOf(it.name) == want }
            .toList()
        val exact = candidates.filter { baseOf(it.name) == base }
            .minWithOrNull(compareBy({ cookRank(it.name) }, { it.name.length }))
        if (exact != null) return exact
        // Fallback fuer Einwort-Bezeichnungen wie "Gekochter Reis" -> "Reis poliert, roh" oder "Aepfel" -> "Apfel roh".
        if (' ' !in base) {
            val baseStems = FoodSearch.stems(base)
            return candidates.filter { f ->
                val b = baseOf(f.name)
                b == base || b.startsWith("$base ") || (b.isNotEmpty() && ' ' !in b && FoodSearch.stems(b).any { it in baseStems })
            }.minWithOrNull(compareBy({ cookRank(it.name) }, { it.name.length }))
        }
        return null
    }

    fun match(name: String, cooked: Boolean?, own: List<Food>, bls: List<BlsFood>, limit: Int = 6): FoodMatch =
        match(name, cooked, own, BlsIndex.of(bls), limit)

    /**
     * Treffer zu [name]. [cooked]: gegart (true), roh (false) oder egal (null) - danach richtet sich, welcher
     * Eintrag des BLS vorn steht. Der Name darf den Zustand selbst nennen ("Gekochter Reis", "Reis (gekocht)").
     */
    fun match(name: String, cooked: Boolean?, own: List<Food>, bls: BlsIndex, limit: Int = 6): FoodMatch {
        val named = prepOf(name)
        val query = words(name).filter { !isCooked(it) && !isRaw(it) }.joinToString(" ")
        val tokens = FoodSearch.tokens(query)
        if (tokens.isEmpty()) return FoodMatch(null, emptyList())
        val want = when {
            named != Prep.NONE -> named
            cooked == true -> Prep.COOKED
            cooked == false -> Prep.RAW
            else -> Prep.NONE
        }
        val anchor = FoodSearch.headToken(tokens)
        val anchorStems = FoodSearch.stems(anchor)
        val anchorSyns = FoodSearch.synonyms(anchor)
        val coreTokens = tokens.filter { it !in FoodSearch.MODIFIERS }.ifEmpty { tokens }

        fun same(word: String, includeSynonyms: Boolean): Boolean {
            if (word in anchorStems || singular(word) in anchorStems || FoodSearch.stems(word).any { it in anchorStems }) return true
            return includeSynonyms && anchorSyns.any { syn -> val head = syn.substringBefore(' '); word == head || word.startsWith(head) }
        }

        fun allCoreIn(foldedName: String, words: List<String>): Boolean = coreTokens.all { ct ->
            FoodSearch.stems(ct).any { s -> if (s != ct && s.length < 3) s in words else foldedName.contains(s) } ||
                FoodSearch.synonyms(ct).any { syn -> syn.split(' ').all { part -> foldedName.contains(part) } }
        }

        // 0 = der Grundname beginnt mit dem Gesuchten; 1 = kurzer Name, der es als ganzes Wort enthaelt; 2 = nur Wortteil / Teilmenge.
        fun level(n: String, includeSynonyms: Boolean): Int {
            val folded = FoodSearch.fold(n)
            val w = folded.split(SPLIT).filter { it.isNotEmpty() }
            if (coreTokens.size > 1 && !allCoreIn(folded, w)) return 2
            val base = w.dropWhile { isCooked(it) || isRaw(it) }.takeWhile { !isCooked(it) && !isRaw(it) }
            return when {
                (base.firstOrNull() ?: w.firstOrNull())?.let { same(it, includeSynonyms) } == true -> 0
                base.size <= 3 && base.any { same(it, includeSynonyms) } -> 1
                else -> 2
            }
        }

        val matching = own.filter { FoodSearch.matches(it.name, query) }
        val ownSure = matching.filter { level(it.name, false) == 0 }.sortedWith(
            compareBy<Food>({ penalty(prepOf(it.name), want) })
                .thenByDescending { it.favorite }.thenByDescending { it.uses }.thenBy { it.name.length }
        )
        val ownLoose = matching.filter { level(it.name, false) > 0 }.sortedWith(compareByDescending<Food> { it.favorite }.thenByDescending { it.uses })
        val seen = HashSet<String>()
        ownSure.forEach { seen.add(FoodSearch.fold(it.name)) }
        ownLoose.forEach { seen.add(FoodSearch.fold(it.name)) }
        val blsHits = Bls.search(bls, query, BLS_FETCH_LIMIT).filter { seen.add(FoodSearch.fold(it.name)) }.sortedWith(
            compareBy<BlsFood>({ level(it.name, true) }, { penalty(prepOf(it.name), want) }, { cookRank(it.name) }, { it.name.length })
        )
        val list = ArrayList<FoodCandidate>()
        ownSure.forEach { list.add(FoodCandidate(it, true, prepOf(it.name))) }
        val sureCount = ownSure.size + blsHits.count { level(it.name, true) <= 1 }
        blsHits.forEach { list.add(FoodCandidate(it.toFood(), false, prepOf(it.name))) }
        ownLoose.forEach { list.add(FoodCandidate(it, true, prepOf(it.name))) }
        val best = if (sureCount > 0) list.firstOrNull() else null
        val others = (if (best != null) list.drop(1) else list).take(limit)
        return FoodMatch(best, others)
    }

    fun itemFor(found: RecognizedFood, own: List<Food>, bls: List<BlsFood>): MealItem =
        itemFor(found, own, BlsIndex.of(bls))

    /**
     * Position fuer ein auf dem Foto erkanntes Lebensmittel: der sichere Treffer mit dessen KH je 100 g; sonst
     * der Schaetzwert des Modells, als Schaetzung gekennzeichnet (ohne Schaetzwert: 0 und ebenso gekennzeichnet).
     * Ohne Angabe gilt "gegart" - fotografiert wird, was auf dem Teller liegt.
     */
    fun itemFor(found: RecognizedFood, own: List<Food>, bls: BlsIndex): MealItem {
        val best = match(found.name, found.cooked ?: true, own, bls).best
        val grams = found.grams
            ?: best?.food?.portionGrams?.takeIf { it > 0.0 }
            ?: best?.takeUnless { it.own }?.let { DefaultPortions.gramsFor(it.food.name) }
            ?: 100.0
        if (best != null) return MealItem(best.food.name, grams, best.food.carbsPer100g, best.food.id)
        val fallbackGrams = found.grams ?: 100.0
        return MealItem(found.name, fallbackGrams, found.carbsPer100g ?: 0.0, MealItem.ESTIMATED)
    }

    private const val BLS_FETCH_LIMIT = 80
}
