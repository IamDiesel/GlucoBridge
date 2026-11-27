package de.glucobridge.app.data

import android.content.Context

/**
 * Zaehlt, was die Datenquelle bei jedem Abruf als Trendpfeil geliefert hat (Feld fehlt / Rohwert).
 * Reine Diagnose fuer den Reiter "Trend"; gespeichert werden nur Zaehler, keine Messwerte.
 */
class SensorTrendLog(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("sensor_trend_log", Context.MODE_PRIVATE)

    fun record(present: Boolean, raw: Int?) {
        val key = if (!present || raw == null) KEY_MISSING else KEY_VALUE + raw.coerceIn(0, MAX_VALUE)
        val now = System.currentTimeMillis()
        val e = p.edit()
        if (!p.contains(KEY_SINCE)) e.putLong(KEY_SINCE, now)
        e.putInt(key, p.getInt(key, 0) + 1).putString(KEY_LAST, key).putLong(KEY_LAST_AT, now).apply()
    }

    fun snapshot(): Snapshot {
        val counts = LinkedHashMap<Int, Int>()
        for (v in 0..MAX_VALUE) {
            val c = p.getInt(KEY_VALUE + v, 0)
            if (c > 0) counts[v] = c
        }
        val last = p.getString(KEY_LAST, null)
        return Snapshot(
            since = p.getLong(KEY_SINCE, 0L),
            lastAt = p.getLong(KEY_LAST_AT, 0L),
            lastMissing = last == KEY_MISSING,
            lastValue = last?.takeIf { it.startsWith(KEY_VALUE) }?.removePrefix(KEY_VALUE)?.toIntOrNull(),
            missing = p.getInt(KEY_MISSING, 0),
            counts = counts
        )
    }

    fun reset() { p.edit().clear().apply() }

    /** [counts]: Rohwert -> Anzahl Abrufe; [missing]: Abrufe ohne Pfeil-Feld. */
    data class Snapshot(
        val since: Long,
        val lastAt: Long,
        val lastMissing: Boolean,
        val lastValue: Int?,
        val missing: Int,
        val counts: Map<Int, Int>
    ) {
        val total: Int get() = missing + counts.values.sum()
    }

    private companion object {
        const val KEY_SINCE = "since"
        const val KEY_LAST = "last"
        const val KEY_LAST_AT = "last_at"
        const val KEY_MISSING = "missing"
        const val KEY_VALUE = "v"
        const val MAX_VALUE = 9
    }
}
