package de.glucobridge.domain

import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * BEWEGUNG AUS DEN MELDUNGEN DER UHR (reine Logik). Die Uhr schickt Pakete mit Zustand (ruhig / Training /
 * schlaeft, samt Zeitpunkt des Wechsels), Puls und dem Schrittzaehler des Tages. Daraus entstehen
 * Bewegungs-Eintraege im Tagebuch:
 *   Training - solange die Uhr "Training" meldet (ein Sportprogramm laeuft)
 *   Schlaf   - solange sie "schlaeft" meldet
 *   Gehen    - aus dem Schrittzaehler: zuegiges Gehen ueber mindestens zehn Minuten, auch ohne Sportprogramm
 * Ein laufender Eintrag hat end = 0. Nur beschreibend: Alarme und Vorschau nutzen das hier noch nicht.
 */

/** Ein Paket der Uhr, wie es am Handy ankommt. [prevSteps]/[prevStepsAt] = Schrittstand des Pakets davor (-1 = keiner). */
data class WatchPacket(
    val state: String,
    val since: Long,
    val exercise: String,
    val hr: Int,
    val hrAt: Long,
    val steps: Long,
    val stepsAt: Long,
    val prevSteps: Long,
    val prevStepsAt: Long,
    val receivedAt: Long
)

object ActivityTracker {
    const val TYPE_SLEEP = "Schlaf"
    const val TYPE_WALK = "Gehen"
    const val TYPE_TRAINING = "Training"

    /** Kennungen der von der Uhr erzeugten Eintraege; von Hand angelegte tragen eine andere. */
    const val WATCH = "uhr-"
    private const val TRAINING = WATCH + "t-"
    private const val SLEEP = WATCH + "s-"
    private const val WALK = WATCH + "w-"

    /** Schritte je Minute: ab hier beginnt "Gehen", darunter endet es (dazwischen laeuft es weiter). */
    const val WALK_ON = 70.0
    const val WALK_OFF = 40.0
    /** Kuerzere Abschnitte werden verworfen. */
    const val WALK_MIN_MS = 10L * 60_000L
    const val TRAINING_MIN_MS = 3L * 60_000L
    const val SLEEP_MIN_MS = 30L * 60_000L
    /** Kommt so lange nichts mehr, gilt ein laufender Eintrag als beendet (zum Zeitpunkt der letzten Meldung). */
    const val TRAINING_STALE_MS = 6L * 60 * 60_000L
    const val SLEEP_STALE_MS = 16L * 60 * 60_000L
    const val WALK_STALE_MS = 30L * 60_000L
    /** Abschnitte mit hoechstens dieser Luecke gehoeren zusammen. */
    const val JOIN_MS = 3L * 60_000L
    /** Zwei Schrittstaende taugen fuer ein Tempo, wenn sie so weit auseinanderliegen. */
    private const val STEP_SPAN_MIN = 1.0
    private const val STEP_SPAN_MAX = 20.0

    fun isFromWatch(e: ActivityEvent): Boolean = e.id.startsWith(WATCH)
    fun isSleep(e: ActivityEvent): Boolean = e.id.startsWith(SLEEP) || e.type == TYPE_SLEEP

    /** Ende eines Eintrags fuer Anzeige und Rechnung: bei laufenden die letzte Meldung bzw. [now]. */
    fun endOf(e: ActivityEvent, now: Long): Long = when {
        e.end > 0L -> e.end
        e.id.startsWith(WALK) -> maxOf(e.lastAt, e.start)
        else -> maxOf(now, e.start)
    }

    /** Art des Trainings aus dem Rohtext der Uhr (z. B. "ExerciseType(name=WALKING)"). */
    fun exerciseName(raw: String): String {
        val name = Regex("name=([A-Za-z0-9_]+)").find(raw)?.groupValues?.get(1) ?: raw.trim()
        return when (name.uppercase()) {
            "", "UNKNOWN", "WORKOUT", "OTHER_WORKOUT" -> TYPE_TRAINING
            "WALKING" -> "Gehen (Training)"
            "RUNNING", "RUNNING_TREADMILL" -> "Laufen"
            "BIKING", "BIKING_STATIONARY" -> "Radfahren"
            "HIKING" -> "Wandern"
            "SWIMMING_POOL", "SWIMMING_OPEN_WATER" -> "Schwimmen"
            "STRENGTH_TRAINING", "WEIGHTLIFTING" -> "Krafttraining"
            "BOXING" -> "Boxen"
            "MARTIAL_ARTS" -> "Kampfsport"
            "YOGA" -> "Yoga"
            "HIGH_INTENSITY_INTERVAL_TRAINING" -> "Intervalltraining"
            "TENNIS", "BADMINTON", "SQUASH", "TABLE_TENNIS", "RACQUETBALL" -> "Schlägersport"
            else -> name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }.take(30)
        }
    }

    private fun minFor(e: ActivityEvent): Long = when {
        e.id.startsWith(SLEEP) -> SLEEP_MIN_MS
        e.id.startsWith(WALK) -> WALK_MIN_MS
        else -> TRAINING_MIN_MS
    }

    private fun staleFor(e: ActivityEvent): Long = when {
        e.id.startsWith(SLEEP) -> SLEEP_STALE_MS
        e.id.startsWith(WALK) -> WALK_STALE_MS
        else -> TRAINING_STALE_MS
    }

    /**
     * Ein Paket einarbeiten. Liefert die neue Liste - oder dieselbe Instanz, wenn sich nichts aendert.
     * Dasselbe Paket zweimal aendert beim zweiten Mal nichts.
     */
    fun apply(activities: List<ActivityEvent>, p: WatchPacket): List<ActivityEvent> {
        val list = activities.toMutableList()
        var changed = false

        fun open(prefix: String): ActivityEvent? = list.lastOrNull { it.end == 0L && it.id.startsWith(prefix) }
        fun replace(e: ActivityEvent) {
            val i = list.indexOfFirst { it.id == e.id }
            if (i >= 0 && list[i] != e) { list[i] = e; changed = true }
        }
        // Schliessen: zu kurze Abschnitte fallen ganz weg.
        fun close(e: ActivityEvent, end: Long) {
            val stop = maxOf(end, e.start)
            if (stop - e.start < minFor(e)) list.removeAll { it.id == e.id } else replace(e.copy(end = stop))
            changed = true
        }

        // 1) Laufende Eintraege, zu denen lange nichts mehr kam.
        for (e in list.filter { it.end == 0L && it.id.startsWith(WATCH) }) {
            val last = maxOf(e.lastAt, e.start)
            if (p.receivedAt - last > staleFor(e)) close(e, last)
        }

        // 2) Zustand der Uhr. "" und UNKNOWN sagen nichts aus - dann bleibt alles, wie es ist.
        val prefix = when (p.state) {
            "EXERCISE" -> TRAINING
            "ASLEEP" -> SLEEP
            "PASSIVE" -> ""
            else -> null
        }
        if (prefix != null) {
            val start = if (p.since > 0L) p.since else p.receivedAt
            for (kind in listOf(TRAINING, SLEEP)) {
                val o = open(kind) ?: continue
                // Anderer Zustand - oder derselbe mit neuem Beginn: der alte Abschnitt ist zu Ende.
                if (kind != prefix || abs(o.start - start) > JOIN_MS) close(o, if (p.since > o.start) p.since else maxOf(o.lastAt, o.start))
            }
            if (prefix.isNotEmpty()) {
                val o = open(prefix)
                if (o != null) {
                    replace(o.copy(lastAt = maxOf(o.lastAt, p.receivedAt)))
                } else {
                    val id = prefix + (start / 60_000L)
                    // Steht der Abschnitt schon abgeschlossen im Bestand, ist das Paket alt - nicht wieder oeffnen.
                    if (list.none { it.id == id }) {
                        if (prefix == TRAINING) open(WALK)?.let { close(it, minOf(start, maxOf(it.lastAt, it.start))) }
                        val type = if (prefix == SLEEP) TYPE_SLEEP else exerciseName(p.exercise)
                        list.add(ActivityEvent(id, start, 0L, type, lastAt = p.receivedAt))
                        changed = true
                    }
                }
            }
        }

        // 3) Puls: Mittel und Hoechstwert der laufenden Eintraege (jede Messung zaehlt einmal).
        if (p.hr > 0 && p.hrAt > 0L) {
            for (o in list.filter { it.end == 0L && it.id.startsWith(WATCH) }) {
                if (p.hrAt < o.start || p.hrAt <= o.hrAt) continue
                val n = o.samples + 1
                replace(o.copy(avgHr = ((o.avgHr.toLong() * o.samples + p.hr) / n.toDouble()).roundToInt(), maxHr = maxOf(o.maxHr, p.hr), samples = n, hrAt = p.hrAt))
            }
        }

        // 4) Gehen aus dem Schrittzaehler - nicht waehrend eines Trainings (das zaehlt schon).
        if (open(TRAINING) == null && p.steps >= 0L && p.prevSteps >= 0L && p.stepsAt > p.prevStepsAt && p.prevStepsAt > 0L) {
            val minutes = (p.stepsAt - p.prevStepsAt) / 60_000.0
            val delta = p.steps - p.prevSteps            // negativ: der Tageszaehler wurde zurueckgesetzt
            val w = open(WALK)
            if (minutes in STEP_SPAN_MIN..STEP_SPAN_MAX && delta >= 0L) {
                val rate = delta / minutes
                when {
                    w != null && p.stepsAt <= w.lastAt -> {}                       // schon verarbeitet
                    rate >= WALK_ON && w != null && p.prevStepsAt - w.lastAt <= JOIN_MS -> replace(w.copy(lastAt = p.stepsAt))
                    rate >= WALK_ON -> {
                        w?.let { close(it, maxOf(it.lastAt, it.start)) }
                        val id = WALK + (p.prevStepsAt / 60_000L)
                        if (list.none { it.id == id }) { list.add(ActivityEvent(id, p.prevStepsAt, 0L, TYPE_WALK, lastAt = p.stepsAt)); changed = true }
                    }
                    w == null -> {}
                    rate < WALK_OFF -> close(w, maxOf(w.lastAt, w.start))
                    else -> replace(w.copy(lastAt = p.stepsAt))                    // dazwischen: laeuft weiter
                }
            } else if (w != null && minutes > STEP_SPAN_MAX) {
                close(w, maxOf(w.lastAt, w.start))
            }
        }

        return if (changed) list.sortedBy { it.start } else activities
    }
}

/** Ein Abschnitt Bewegung fuers Glukose-Diagramm. */
data class ChartSpan(val start: Long, val end: Long, val sleep: Boolean)
