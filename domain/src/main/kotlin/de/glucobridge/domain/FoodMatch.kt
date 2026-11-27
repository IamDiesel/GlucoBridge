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

    /** Zustand, den der Name nennt ("Broccoli gekocht", "Kartoffel geschaelt, roh"). "roh gebraten" ist gegart. */
    fun prepOf(name: String): Prep {
        val w = words(name)
        return when {
            w.any { isCooked(it) } -> Prep.COOKED
            w.any { isRaw(it) } -> Prep.RAW
            else -> Prep.NONE
        }
    }

    /** Der Name ohne Zustand und was danach kommt: gleich fuer "Broccoli roh" und "Broccoli gekocht". */
    fun baseOf(name: String): String {
        val w = words(name)
        val cut = w.indexOfFirst { isCooked(it) || isRaw(it) }
        return (if (cut >= 0) w.take(cut) else w).joinToString(" ") { singular(it) }
    }

    private fun cookRank(name: String): Int {
        val w = words(name)
        val kind = COOKED.indexOfFirst { c -> w.any { it == c } }.let { if (it < 0) 0 else it }
        // Zusammengesetztes ("... mit gerösteten Mandelblättchen") nach den schlichten Eintraegen.
        return kind + if ("mit" in w) 100 else 0
    }

    private fun penalty(prep: Prep, want: Prep): Int = when {
        want == Prep.NONE || prep == want -> 0
        prep == Prep.NONE -> 1
        else -> 2
    }

    /**
     * Der Eintrag des BLS im anderen Zustand - zu "Broccoli gekocht" also "Broccoli roh" und umgekehrt; null, wenn
     * der Name keinen Zustand nennt oder es kein Gegenstueck gibt.
     */
    fun sibling(name: String, bls: List<BlsFood>): BlsFood? {
        val prep = prepOf(name)
        if (prep == Prep.NONE) return null
        val base = baseOf(name)
        if (base.isEmpty()) return null
        val want = if (prep == Prep.RAW) Prep.COOKED else Prep.RAW
        val prefix = base.take(minOf(4, base.length))
        return bls.asSequence()
            .filter { FoodSearch.fold(it.name).startsWith(prefix) }
            .filter { prepOf(it.name) == want && baseOf(it.name) == base }
            .minWithOrNull(compareBy({ cookRank(it.name) }, { it.name.length }))
    }

    /**
     * Treffer zu [name]. [cooked]: gegart (true), roh (false) oder egal (null) - danach richtet sich, welcher
     * Eintrag des BLS vorn steht. Der Name darf den Zustand selbst nennen ("Gekochter Reis", "Reis (gekocht)").
     */
    fun match(name: String, cooked: Boolean?, own: List<Food>, bls: List<BlsFood>, limit: Int = 6): FoodMatch {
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
        val first = FoodSearch.stems(tokens[0])
        fun same(word: String): Boolean = word in first || singular(word) in first || FoodSearch.stems(word).any { it in first }
        // 0 = der Name beginnt mit dem Gesuchten; 1 = kurzer Name, der es als ganzes Wort enthaelt; 2 = nur Wortteil.
        fun level(n: String): Int {
            val w = words(n)
            val base = w.takeWhile { !isCooked(it) && !isRaw(it) }
            return when {
                w.isNotEmpty() && same(w[0]) -> 0
                base.size <= 3 && base.any { same(it) } -> 1
                else -> 2
            }
        }

        val matching = own.filter { FoodSearch.matches(it.name, query) }
        val ownSure = matching.filter { level(it.name) == 0 }.sortedWith(
            compareBy<Food> { penalty(prepOf(it.name), want) }.thenByDescending { it.favorite }.thenByDescending { it.uses }.thenBy { it.name.length }
        )
        val ownLoose = matching.filter { level(it.name) != 0 }.sortedWith(compareByDescending<Food> { it.favorite }.thenByDescending { it.uses })
        val seen = HashSet<String>()
        ownSure.forEach { seen.add(FoodSearch.fold(it.name)) }
        ownLoose.forEach { seen.add(FoodSearch.fold(it.name)) }
        val blsHits = Bls.search(bls, query, 24).filter { seen.add(FoodSearch.fold(it.name)) }.sortedWith(
            compareBy<BlsFood>({ level(it.name) }, { penalty(prepOf(it.name), want) }, { cookRank(it.name) }, { it.name.length })
        )
        val list = ArrayList<FoodCandidate>()
        ownSure.forEach { list.add(FoodCandidate(it, true, prepOf(it.name))) }
        val sureCount = ownSure.size + blsHits.count { level(it.name) <= 1 }
        blsHits.forEach { list.add(FoodCandidate(it.toFood(), false, prepOf(it.name))) }
        ownLoose.forEach { list.add(FoodCandidate(it, true, prepOf(it.name))) }
        val best = if (sureCount > 0) list.firstOrNull() else null
        val others = (if (best != null) list.drop(1) else list).take(limit)
        return FoodMatch(best, others)
    }

    /**
     * Position fuer ein auf dem Foto erkanntes Lebensmittel: der sichere Treffer mit dessen KH je 100 g; sonst
     * der Schaetzwert des Modells, als Schaetzung gekennzeichnet (ohne Schaetzwert: 0 und ebenso gekennzeichnet).
     * Ohne Angabe gilt "gegart" - fotografiert wird, was auf dem Teller liegt.
     */
    fun itemFor(found: RecognizedFood, own: List<Food>, bls: List<BlsFood>): MealItem {
        val best = match(found.name, found.cooked ?: true, own, bls).best
        val grams = found.grams ?: best?.food?.portionGrams?.takeIf { it > 0.0 } ?: 100.0
        if (best != null) return MealItem(best.food.name, grams, best.food.carbsPer100g, best.food.id)
        return MealItem(found.name, grams, found.carbsPer100g ?: 0.0, MealItem.ESTIMATED)
    }
}
