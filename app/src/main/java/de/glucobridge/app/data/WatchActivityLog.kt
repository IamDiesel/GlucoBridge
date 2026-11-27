package de.glucobridge.app.data

import android.content.Context

/**
 * Was die Uhr ueber Bewegung und Training meldet (Pfad /activity): aktueller Stand und die letzten Pakete
 * mit Ankunftszeit. Erster Versuch - dient dazu, zu sehen, wie schnell und zuverlaessig die Uhr meldet,
 * bevor Vorschau und Extremlinie darauf aufbauen.
 */
class WatchActivityLog(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("watch_activity", Context.MODE_PRIVATE)

    /** [state]: PASSIVE (ruhig) / EXERCISE (Training) / ASLEEP (schlaeft) / UNKNOWN / "" (noch nichts). */
    data class Current(
        val state: String, val since: Long, val exercise: String,
        val hr: Int, val hrAt: Long, val steps: Long, val stepsAt: Long,
        val receivedAt: Long, val sentAt: Long
    )

    data class Event(
        val receivedAt: Long, val reason: String, val urgent: Boolean, val state: String, val since: Long,
        val hr: Int, val hrAt: Long, val sentAt: Long
    )

    class Snapshot(val current: Current?, val events: List<Event>, val total: Int, val firstAt: Long)

    @Synchronized
    fun record(
        state: String, since: Long, exercise: String, hr: Int, hrAt: Long, steps: Long, stepsAt: Long,
        reason: String, urgent: Boolean, sentAt: Long, receivedAt: Long = System.currentTimeMillis()
    ): Boolean {
        // Dasselbe Paket kann mehrfach zugestellt werden (dann false).
        if (sentAt != 0L && sentAt == prefs.getLong("sentAt", 0L)) return false
        val line = listOf(receivedAt, reason, if (urgent) 1 else 0, state, since, hr, hrAt, sentAt).joinToString(",")
        val events = (prefs.getString("events", "").orEmpty().split(';').filter { it.isNotBlank() } + line).takeLast(MAX_EVENTS)
        val edit = prefs.edit()
            .putString("state", state).putLong("since", since).putString("exercise", exercise)
            .putInt("hr", hr).putLong("hrAt", hrAt).putLong("steps", steps).putLong("stepsAt", stepsAt)
            .putLong("receivedAt", receivedAt).putLong("sentAt", sentAt)
            .putString("events", events.joinToString(";"))
            .putInt("total", prefs.getInt("total", 0) + 1)
        if (prefs.getLong("firstAt", 0L) == 0L) edit.putLong("firstAt", receivedAt)
        edit.apply()
        return true
    }

    fun snapshot(): Snapshot {
        val receivedAt = prefs.getLong("receivedAt", 0L)
        val current = if (receivedAt == 0L) null else Current(
            prefs.getString("state", "").orEmpty(), prefs.getLong("since", 0L), prefs.getString("exercise", "").orEmpty(),
            prefs.getInt("hr", 0), prefs.getLong("hrAt", 0L), prefs.getLong("steps", -1L), prefs.getLong("stepsAt", 0L),
            receivedAt, prefs.getLong("sentAt", 0L)
        )
        val events = prefs.getString("events", "").orEmpty().split(';').mapNotNull { line ->
            val p = line.split(',')
            if (p.size != 8) return@mapNotNull null
            runCatching {
                Event(p[0].toLong(), p[1], p[2] == "1", p[3], p[4].toLong(), p[5].toInt(), p[6].toLong(), p[7].toLong())
            }.getOrNull()
        }
        return Snapshot(current, events, prefs.getInt("total", 0), prefs.getLong("firstAt", 0L))
    }

    fun reset() {
        prefs.edit().clear().apply()
    }

    private companion object { const val MAX_EVENTS = 60 }
}
