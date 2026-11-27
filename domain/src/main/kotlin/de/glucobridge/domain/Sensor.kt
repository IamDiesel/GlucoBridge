package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * SENSORSTOERUNGEN UND WERTELUECKEN (reine Logik, ohne Android).
 *
 * Zwei Dinge, die ein Sensor nebenbei tut und die mit dem Stoffwechsel nichts zu tun haben:
 *  A) Einbrueche: der Live-Wert sackt kurz ab (z. B. Druck auf den Sensor im Liegen) und erholt sich
 *     schlagartig. Der Server liefert fuer dieselbe Zeit spaeter geglaettete Verlaufspunkte ohne den Einbruch.
 *  B) Luecken: in schnellen Phasen meldet der Sensor minutenlang gar nichts.
 *
 * Grundsatz: Alarme werden NIE automatisch unterdrueckt. Der aktuelle Wert bleibt immer der gemessene.
 * Bereinigt wird nur, was zurueckliegt - fuer Pfeil, Vorschau, Kennzahlen und das Lernen.
 */

/** Warum ein Tief vermutlich nicht echt war: Server hat nachtraeglich korrigiert / Form (Einbruch + sofortige Erholung). */
enum class LowHint { NONE, SERVER, SHAPE }

/** Entscheidung des Nutzers zu einem Tief. */
enum class LowVerdict { OPEN, FALSE_ALARM, REAL }

/** Gespeicherte Entscheidung: gilt fuer alle Werte im Zeitfenster. */
data class LowDecision(val startTs: Long, val endTs: Long, val verdict: LowVerdict)

/**
 * Ein Tief-Ereignis aus den gemessenen (rohen) Live-Werten.
 * [startTs]..[endTs] reicht von der Schulter vor dem Abfall bis zur Schulter nach der Erholung.
 * [raw] = gemessene Werte rund um das Ereignis, [corrected] = dieselben Zeitpunkte, wie sie als Fehlalarm
 * aussaehen (Vorschau). [correctedMin] = tiefster Wert nach Korrektur (null ohne Hinweis).
 */
data class LowEvent(
    val startTs: Long,
    val endTs: Long,
    val minTs: Long,
    val minValue: Int,
    val limit: Int,
    val hint: LowHint,
    val verdict: LowVerdict,
    val correctedMin: Int?,
    val ongoing: Boolean,
    val raw: List<GlucoseReading>,
    val corrected: List<GlucoseReading>
)

/** Speicher fuer die Entscheidungen (klein; in der App: SharedPreferences). */
interface LowDecisionStore {
    suspend fun load(): List<LowDecision>
    suspend fun save(decisions: List<LowDecision>)
}

/** Ohne Persistenz (Tests, Vorgabe). */
class MemoryLowDecisionStore : LowDecisionStore {
    private var list: List<LowDecision> = emptyList()
    override suspend fun load(): List<LowDecision> = list
    override suspend fun save(decisions: List<LowDecision>) { list = decisions }
}

/**
 * Seit [lastValueTs] kam kein neuer Wert - festgestellt bei einem Abrufversuch um [checkedAt] (das blosse
 * Alter eines Werts sagt nichts: zwischen zwei Abrufen altert jeder Wert).
 * [serverReachable]: der Abruf selbst klappte (der Sensor meldet nichts).
 */
data class SensorGap(val lastValueTs: Long, val checkedAt: Long, val serverReachable: Boolean)

/** Zusatz zum aktuellen Zustand: Luecke, Auffaelligkeiten, bereinigte Werte, offene Rueckfragen. */
data class SensorInfo(
    val gap: SensorGap? = null,
    /** Sehr schneller Abfall: so viele mg/dL in hoechstens 6 Minuten (null = unauffaellig). */
    val suddenDrop: Int? = null,
    /** Tiefpunkt (gemessen) eines gerade uebergangenen Einbruchs, der sich sofort erholt hat. */
    val bridgedDip: GlucoseReading? = null,
    /** Gemessene Live-Werte der letzten Minuten, die in [GlucoseState.Content.history] ersetzt wurden. */
    val replaced: List<GlucoseReading> = emptyList(),
    /** Tiefs mit Hinweis auf Fehlalarm, zu denen der Nutzer noch nichts entschieden hat. */
    val openEvents: List<LowEvent> = emptyList()
)

object SensorCleanup {
    /** Ab dieser Abweichung zwischen Live-Wert und Server-Verlauf gilt der Live-Wert als widerlegt. */
    const val CONTRADICTION_MG_DL = 15
    /** Die beiden Verlaufspunkte um einen Live-Wert duerfen hoechstens so weit auseinander liegen (Raster 5 min, ein Punkt darf fehlen). */
    const val BRACKET_MS = 11L * 60_000L
    /** Einbruch: Abfall gegenueber dem Hoechstwert der letzten 6,5 min ... */
    const val DIP_DROP_MG_DL = 20
    /** ... und Rueckkehr bis auf diesen Abstand ans Vorniveau ... */
    const val DIP_RETURN_MG_DL = 10
    const val DIP_PRE_MS = 6L * 60_000L + 30_000L
    /** ... binnen 20 Minuten. */
    const val DIP_MAX_MS = 20L * 60_000L
    /** Die Form-Regel gilt nur fuer das juengste Stueck; danach entscheiden Server oder Nutzer. */
    const val RECENT_MS = 45L * 60_000L
    /** Schulter eines Tiefs: Hoechstwert in diesem Fenster davor bzw. danach. */
    const val SHOULDER_MS = 12L * 60_000L
    const val LOW_MERGE_MS = 15L * 60_000L
    const val SUDDEN_DROP_MG_DL = 20
    private const val NONE = Int.MIN_VALUE

    class Dip(val fromIndex: Int, val toIndex: Int, val minIndex: Int)

    class Result(
        /** Verlaufspunkte und (bereinigte) Live-Werte, zeitlich sortiert. */
        val readings: List<GlucoseReading>,
        /** Gemessene Live-Werte, die ersetzt wurden. */
        val replaced: List<GlucoseReading>,
        /** Tiefpunkt (gemessen) des juengsten Einbruchs, den die Form-Regel uebergangen hat. */
        val bridgedDip: GlucoseReading?
    )

    internal class Series(val t: LongArray, val v: IntArray, val src: List<GlucoseReading>)

    internal fun split(all: List<GlucoseReading>): Pair<Series, Series> {
        val sorted = all.sortedBy { it.timestampEpochMillis }
        val hist = ArrayList<GlucoseReading>()
        val live = ArrayList<GlucoseReading>()
        var lastH = Long.MIN_VALUE
        var lastL = Long.MIN_VALUE
        for (r in sorted) {
            if (r.trend == Trend.UNKNOWN) {
                if (r.timestampEpochMillis != lastH) hist.add(r)
                lastH = r.timestampEpochMillis
            } else {
                if (r.timestampEpochMillis != lastL) live.add(r)
                lastL = r.timestampEpochMillis
            }
        }
        fun series(l: List<GlucoseReading>) =
            Series(LongArray(l.size) { l[it].timestampEpochMillis }, IntArray(l.size) { l[it].valueMgDl }, l)
        return series(hist) to series(live)
    }

    /** Server-Wert (zwischen zwei Verlaufspunkten) je Live-Wert, wo er dem Live-Wert widerspricht; sonst [NONE]. */
    internal fun serverValues(hist: Series, live: Series): IntArray {
        val out = IntArray(live.t.size) { NONE }
        val hn = hist.t.size
        var k = 0
        for (i in live.t.indices) {
            val t = live.t[i]
            while (k < hn && hist.t[k] <= t) k++
            if (k < 1 || k >= hn) continue
            val t0 = hist.t[k - 1]
            val t1 = hist.t[k]
            if (t1 - t0 > BRACKET_MS) continue
            val frac = (t - t0).toDouble() / (t1 - t0).toDouble()
            val interp = (hist.v[k - 1] + frac * (hist.v[k] - hist.v[k - 1])).roundToInt()
            if (abs(live.v[i] - interp) >= CONTRADICTION_MG_DL) out[i] = interp
        }
        return out
    }

    /** Erster Index mit t >= [time]. */
    internal fun lowerBound(t: LongArray, time: Long): Int {
        var lo = 0
        var hi = t.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (t[m] < time) lo = m + 1 else hi = m
        }
        return lo
    }

    /**
     * Einbrueche mit sofortiger Erholung im Indexbereich [from, to): Abfall >= [DIP_DROP_MG_DL] gegenueber
     * dem Hoechstwert der letzten 6,5 min, danach binnen 20 min zurueck bis auf [DIP_RETURN_MG_DL] ans Vorniveau.
     * In den eigenen Daten war das in rund 9 von 10 Faellen eine Sensorstoerung (Server-Verlauf ohne Einbruch).
     */
    fun findDips(t: LongArray, v: IntArray, from: Int, to: Int): List<Dip> {
        val dips = ArrayList<Dip>()
        var i = maxOf(from, 0)
        val end = minOf(to, t.size)
        while (i < end) {
            var a = -1
            var p = Int.MIN_VALUE
            var k = i - 1
            while (k >= 0 && t[i] - t[k] <= DIP_PRE_MS) {
                if (v[k] > p) { p = v[k]; a = k }
                k--
            }
            if (a >= 0 && p - v[i] >= DIP_DROP_MG_DL) {
                var j = i + 1
                var mi = i
                var found = -1
                while (j < end && t[j] - t[i] <= DIP_MAX_MS) {
                    if (v[j] < v[mi]) mi = j
                    if (v[j] >= p - DIP_RETURN_MG_DL) { found = j; break }
                    j++
                }
                if (found >= 0) {
                    dips.add(Dip(a, found, mi))
                    i = found
                    continue
                }
            }
            i++
        }
        return dips
    }

    /** Sehr schneller Abfall am Ende der Live-Reihe: mg/dL gegenueber dem Hoechstwert der letzten 6,5 min. */
    fun suddenDrop(t: LongArray, v: IntArray): Int? {
        val end = t.size - 1
        if (end < 1) return null
        var p = Int.MIN_VALUE
        var k = end - 1
        while (k >= 0 && t[end] - t[k] <= DIP_PRE_MS) {
            if (v[k] > p) p = v[k]
            k--
        }
        if (p == Int.MIN_VALUE) return null
        val d = p - v[end]
        return if (d >= SUDDEN_DROP_MG_DL) d else null
    }

    /**
     * Bereinigte Sicht auf die gespeicherten Werte.
     *  1. Server: Live-Werte, denen der spaeter gelieferte Verlauf um >= 15 mg/dL widerspricht, werden durch
     *     den Verlaufswert ersetzt (beide Richtungen). Der juengste Wert hat nie einen Verlaufspunkt nach sich
     *     und bleibt deshalb immer der gemessene.
     *  2. Entscheidungen: "war echt" haelt die gemessenen Werte fest (und blendet widersprechende
     *     Verlaufspunkte aus); "Fehlalarm" ohne Server-Korrektur ueberbrueckt das Fenster geradlinig.
     *  3. Form: Einbrueche mit sofortiger Erholung ab [recentFrom] werden geradlinig ueberbrueckt - damit
     *     Pfeil und Vorschau nicht auf den Einbruch hereinfallen, bevor der Server korrigiert hat.
     * [auto] = false schaltet 1 und 3 ab (Entscheidungen des Nutzers gelten immer).
     */
    fun clean(
        all: List<GlucoseReading>,
        decisions: List<LowDecision>,
        recentFrom: Long,
        auto: Boolean = true
    ): Result {
        val (hist, live) = split(all)
        val n = live.t.size
        if (n == 0) return Result(hist.src, emptyList(), null)
        val srv = serverValues(hist, live)
        val out = IntArray(n) { if (auto && srv[it] != NONE) srv[it] else live.v[it] }
        val keepRaw = BooleanArray(n)
        val histDrop = BooleanArray(hist.t.size)
        val histOut = hist.v.copyOf()

        for (d in decisions) {
            if (d.verdict == LowVerdict.OPEN) continue
            val a = lowerBound(live.t, d.startTs)
            var b = lowerBound(live.t, d.endTs + 1) - 1
            if (b >= n) b = n - 1
            if (a > b) continue
            var contradicted = false
            for (i in a..b) if (srv[i] != NONE) contradicted = true
            if (d.verdict == LowVerdict.REAL) {
                for (i in a..b) { keepRaw[i] = true; out[i] = live.v[i] }
                // Der Verlauf zeigt hier etwas anderes als gemessen: ausblenden, damit die Messung sichtbar bleibt.
                if (contradicted) {
                    var h = lowerBound(hist.t, d.startTs)
                    while (h < hist.t.size && hist.t[h] <= d.endTs) { histDrop[h] = true; h++ }
                }
            } else if (contradicted) {
                for (i in a..b) if (srv[i] != NONE) out[i] = srv[i]
            } else {
                // Der Server hat nicht korrigiert: zwischen den Schultern geradlinig ueberbruecken.
                val left = if (live.t[a] <= d.startTs) a else a - 1
                val right = if (live.t[b] >= d.endTs) b else b + 1
                if (left < 0 || right >= n || right - left < 2) continue
                val t0 = live.t[left]
                val t1 = live.t[right]
                val v0 = out[left]
                val v1 = out[right]
                fun bridge(t: Long): Int = (v0 + (t - t0).toDouble() / (t1 - t0).toDouble() * (v1 - v0)).roundToInt()
                for (i in left + 1 until right) out[i] = bridge(live.t[i])
                var h = lowerBound(hist.t, t0 + 1)
                while (h < hist.t.size && hist.t[h] < t1) { histOut[h] = bridge(hist.t[h]); h++ }
            }
        }

        var dipReading: GlucoseReading? = null
        if (auto) {
            val from = lowerBound(live.t, recentFrom)
            if (from < n) {
                for (dip in findDips(live.t, out, from, n)) {
                    var blocked = false
                    for (i in dip.fromIndex + 1 until dip.toIndex) if (keepRaw[i]) blocked = true
                    if (blocked) continue
                    val t0 = live.t[dip.fromIndex]
                    val t1 = live.t[dip.toIndex]
                    val v0 = out[dip.fromIndex]
                    val v1 = out[dip.toIndex]
                    for (i in dip.fromIndex + 1 until dip.toIndex) {
                        out[i] = (v0 + (live.t[i] - t0).toDouble() / (t1 - t0).toDouble() * (v1 - v0)).roundToInt()
                    }
                    dipReading = live.src[dip.minIndex]
                }
            }
        }

        val merged = ArrayList<GlucoseReading>(hist.t.size + n)
        val replaced = ArrayList<GlucoseReading>()
        var hi = 0
        var li = 0
        while (hi < hist.t.size || li < n) {
            val takeHist = li >= n || (hi < hist.t.size && hist.t[hi] <= live.t[li])
            if (takeHist) {
                if (!histDrop[hi]) {
                    merged.add(if (histOut[hi] == hist.v[hi]) hist.src[hi] else hist.src[hi].copy(valueMgDl = histOut[hi]))
                }
                hi++
            } else {
                if (out[li] == live.v[li]) merged.add(live.src[li])
                else {
                    merged.add(live.src[li].copy(valueMgDl = out[li]))
                    replaced.add(live.src[li])
                }
                li++
            }
        }
        return Result(merged, replaced, dipReading)
    }
}

object LowEvents {
    private const val PREVIEW_MARGIN_MS = 10L * 60_000L
    private const val CONTEXT_MS = 40L * 60_000L

    /** Grenze, ab der ein Wert als Tief zaehlt (Wert <= Grenze): Alarmgrenze, mindestens aber "unter Zielbereich". */
    fun limitFor(s: Settings): Int =
        maxOf(if (s.alarmLowEnabled) s.alarmLowMgDl else Int.MIN_VALUE, s.target.lowMgDl - 1)

    /**
     * Tief-Ereignisse ab [since] aus den gemessenen Live-Werten, aelteste zuerst. Hinweis SERVER: der Verlauf
     * des Servers liegt fuer alle Tief-Werte ueber der Grenze. Hinweis SHAPE: Einbruch mit sofortiger Erholung.
     */
    fun find(
        all: List<GlucoseReading>,
        decisions: List<LowDecision>,
        limit: Int,
        since: Long
    ): List<LowEvent> {
        val (hist, live) = SensorCleanup.split(all)
        val t = live.t
        val v = live.v
        val n = t.size
        if (n == 0) return emptyList()
        val srv = SensorCleanup.serverValues(hist, live)
        val events = ArrayList<LowEvent>()
        var i = SensorCleanup.lowerBound(t, since)
        while (i < n) {
            if (v[i] > limit) { i++; continue }
            val f = i
            var l = i
            var j = i + 1
            while (j < n && t[j] - t[l] <= SensorCleanup.LOW_MERGE_MS) {
                if (v[j] <= limit) l = j
                j++
            }
            var m = f
            for (k in f..l) if (v[k] < v[m]) m = k
            // Schultern: Hoechstwert kurz davor bzw. danach.
            var a = f
            var k = f - 1
            var best = Int.MIN_VALUE
            while (k >= 0 && t[f] - t[k] <= SensorCleanup.SHOULDER_MS) {
                if (v[k] > best) { best = v[k]; a = k }
                k--
            }
            var b = l
            k = l + 1
            best = Int.MIN_VALUE
            while (k < n && t[k] - t[l] <= SensorCleanup.SHOULDER_MS) {
                if (v[k] > best) { best = v[k]; b = k }
                k++
            }
            val startTs = t[a]
            val endTs = t[b]

            // Hinweis: hat der Server alle Tief-Werte ueber die Grenze gehoben?
            var hint = LowHint.NONE
            var correctedMin: Int? = null
            var serverMin = Int.MAX_VALUE
            var anyServer = false
            for (q in f..l) {
                if (v[q] > limit) continue
                val c = if (srv[q] != Int.MIN_VALUE) { anyServer = true; srv[q] } else v[q]
                if (c < serverMin) serverMin = c
            }
            if (anyServer && serverMin > limit) {
                hint = LowHint.SERVER
                correctedMin = serverMin
            } else {
                val from = SensorCleanup.lowerBound(t, t[f] - SensorCleanup.DIP_MAX_MS)
                val to = SensorCleanup.lowerBound(t, t[l] + SensorCleanup.DIP_MAX_MS + 1)
                for (dip in SensorCleanup.findDips(t, v, from, to)) {
                    if (dip.fromIndex >= f || dip.toIndex <= l) continue
                    val t0 = t[dip.fromIndex]
                    val t1 = t[dip.toIndex]
                    var bridgedMin = Int.MAX_VALUE
                    for (q in f..l) {
                        val bv = (v[dip.fromIndex] + (t[q] - t0).toDouble() / (t1 - t0).toDouble() *
                            (v[dip.toIndex] - v[dip.fromIndex])).roundToInt()
                        if (bv < bridgedMin) bridgedMin = bv
                    }
                    if (bridgedMin > limit) {
                        hint = LowHint.SHAPE
                        correctedMin = bridgedMin
                    }
                }
            }

            var verdict = LowVerdict.OPEN
            for (d in decisions) if (d.startTs <= endTs && d.endTs >= startTs) verdict = d.verdict

            // Vorschau: gemessen gegen "als Fehlalarm".
            val w0 = startTs - PREVIEW_MARGIN_MS
            val w1 = endTs + PREVIEW_MARGIN_MS
            val context = all.filter {
                it.timestampEpochMillis >= startTs - CONTEXT_MS && it.timestampEpochMillis <= endTs + CONTEXT_MS
            }
            val asFalse = SensorCleanup.clean(
                context, listOf(LowDecision(startTs, endTs, LowVerdict.FALSE_ALARM)), startTs - CONTEXT_MS
            ).readings.filter { it.trend != Trend.UNKNOWN && it.timestampEpochMillis in w0..w1 }
            val raw = ArrayList<GlucoseReading>()
            var q = SensorCleanup.lowerBound(t, w0)
            while (q < n && t[q] <= w1) { raw.add(live.src[q]); q++ }

            events.add(
                LowEvent(
                    startTs, endTs, t[m], v[m], limit, hint, verdict, correctedMin,
                    ongoing = l == n - 1, raw = raw, corrected = asFalse
                )
            )
            i = l + 1
        }
        return events
    }
}

/** LUECKE: keine neuen Werte. Wann anzeigen, ueberbruecken, dichter abrufen, alarmieren. */
object GapPolicy {
    /** Ab hier gilt "keine neuen Werte" (der Sensor liefert sonst jede Minute). */
    const val NOTICE_MS = 3L * 60_000L
    /** Ab hier Alarm, wenn die Lage beim letzten Wert riskant war. */
    const val ALARM_MS = 5L * 60_000L
    /** So lange wird alarmiert bzw. jede Minute nachgefragt; danach weiss der Nutzer Bescheid. */
    const val ALARM_MAX_MS = 60L * 60_000L
    /** So weit reicht die Ueberbrueckung mit der Vorschau. */
    const val BRIDGE_MAX_MIN = 15.0
    const val NEAR_LOW_MG_DL = 15
    const val REACH_MIN = 30

    fun lowLimit(s: Settings): Int = if (s.alarmLowEnabled) s.alarmLowMgDl else s.target.lowMgDl

    fun gapOf(reading: GlucoseReading, now: Long, serverReachable: Boolean): SensorGap? =
        if (now - reading.timestampEpochMillis >= NOTICE_MS) {
            SensorGap(reading.timestampEpochMillis, now, serverReachable)
        } else null

    /**
     * War die Lage beim letzten Wert riskant? Schon im Tief, oder fallend und die Tief-Grenze nah bzw. im
     * Extremfall binnen [REACH_MIN] Minuten erreichbar.
     */
    fun atRisk(s: Settings, r: GlucoseReading, info: TrendInfo?): Boolean {
        val limit = lowLimit(s)
        if (r.valueMgDl <= limit) return true
        val trend = info?.computed ?: r.trend
        if (trend != Trend.FALLING && trend != Trend.FALLING_QUICK) return false
        if (r.valueMgDl - limit <= NEAR_LOW_MG_DL) return true
        val fc = info?.forecast
        if (fc != null && fc.extreme != null) {
            val minutes = fc.extremeMinutesTo(limit)
            return minutes != null && minutes <= REACH_MIN
        }
        return r.valueMgDl - limit <= TrendConfig.EXTREME_RATE_DEFAULT * REACH_MIN
    }

    /** Gilt die Luecke [gap] (noch) fuer diesen Wert? */
    fun active(gap: SensorGap?, r: GlucoseReading): Boolean =
        gap != null && gap.lastValueTs == r.timestampEpochMillis

    /** Luecke in riskanter Lage: jede Minute nachfragen, damit der naechste Wert sofort da ist. */
    fun fastPollDue(s: Settings, r: GlucoseReading, info: TrendInfo?, gap: SensorGap?, now: Long): Boolean =
        active(gap, r) && now - r.timestampEpochMillis <= ALARM_MAX_MS && atRisk(s, r, info)

    /**
     * Alarm "keine Werte": Unterzucker-Alarm an, ein Abrufversuch mindestens 5 min nach dem letzten Wert
     * brachte nichts Neues, und die Lage war riskant.
     */
    fun alarmDue(s: Settings, r: GlucoseReading, info: TrendInfo?, gap: SensorGap?, now: Long): Boolean {
        if (!s.alarmLowEnabled || !s.gapAlarmEnabled || gap == null || !active(gap, r)) return false
        return gap.checkedAt - r.timestampEpochMillis >= ALARM_MS &&
            now - r.timestampEpochMillis <= ALARM_MAX_MS && atRisk(s, r, info)
    }
}

private fun interpolate(anchor: Int, points: List<Int>, elapsedMin: Double): Int? {
    if (elapsedMin < 0.0 || elapsedMin > GapPolicy.BRIDGE_MAX_MIN) return null
    val minutes = TrendConfig.FORECAST_MINUTES
    var t0 = 0.0
    var v0 = anchor.toDouble()
    for (i in points.indices) {
        val t1 = minutes[i].toDouble()
        val v1 = points[i].toDouble()
        if (elapsedMin <= t1) return (v0 + (elapsedMin - t0) / (t1 - t0) * (v1 - v0)).roundToInt()
        t0 = t1
        v0 = v1
    }
    return points.lastOrNull()
}

/** Ueberbrueckung: Faecher [elapsedMin] Minuten nach dem letzten Wert (unten, Mitte, oben); null jenseits von 15 min. */
fun Forecast.bandAt(elapsedMin: Double): Triple<Int, Int, Int>? {
    val low = interpolate(anchorValue, this.lo, elapsedMin) ?: return null
    val middle = interpolate(anchorValue, this.mid, elapsedMin) ?: return null
    val high = interpolate(anchorValue, this.hi, elapsedMin) ?: return null
    return Triple(low, middle, high)
}

/** Ueberbrueckung: Extremlinie [elapsedMin] Minuten nach dem letzten Wert; null ohne Extremlinie oder jenseits von 15 min. */
fun Forecast.extremeAt(elapsedMin: Double): Int? {
    val e = extreme ?: return null
    return interpolate(anchorValue, e, elapsedMin)
}
