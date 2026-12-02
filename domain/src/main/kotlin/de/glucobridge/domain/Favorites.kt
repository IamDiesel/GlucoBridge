package de.glucobridge.domain

import java.time.Instant
import java.time.ZoneId

/*
 * FAVORITEN UND LETZTE MAHLZEITEN (reine Logik) fuer den Start von "Neue Mahlzeit":
 * was zur Tageszeit passt, was zuletzt gegessen wurde, welches gespeicherte Gericht dem aehnelt, was gerade in
 * der Liste steht. Marken ([MealTag]) setzt der Nutzer; ohne Marke zaehlt, wann etwas laut Tagebuch gegessen wurde.
 */

/** Ein Vorschlag: Lebensmittel ([food]) oder Gericht ([dish]) - genau eines ist gesetzt. [count] = wie oft zu dieser Tageszeit gegessen. */
data class FavoriteEntry(val food: Food?, val dish: MealTemplate?, val count: Int = 0) {
    val name: String get() = dish?.name ?: food?.name ?: ""
    val tags: Set<MealTag> get() = dish?.tags ?: food?.tags ?: emptySet()
    val isPotRecipe: Boolean get() = dish?.isPotRecipe == true
    /** Was ein Tippen in die Liste legt. */
    val items: List<MealItem>
        get() = dish?.items ?: listOfNotNull(food?.let {
            val useCooked = it.hasCookConversion() && it.defaultCooked
            MealItem(
                it.name,
                if (it.portionGrams > 0.0) it.portionGrams else 100.0,
                it.effectiveCarbsPer100g(useCooked),
                it.id,
                cooked = useCooked
            )
        })
    val carbs: Double get() = if (dish?.isPotRecipe == true) dish.displayCarbs else items.sumOf { it.carbs }
}

/** Eine fruehere Mahlzeit als Vorschlag; [times] = wie oft diese Zusammenstellung im Tagebuch steht, [dish] = schon als Gericht gemerkt. */
data class RecentMeal(val meal: Meal, val name: String, val times: Int, val tag: MealTag, val dish: MealTemplate?)

/** Ein gespeichertes Gericht, das dem aehnelt, was in der Liste steht: [common] von [of] Positionen gleich, [missing] fehlt in der Liste. */
data class SimilarDish(val dish: MealTemplate, val common: Int, val of: Int, val missing: List<MealItem>)

object Favorites {
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val FILLER = setOf("mit", "und", "ohne", "oder", "roh", "bio", "frisch", "natur")

    /** Marke zur Uhrzeit - nach den Tageszeiten der Einstellungen. */
    fun tagAt(time: Long, therapy: TherapySettings, zone: ZoneId = ZoneId.systemDefault()): MealTag {
        val t = Instant.ofEpochMilli(time).atZone(zone)
        return when (therapy.dayPart(t.hour * 60 + t.minute)) {
            DayPart.MORNING -> MealTag.MORNING
            DayPart.NOON -> MealTag.NOON
            DayPart.EVENING -> MealTag.EVENING
        }
    }

    /** Alle Favoriten: gespeicherte Gerichte (sofern nicht abgewaehlt) und Lebensmittel mit Stern. */
    fun all(journal: Journal): List<FavoriteEntry> =
        journal.templates.filter { it.favorite }.map { FavoriteEntry(null, it) } + journal.foods.filter { it.favorite }.map { FavoriteEntry(it, null) }

    /**
     * Favoriten zur Marke [tag], die passendsten zuerst. Es zaehlt die gesetzte Marke; ein Favorit ganz ohne Marke
     * erscheint bei einer Tageszeit trotzdem, wenn er laut Tagebuch zu ihr gegessen wurde. Passt gar nichts,
     * stehen die Favoriten ohne Marke da - damit der Start nie leer ist, solange es Favoriten gibt.
     */
    fun forTag(journal: Journal, tag: MealTag, zone: ZoneId = ZoneId.systemDefault(), limit: Int = 4): List<FavoriteEntry> {
        val timed = tag == MealTag.MORNING || tag == MealTag.NOON || tag == MealTag.EVENING
        val counts = HashMap<String, Int>()
        if (timed) for (m in journal.meals) {
            if (tagAt(m.time, journal.therapy, zone) != tag) continue
            if (m.templateId.isNotEmpty()) counts.merge("d:" + m.templateId, 1, Int::plus)
            m.items.map { it.foodId }.filter { it.isNotEmpty() }.distinct().forEach { counts.merge("f:$it", 1, Int::plus) }
        }
        val scored = all(journal).map { e -> e.copy(count = counts[if (e.dish != null) "d:" + e.dish.id else "f:" + e.food?.id] ?: 0) }
        val order = compareByDescending<FavoriteEntry> { tag in it.tags }.thenByDescending { it.count }
            .thenByDescending { it.dish?.uses ?: it.food?.uses ?: 0 }.thenBy { it.name.lowercase() }
        val fitting = scored.filter { tag in it.tags || (timed && it.tags.isEmpty() && it.count > 0) }.sortedWith(order)
        if (fitting.isNotEmpty() || !timed) return fitting.take(limit)
        return scored.filter { it.tags.isEmpty() }.sortedWith(order).take(limit)
    }

    /** Suche in den Favoriten (Schreibweise egal), optional auf eine Marke beschraenkt; bei Gerichten auch in Zutaten. */
    fun search(journal: Journal, query: String, tag: MealTag?): List<FavoriteEntry> =
        all(journal).filter { entry ->
            (tag == null || tag in entry.tags) &&
                (query.isBlank() || FoodSearch.matches(entry.name, query) ||
                    entry.dish?.items?.any { FoodSearch.matches(it.name, query) } == true)
        }.sortedWith(compareByDescending<FavoriteEntry> { it.dish?.uses ?: it.food?.uses ?: 0 }.thenBy { it.name.lowercase() })

    private fun keys(name: String): Set<String> =
        FoodMatcher.baseOf(name).split(SPLIT).filter { it.length >= 4 && it !in FILLER }.toSet()

    /** Kennzeichen einer Zusammenstellung: dieselben Lebensmittel, gleich in welcher Reihenfolge und Menge. */
    fun signature(items: List<MealItem>): String = items.map { FoodSearch.fold(it.name) }.sorted().joinToString("|")

    /** Name fuer eine Mahlzeit ohne eigenen: ihre ersten Positionen. */
    fun autoName(items: List<MealItem>): String {
        val names = items.filter { !it.isPlainCarbs }.map { it.name.substringBefore(" (").substringBefore(",").trim() }.filter { it.isNotEmpty() }
        return when {
            names.isEmpty() -> "Kohlenhydrate"
            names.size <= 3 -> names.joinToString(", ")
            else -> names.take(3).joinToString(", ") + " …"
        }
    }

    /** Die letzten Mahlzeiten, neueste zuerst; gleiche Zusammenstellungen nur einmal (mit Zaehler). */
    fun recent(journal: Journal, zone: ZoneId = ZoneId.systemDefault(), limit: Int = 6): List<RecentMeal> {
        val bySignature = journal.meals.filter { it.items.isNotEmpty() }.groupBy { signature(it.items) }
        val dishes = journal.templates.associateBy { signature(it.items) }
        return bySignature.values.map { group ->
            val last = group.maxByOrNull { it.time }!!
            val dish = journal.templates.firstOrNull { it.id == last.templateId } ?: dishes[signature(last.items)]
            RecentMeal(last, dish?.name ?: last.name.ifBlank { autoName(last.items) }, group.size, tagAt(last.time, journal.therapy, zone), dish)
        }.sortedByDescending { it.meal.time }.take(limit)
    }

    /** Eine fruehere Mahlzeit als Gericht merken: Name wie gezeigt, Marke aus der Uhrzeit, auf dem Start sichtbar. */
    fun dishFrom(recent: RecentMeal, id: String): MealTemplate =
        MealTemplate(id, recent.name, recent.meal.items, tags = setOf(recent.tag), favorite = true)

    /**
     * Das gespeicherte Gericht, das der Liste am meisten aehnelt - oder null. Gleich heisst: ein gemeinsames
     * Namenswort (ohne Zustand, Mehrzahl, Fuellwoerter). Noetig: mindestens die Haelfte der Liste und zwei
     * Positionen gleich (bei einer einzigen Position: diese eine). Nennt das Foto ein Gericht ([dishName]) und
     * heisst ein gespeichertes so, genuegt eine gemeinsame Position - und es geht vor.
     */
    fun similar(items: List<MealItem>, templates: List<MealTemplate>, dishName: String = ""): SimilarDish? {
        val mine = items.filter { !it.isPlainCarbs }.map { keys(it.name) }.filter { it.isNotEmpty() }
        if (mine.isEmpty()) return null
        var best: SimilarDish? = null
        for (t in templates) {
            if (t.items.isEmpty() || signature(t.items) == signature(items)) continue
            val theirs = t.items.map { it to keys(it.name) }
            val common = mine.count { m -> theirs.any { (_, k) -> k.any { it in m } } }
            val named = dishName.isNotBlank() && (FoodSearch.matches(t.name, dishName) || FoodSearch.matches(dishName, t.name))
            if (named && common >= 1) {
                return SimilarDish(t, common, mine.size, theirs.filter { (_, k) -> mine.none { m -> k.any { it in m } } }.map { it.first })
            }
            if (common * 2 < mine.size || common < minOf(2, mine.size)) continue
            val missing = theirs.filter { (_, k) -> mine.none { m -> k.any { it in m } } }.map { it.first }
            val found = SimilarDish(t, common, mine.size, missing)
            val b = best
            if (b == null || common > b.common || (common == b.common && t.uses > b.dish.uses)) best = found
        }
        return best
    }

    /** Alle Mengen so strecken, dass die Positionen mit Gewicht zusammen [totalGrams] wiegen. */
    fun scaleTo(items: List<MealItem>, totalGrams: Double): List<MealItem> {
        val now = totalWeight(items)
        if (now <= 0.0 || totalGrams <= 0.0) return items
        val f = totalGrams / now
        return items.map { if (it.carbsOnly) it else it.copy(grams = it.grams * f) }
    }

    fun totalWeight(items: List<MealItem>): Double = items.filter { !it.carbsOnly }.sumOf { it.grams }
}
