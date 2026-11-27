package de.glucobridge.domain

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * MAHLZEITEN-AUSWERTUNG (reine Logik).
 *
 * Zu jeder Mahlzeit wird der Glukoseverlauf darum herum festgehalten ("Episode"). Aus den Episoden frueherer,
 * aehnlicher Mahlzeiten entsteht die ERFAHRUNGSKURVE: wie der Wert danach meist verlief (Mitte und Band).
 *
 * Bewusst KEINE Rechnung "so viel Insulin -> so viel Abfall": in den bisherigen Daten des Nutzers erklaeren
 * eingetragene KH- und Insulinmengen die Abweichungen nicht (Dosis und KH laufen fast immer parallel, dazu
 * kommt Ungenauigkeit der Eintraege). Ein Modell mit ueblicher Insulinwirkung lag dort deutlich schlechter
 * als die schlichte Erfahrungskurve. Die Selbstpruefung [MealAnalysis.selfCheck] zeigt laufend, wie gut die
 * Erfahrungskurve trifft; daran wird spaeter auch jede kluegere Variante gemessen.
 */

/** Glukoseverlauf um eine Mahlzeit: Werte im 5-Minuten-Raster von -30 bis +240 min ([values], 0 = fehlt). */
data class Episode(val mealId: String, val mealTime: Long, val values: List<Int>) {
    /** Wert zur Mahlzeit; 0 = fehlt. */
    val start: Int get() = values.getOrElse(Episodes.ZERO) { 0 }
    /** Aenderung gegenueber dem Wert zur Mahlzeit, [minute] Minuten danach; null = fehlt. */
    fun delta(minute: Int): Int? {
        val v = values.getOrElse(Episodes.ZERO + minute / Episodes.STEP_MIN) { 0 }
        return if (v > 0 && start > 0) v - start else null
    }
}

/** Was nach einer Mahlzeit tatsaechlich geschah. */
data class Outcome(val start: Int, val peak: Int, val peakMinute: Int, val low: Int, val lowMinute: Int, val after2h: Int?, val after3h: Int?)

object Episodes {
    const val STEP_MIN = 5
    const val PRE_MIN = 30
    const val POST_MIN = 240
    /** Index des Werts zur Mahlzeit. */
    const val ZERO = PRE_MIN / STEP_MIN
    const val SIZE = (PRE_MIN + POST_MIN) / STEP_MIN + 1
    /** Zwischen zwei Messwerten wird hoechstens ueber diese Luecke hinweg verbunden. */
    private const val MAX_GAP_MS = 16L * 60_000L
    /** So viele Rasterpunkte ab der Mahlzeit duerfen fehlen. */
    private const val MAX_MISSING = 6

    /**
     * Episode aus einer zeitlich sortierten Messreihe; null, wenn der Wert zur Mahlzeit fehlt oder der Verlauf
     * danach zu lueckenhaft ist.
     */
    fun build(mealId: String, mealTime: Long, times: LongArray, values: IntArray): Episode? {
        if (times.isEmpty()) return null
        val out = ArrayList<Int>(SIZE)
        var missing = 0
        for (i in 0 until SIZE) {
            val t = mealTime + (i - ZERO) * STEP_MIN * 60_000L
            val v = valueAt(times, values, t)
            if (v == 0 && i >= ZERO) missing++
            out.add(v)
        }
        if (out[ZERO] == 0 || missing > MAX_MISSING) return null
        return Episode(mealId, mealTime, out)
    }

    private fun valueAt(times: LongArray, values: IntArray, t: Long): Int {
        var k = times.binarySearch(t)
        if (k >= 0) return values[k]
        k = -k - 1                                   // erster Wert nach t
        if (k <= 0 || k >= times.size) return 0
        val ta = times[k - 1]
        val tb = times[k]
        if (tb - ta > MAX_GAP_MS) return 0
        return (values[k - 1] + (values[k] - values[k - 1]) * ((t - ta).toDouble() / (tb - ta))).roundToInt()
    }

    /** Episode gilt noch: die Mahlzeit gibt es und sie liegt zur selben Zeit. */
    fun valid(e: Episode, meals: Map<String, Meal>): Boolean = meals[e.mealId]?.time == e.mealTime

    /**
     * Fehlende Episoden aus einer Messreihe ergaenzen und veraltete entfernen. Liefert die neue Liste und die
     * Zahl der neuen Episoden - oder dieselbe Instanz, wenn sich nichts aendert.
     */
    fun fill(meals: List<Meal>, episodes: List<Episode>, times: LongArray, values: IntArray): Pair<List<Episode>, Int> {
        val byId = meals.associateBy { it.id }
        val kept = episodes.filter { valid(it, byId) }
        val have = kept.map { it.mealId }.toHashSet()
        val added = ArrayList<Episode>()
        if (times.isNotEmpty()) {
            val first = times.first()
            val last = times.last()
            for (m in meals) {
                if (m.id in have || m.time < first || m.time + POST_MIN * 60_000L > last + MAX_GAP_MS) continue
                build(m.id, m.time, times, values)?.let { added.add(it) }
            }
        }
        if (added.isEmpty() && kept.size == episodes.size) return episodes to 0
        return (kept + added).sortedBy { it.mealTime } to added.size
    }

    fun outcome(e: Episode): Outcome? {
        val s = e.start
        if (s <= 0) return null
        var peak = s; var peakMin = 0; var low = s; var lowMin = 0
        for (i in ZERO until e.values.size) {
            val v = e.values[i]
            if (v <= 0) continue
            val minute = (i - ZERO) * STEP_MIN
            if (v > peak) { peak = v; peakMin = minute }
            if (v < low) { low = v; lowMin = minute }
        }
        return Outcome(s, peak, peakMin, low, lowMin, e.delta(120)?.let { s + it }, e.delta(180)?.let { s + it })
    }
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

object MealAnalysis {
    /** Eine Bolusgabe gehoert zur Mahlzeit, wenn sie ihr zugeordnet ist oder hoechstens so weit entfernt liegt. */
    const val BOLUS_WINDOW_MS = 45L * 60_000L
    const val MIN_SAME_MEAL = 6
    const val MIN_CASES = 8
    val MINUTES: List<Int> = (0..Episodes.POST_MIN step 15).toList()
    private val CHECK_MINUTES = listOf(60, 120, 180)

    /** Ein auswertbarer Fall: Mahlzeit mit Bolus und Verlauf. */
    class Case(val meal: Meal, val episode: Episode, val units: Double, val part: DayPart)

    private fun minuteOfDay(ms: Long, zone: ZoneId): Int = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }

    fun bolusFor(meal: Meal, doses: List<InsulinDose>): Double = doses.sumOf {
        if (it.kind == InsulinKind.BOLUS && (it.mealId == meal.id || (it.mealId.isEmpty() && abs(it.time - meal.time) <= BOLUS_WINDOW_MS))) it.units else 0.0
    }

    fun cases(journal: Journal, zone: ZoneId = ZoneId.systemDefault()): List<Case> {
        val byId = journal.meals.associateBy { it.id }
        return journal.episodes.mapNotNull { e ->
            val meal = byId[e.mealId] ?: return@mapNotNull null
            if (meal.time != e.mealTime || e.start <= 0) return@mapNotNull null
            val units = bolusFor(meal, journal.doses)
            if (units <= 0.0) return@mapNotNull null          // ohne eingetragenen Bolus nicht vergleichbar
            Case(meal, e, units, journal.therapy.dayPart(minuteOfDay(meal.time, zone)))
        }
    }

    private fun sameMeal(a: Meal, templateId: String, name: String): Boolean =
        (templateId.isNotEmpty() && a.templateId == templateId) || (name.isNotBlank() && a.name.trim().equals(name.trim(), ignoreCase = true))

    /** Die Faelle, mit denen eine Mahlzeit verglichen wird - vom Engen zum Weiten. */
    private fun similar(all: List<Case>, part: DayPart, templateId: String, name: String): Pair<List<Case>, String>? {
        val same = all.filter { sameMeal(it.meal, templateId, name) }
        if (same.size >= MIN_SAME_MEAL) return same to "dieselbe Mahlzeit"
        val byPart = all.filter { it.part == part }
        if (byPart.size >= MIN_CASES) return byPart to "Mahlzeiten ${part.label}"
        if (all.size >= MIN_CASES) return all to "alle Mahlzeiten"
        return null
    }

    private fun quantile(sorted: List<Int>, q: Double): Int {
        if (sorted.size == 1) return sorted[0]
        val pos = q * (sorted.size - 1)
        val i = pos.toInt().coerceIn(0, sorted.size - 2)
        return (sorted[i] + (sorted[i + 1] - sorted[i]) * (pos - i)).roundToInt()
    }

    private fun reaction(cases: List<Case>, basis: String): Reaction {
        val mid = ArrayList<Int>(); val lo = ArrayList<Int>(); val hi = ArrayList<Int>()
        for (m in MINUTES) {
            val d = cases.mapNotNull { it.episode.delta(m) }.sorted()
            if (d.isEmpty()) { mid.add(0); lo.add(0); hi.add(0) } else {
                mid.add(quantile(d, 0.5)); lo.add(quantile(d, 0.1)); hi.add(quantile(d, 0.9))
            }
        }
        val outcomes = cases.mapNotNull { Episodes.outcome(it.episode) }
        val peaks = outcomes.map { it.peak - it.start }.sorted()
        val peakMinutes = outcomes.map { it.peakMinute }.sorted()
        return Reaction(
            cases.size, basis, MINUTES, mid, lo, hi,
            if (peaks.isEmpty()) 0 else quantile(peaks, 0.5), if (peakMinutes.isEmpty()) 0 else quantile(peakMinutes, 0.5)
        )
    }

    /**
     * Erfahrungskurve fuer eine Mahlzeit zur Zeit [time] (mit Bolus). [excludeMealId]: dieser Fall zaehlt nicht
     * mit (beim Bearbeiten einer vorhandenen Mahlzeit). null = zu wenige Vergleichsfaelle.
     */
    fun expected(
        journal: Journal, time: Long, templateId: String = "", name: String = "", excludeMealId: String = "",
        zone: ZoneId = ZoneId.systemDefault()
    ): Reaction? {
        val all = cases(journal, zone).filter { it.meal.id != excludeMealId }
        val part = journal.therapy.dayPart(minuteOfDay(time, zone))
        val (chosen, basis) = similar(all, part, templateId, name) ?: return null
        return reaction(chosen, basis)
    }

    /** Erfahrungskurve je Tageszeit (fuer die Uebersicht); nur Tageszeiten mit genug Faellen. */
    fun byDayPart(journal: Journal, zone: ZoneId = ZoneId.systemDefault()): List<Pair<DayPart, Reaction>> {
        val all = cases(journal, zone)
        return DayPart.values().mapNotNull { p ->
            val c = all.filter { it.part == p }
            if (c.size >= MIN_CASES) p to reaction(c, "Mahlzeiten ${p.label}") else null
        }
    }

    /** Selbstpruefung: jede Mahlzeit einmal weglassen, aus den uebrigen schaetzen, mit dem Verlauf vergleichen. */
    fun selfCheck(journal: Journal, zone: ZoneId = ZoneId.systemDefault()): ReactionCheck? {
        val all = cases(journal, zone)
        if (all.size < MIN_CASES + 1) return null
        var inBand = 0; var total = 0
        val err = DoubleArray(CHECK_MINUTES.size); val flat = DoubleArray(CHECK_MINUTES.size); val count = IntArray(CHECK_MINUTES.size)
        var used = 0
        for (c in all) {
            val rest = all.filter { it !== c }
            val (chosen, basis) = similar(rest, c.part, c.meal.templateId, c.meal.name) ?: continue
            val r = reaction(chosen, basis)
            used++
            CHECK_MINUTES.forEachIndexed { k, m ->
                val actual = c.episode.delta(m) ?: return@forEachIndexed
                val (lo, mid, hi) = r.at(m) ?: return@forEachIndexed
                total++
                if (actual in lo..hi) inBand++
                err[k] += abs(actual - mid).toDouble(); flat[k] += abs(actual).toDouble(); count[k]++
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
            // Hoechster Wert im Fenster nach i - ohne ueber eine Luecke hinwegzusehen.
            var peak = i
            var k = i + 1
            while (k < times.size && times[k] - times[i] <= WINDOW_MS && times[k] - times[k - 1] <= MAX_GAP_MS) {
                if (values[k] > values[peak]) peak = k
                k++
            }
            if (values[peak] - values[i] < MIN_RISE) { i++; continue }
            // Dem Anstieg bis zu seinem Gipfel folgen (er kann ueber das Fenster hinausreichen).
            while (peak + 1 < times.size && times[peak + 1] - times[peak] <= MAX_GAP_MS && values[peak + 1] >= values[peak]) peak++
            // Beginn des Anstiegs: der tiefste Wert zwischen i und dem Gipfel.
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
