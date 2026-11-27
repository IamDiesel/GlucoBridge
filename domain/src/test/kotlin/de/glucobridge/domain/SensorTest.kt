package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorTest {
    private val min = 60_000L
    private val t0 = 1_000_000_000_000L

    private fun live(minute: Int, value: Int) = GlucoseReading(value, Trend.STABLE, t0 + minute * min)
    private fun hist(minute: Int, value: Int) = GlucoseReading(value, Trend.UNKNOWN, t0 + minute * min)

    /** Ruhige Lage bei 110, Einbruch auf [bottom] in Minute 20..24, danach wieder 110. Ein Live-Wert je Minute. */
    private fun dipSeries(bottom: Int, until: Int = 40): List<GlucoseReading> = (0..until).map { m ->
        val v = when (m) {
            19 -> 100; 20 -> 85; 21 -> bottom; 22 -> bottom; 23 -> bottom + 6; 24 -> 95
            else -> 110
        }
        live(m, v)
    }

    private fun flatHistory(until: Int, value: Int = 110) = (0..until step 5).map { hist(it, value) }

    @Test fun server_history_replaces_contradicted_live_values() {
        val all = dipSeries(68) + flatHistory(40)
        val r = SensorCleanup.clean(all, emptyList(), recentFrom = Long.MAX_VALUE)
        val liveOut = r.readings.filter { it.trend != Trend.UNKNOWN }
        assertEquals(41, liveOut.size)
        assertEquals(110, liveOut[21].valueMgDl)
        assertEquals(110, liveOut[20].valueMgDl)
        assertEquals(100, liveOut[19].valueMgDl)          // 10 Abweichung: bleibt
        assertEquals(5, r.replaced.size)                  // 85, 68, 68, 74 und 95 (genau 15 Abweichung)
    }

    @Test fun latest_value_is_never_replaced() {
        // Der Verlauf endet vor dem juengsten Wert: ohne Punkt danach kein Vergleich.
        val all = (0..30).map { live(it, if (it == 30) 60 else 110) } + flatHistory(25)
        val r = SensorCleanup.clean(all, emptyList(), recentFrom = Long.MAX_VALUE)
        assertEquals(60, r.readings.last().valueMgDl)
        assertTrue(r.replaced.isEmpty())
    }

    @Test fun cleanup_can_be_switched_off() {
        val all = dipSeries(68) + flatHistory(40)
        val r = SensorCleanup.clean(all, emptyList(), recentFrom = 0L, auto = false)
        assertTrue(r.replaced.isEmpty())
        assertEquals(68, r.readings.filter { it.trend != Trend.UNKNOWN }[21].valueMgDl)
    }

    @Test fun real_verdict_keeps_measured_values_and_hides_contradicting_history() {
        val all = dipSeries(68) + flatHistory(40)
        val d = LowDecision(t0 + 18 * min, t0 + 25 * min, LowVerdict.REAL)
        val r = SensorCleanup.clean(all, listOf(d), recentFrom = 0L)
        val liveOut = r.readings.filter { it.trend != Trend.UNKNOWN }
        assertEquals(68, liveOut[21].valueMgDl)
        assertTrue(r.replaced.isEmpty())
        // Verlaufspunkte bei Minute 20 und 25 liegen im Fenster und sind ausgeblendet.
        assertEquals(7, r.readings.count { it.trend == Trend.UNKNOWN })
    }

    @Test fun dip_with_instant_recovery_is_bridged_without_server_history() {
        val all = dipSeries(68, until = 26)
        val r = SensorCleanup.clean(all, emptyList(), recentFrom = 0L)
        val out = r.readings
        assertNotNull(r.bridgedDip)
        assertEquals(68, r.bridgedDip!!.valueMgDl)
        assertTrue(out[21].valueMgDl >= 105)
        assertEquals(110, out.last().valueMgDl)
        assertTrue(r.replaced.size >= 4)
    }

    @Test fun dip_is_not_bridged_before_recovery() {
        // Noch im Einbruch: der juengste Wert ist der tiefe - nichts wird angefasst.
        val all = dipSeries(68, until = 22)
        val r = SensorCleanup.clean(all, emptyList(), recentFrom = 0L)
        assertNull(r.bridgedDip)
        assertTrue(r.replaced.isEmpty())
        assertEquals(68, r.readings.last().valueMgDl)
    }

    @Test fun steady_fall_is_no_dip() {
        val all = (0..30).map { live(it, 200 - it * 3) }
        val r = SensorCleanup.clean(all, emptyList(), recentFrom = 0L)
        assertNull(r.bridgedDip)
        assertTrue(r.replaced.isEmpty())
    }

    @Test fun sudden_drop_is_flagged_only_when_fast() {
        val (ts, v) = TrendEngine.liveArrays(dipSeries(68, until = 21), null)
        assertEquals(42, SensorCleanup.suddenDrop(ts, v))
        val (ts2, v2) = TrendEngine.liveArrays((0..20).map { live(it, 200 - it * 2) }, null)
        assertNull(SensorCleanup.suddenDrop(ts2, v2))
    }

    @Test fun low_event_with_server_correction_gets_server_hint() {
        val all = dipSeries(68) + flatHistory(40)
        val events = LowEvents.find(all, emptyList(), limit = 70, since = 0L)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals(LowHint.SERVER, e.hint)
        assertEquals(LowVerdict.OPEN, e.verdict)
        assertEquals(68, e.minValue)
        assertTrue(e.correctedMin!! > 70)
        assertFalse(e.ongoing)
        assertTrue(e.corrected.all { it.valueMgDl >= 95 })
        assertTrue(e.raw.any { it.valueMgDl == 68 })
    }

    @Test fun low_event_with_v_shape_gets_shape_hint_and_decision_bridges_it() {
        // Der Server hat nicht korrigiert: sein einziger Verlaufspunkt in der Naehe zeigt den Einbruch ebenfalls.
        val history = listOf(hist(0, 110), hist(5, 110), hist(22, 70))
        val all = dipSeries(68) + history
        val e = LowEvents.find(all, emptyList(), limit = 70, since = 0L).single()
        assertEquals(LowHint.SHAPE, e.hint)
        // Als Fehlalarm markiert: Live-Werte und der Verlaufspunkt im Fenster werden ueberbrueckt.
        val d = LowDecision(e.startTs, e.endTs, LowVerdict.FALSE_ALARM)
        val r = SensorCleanup.clean(all, listOf(d), recentFrom = Long.MAX_VALUE)
        assertTrue(r.readings.none { it.valueMgDl < 95 })
        val again = LowEvents.find(all, listOf(d), limit = 70, since = 0L).single()
        assertEquals(LowVerdict.FALSE_ALARM, again.verdict)
    }

    @Test fun slow_real_low_gets_no_hint() {
        val all = (0..60).map { m -> live(m, if (m <= 30) 100 - m else 70 + (m - 30)) } +
            (0..60 step 5).map { m -> hist(m, if (m <= 30) 100 - m else 70 + (m - 30)) }
        val e = LowEvents.find(all, emptyList(), limit = 75, since = 0L).single()
        assertEquals(LowHint.NONE, e.hint)
        assertNull(e.correctedMin)
        assertEquals(70, e.minValue)
    }

    @Test fun ongoing_low_is_marked() {
        val all = (0..20).map { live(it, 100 - it * 2) }
        val e = LowEvents.find(all, emptyList(), limit = 70, since = 0L).single()
        assertTrue(e.ongoing)
    }

    private fun fc(anchor: Int, extreme: List<Int>?) = Forecast(
        t0, anchor, mid = listOf(anchor - 5, anchor - 10, anchor - 15), lo = listOf(anchor - 10, anchor - 20, anchor - 30),
        hi = listOf(anchor, anchor, anchor), extreme = extreme, learned = true, samples = 100
    )

    @Test fun bridge_interpolates_the_fan() {
        val f = fc(120, listOf(100, 85, 75))
        assertEquals(Triple(120, 120, 120), f.bandAt(0.0))
        assertEquals(Triple(115, 118, 120), f.bandAt(2.5)!!.let { Triple(it.first, it.second, it.third) })
        assertEquals(Triple(100, 110, 120), f.bandAt(10.0))
        assertEquals(Triple(90, 105, 120), f.bandAt(15.0))
        assertNull(f.bandAt(15.5))
        assertEquals(110, f.extremeAt(2.5))
        assertEquals(80, f.extremeAt(12.5))
        assertNull(fc(120, null).extremeAt(5.0))
    }

    private fun info(trend: Trend, f: Forecast?) = TrendInfo(-2.0, false, trend, trend, f)

    @Test fun gap_alarm_only_in_risky_situations() {
        val s = Settings(alarmLowEnabled = true, alarmLowMgDl = 70)
        val falling = GlucoseReading(110, Trend.FALLING, t0)
        val riskyInfo = info(Trend.FALLING, fc(110, listOf(95, 80, 68)))
        fun gap(r: GlucoseReading, checkedMin: Int) = GapPolicy.gapOf(r, t0 + checkedMin * min, true)
        // Riskant: Extremlinie erreicht 70 binnen 30 min. Der Alarm braucht einen Abrufversuch >= 5 min danach.
        assertFalse(GapPolicy.alarmDue(s, falling, riskyInfo, gap(falling, 4), t0 + 6 * min))
        assertTrue(GapPolicy.alarmDue(s, falling, riskyInfo, gap(falling, 5), t0 + 5 * min))
        assertTrue(GapPolicy.alarmDue(s, falling, riskyInfo, gap(falling, 40), t0 + 40 * min))
        assertFalse(GapPolicy.alarmDue(s, falling, riskyInfo, gap(falling, 61), t0 + 61 * min))   // nach 60 min Schluss
        // Ohne festgestellte Luecke nie - auch wenn der Wert zwischen zwei Abrufen aelter als 5 min ist.
        assertFalse(GapPolicy.alarmDue(s, falling, riskyInfo, null, t0 + 8 * min))
        // Eine Luecke zu einem aelteren Wert gilt nicht fuer den neuen.
        val newer = GlucoseReading(104, Trend.FALLING, t0 + 9 * min)
        assertFalse(GapPolicy.alarmDue(s, newer, riskyInfo, gap(falling, 8), t0 + 15 * min))
        // Nicht riskant: stabil im Zielbereich.
        val stable = GlucoseReading(120, Trend.STABLE, t0)
        assertFalse(GapPolicy.alarmDue(s, stable, info(Trend.STABLE, fc(120, null)), gap(stable, 10), t0 + 10 * min))
        // Fallend, aber weit weg: Extremlinie erreicht die Grenze nicht.
        val high = GlucoseReading(220, Trend.FALLING, t0)
        assertFalse(GapPolicy.alarmDue(s, high, info(Trend.FALLING, fc(220, listOf(200, 185, 172))), gap(high, 10), t0 + 10 * min))
        // Schon im Tief: immer riskant - auch wenn der Wert laengst als veraltet gilt.
        val low = GlucoseReading(64, Trend.STABLE, t0)
        assertTrue(GapPolicy.alarmDue(s, low, null, gap(low, 20), t0 + 20 * min))
        assertEquals(AlarmKind.NO_DATA, AlarmPolicy.gapKind(s, low, null, gap(low, 20), t0 + 20 * min))
        assertNull(AlarmPolicy.kindFor(s, low, t0 + 20 * min))
        // Abschaltbar; ohne Unterzucker-Alarm kein Luecken-Alarm.
        assertFalse(GapPolicy.alarmDue(s.copy(gapAlarmEnabled = false), low, null, gap(low, 20), t0 + 20 * min))
        assertFalse(GapPolicy.alarmDue(s.copy(alarmLowEnabled = false), low, null, gap(low, 20), t0 + 20 * min))
    }

    @Test fun gap_notice_and_fast_polling() {
        val s = Settings()
        val r = GlucoseReading(80, Trend.FALLING, t0)
        assertNull(GapPolicy.gapOf(r, t0 + 2 * min, true))
        val g = GapPolicy.gapOf(r, t0 + 3 * min, true)
        assertNotNull(g)
        assertTrue(g!!.serverReachable)
        assertTrue(GapPolicy.fastPollDue(s, r, null, g, t0 + 3 * min))   // 80 fallend, Grenze 70: nah
        assertFalse(GapPolicy.fastPollDue(s, r, null, null, t0 + 4 * min))
        assertFalse(GapPolicy.fastPollDue(s, r, null, g, t0 + 61 * min))
        assertEquals(1, PollPolicy.effectiveIntervalMin(s.copy(pollIntervalMin = 5), r, emptyList(), t0 + 30 * min, 12, gapRisk = true))
        assertEquals(5, PollPolicy.effectiveIntervalMin(s.copy(pollIntervalMin = 5), r, emptyList(), t0 + 30 * min, 12))
    }
}
