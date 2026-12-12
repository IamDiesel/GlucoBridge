package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reine Logik von Abruf (Pull), Push und Alarm - ohne Android lauffaehig. */
class PolicyTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val noon = 12
    private val night = 2

    private fun reading(value: Int, trend: Trend = Trend.STABLE, ageMin: Long = 1) =
        GlucoseReading(value, trend, now - ageMin * min)

    /** Ruhiger Verlauf: drei Punkte in den letzten 15 min, alle nahe am aktuellen Wert. */
    private fun calmHistory(value: Int) = listOf(
        GlucoseReading(value - 2, Trend.STABLE, now - 11 * min),
        GlucoseReading(value + 2, Trend.STABLE, now - 6 * min),
        GlucoseReading(value, Trend.STABLE, now - 1 * min)
    )

    // ---------- PULL ----------

    @Test fun pull_withoutReading_usesBaseInterval() {
        val s = Settings(pollIntervalMin = 5, adaptivePolling = true, nightMode = true)
        assertEquals(5, PollPolicy.effectiveIntervalMin(s, null, emptyList(), now, night))
    }

    @Test fun pull_adaptive_halvesWhenCritical() {
        val s = Settings(pollIntervalMin = 5, adaptivePolling = true)
        assertEquals(2, PollPolicy.effectiveIntervalMin(s, reading(60), emptyList(), now, noon))
        assertEquals(2, PollPolicy.effectiveIntervalMin(s, reading(120, Trend.FALLING_QUICK), emptyList(), now, noon))
        // nahe an der unteren Grenze (70 + 10)
        assertEquals(2, PollPolicy.effectiveIntervalMin(s, reading(80), emptyList(), now, noon))
    }

    @Test fun pull_adaptive_neverBelowOneMinute() {
        val s = Settings(pollIntervalMin = 1, adaptivePolling = true)
        assertEquals(1, PollPolicy.effectiveIntervalMin(s, reading(60), emptyList(), now, noon))
    }

    @Test fun pull_withoutAdaptive_criticalKeepsBase() {
        val s = Settings(pollIntervalMin = 5)
        assertEquals(5, PollPolicy.effectiveIntervalMin(s, reading(60), emptyList(), now, noon))
    }

    @Test fun pull_adaptive_stretchesWhenCalm_cappedAt15() {
        assertEquals(9, PollPolicy.effectiveIntervalMin(
            Settings(pollIntervalMin = 3, adaptivePolling = true), reading(120), calmHistory(120), now, noon))
        assertEquals(15, PollPolicy.effectiveIntervalMin(
            Settings(pollIntervalMin = 10, adaptivePolling = true), reading(120), calmHistory(120), now, noon))
        // Basis schon ueber dem Deckel -> bleibt Basis
        assertEquals(20, PollPolicy.effectiveIntervalMin(
            Settings(pollIntervalMin = 20, adaptivePolling = true), reading(120), calmHistory(120), now, noon))
    }

    @Test fun pull_adaptive_notCalmWithoutRecentHistory() {
        val s = Settings(pollIntervalMin = 3, adaptivePolling = true)
        assertEquals(3, PollPolicy.effectiveIntervalMin(s, reading(120), emptyList(), now, noon))
    }

    @Test fun pull_night_onlyInWindowAndOnlyWhenUncritical() {
        val s = Settings(pollIntervalMin = 3, nightMode = true, nightStartHour = 23, nightEndHour = 6, nightIntervalMin = 15)
        assertEquals(15, PollPolicy.effectiveIntervalMin(s, reading(120), emptyList(), now, night))
        assertEquals(3, PollPolicy.effectiveIntervalMin(s, reading(120), emptyList(), now, noon))
        assertEquals(3, PollPolicy.effectiveIntervalMin(s, reading(60), emptyList(), now, night))
    }

    @Test fun pull_staleReading_usesBaseInterval() {
        val s = Settings(pollIntervalMin = 3, nightMode = true, nightIntervalMin = 15)
        // Schwelle = max(10, 15 + 3) = 18 min -> 30 min alter Wert ist veraltet
        assertEquals(3, PollPolicy.effectiveIntervalMin(s, reading(120, ageMin = 30), emptyList(), now, night))
    }

    @Test fun window_wrapsOverMidnight() {
        assertTrue(PollPolicy.inWindow(23, 6, 23))
        assertTrue(PollPolicy.inWindow(23, 6, 0))
        assertTrue(PollPolicy.inWindow(23, 6, 5))
        assertFalse(PollPolicy.inWindow(23, 6, 6))
        assertFalse(PollPolicy.inWindow(23, 6, 12))
        assertTrue(PollPolicy.inWindow(1, 5, 3))
        assertFalse(PollPolicy.inWindow(1, 5, 5))
        assertFalse(PollPolicy.inWindow(4, 4, 4))
    }

    @Test fun staleThreshold_followsLongestInterval() {
        assertEquals(10 * min, PollPolicy.staleThresholdMs(Settings(pollIntervalMin = 3)))
        assertEquals(33 * min, PollPolicy.staleThresholdMs(Settings(pollIntervalMin = 3, nightMode = true, nightIntervalMin = 30)))
        assertEquals(63 * min, PollPolicy.staleThresholdMs(Settings(pollIntervalMin = 60)))
    }

    // ---------- PUSH ----------

    @Test fun push_default_everyNewValue() {
        assertEquals(0, PushPolicy.minGapMin(Settings(), reading(120), calmHistory(120), now, night))
    }

    @Test fun push_criticalAlwaysImmediately() {
        val s = Settings(wearPushIntervalMin = 10, wearAdaptive = true, wearNightMode = true)
        assertEquals(0, PushPolicy.minGapMin(s, reading(60), emptyList(), now, night))
        assertEquals(0, PushPolicy.minGapMin(s, reading(120, Trend.RISING_QUICK), emptyList(), now, night))
    }

    @Test fun push_intervalAdaptiveAndNight() {
        assertEquals(5, PushPolicy.minGapMin(Settings(wearPushIntervalMin = 5), reading(120), emptyList(), now, noon))
        // adaptiv, Push-Intervall "jeder Wert" -> Basis ist der Abruftakt (3 min) x3
        assertEquals(9, PushPolicy.minGapMin(
            Settings(pollIntervalMin = 3, wearAdaptive = true), reading(120), calmHistory(120), now, noon))
        assertEquals(15, PushPolicy.minGapMin(
            Settings(wearNightMode = true, wearNightIntervalMin = 15), reading(120), emptyList(), now, night))
        assertEquals(0, PushPolicy.minGapMin(
            Settings(wearNightMode = true, wearNightIntervalMin = 15), reading(120), emptyList(), now, noon))
    }

    @Test fun push_doesNotChangePullInterval() {
        val s = Settings(pollIntervalMin = 3, wearPushIntervalMin = 30, wearAdaptive = true, wearNightMode = true)
        assertEquals(3, PollPolicy.effectiveIntervalMin(s, reading(120), calmHistory(120), now, night))
    }

    @Test fun watchStaleThreshold_coversPullPlusPushGap() {
        // 3 (Abruf) + 30 (Push-Nacht) + 3 (Puffer)
        assertEquals(36 * min, PushPolicy.watchStaleThresholdMs(
            Settings(pollIntervalMin = 3, wearNightMode = true, wearNightIntervalMin = 30)))
        assertEquals(10 * min, PushPolicy.watchStaleThresholdMs(Settings(pollIntervalMin = 3)))
    }

    // ---------- ALARM ----------

    @Test fun alarm_kinds() {
        val s = Settings(alarmLowEnabled = true, alarmLowMgDl = 70, alarmHighEnabled = true, alarmHighMgDl = 250)
        assertEquals(AlarmKind.LOW, AlarmPolicy.kindFor(s, reading(70), now))
        assertEquals(AlarmKind.HIGH, AlarmPolicy.kindFor(s, reading(250), now))
        assertNull(AlarmPolicy.kindFor(s, reading(120), now))
        assertNull(AlarmPolicy.kindFor(Settings(), reading(40), now))          // Alarme aus
        assertNull(AlarmPolicy.kindFor(s, reading(40, ageMin = 60), now))      // veraltet
    }

    @Test fun alarm_twoTierLowHint_precedenceAndEscalation() {
        val s = Settings(
            alarmLowHintEnabled = true,
            alarmLowHintMgDl = 85,
            alarmLowEnabled = true,
            alarmLowMgDl = 70,
            alarmRepeatMin = 15
        )
        assertEquals(AlarmKind.LOW_HINT, AlarmPolicy.kindFor(s, reading(85), now))
        assertEquals(AlarmKind.LOW_HINT, AlarmPolicy.kindFor(s, reading(71), now))
        assertEquals(AlarmKind.LOW, AlarmPolicy.kindFor(s, reading(70), now))
        assertNull(AlarmPolicy.kindFor(s, reading(86), now))

        // Eskalation Hinweis -> kritische Warnung loest auch bei aktiver Stummschaltung sofort aus
        assertTrue(AlarmPolicy.shouldFire(s, AlarmKind.LOW, AlarmKind.LOW_HINT, now - 1 * min, snoozed = true, now))

        // Deeskalation Warnung -> Hinweis (Erholung 68 -> 75) loest NICHT sofort neu aus und respektiert Snooze
        assertFalse(AlarmPolicy.shouldFire(s, AlarmKind.LOW_HINT, AlarmKind.LOW, now - 2 * min, snoozed = false, now))
        assertFalse(AlarmPolicy.shouldFire(s, AlarmKind.LOW_HINT, AlarmKind.LOW, now - 30 * min, snoozed = true, now))
        assertTrue(AlarmPolicy.shouldFire(s, AlarmKind.LOW_HINT, AlarmKind.LOW, now - 15 * min, snoozed = false, now))
    }

    @Test fun alarm_firesOnceThenRepeats() {
        val s = Settings(alarmLowEnabled = true, alarmRepeatMin = 15)
        assertTrue(AlarmPolicy.shouldFire(s, AlarmKind.LOW, null, 0L, false, now))
        assertFalse(AlarmPolicy.shouldFire(s, AlarmKind.LOW, AlarmKind.LOW, now - 5 * min, false, now))
        assertTrue(AlarmPolicy.shouldFire(s, AlarmKind.LOW, AlarmKind.LOW, now - 15 * min, false, now))
        assertFalse(AlarmPolicy.shouldFire(s, AlarmKind.LOW, AlarmKind.LOW, now - 60 * min, true, now))   // stumm
        assertTrue(AlarmPolicy.shouldFire(s, AlarmKind.LOW, AlarmKind.HIGH, now - 1 * min, true, now))    // Art gewechselt
        assertFalse(AlarmPolicy.shouldFire(s.copy(alarmRepeatMin = 0), AlarmKind.LOW, AlarmKind.LOW, now - 600 * min, false, now))
    }
}
