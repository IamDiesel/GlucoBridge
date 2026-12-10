package de.glucobridge.domain

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * MAHLZEITEN-AUSWERTUNG & KONTEXTERKENNUNG (reine Logik).
 *
 * Zu jeder Mahlzeit wird der Glukoseverlauf darum herum festgehalten ("Episode": -30 bis +360 min,
 * abwaertskompatibel zu aelteren 4h-Episoden). Aus ruhigen frueheren Faellen aehnlicher Gerichte oder
 * Hauptzutaten entsteht die ERFAHRUNGSKURVE (Mitte und 80%-Band).
 *
 * Kontextfaktoren (Sport, gestapelte Mahlzeiten, Alkohol, Krankheit, Stress, neuer Sensor) werden erkannt,
 * markiert und sauber von ruhigen Vergleichsfaellen getrennt - fuer eigene Spezialauswertungen ohne
 * Verrauschung der Regel-Kurven.
 */

/** Glukoseverlauf um eine Mahlzeit: Werte im 5-Minuten-Raster von -30 bis +360 min ([values], 0 = fehlt). */
data class Episode(val mealId: String, val mealTime: Long, val values: List<Int>) {
    /** Wert zur Mahlzeit; 0 = fehlt. */
    val start: Int get() = values.getOrElse(Episodes.ZERO) { 0 }

    /** Aenderung gegenueber dem Wert zur Mahlzeit, [minute] Minuten danach; null = fehlt. */
    fun delta(minute: Int): Int? {
        val i = Episodes.ZERO + minute / Episodes.STEP_MIN
        val v = values.getOrElse(i) { 0 }
        return if (v > 0 && start > 0) v - start else null
    }
}

/** Was nach einer Mahlzeit tatsaechlich geschah. */
data class Outcome(
    val start: Int,
    val peak: Int,
    val peakMinute: Int,
    val low: Int,
    val lowMinute: Int,
    val after2h: Int?,
    val after3h: Int?,
    val after4h: Int? = null,
    val after6h: Int? = null,
    val preTrendPerMin: Double? = null
)

object Episodes {
    const val STEP_MIN = 5
    const val PRE_MIN = 30
    const val LEGACY_POST_MIN = 240
    const val POST_MIN = 360
    /** Index des Werts zur Mahlzeit. */
    const val ZERO = PRE_MIN / STEP_MIN
    const val LEGACY_SIZE = (PRE_MIN + LEGACY_POST_MIN) / STEP_MIN + 1
    const val SIZE = (PRE_MIN + POST_MIN) / STEP_MIN + 1
    /** Zwischen zwei Messwerten wird hoechstens ueber diese Luecke hinweg verbunden. */
    private const val MAX_GAP_MS = 16L * 60_000L
    /** So viele Rasterpunkte in den ersten 4 h nach der Mahlzeit duerfen fehlen. */
    private const val MAX_MISSING = 6

    /**
     * Episode aus einer zeitlich sortierten Messreihe; null, wenn der Wert zur Mahlzeit fehlt oder der Verlauf
     * in den ersten 4 Stunden danach zu lueckenhaft ist. Punkte bis +6 h werden gefuellt, sobald sie vorliegen.
     */
    fun build(mealId: String, mealTime: Long, times: LongArray, values: IntArray): Episode? {
        if (times.isEmpty()) return null
        val out = ArrayList<Int>(SIZE)
        var coreMissing = 0
        for (i in 0 until SIZE) {
            val t = mealTime + (i - ZERO) * STEP_MIN * 60_000L
            val v = valueAt(times, values, t)
            if (v == 0 && i in ZERO until LEGACY_SIZE) coreMissing++
            out.add(v)
        }
        if (out[ZERO] == 0 || coreMissing > MAX_MISSING) return null
        return Episode(mealId, mealTime, out)
    }

    fun valueAt(times: LongArray, values: IntArray, t: Long): Int {
        var k = times.binarySearch(t)
        if (k >= 0) return values[k]
        k = -k - 1
        if (k <= 0 || k >= times.size) return 0
        val va = values[k - 1]
        val vb = values[k]
        if (va <= 0 || vb <= 0) return 0
        val ta = times[k - 1]
        val tb = times[k]
        if (tb - ta > MAX_GAP_MS) return 0
        return (va + (vb - va) * ((t - ta).toDouble() / (tb - ta))).roundToInt()
    }

    /** Episode gilt noch: die Mahlzeit gibt es und sie liegt zur selben Zeit. */
    fun valid(e: Episode, meals: Map<String, Meal>): Boolean = meals[e.mealId]?.time == e.mealTime

    /**
     * Fehlende Episoden aus einer Messreihe ergaenzen, veraltete entfernen und fruehere/unvollstaendige
     * 4h-Episoden auf 6 h erweitern, sobald echte Messwerte bis +6 h vorliegen.
     */
    fun fill(meals: List<Meal>, episodes: List<Episode>, times: LongArray, values: IntArray): Pair<List<Episode>, Int> {
        val byId = meals.associateBy { it.id }
        val kept = episodes.filter { valid(it, byId) }
        val lastTs = times.lastOrNull() ?: Long.MIN_VALUE
        val updatedList = ArrayList<Episode>(kept.size)
        val have = HashSet<String>(kept.size)
        var changes = 0

        for (e in kept) {
            have.add(e.mealId)
            val tailIncomplete = e.values.size < SIZE || (LEGACY_SIZE until SIZE).any { e.values[it] == 0 }
            val canExtend = times.isNotEmpty() && e.mealTime + POST_MIN * 60_000L <= lastTs
            val extended = if (tailIncomplete && canExtend) {
                build(e.mealId, e.mealTime, times, values)?.takeIf { ext ->
                    val oldNonZero = (LEGACY_SIZE until minOf(e.values.size, SIZE)).count { e.values[it] > 0 }
                    val newNonZero = (LEGACY_SIZE until SIZE).count { ext.values[it] > 0 }
                    e.values.size < SIZE || newNonZero > oldNonZero
                }
            } else null
            if (extended != null) {
                updatedList.add(extended)
                changes++
            } else {
                updatedList.add(e)
            }
        }

        val added = ArrayList<Episode>()
        if (times.isNotEmpty()) {
            val first = times.first()
            for (m in meals) {
                if (m.id in have || m.time < first || m.time + LEGACY_POST_MIN * 60_000L > lastTs) continue
                build(m.id, m.time, times, values)?.let { added.add(it) }
            }
        }
        if (changes == 0 && added.isEmpty() && kept.size == episodes.size) return episodes to 0
        return (updatedList + added).sortedBy { it.mealTime } to (changes + added.size)
    }

    fun outcome(e: Episode): Outcome? {
        val s = e.start
        if (s <= 0) return null
        var peak = s
        var peakMin = 0
        var low = s
        var lowMin = 0
        for (i in ZERO until e.values.size) {
            val v = e.values[i]
            if (v <= 0) continue
            val minute = (i - ZERO) * STEP_MIN
            if (v > peak) { peak = v; peakMin = minute }
            if (v < low) { low = v; lowMin = minute }
        }
        var preTrend: Double? = null
        for (idx in 0..(ZERO - 2)) {
            val vPre = e.values.getOrElse(idx) { 0 }
            if (vPre > 0) {
                val mins = (ZERO - idx) * STEP_MIN
                preTrend = (s - vPre).toDouble() / mins
                break
            }
        }
        return Outcome(
            start = s,
            peak = peak,
            peakMinute = peakMin,
            low = low,
            lowMinute = lowMin,
            after2h = e.delta(120)?.let { s + it },
            after3h = e.delta(180)?.let { s + it },
            after4h = e.delta(240)?.let { s + it },
            after6h = e.delta(360)?.let { s + it },
            preTrendPerMin = preTrend
        )
    }
}

/**
 * Erkennt automatisch Alkohol aus Mahlzeiten/Lebensmitteln sowie Sport, Mahlzeit-Ueberlagerungen,
 * Notfall-KH und gesetzte Ausnahme-Notizen.
 */
object ContextDetector {
    private val NON_ALCOHOL_PHRASES = listOf(
        "malzbier", "kinderpunsch", "weintrauben", "weintraube",
        "weinessig", "rotweinessig", "rotwein essig", "weissweinessig", "weisswein essig", "wein essig", "apfelessig",
        "weingummi", "weinblatt", "weinblaetter", "weinrebe",
        "bierhefe", "bier hefe", "bierwurst", "bier wurst", "bierschinken", "bier schinken",
        "biersauce", "biersosse", "bier sauce", "bier sosse",
        "weinsauce", "weinsosse", "rotweinsauce", "rotweinsosse", "rotwein sauce", "rotwein sosse",
        "weissweinsauce", "weissweinsosse", "weisswein sauce", "weisswein sosse",
        "rumaroma", "rum aroma", "rumkugel", "rumkugeln", "rum kugel", "rum kugeln",
        "helles brot", "helles broetchen", "helles weizenbrot", "helles baguette", "helles ciabatta",
        "helles toast", "helles mehl", "helles fleisch", "helles gebaeck", "helles brotleib", "helles broetle"
    )

    private val ALCOHOL_WORDS = setOf(
        "alkohol", "bier", "biere", "pils", "pilsner", "pilsener", "weizenbier", "weissbier", "hefeweizen",
        "helles", "koelsch", "altbier", "schwarzbier", "kellerbier", "radler", "alster", "alsterwasser",
        "starkbier", "bockbier", "ipa", "lager",
        "wein", "weine", "rotwein", "weisswein", "rosewein", "weinschorle", "weissweinschorle", "rotweinschorle",
        "apfelwein", "sekt", "prosecco", "champagner",
        "aperol", "spritz", "gin", "wodka", "vodka", "rum", "whisky", "whiskey", "bourbon",
        "tequila", "likoer", "eierlikoer", "schnaps", "obstler", "jaegermeister", "ouzo", "grappa", "cognac", "brandy",
        "cocktail", "cocktails", "mojito", "caipirinha", "longdrink", "longdrinks",
        "gluehwein", "gluhwein", "cider", "cidre", "federweisser", "sangria", "baileys", "amaretto", "campari", "martini"
    )

    private val FOLDED_NON_ALCOHOL_PHRASES: List<String> = NON_ALCOHOL_PHRASES.map { FoodSearch.fold(it) }
    private val FOLDED_ALCOHOL_WORDS: Set<String> = ALCOHOL_WORDS.map { FoodSearch.fold(it) }.toSet()
    private val FOLDED_ILLNESS_WORDS: List<String> = listOf(
        "krank", "fieber", "infekt", "erkaelt", "grippe", "corona", "covid", "magen darm"
    ).map { FoodSearch.fold(it) }
    private val FOLDED_STRESS_WORDS: List<String> = listOf(
        "stress", "pruefung", "kortisol", "adrenalin"
    ).map { FoodSearch.fold(it) }
    private val FOLDED_SENSOR_WORDS: List<String> = listOf(
        "neuer sensor", "sensorwechsel", "sensor gewechselt"
    ).map { FoodSearch.fold(it) }
    private val FOLDED_OTHER_WORD: String = FoodSearch.fold("ausnahme")

    private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val ALK_FREE_BEFORE = Regex("""\b(?:alkoholfrei\w*|0[.,]0\s*%?)\s+\p{L}+\b""", RegexOption.IGNORE_CASE)
    private val ALK_FREE_AFTER = Regex("""\b\p{L}+\s+(?:alkoholfrei\w*|0[.,]0\s*%?)\b""", RegexOption.IGNORE_CASE)

    fun containsAlcohol(text: String): Boolean {
        if (text.isBlank()) return false
        var stripped = text.lowercase().replace('-', ' ').replace('/', ' ')
        stripped = ALK_FREE_BEFORE.replace(stripped, " ")
        stripped = ALK_FREE_AFTER.replace(stripped, " ")
        var clean = " " + WORD_SPLIT.replace(FoodSearch.fold(stripped), " ").trim() + " "
        for (phrase in FOLDED_NON_ALCOHOL_PHRASES) {
            clean = clean.replace(" $phrase ", " ")
        }
        val words = clean.split(WORD_SPLIT)
        return words.any { it in FOLDED_ALCOHOL_WORDS }
    }

    fun containsAlcohol(meal: Meal, templatesById: Map<String, MealTemplate> = emptyMap()): Boolean {
        if (containsAlcohol(meal.name) || containsAlcohol(meal.note)) return true
        if (meal.items.any { item ->
                containsAlcohol(item.name) ||
                    (item.potTemplateId != null && templatesById[item.potTemplateId]?.items?.any { containsAlcohol(it.name) } == true)
            }) return true
        val tpl = meal.templateId.takeIf { it.isNotEmpty() }?.let { templatesById[it] }
        return tpl?.items?.any { containsAlcohol(it.name) } == true
    }

    fun noteTag(note: JournalNote): ContextTag? {
        if (note.tag != null) return note.tag
        val folded = WORD_SPLIT.replace(FoodSearch.fold(note.text), " ").trim()
        return when {
            containsAlcohol(note.text) -> ContextTag.ALCOHOL
            FOLDED_ILLNESS_WORDS.any { it in folded } -> ContextTag.ILLNESS
            FOLDED_STRESS_WORDS.any { it in folded } -> ContextTag.STRESS
            FOLDED_SENSOR_WORDS.any { it in folded } -> ContextTag.NEW_SENSOR
            FOLDED_OTHER_WORD in folded -> ContextTag.OTHER
            else -> null
        }
    }

    /** Alle aktiven Kontext-Tags (Notizen oder alkoholische Mahlzeiten) zum Zeitpunkt [time]. */
    fun activeContextsAt(time: Long, journal: Journal): Set<ContextTag> {
        val out = LinkedHashSet<ContextTag>()
        for (n in journal.notes) {
            val tag = noteTag(n) ?: continue
            if (time in n.time..(n.time + tag.effectWindowMs)) out.add(tag)
        }
        val templatesById = if (journal.templates.isEmpty()) emptyMap() else journal.templates.associateBy { it.id }
        for (m in journal.meals) {
            if (!containsAlcohol(m, templatesById)) continue
            if (time in (m.time - 30L * 60_000L)..(m.time + ContextTag.ALCOHOL.effectWindowMs)) {
                out.add(ContextTag.ALCOHOL)
                break
            }
        }
        return out
    }

    /** True, wenn waehrend oder kurz vor/nach [start..end] nennenswerte Bewegung lag (ohne Schlaf). */
    fun hasNearbySport(start: Long, end: Long, activities: List<ActivityEvent>, now: Long = Long.MAX_VALUE): Boolean {
        for (a in activities) {
            if (ActivityTracker.isSleep(a)) continue
            val aEnd = if (a.ongoing && now < Long.MAX_VALUE && now - a.start > ActivityTracker.TRAINING_STALE_MS) {
                a.start + ActivityTracker.TRAINING_STALE_MS
            } else {
                ActivityTracker.endOf(a, now)
            }
            val durMin = ((aEnd - a.start) / 60_000L).coerceAtLeast(0L)
            if (durMin < 10L) continue
            if (a.start <= end && aEnd >= start - 2L * 3_600_000L) return true
            if ((durMin >= 30L || a.avgHr >= 120) && aEnd in (start - 6L * 3_600_000L)..start) return true
        }
        return false
    }

    /** True, wenn innerhalb von 3 h nach [meal] eine weitere Mahlzeit oder ein nicht zu [meal] gehoerender Bolus ueberlagert. */
    fun hasMealStacking(meal: Meal, meals: List<Meal>, doses: List<InsulinDose>): Boolean {
        val wStart = meal.time + 15L * 60_000L
        val wEnd = meal.time + 180L * 60_000L
        if (meals.any { it.id != meal.id && it.carbs >= 5.0 && it.time in wStart..wEnd }) return true
        val linkedIds = MealAnalysis.dosesForMeal(meal, doses).map { it.id }.toSet()
        val bolusStart = meal.time + 20L * 60_000L
        return doses.any {
            it.kind == InsulinKind.BOLUS && it.units > 0.0 && it.id !in linkedIds && it.time in bolusStart..wEnd
        }
    }

    /** Hypo-Notfall-KH: kleine KH-Menge ohne Bolus bei niedrigem Ausgangswert. */
    fun isHypoRescue(meal: Meal, episode: Episode?, doses: List<InsulinDose>, lowTarget: Int): Boolean {
        if (episode == null || episode.start <= 0) return false
        return meal.carbs in 1.0..40.0 && MealAnalysis.bolusFor(meal, doses) <= 0.0 && episode.start <= lowTarget
    }

    /** Naehrwertsumme einer Positionsliste (Zucker, Ballaststoffe, Fett, Eiweiss, kcal, FPE). */
    fun itemsNutrition(
        items: List<MealItem>,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate> = emptyMap()
    ): MealNutrition {
        val carbs = items.sumOf { it.carbs }
        var sugar = 0.0; var fiber = 0.0; var fat = 0.0; var prot = 0.0; var kcal = 0.0
        var hasSugar = false; var hasFiber = false; var hasFat = false; var hasProt = false; var hasKcal = false
        for (item in items) {
            if (item.carbsOnly || item.grams <= 0.0) continue
            val potTpl = item.potTemplateId?.let { templatesById[it] }
            val potYield = potTpl?.yieldGrams?.takeIf { it.isFinite() && it > 0.0 }
            if (potTpl != null && potYield != null) {
                val base = itemsNutrition(potTpl.items, foodsById, emptyMap())
                val frac = item.grams / potYield
                base.sugar?.let { sugar += it * frac; hasSugar = true }
                base.fiber?.let { fiber += it * frac; hasFiber = true }
                base.fat?.let { fat += it * frac; hasFat = true }
                base.protein?.let { prot += it * frac; hasProt = true }
                base.kcal?.let { kcal += it * frac; hasKcal = true }
                continue
            }
            val f = foodsById[item.foodId] ?: continue
            val prepScale = if (!item.cooked) 1.0 else {
                f.cookFactor?.takeIf { it.isFinite() && it in 0.2..8.0 }?.let { 1.0 / it }
                    ?: if (f.carbsPer100g > 0.0) (item.carbsPer100g / f.carbsPer100g).coerceIn(0.1, 4.0) else 1.0
            }
            val factor = (item.grams / 100.0) * prepScale
            f.sugarPer100g?.let { sugar += it * factor; hasSugar = true }
            f.fiberPer100g?.let { fiber += it * factor; hasFiber = true }
            f.fatPer100g?.let { fat += it * factor; hasFat = true }
            f.proteinPer100g?.let { prot += it * factor; hasProt = true }
            f.kcalPer100g?.let { kcal += it * factor; hasKcal = true }
        }
        return MealNutrition(
            carbs = carbs,
            sugar = if (hasSugar) sugar else null,
            fiber = if (hasFiber) fiber else null,
            fat = if (hasFat) fat else null,
            protein = if (hasProt) prot else null,
            kcal = if (hasKcal) kcal else null
        )
    }

    /** Gesamtnaehrwerte einer Mahlzeit: bevorzugt gespeicherte Werte und ergaenzt fehlende aus den Zutaten. */
    fun mealNutrition(
        meal: Meal,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate> = emptyMap()
    ): MealNutrition {
        val fromItems = itemsNutrition(meal.items, foodsById, templatesById)
        return MealNutrition(
            carbs = meal.carbs,
            sugar = meal.sugar ?: fromItems.sugar,
            fiber = meal.fiber ?: fromItems.fiber,
            fat = meal.fat ?: fromItems.fat,
            protein = meal.protein ?: fromItems.protein,
            kcal = meal.kcal ?: fromItems.kcal
        )
    }

    /** Fett, Eiweiss und kcal einer Mahlzeit (entweder direkt gespeichert oder ueber verknuepfte Lebensmittel). */
    fun mealMacros(
        meal: Meal,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate> = emptyMap()
    ): Triple<Double?, Double?, Double?> {
        val n = mealNutrition(meal, foodsById, templatesById)
        return Triple(n.fat, n.protein, n.kcal)
    }
}

data class MealNutrition(
    val carbs: Double,
    val sugar: Double?,
    val fiber: Double?,
    val fat: Double?,
    val protein: Double?,
    val kcal: Double?
) {
    val fpe: Double?
        get() = if (fat != null || protein != null) ((fat ?: 0.0) * 9.0 + (protein ?: 0.0) * 4.0) / 100.0 else null

    val sugarSharePct: Int?
        get() = if (sugar != null && carbs >= 1.0) ((sugar / carbs) * 100.0).roundToInt().coerceIn(0, 100) else null
}

/**
 * Erfahrungskurve: Aenderung gegenueber dem Startwert zu den [minutes] nach der Mahlzeit - Mitte ([mid]) und
 * Band, in dem 8 von 10 frueheren Faellen lagen ([lo]..[hi]). [basis] sagt, welche Faelle zugrunde liegen.
 */
data class Reaction(
    val n: Int,
    val basis: String,
    val minutes: List<Int>,
    val mid: List<Int>,
    val lo: List<Int>,
    val hi: List<Int>,
    val peakMid: Int,
    val peakMinuteMid: Int
) {
    fun at(minute: Int): Triple<Int, Int, Int>? {
        val i = minutes.indexOf(minute)
        return if (i < 0) null else Triple(lo[i], mid[i], hi[i])
    }
}

/** Wie gut die Erfahrungskurve bisher traf ("jede Mahlzeit einmal weggelassen und aus den uebrigen geschaetzt"). */
data class ReactionCheck(
    val n: Int,
    /** Anteil der Faelle, die nach 1, 2 und 3 h im Band lagen (Soll: 0,8). */
    val inBand: Double,
    /** Mittlerer Fehler der Mitte nach 1 / 2 / 3 h in mg/dL. */
    val error: List<Int>,
    /** Zum Vergleich: mittlerer Fehler der Annahme "bleibt wie zu Beginn". */
    val errorFlat: List<Int>
)

/** Auswertung je Gericht oder dominierendem Lebensmittel. */
data class FoodReactionSummary(
    val key: String,
    val title: String,
    val isDish: Boolean,
    val totalCount: Int,
    val quietCount: Int,
    val reaction: Reaction?,
    val cases: List<MealAnalysis.Case>,
    val avgCarbs: Double,
    val avgFat: Double?,
    val avgProtein: Double?,
    val avgPeakDelta: Int,
    val avgAfter3h: Int?,
    val lateRiseCount: Int,
    val bestTimingHint: String? = null
)

/** Auswertung kleiner KH-Korrekturen bei Unterzucker (ohne Bolus). */
data class HypoRescueStats(
    val count: Int,
    val avgCarbs: Double,
    val avgRisePer10g: Int,
    val overshootPct: Int,
    val cases: List<Pair<Meal, Outcome>>
)

object MealAnalysis {
    /** Eine Bolusgabe gehoert zur Mahlzeit, wenn sie ihr zugeordnet ist oder hoechstens so weit entfernt liegt. */
    const val BOLUS_WINDOW_MS = 45L * 60_000L
    const val MIN_SAME_MEAL = 3
    const val MIN_CASES = 3
    val MINUTES: List<Int> = (0..Episodes.LEGACY_POST_MIN step 15).toList()
    val MINUTES_6H: List<Int> = (0..Episodes.POST_MIN step 15).toList()
    private val CHECK_MINUTES = listOf(60, 120, 180)

    /** Ein auswertbarer Fall: Mahlzeit mit Bolus, Verlauf und vollem Kontext. */
    class Case(
        val meal: Meal,
        val episode: Episode,
        val units: Double,
        val part: DayPart,
        val quiet: Boolean = true,
        val hasSport: Boolean = false,
        val stacked: Boolean = false,
        val contexts: Set<ContextTag> = emptySet(),
        val leadMin: Int? = null,
        val startIob: Double = 0.0,
        val preTrend: Double? = null,
        val fatGrams: Double? = null,
        val proteinGrams: Double? = null,
        val split: SplitInfo? = null
    )

    private fun minuteOfDay(ms: Long, zone: ZoneId): Int =
        Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }

    fun dosesForMeal(meal: Meal, doses: List<InsulinDose>): List<InsulinDose> = doses.filter {
        it.kind == InsulinKind.BOLUS &&
            (it.mealId == meal.id || (it.mealId.isEmpty() && abs(it.time - meal.time) <= BOLUS_WINDOW_MS))
    }.sortedBy { it.time }

    fun bolusFor(meal: Meal, doses: List<InsulinDose>): Double = dosesForMeal(meal, doses).sumOf { it.units }

    /** Spritz-Ess-Abstand (SEA) in Minuten zur ersten zugehoerigen Gabe; positiv = vor dem Essen gespritzt. */
    fun bolusLeadMinutes(meal: Meal, doses: List<InsulinDose>): Int? {
        val d = dosesForMeal(meal, doses).minByOrNull { it.time } ?: return null
        return ((meal.time - d.time) / 60_000L).toInt().coerceIn(-45, 60)
    }

    /** Split-Aufteilung einer Mahlzeit mit mindestens 2 zugehoerigen Bolusgaben. */
    fun splitInfo(meal: Meal, doses: List<InsulinDose>): SplitInfo? {
        val linked = dosesForMeal(meal, doses).filter { it.units > 0.0 }
        if (linked.size < 2) return null
        val total = linked.sumOf { it.units }
        if (total <= 0.0) return null
        val firstTime = linked.first().time
        val shares = linked.map { ((it.units / total) * 100.0).roundToInt().coerceIn(1, 99) }
        val fromMeal = linked.map { ((it.time - meal.time) / 60_000L).toInt() }
        val fromFirst = linked.map { ((it.time - firstTime) / 60_000L).toInt().coerceAtLeast(0) }
        return SplitInfo(
            partCount = linked.size,
            firstSharePct = shares.first(),
            partSharesPct = shares,
            delaysMinFromMeal = fromMeal,
            delaysMinFromFirst = fromFirst,
            totalUnits = total
        )
    }

    /** Hauptzutat einer Mahlzeit (>= 50 % der KH oder einzige benannte Zutat) als (Schluessel, Name). */
    fun primaryFoodKey(items: List<MealItem>): Pair<String, String>? {
        val named = items.filter { !it.isPlainCarbs && it.name.isNotBlank() }
        if (named.isEmpty()) return null
        val totalCarbs = items.sumOf { it.carbs }
        val main = if (named.size == 1) {
            named[0]
        } else if (totalCarbs > 0.0) {
            named.maxByOrNull { it.carbs }?.takeIf { it.carbs / totalCarbs >= 0.5 }
        } else null
        main ?: return null
        val key = if (main.foodId.isNotEmpty() && !main.isNamedCarbs && !main.isEstimated) {
            "id:${main.foodId}"
        } else {
            "nm:${FoodDedupe.canonicalKey(main.name)}"
        }
        return key to main.name.trim()
    }

    fun primaryFoodKey(meal: Meal): Pair<String, String>? = primaryFoodKey(meal.items)

    fun cases(
        journal: Journal,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Long = System.currentTimeMillis()
    ): List<Case> {
        val byId = journal.meals.associateBy { it.id }
        val foodsById = journal.foods.associateBy { it.id }
        val curve = journal.therapy.bolusCurve()
        return journal.episodes.mapNotNull { e ->
            val meal = byId[e.mealId] ?: return@mapNotNull null
            if (meal.time != e.mealTime || e.start <= 0) return@mapNotNull null
            val units = bolusFor(meal, journal.doses)
            if (units <= 0.0) return@mapNotNull null
            val contexts = ContextDetector.activeContextsAt(meal.time, journal)
            val hasSport = ContextDetector.hasNearbySport(meal.time, meal.time + 240L * 60_000L, journal.activities, now)
            val stacked = ContextDetector.hasMealStacking(meal, journal.meals, journal.doses)
            val quiet = !hasSport && !stacked && contexts.isEmpty()
            val linkedDoses = dosesForMeal(meal, journal.doses)
            val leadMin = linkedDoses.minByOrNull { it.time }
                ?.let { ((meal.time - it.time) / 60_000L).toInt().coerceIn(-45, 60) }
            val split = splitInfo(meal, journal.doses)
            val linkedIds = linkedDoses.map { it.id }.toSet()
            val startIob = curve.active(journal.doses.filter { it.id !in linkedIds }, meal.time)
            val (fat, prot, _) = ContextDetector.mealMacros(meal, foodsById)
            val out = Episodes.outcome(e)
            Case(
                meal = meal,
                episode = e,
                units = units,
                part = journal.therapy.dayPart(minuteOfDay(meal.time, zone)),
                quiet = quiet,
                hasSport = hasSport,
                stacked = stacked,
                contexts = contexts,
                leadMin = leadMin,
                startIob = startIob,
                preTrend = out?.preTrendPerMin,
                fatGrams = fat,
                proteinGrams = prot,
                split = split
            )
        }
    }

    private fun sameMeal(a: Meal, templateId: String, name: String): Boolean =
        (templateId.isNotEmpty() && a.templateId == templateId) ||
            (name.isNotBlank() && a.name.trim().equals(name.trim(), ignoreCase = true))

    private fun samePrimaryFood(a: Meal, targetKey: Pair<String, String>?): Boolean {
        targetKey ?: return false
        val aKey = primaryFoodKey(a) ?: return false
        return aKey.first == targetKey.first ||
            FoodDedupe.canonicalKey(aKey.second) == FoodDedupe.canonicalKey(targetKey.second) ||
            a.items.any { !it.isPlainCarbs && FoodDedupe.canonicalKey(it.name) == FoodDedupe.canonicalKey(targetKey.second) }
    }

    /**
     * Die Faelle, mit denen eine Mahlzeit verglichen wird - vom Engen zum Weiten, ruhige Faelle zuerst.
     * Nutzt die konfigurierte Mindestanzahl [minCases].
     */
    private fun similar(
        all: List<Case>,
        part: DayPart,
        templateId: String,
        name: String,
        primaryKey: Pair<String, String>?,
        minCases: Int,
        preferQuiet: Boolean
    ): Pair<List<Case>, String>? {
        val threshold = minCases.coerceIn(1, 20)
        fun pick(pool: List<Case>, quietLabel: String, allLabel: String): Pair<List<Case>, String>? {
            if (preferQuiet) {
                val q = pool.filter { it.quiet }
                if (q.size >= threshold) return q to quietLabel
            }
            if (pool.size >= threshold) return pool to allLabel
            return null
        }

        val same = all.filter { sameMeal(it.meal, templateId, name) }
        pick(same, "dieselbe Mahlzeit (ruhig)", "dieselbe Mahlzeit")?.let { return it }

        if (primaryKey != null) {
            val byFood = all.filter { samePrimaryFood(it.meal, primaryKey) }
            pick(byFood, "Lebensmittel „${primaryKey.second}“ (ruhig)", "Lebensmittel „${primaryKey.second}“")
                ?.let { return it }
        }

        val byPart = all.filter { it.part == part }
        pick(byPart, "Mahlzeiten ${part.label} (ruhig)", "Mahlzeiten ${part.label}")?.let { return it }

        return pick(all, "alle ruhigen Mahlzeiten", "alle Mahlzeiten")
    }

    fun quantile(sorted: List<Int>, q: Double): Int {
        if (sorted.isEmpty()) return 0
        if (sorted.size == 1) return sorted[0]
        val pos = q * (sorted.size - 1)
        val i = pos.toInt().coerceIn(0, sorted.size - 2)
        return (sorted[i] + (sorted[i + 1] - sorted[i]) * (pos - i)).roundToInt()
    }

    internal fun reactionFromDeltas(
        series: List<List<Int?>>,
        minutes: List<Int>,
        basis: String,
        outcomes: List<Outcome> = emptyList()
    ): Reaction? {
        if (series.isEmpty()) return null
        val midAll = ArrayList<Int>(minutes.size)
        val loAll = ArrayList<Int>(minutes.size)
        val hiAll = ArrayList<Int>(minutes.size)
        var lastNonEmpty = -1
        var nonEmptyBuckets = 0
        for (idx in minutes.indices) {
            val d = series.mapNotNull { it.getOrNull(idx) }.sorted()
            if (d.isEmpty()) {
                midAll.add(0); loAll.add(0); hiAll.add(0)
            } else {
                lastNonEmpty = idx
                nonEmptyBuckets++
                midAll.add(quantile(d, 0.5))
                loAll.add(quantile(d, 0.1))
                hiAll.add(quantile(d, 0.9))
            }
        }
        if (nonEmptyBuckets < 2 || lastNonEmpty < 1) return null
        val keptMinutes = minutes.subList(0, lastNonEmpty + 1).toList()
        val mid = midAll.subList(0, lastNonEmpty + 1).toList()
        val lo = loAll.subList(0, lastNonEmpty + 1).toList()
        val hi = hiAll.subList(0, lastNonEmpty + 1).toList()
        val peaks = outcomes.map { it.peak - it.start }.sorted()
        val peakMinutes = outcomes.map { it.peakMinute }.sorted()
        return Reaction(
            n = series.size,
            basis = basis,
            minutes = keptMinutes,
            mid = mid,
            lo = lo,
            hi = hi,
            peakMid = if (peaks.isEmpty()) mid.maxOrNull() ?: 0 else quantile(peaks, 0.5),
            peakMinuteMid = if (peakMinutes.isEmpty()) keptMinutes.getOrElse(mid.indices.maxByOrNull { mid[it] } ?: 0) { 0 } else quantile(peakMinutes, 0.5)
        )
    }

    private fun reaction(cases: List<Case>, basis: String): Reaction {
        val use6h = cases.size >= 2 && cases.count { it.episode.delta(300) != null } >= (cases.size + 1) / 2
        val mins = if (use6h) MINUTES_6H else MINUTES
        val midAll = ArrayList<Int>(mins.size)
        val loAll = ArrayList<Int>(mins.size)
        val hiAll = ArrayList<Int>(mins.size)
        var lastNonEmpty = -1
        for ((idx, m) in mins.withIndex()) {
            val d = cases.mapNotNull { it.episode.delta(m) }.sorted()
            if (d.isEmpty()) {
                midAll.add(0); loAll.add(0); hiAll.add(0)
            } else {
                lastNonEmpty = idx
                midAll.add(quantile(d, 0.5))
                loAll.add(quantile(d, 0.1))
                hiAll.add(quantile(d, 0.9))
            }
        }
        val endIdx = (lastNonEmpty + 1).coerceAtLeast(1)
        val outcomes = cases.mapNotNull { Episodes.outcome(it.episode) }
        val peaks = outcomes.map { it.peak - it.start }.sorted()
        val peakMinutes = outcomes.map { it.peakMinute }.sorted()
        return Reaction(
            cases.size, basis, mins.subList(0, endIdx).toList(),
            midAll.subList(0, endIdx).toList(), loAll.subList(0, endIdx).toList(), hiAll.subList(0, endIdx).toList(),
            if (peaks.isEmpty()) 0 else quantile(peaks, 0.5),
            if (peakMinutes.isEmpty()) 0 else quantile(peakMinutes, 0.5)
        )
    }

    /**
     * Erfahrungskurve fuer eine Mahlzeit oder ein Haupt-Lebensmittel zur Zeit [time].
     * [excludeMealId]: dieser Fall zaehlt nicht mit. null = zu wenige Vergleichsfaelle.
     */
    fun expected(
        journal: Journal,
        time: Long,
        templateId: String = "",
        name: String = "",
        excludeMealId: String = "",
        items: List<MealItem> = emptyList(),
        onlyQuiet: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault()
    ): Reaction? {
        val all = cases(journal, zone).filter { it.meal.id != excludeMealId }
        val part = journal.therapy.dayPart(minuteOfDay(time, zone))
        val primaryKey = primaryFoodKey(items)
        val (chosen, basis) = similar(
            all = all,
            part = part,
            templateId = templateId,
            name = name,
            primaryKey = primaryKey,
            minCases = journal.therapy.minQuietCases,
            preferQuiet = onlyQuiet
        ) ?: return null
        return reaction(chosen, basis)
    }

    /** Direkt passende fruehere Mahlzeiten (selbes Gericht oder Hauptzutat) – auch unterhalb der Mindestanzahl. */
    fun recentMatches(
        journal: Journal,
        templateId: String = "",
        name: String = "",
        items: List<MealItem> = emptyList(),
        excludeMealId: String = "",
        limit: Int = 5,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<Case> {
        val all = cases(journal, zone).filter { it.meal.id != excludeMealId }
        val primaryKey = primaryFoodKey(items)
        return all.filter { sameMeal(it.meal, templateId, name) || samePrimaryFood(it.meal, primaryKey) }
            .sortedByDescending { it.meal.time }
            .take(limit)
    }

    /** Erfahrungskurve je Tageszeit (fuer die Uebersicht); nur Tageszeiten mit genug Faellen. */
    fun byDayPart(
        journal: Journal,
        onlyQuiet: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<Pair<DayPart, Reaction>> {
        val all = cases(journal, zone)
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)
        return DayPart.entries.mapNotNull { p ->
            val partCases = all.filter { it.part == p }
            val chosen = if (onlyQuiet) partCases.filter { it.quiet }.takeIf { it.size >= minN } ?: partCases else partCases
            if (chosen.size >= minN) p to reaction(chosen, "Mahlzeiten ${p.label}") else null
        }
    }

    /** Gruppierte Auswertung pro Gericht und pro Haupt-Lebensmittel (ab 2 Faellen; Kurve ab [minQuietCases]). */
    fun byDishOrFood(
        journal: Journal,
        onlyQuiet: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<FoodReactionSummary> {
        val all = cases(journal, zone)
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)
        val templatesById = journal.templates.associateBy { it.id }

        data class Bucket(val key: String, val title: String, val isDish: Boolean, val list: MutableList<Case> = ArrayList())
        val map = LinkedHashMap<String, Bucket>()

        for (c in all) {
            val dishKey: String?
            val dishTitle: String?
            when {
                c.meal.templateId.isNotEmpty() -> {
                    dishKey = "d:${c.meal.templateId}"
                    dishTitle = templatesById[c.meal.templateId]?.name ?: c.meal.name.ifBlank { "Gericht" }
                }
                c.meal.name.isNotBlank() -> {
                    dishKey = "m:${FoodDedupe.canonicalKey(c.meal.name)}"
                    dishTitle = c.meal.name.trim()
                }
                else -> { dishKey = null; dishTitle = null }
            }
            if (dishKey != null && dishTitle != null) {
                map.getOrPut(dishKey) { Bucket(dishKey, dishTitle, isDish = true) }.list.add(c)
            }

            val pf = primaryFoodKey(c.meal)
            if (pf != null) {
                val fKey = "f:${pf.first}"
                if (dishKey == null || !FoodDedupe.canonicalKey(dishTitle ?: "").equals(FoodDedupe.canonicalKey(pf.second), ignoreCase = true)) {
                    map.getOrPut(fKey) { Bucket(fKey, pf.second, isDish = false) }.list.add(c)
                }
            }
        }

        val summaries = ArrayList<FoodReactionSummary>()
        for (b in map.values) {
            if (b.list.size < 2) continue
            val sorted = b.list.sortedByDescending { it.meal.time }
            val quietList = sorted.filter { it.quiet }
            val evalPool = if (onlyQuiet) quietList.takeIf { it.isNotEmpty() } ?: sorted else sorted
            val r = when {
                onlyQuiet && quietList.size >= minN -> reaction(quietList, b.title)
                onlyQuiet && quietList.isNotEmpty() -> null
                sorted.size >= minN -> reaction(sorted, b.title)
                else -> null
            }
            val outcomes = evalPool.mapNotNull { Episodes.outcome(it.episode) }
            val avgPeak = if (outcomes.isEmpty()) 0 else outcomes.map { it.peak - it.start }.average().roundToInt()
            val after3hVals = evalPool.mapNotNull { it.episode.delta(180) }
            val lateRises = evalPool.count { c ->
                val o = Episodes.outcome(c.episode) ?: return@count false
                val d2 = c.episode.delta(120) ?: return@count false
                val lateMax = listOfNotNull(c.episode.delta(240), c.episode.delta(300), c.episode.delta(360)).maxOrNull() ?: o.peak - o.start
                lateMax > d2 + 20 && o.peakMinute >= 150
            }
            val fats = evalPool.mapNotNull { it.fatGrams }
            val prots = evalPool.mapNotNull { it.proteinGrams }
            val bestCase = evalPool
                .filter { it.leadMin != null || it.split != null }
                .minByOrNull { c ->
                    val o = Episodes.outcome(c.episode)
                    val peakScore = kotlin.math.abs(o?.let { it.peak - it.start } ?: 999)
                    val lateScore = kotlin.math.abs((c.episode.delta(240) ?: c.episode.delta(180)) ?: 0)
                    peakScore + lateScore
                }
            val timingHint = when {
                bestCase != null -> buildList {
                    bestCase.leadMin?.let { sea -> add(if (sea == 0) "SEA 0 min" else if (sea > 0) "SEA $sea min" else "${-sea} min danach") }
                    bestCase.split?.let { s -> add("Split ${BolusSplitSpec.humanLabel(s.toSpec())}") }
                }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                lateRises >= 2 -> "Häufig Spätanstieg · Split testen"
                else -> null
            }
            summaries.add(
                FoodReactionSummary(
                    key = b.key,
                    title = b.title,
                    isDish = b.isDish,
                    totalCount = sorted.size,
                    quietCount = quietList.size,
                    reaction = r,
                    cases = sorted,
                    avgCarbs = sorted.map { it.meal.carbs }.average(),
                    avgFat = if (fats.isEmpty()) null else fats.average(),
                    avgProtein = if (prots.isEmpty()) null else prots.average(),
                    avgPeakDelta = avgPeak,
                    avgAfter3h = if (after3hVals.isEmpty()) null else after3hVals.average().roundToInt(),
                    lateRiseCount = lateRises,
                    bestTimingHint = timingHint
                )
            )
        }
        return summaries.sortedWith(compareByDescending<FoodReactionSummary> { it.quietCount }.thenByDescending { it.totalCount }.thenBy { it.title.lowercase() })
    }

    /** Auswertung kleiner Hypo-KH ohne Bolus: wie stark heben 10 g KH an, und wie oft schiesst es danach hoch? */
    fun hypoRescues(journal: Journal, lowTarget: Int, highTarget: Int = 180): HypoRescueStats? {
        val byId = journal.meals.associateBy { it.id }
        val pairs = journal.episodes.mapNotNull { e ->
            val m = byId[e.mealId] ?: return@mapNotNull null
            if (m.time != e.mealTime) return@mapNotNull null
            if (!ContextDetector.isHypoRescue(m, e, journal.doses, lowTarget)) return@mapNotNull null
            val o = Episodes.outcome(e) ?: return@mapNotNull null
            m to o
        }
        if (pairs.size < 2) return null
        val avgCarbs = pairs.map { it.first.carbs }.average()
        val rises = pairs.map { (m, o) -> (o.peak - o.start) / (m.carbs / 10.0).coerceAtLeast(0.1) }
        val overshoots = pairs.count { it.second.peak > highTarget }
        return HypoRescueStats(
            count = pairs.size,
            avgCarbs = avgCarbs,
            avgRisePer10g = rises.average().roundToInt(),
            overshootPct = (overshoots * 100.0 / pairs.size).roundToInt(),
            cases = pairs.sortedByDescending { it.first.time }
        )
    }

    /** Selbstpruefung: jede Mahlzeit einmal weglassen, aus den uebrigen schaetzen, mit dem Verlauf vergleichen. */
    fun selfCheck(journal: Journal, zone: ZoneId = ZoneId.systemDefault()): ReactionCheck? {
        val all = cases(journal, zone)
        val minN = journal.therapy.minQuietCases.coerceIn(1, 20)
        if (all.size < minN + 1) return null
        var inBand = 0; var total = 0
        val err = DoubleArray(CHECK_MINUTES.size); val flat = DoubleArray(CHECK_MINUTES.size); val count = IntArray(CHECK_MINUTES.size)
        var used = 0
        for (c in all) {
            val rest = all.filter { it !== c }
            val (chosen, basis) = similar(
                all = rest,
                part = c.part,
                templateId = c.meal.templateId,
                name = c.meal.name,
                primaryKey = primaryFoodKey(c.meal),
                minCases = minN,
                preferQuiet = true
            ) ?: continue
            val r = reaction(chosen, basis)
            used++
            CHECK_MINUTES.forEachIndexed { k, m ->
                val actual = c.episode.delta(m) ?: return@forEachIndexed
                val (lo, mid, hi) = r.at(m) ?: return@forEachIndexed
                total++
                if (actual in lo..hi) inBand++
                err[k] += abs(actual - mid).toDouble()
                flat[k] += abs(actual).toDouble()
                count[k]++
            }
        }
        if (total == 0) return null
        return ReactionCheck(
            used, inBand.toDouble() / total,
            CHECK_MINUTES.indices.map { if (count[it] == 0) 0 else (err[it] / count[it]).roundToInt() },
            CHECK_MINUTES.indices.map { if (count[it] == 0) 0 else (flat[it] / count[it]).roundToInt() }
        )
    }
}

/** Ein deutlicher Anstieg, zu dem im Tagebuch keine Mahlzeit steht. */
data class Rise(val start: Long, val startValue: Int, val peak: Long, val peakValue: Int) {
    val delta: Int get() = peakValue - startValue
}

/**
 * Anstiege ohne Eintrag finden - Hinweis auf vergessene Mahlzeiten. Fehlende Eintraege sind der Hauptgrund,
 * warum sich aus dem Tagebuch bisher wenig lernen laesst; darum fragt die App hier nach.
 */
object UnexplainedRises {
    /** Mindestens so viel Anstieg ... */
    const val MIN_RISE = 50
    /** ... innerhalb dieser Zeit. */
    const val WINDOW_MS = 90L * 60_000L
    /** Eine Mahlzeit erklaert einen Anstieg, wenn sie hoechstens so lange vor seinem Beginn liegt (oder in ihm). */
    const val MEAL_BEFORE_MS = 90L * 60_000L
    private const val MAX_GAP_MS = 20L * 60_000L

    fun find(times: LongArray, values: IntArray, meals: List<Meal>, from: Long): List<Rise> {
        val out = ArrayList<Rise>()
        val mealTimes = meals.map { it.time }.sorted()
        var i = times.indexOfFirst { it >= from }
        if (i < 0) return out
        while (i < times.size) {
            var peak = i
            var k = i + 1
            while (k < times.size && times[k] - times[i] <= WINDOW_MS && times[k] - times[k - 1] <= MAX_GAP_MS) {
                if (values[k] > values[peak]) peak = k
                k++
            }
            if (values[peak] - values[i] < MIN_RISE) { i++; continue }
            while (peak + 1 < times.size && times[peak + 1] - times[peak] <= MAX_GAP_MS && values[peak + 1] >= values[peak]) peak++
            var low = i
            for (m in i..peak) if (values[m] <= values[low]) low = m
            if (values[peak] - values[low] >= MIN_RISE) {
                val a = times[low] - MEAL_BEFORE_MS
                val b = times[peak]
                if (mealTimes.none { it in a..b }) out.add(Rise(times[low], values[low], times[peak], values[peak]))
            }
            i = peak + 1
        }
        return out
    }
}
