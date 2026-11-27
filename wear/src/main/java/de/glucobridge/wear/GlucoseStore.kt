package de.glucobridge.wear

import android.content.Context
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone

/** Lokaler Uhr-Cache des zuletzt gepushten Werts (fuer Tile/Complication/App). */
class GlucoseStore(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("glucose_wear", Context.MODE_PRIVATE)

    fun save(
        value: Int, trend: String, ts: Long, low: Int, high: Int, unit: String,
        mode: String = "PUSH", staleMs: Long = DEFAULT_STALE_MS
    ) {
        p.edit().putInt("value", value).putString("trend", trend).putLong("ts", ts)
            .putInt("low", low).putInt("high", high).putString("unit", unit)
            .putString("mode", mode).putLong("staleMs", staleMs).apply()
    }

    /** Alarmgrenzen vom Handy (0 = Alarm aus) - nur fuer die Linien im Verlauf. */
    fun saveAlarmLimits(low: Int, high: Int) {
        p.edit().putInt("alarmLow", low).putInt("alarmHigh", high).apply()
    }
    val alarmLow: Int get() = p.getInt("alarmLow", 0)
    val alarmHigh: Int get() = p.getInt("alarmHigh", 0)

    /** Vorschau vom Handy (gehoert zum gleichzeitig gespeicherten Wert); leer/null = keine Vorschau. */
    fun saveForecast(fan: LongArray?, extreme: LongArray?) {
        p.edit().putString("fcFan", fan?.joinToString(",") ?: "")
            .putString("fcExtreme", extreme?.joinToString(",") ?: "").apply()
    }
    fun forecast(): WatchForecast? {
        if (!has()) return null
        return WatchForecast.of(ts, value, ints(p.getString("fcFan", "")), ints(p.getString("fcExtreme", "")))
    }
    /** Aendert sich mit der Vorschau (fuer die Bild-Version der Kachel). */
    fun forecastKey(): Int = ((p.getString("fcFan", "") ?: "") + "|" + (p.getString("fcExtreme", "") ?: "")).hashCode()
    private fun ints(s: String?): IntArray =
        if (s.isNullOrBlank()) IntArray(0)
        else runCatching { s.split(',').map { it.trim().toInt() }.toIntArray() }.getOrDefault(IntArray(0))

    val value: Int get() = p.getInt("value", -1)
    val trend: String get() = p.getString("trend", "UNKNOWN") ?: "UNKNOWN"
    val ts: Long get() = p.getLong("ts", 0L)
    val low: Int get() = p.getInt("low", 70)
    val high: Int get() = p.getInt("high", 180)
    val unit: String get() = p.getString("unit", "MG_DL") ?: "MG_DL"
    val mode: String get() = p.getString("mode", "PUSH") ?: "PUSH"

    /** Ab diesem Alter gilt der Wert als veraltet (kommt vom Handy, passend zu dessen Intervallen). */
    val staleMs: Long get() = p.getLong("staleMs", DEFAULT_STALE_MS).coerceAtLeast(60_000L)

    fun has(): Boolean = value >= 0
    fun isStale(now: Long = System.currentTimeMillis()): Boolean = has() && ts > 0L && now - ts > staleMs
    fun zone(): Zone = TargetRange(low, high).zoneFor(value)
    fun display(): String =
        if (unit == GlucoseUnit.MMOL_L.name) String.format("%.1f", value / 18.0182) else value.toString()
    fun unitLabel(): String = if (unit == GlucoseUnit.MMOL_L.name) "mmol/L" else "mg/dL"

    companion object { const val DEFAULT_STALE_MS = 15L * 60_000L }
}

/**
 * Vorschau fuer 5/10/15 Minuten nach dem Messwert [anchorTs]: wahrscheinlicher Verlauf [mid],
 * ueblicher Bereich [lo]..[hi], optional die Extremlinie [extreme] (nur bei fallendem Pfeil).
 */
class WatchForecast(
    val anchorTs: Long, val anchorValue: Int,
    val mid: IntArray, val lo: IntArray, val hi: IntArray, val extreme: IntArray?
) {
    companion object {
        /** [fan] = 9 Werte (Mitte, unten, oben je 3), [extreme] = 3 Werte oder leer. */
        fun of(ts: Long, value: Int, fan: IntArray, extreme: IntArray): WatchForecast? {
            if (fan.size != 9) return null
            return WatchForecast(
                ts, value, fan.copyOfRange(0, 3), fan.copyOfRange(3, 6), fan.copyOfRange(6, 9),
                extreme.takeIf { it.size == 3 }
            )
        }
        fun of(ts: Long, value: Int, fan: LongArray?, extreme: LongArray?): WatchForecast? = of(
            ts, value,
            fan?.let { a -> IntArray(a.size) { a[it].toInt() } } ?: IntArray(0),
            extreme?.let { a -> IntArray(a.size) { a[it].toInt() } } ?: IntArray(0)
        )
    }
}

/** Stuetzstellen der Vorschau in Minuten und Breite des Zukunfts-Bereichs in den Kurven. */
internal val FC_MINUTES = intArrayOf(5, 10, 15)

/** Ab hier gilt "keine neuen Werte" (der Sensor liefert sonst jede Minute). */
internal const val GAP_NOTICE_MIN = 3.0
/** So beginnt der Titel des Alarms "keine Werte" vom Handy (siehe GlucoseAlerter in :app). */
internal const val GAP_ALARM_TITLE = "Keine Werte"

/**
 * Ueberbrueckung bei ausbleibenden Werten: Linie [points] (5/10/15 min) der Vorschau, [elapsedMin] Minuten
 * nach dem letzten Wert; null jenseits von 15 min.
 */
internal fun WatchForecast.at(points: IntArray, elapsedMin: Double): Int? {
    if (elapsedMin < 0.0 || elapsedMin > FC_MINUTES.last() || points.size != FC_MINUTES.size) return null
    var t0 = 0.0
    var v0 = anchorValue.toDouble()
    for (i in points.indices) {
        val t1 = FC_MINUTES[i].toDouble()
        val v1 = points[i].toDouble()
        if (elapsedMin <= t1) return Math.round(v0 + (elapsedMin - t0) / (t1 - t0) * (v1 - v0)).toInt()
        t0 = t1
        v0 = v1
    }
    return points.last()
}
internal const val FC_FUTURE_MIN = 17f
/** Hoechstens dieser Anteil der Kurvenbreite gehoert dem Verlauf, wenn eine Vorschau gezeichnet wird. */
internal const val FC_MAX_HISTORY_FRACTION = 0.86f
/** Aeltere Vorschauen werden nicht mehr gezeichnet (der Wert, an dem sie haengt, ist dann ueberholt). */
internal const val FC_MAX_AGE_MS = 10L * 60_000L

/** Die Vorschau gehoert nur ins Bild, wenn ihr Messwert der letzte gezeichnete Punkt ist. */
internal fun forecastFor(forecast: WatchForecast?, times: LongArray, n: Int): WatchForecast? =
    forecast?.takeIf { n >= 1 && times.size == n && kotlin.math.abs(it.anchorTs - times[n - 1]) <= 90_000L }

/** Anteil der Breite fuer den Verlauf: zeitgetreu, aber die Vorschau bekommt mindestens 14 %. */
internal fun historyFraction(times: LongArray, n: Int, hasForecast: Boolean): Float {
    if (!hasForecast) return 1f
    if (times.size != n || n < 2) return FC_MAX_HISTORY_FRACTION
    val span = (times[n - 1] - times[0]).coerceAtLeast(1L).toFloat()
    return minOf(span / (span + FC_FUTURE_MIN * 60_000f), FC_MAX_HISTORY_FRACTION)
}

/** Grau fuer veraltete Werte (statt Zonenfarbe). */
internal const val STALE_COLOR_INT = 0xFF9E9E9E.toInt()

internal fun arrowOf(trend: String): String =
    when (runCatching { Trend.valueOf(trend) }.getOrDefault(Trend.UNKNOWN)) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }

internal fun zoneColorInt(zone: Zone): Int = when (zone) {
    Zone.LOW -> 0xFFEF5350.toInt()
    Zone.HIGH -> 0xFFFFCA28.toInt()
    Zone.IN_RANGE -> 0xFF66BB6A.toInt()
}

internal fun ageShort(ts: Long): String {
    val m = (System.currentTimeMillis() - ts) / 60_000L
    return when {
        m < 1 -> "jetzt"
        m < 60 -> "vor $m min"
        else -> "vor ${m / 60} h"
    }
}
