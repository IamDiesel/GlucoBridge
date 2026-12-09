package de.glucobridge.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityTrackerTest {
    private val t0 = 1_800_000_000_000L
    private fun min(m: Int): Long = t0 + m * 60_000L

    private fun packet(
        at: Int, state: String = "", since: Int = 0, exercise: String = "", hr: Int = 0, hrAt: Int = at,
        steps: Long = -1, stepsAt: Int = at, prevSteps: Long = -1, prevStepsAt: Int = 0
    ) = WatchPacket(
        state, if (state.isEmpty()) 0L else min(since), exercise, hr, if (hr > 0) min(hrAt) else 0L,
        steps, if (steps >= 0) min(stepsAt) else 0L, prevSteps, if (prevSteps >= 0) min(prevStepsAt) else 0L, min(at)
    )

    private fun run(vararg packets: WatchPacket): List<ActivityEvent> {
        var list = emptyList<ActivityEvent>()
        for (p in packets) list = ActivityTracker.apply(list, p)
        return list
    }

    @Test fun training_with_pulse_from_start_to_end() {
        val list = run(
            packet(10, "EXERCISE", 10, "ExerciseType(name=RUNNING)"),
            packet(12, "EXERCISE", 10, hr = 120),
            packet(14, "EXERCISE", 10, hr = 150),
            packet(14, "EXERCISE", 10, hr = 150),          // dasselbe Paket noch einmal
            packet(41, "PASSIVE", 40)
        )
        val e = list.single()
        assertEquals("Laufen", e.type)
        assertEquals(min(10), e.start)
        assertEquals(min(40), e.end)
        assertEquals(135, e.avgHr)
        assertEquals(150, e.maxHr)
        assertEquals(2, e.samples)
        assertTrue(ActivityTracker.isFromWatch(e))
    }

    @Test fun running_training_has_no_end_yet() {
        val e = run(packet(10, "EXERCISE", 10)).single()
        assertTrue(e.ongoing)
        assertEquals(ActivityTracker.TYPE_TRAINING, e.type)
        assertEquals(min(25), ActivityTracker.endOf(e, min(25)))
    }

    @Test fun very_short_training_is_dropped() {
        assertTrue(run(packet(10, "EXERCISE", 10), packet(12, "PASSIVE", 12)).isEmpty())
    }

    @Test fun unknown_state_changes_nothing() {
        val first = run(packet(10, "EXERCISE", 10))
        assertSame(first, ActivityTracker.apply(first, packet(11)))
        assertEquals(1, ActivityTracker.apply(first, packet(20, "UNKNOWN", 20)).count { it.ongoing })
    }

    @Test fun old_packet_does_not_reopen_finished_training() {
        val done = run(packet(10, "EXERCISE", 10), packet(41, "PASSIVE", 40))
        assertSame(done, ActivityTracker.apply(done, packet(42, "PASSIVE", 40)))
        val again = ActivityTracker.apply(done, packet(43, "EXERCISE", 10))
        assertEquals(1, again.size)
        assertEquals(min(40), again.single().end)
    }

    @Test fun sleep_then_awake() {
        val list = run(packet(0, "ASLEEP", 0), packet(300, "ASLEEP", 0, hr = 52), packet(431, "PASSIVE", 430))
        val e = list.single()
        assertEquals(ActivityTracker.TYPE_SLEEP, e.type)
        assertTrue(ActivityTracker.isSleep(e))
        assertEquals(min(430), e.end)
        assertEquals(52, e.avgHr)
    }

    @Test fun walk_from_step_counter_with_pause_tolerance() {
        val list = run(
            packet(5, steps = 1000, stepsAt = 5),
            packet(10, steps = 1500, stepsAt = 10, prevSteps = 1000, prevStepsAt = 5),      // 100 je min: Beginn
            packet(15, steps = 1750, stepsAt = 15, prevSteps = 1500, prevStepsAt = 10),     // 50: laeuft weiter
            packet(20, steps = 2250, stepsAt = 20, prevSteps = 1750, prevStepsAt = 15),     // 100
            packet(25, steps = 2300, stepsAt = 25, prevSteps = 2250, prevStepsAt = 20)      // 10: Ende
        )
        val e = list.single()
        assertEquals(ActivityTracker.TYPE_WALK, e.type)
        assertEquals(min(5), e.start)
        assertEquals(min(20), e.end)
    }

    @Test fun short_walk_is_dropped_and_counter_reset_ignored() {
        assertTrue(
            run(
                packet(10, steps = 1500, stepsAt = 10, prevSteps = 1000, prevStepsAt = 5),
                packet(15, steps = 1510, stepsAt = 15, prevSteps = 1500, prevStepsAt = 10)
            ).isEmpty()
        )
        // Mitternacht: der Tageszaehler faellt auf 0 - kein Tempo daraus.
        assertTrue(run(packet(10, steps = 20, stepsAt = 10, prevSteps = 9000, prevStepsAt = 5)).isEmpty())
    }

    @Test fun training_takes_over_from_walk() {
        val list = run(
            packet(10, steps = 1500, stepsAt = 10, prevSteps = 1000, prevStepsAt = 0),      // 50 je min ueber 10 min: kein Gehen
            packet(15, steps = 2100, stepsAt = 15, prevSteps = 1500, prevStepsAt = 10),     // 120: Beginn
            packet(27, steps = 3400, stepsAt = 27, prevSteps = 2100, prevStepsAt = 15),     // 108
            packet(28, "EXERCISE", 27, "ExerciseType(name=WALKING)", steps = 3500, stepsAt = 28, prevSteps = 3400, prevStepsAt = 27)
        )
        assertEquals(2, list.size)
        val walk = list.first { it.type == ActivityTracker.TYPE_WALK }
        assertEquals(min(10), walk.start)
        assertEquals(min(27), walk.end)
        assertTrue(list.first { it.type == "Gehen (Training)" }.ongoing)
    }

    @Test fun silent_watch_ends_running_entries() {
        val list = run(packet(10, "EXERCISE", 10), packet(30, "EXERCISE", 10, hr = 140), packet(30 + 7 * 60, hr = 60))
        val e = list.single()
        assertEquals(min(30), e.end)
    }

    @Test fun codec_keeps_new_fields_and_reads_old_lines() {
        val e = run(packet(10, "EXERCISE", 10), packet(12, "EXERCISE", 10, hr = 120)).single()
        assertEquals(e, JournalCodec.parseActivity(JournalCodec.activityLine(e)))
        val old = JournalCodec.activityLine(e).split('\t').take(6).joinToString("\t")
        assertEquals(e.copy(samples = 0, hrAt = 0L, lastAt = 0L), JournalCodec.parseActivity(old))
    }

    @Test fun spans_for_chart() {
        val j = Journal(activities = run(packet(10, "EXERCISE", 10), packet(41, "PASSIVE", 40), packet(100, "ASLEEP", 100)))
        val spans = JournalMarks.spans(j, min(0), min(500), now = min(200))
        assertEquals(listOf(ChartSpan(min(10), min(40), false), ChartSpan(min(100), min(200), true)), spans)
        assertTrue(JournalMarks.spans(j, min(41), min(90), now = min(200)).isEmpty())
    }

    @Test fun walk_survives_25_min_wear_os_step_batching() {
        val list = run(
            packet(0, steps = 1000, stepsAt = 0),
            packet(25, steps = 3100, stepsAt = 25, prevSteps = 1000, prevStepsAt = 0),     // 84 je min ueber 25 min -> Gehen
            packet(50, steps = 3300, stepsAt = 50, prevSteps = 3100, prevStepsAt = 25)     // 8 je min -> Ende
        )
        val walk = list.single()
        assertEquals(ActivityTracker.TYPE_WALK, walk.type)
        assertEquals(min(0), walk.start)
        assertEquals(min(25), walk.end)
    }

    @Test fun sustained_high_hr_without_workout_logs_effort_and_closes_on_cooldown() {
        val list = run(
            packet(10, "PASSIVE", 0, hr = 118, hrAt = 10),
            packet(16, "PASSIVE", 0, hr = 128, hrAt = 16),
            packet(22, "PASSIVE", 0, hr = 122, hrAt = 22),
            packet(27, "PASSIVE", 0, hr = 88, hrAt = 27)
        )
        val effort = list.single()
        assertEquals(ActivityTracker.TYPE_EFFORT, effort.type)
        assertEquals(min(10), effort.start)
        assertEquals(min(22), effort.end)
        assertEquals(128, effort.maxHr)

        // Kurzer Puls-Spike unter 10 Minuten wird verworfen.
        assertTrue(run(packet(10, hr = 125, hrAt = 10), packet(15, hr = 80, hrAt = 15)).isEmpty())

        // Start eines Trainings schliesst laufende Belastung nahtlos ab.
        val replaced = run(
            packet(0, "PASSIVE", 0, hr = 120, hrAt = 0),
            packet(12, "PASSIVE", 0, hr = 124, hrAt = 12),
            packet(15, "EXERCISE", 15, "ExerciseType(name=RUNNING)", hr = 135, hrAt = 15)
        )
        assertEquals(2, replaced.size)
        assertEquals(ActivityTracker.TYPE_EFFORT, replaced[0].type)
        assertEquals(min(12), replaced[0].end)
        assertEquals("Laufen", replaced[1].type)
    }

    @Test fun merge_external_deduplicates_and_enriches_watch_activities_while_preserving_manual() {
        val watchGeneric = ActivityEvent("${ActivityTracker.WATCH}t-10", min(10), min(45), ActivityTracker.TYPE_TRAINING)
        val manual = ActivityEvent("man-1", min(200), min(240), "Yoga")
        val hcMatch = ActivityEvent("${ActivityTracker.HEALTH_CONNECT}e-1", min(11), min(46), "Radfahren", avgHr = 138, maxHr = 162, samples = 25)
        val hcDupManual = ActivityEvent("${ActivityTracker.HEALTH_CONNECT}e-2", min(202), min(238), "Yoga", avgHr = 98, maxHr = 110, samples = 10)
        val hcNew = ActivityEvent("${ActivityTracker.HEALTH_CONNECT}e-3", min(400), min(450), "Schwimmen", avgHr = 132, maxHr = 150, samples = 15)

        val (merged, count) = ActivityTracker.mergeExternal(listOf(watchGeneric, manual), listOf(hcMatch, hcDupManual, hcNew))
        assertEquals(2, count)
        assertEquals(3, merged.size)
        assertEquals("Radfahren", merged[0].type)
        assertEquals(138, merged[0].avgHr)
        assertEquals("Yoga", merged[1].type)
        assertEquals(0, merged[1].avgHr) // manuell unberuehrt
        assertEquals("Schwimmen", merged[2].type)
    }
}
