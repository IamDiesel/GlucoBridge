package de.glucobridge.domain

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendTest {
    private val min = 60_000L
    private val th = TrendThresholds(riseSlight = 1.0, riseStrong = 2.0, fallSlight = 0.8, fallStrong = 1.6)

    /** Gerade mit [rate] mg/dL pro Minute, ein Wert pro [stepMin] Minuten. */
    private fun line(rate: Double, count: Int, stepMin: Int = 1, start: Int = 150, t0: Long = 1_000_000_000_000L) =
        List(count) { i -> GlucoseReading((start + rate * i * stepMin).toInt(), Trend.STABLE, t0 + i * stepMin * min) }

    private fun arrays(list: List<GlucoseReading>) = TrendEngine.liveArrays(list, null)

    @Test fun estimator_recovers_slope_of_a_line() {
        val (ts, v) = arrays(line(-2.0, 21))
        val e = TrendEstimator.estimate(ts, v, ts.size - 1)
        assertNotNull(e)
        assertEquals(-2.0, e!!.ratePerMin, 0.05)
        assertEquals(110.0, e.fitted, 1.0)
        assertFalse(e.weak)
    }

    @Test fun estimator_needs_three_points_over_ten_minutes() {
        val (ts, v) = arrays(line(1.0, 9))            // nur 8 Minuten Spanne
        assertNull(TrendEstimator.estimate(ts, v, ts.size - 1))
        val (ts2, v2) = arrays(line(1.0, 3, stepMin = 5))   // 3 Werte ueber 10 Minuten
        val e = TrendEstimator.estimate(ts2, v2, 2)
        assertNotNull(e)
        assertTrue(e!!.weak)
    }

    @Test fun classifier_uses_separate_limits_for_rise_and_fall() {
        assertEquals(Trend.STABLE, TrendClassifier.classify(0.9, th))
        assertEquals(Trend.RISING, TrendClassifier.classify(1.1, th))
        assertEquals(Trend.RISING_QUICK, TrendClassifier.classify(2.1, th))
        assertEquals(Trend.FALLING, TrendClassifier.classify(-0.9, th))
        assertEquals(Trend.FALLING_QUICK, TrendClassifier.classify(-1.7, th))
    }

    @Test fun classifier_keeps_level_inside_hysteresis_band() {
        // knapp unter der Grenze: bleibt schraeg, wenn es vorher schraeg war ...
        assertEquals(Trend.RISING, TrendClassifier.classify(0.9, th, Trend.RISING))
        // ... und wird erst deutlich darunter wieder waagrecht
        assertEquals(Trend.STABLE, TrendClassifier.classify(0.8, th, Trend.RISING))
        // knapp ueber der Grenze: bleibt waagrecht, wenn es vorher waagrecht war
        assertEquals(Trend.STABLE, TrendClassifier.classify(1.1, th, Trend.STABLE))
        assertEquals(Trend.RISING, TrendClassifier.classify(1.2, th, Trend.STABLE))
        // Richtungswechsel geht direkt
        assertEquals(Trend.FALLING_QUICK, TrendClassifier.classify(-2.0, th, Trend.RISING))
    }

    @Test fun thresholds_follow_easy_mode_and_stay_in_bounds() {
        val easy = TrendConfig.thresholds(Settings(trendSensitivity = TrendSensitivity.LIBRE, trendFallEarlier = true))
        assertEquals(TrendThresholds(1.0, 2.0, 0.8, 1.6), easy)
        val same = TrendConfig.thresholds(Settings(trendSensitivity = TrendSensitivity.LIBRE, trendFallEarlier = false))
        assertEquals(TrendThresholds(1.0, 2.0, 1.0, 2.0), same)
        val custom = TrendConfig.thresholds(
            Settings(trendSensitivity = TrendSensitivity.CUSTOM, trendRiseSlight = 1.4f, trendRiseStrong = 1.5f,
                trendFallSlight = 0.1f, trendFallStrong = 9f)
        )
        assertEquals(1.4, custom.riseSlight, 1e-6)
        assertEquals(1.9, custom.riseStrong, 1e-6)      // Mindestabstand 0,5
        assertEquals(TrendConfig.SLIGHT_MIN, custom.fallSlight, 1e-6)
        assertEquals(TrendConfig.STRONG_MAX, custom.fallStrong, 1e-6)
    }

    @Test fun quick_trend_for_polling_ignores_display_limits() {
        val s = Settings(trendSensitivity = TrendSensitivity.VERY_SENSITIVE)
        val r = GlucoseReading(130, Trend.FALLING_QUICK, 0L)   // Anzeige: senkrecht (ab 1,2)
        assertFalse(PollPolicy.isCritical(s, r, ratePerMin = -1.5))
        assertTrue(PollPolicy.isCritical(s, r, ratePerMin = -2.1))
        assertTrue(PollPolicy.isCritical(s, r))               // ohne Tempo zaehlt der Pfeil wie bisher
    }

    @Test fun falling_towards_low_limit_polls_every_minute_when_enabled() {
        val s = Settings(pollIntervalMin = 5)
        fun info(value: Int, trend: Trend, extreme: List<Int>?) = TrendInfo(
            -1.2, false, trend, Trend.STABLE,
            Forecast(0L, value, listOf(value, value, value), listOf(value - 5, value - 8, value - 10),
                listOf(value + 5, value + 8, value + 10), extreme, true, 100)
        )
        // 110 fallend, Extremlinie erreicht 70 nach ~10 min -> dichter Abruf
        val near = GlucoseReading(110, Trend.FALLING, 1_000L)
        assertTrue(PollPolicy.fastFallDue(s, near, info(110, Trend.FALLING, listOf(90, 70, 55))))
        // 200 fallend: 70 ist in 20 min nicht erreichbar -> normales Intervall
        val high = GlucoseReading(200, Trend.FALLING, 1_000L)
        assertFalse(PollPolicy.fastFallDue(s, high, info(200, Trend.FALLING, listOf(180, 165, 152))))
        // steigend oder abgeschaltet -> nie
        assertFalse(PollPolicy.fastFallDue(s, near, info(110, Trend.RISING, null)))
        assertFalse(PollPolicy.fastFallDue(s.copy(fastPollOnFall = false), near, info(110, Trend.FALLING, listOf(90, 70, 55))))
        // ohne Extremlinie zaehlt das Vorgabe-Tempo (3,3 pro min ueber 20 min = 66 mg/dL)
        assertTrue(PollPolicy.fastFallDue(s, near, info(110, Trend.FALLING, null)))
        assertFalse(PollPolicy.fastFallDue(s, GlucoseReading(150, Trend.FALLING, 1_000L), info(150, Trend.FALLING, null)))
        assertEquals(1, PollPolicy.effectiveIntervalMin(s, near, emptyList(), 2_000L, 12, ratePerMin = -1.2, fastFall = true))
        assertEquals(5, PollPolicy.effectiveIntervalMin(s, near, emptyList(), 2_000L, 12, ratePerMin = -1.2, fastFall = false))
    }

    @Test fun engine_falls_back_to_start_values_without_history() {
        val engine = TrendEngine()
        val data = line(-1.5, 21)
        val info = engine.evaluate(data, data.last(), Settings())
        assertNotNull(info)
        assertEquals(Trend.FALLING, info!!.computed)
        val f = info.forecast!!
        assertFalse(f.learned)
        for (h in 0 until 3) {
            assertTrue(f.lo[h] <= f.mid[h] && f.mid[h] <= f.hi[h])
            assertTrue(f.extreme!![h] <= f.lo[h])
        }
        assertTrue(f.extreme!![0] >= f.extreme!![1] && f.extreme!![1] >= f.extreme!![2])
        assertTrue(f.mid[2] < f.anchorValue)
    }

    @Test fun extreme_line_only_with_falling_arrow_and_when_enabled() {
        val rising = line(1.5, 21)
        assertNull(TrendEngine().evaluate(rising, rising.last(), Settings())!!.forecast!!.extreme)
        val falling = line(-1.5, 21)
        assertNull(TrendEngine().evaluate(falling, falling.last(), Settings(extremeEnabled = false))!!.forecast!!.extreme)
        assertNull(TrendEngine().evaluate(falling, falling.last(), Settings(forecastEnabled = false))!!.forecast)
    }

    @Test fun extreme_minutes_to_limit_interpolates() {
        val f = Forecast(0L, 100, listOf(98, 96, 95), listOf(90, 85, 80), listOf(105, 108, 110), listOf(85, 70, 55), false, 0)
        assertEquals(10, f.extremeMinutesTo(70))
        assertEquals(5, f.extremeMinutesTo(85))
        assertEquals(17, f.extremeMinutesTo(50))          // ueber 15 min hinaus: letztes Tempo (3 pro min)
        assertEquals(0, f.extremeMinutesTo(100))
        assertNull(f.copy(extreme = null).extremeMinutesTo(70))
    }

    @Test fun model_learns_typical_continuation_from_history() {
        // Zwei Tage Saegezahn: 30 min runter mit 1 pro Minute, 30 min rauf.
        val t0 = 1_000_000_000_000L
        val data = List(2 * 24 * 60) { i ->
            val phase = i % 60
            val value = if (phase < 30) 160 - phase else 130 + (phase - 30)
            GlucoseReading(value, Trend.STABLE, t0 + i * min)
        }
        val engine = TrendEngine()
        engine.rebuild(data, data.last().timestampEpochMillis)
        assertTrue(engine.modelLearned)
        // Mitten im Abfall (Phase 15): in 10 Minuten geht es etwa 10 weiter runter.
        val upTo = data.subList(0, data.size - 60 + 16)
        val info = engine.evaluate(upTo.takeLast(46), upTo.last(), Settings())!!
        val f = info.forecast!!
        assertTrue(f.learned)
        assertEquals((upTo.last().valueMgDl - 10).toDouble(), f.mid[1].toDouble(), 3.0)
        assertNotNull(engine.selfCheck(80, t0))
    }

    @Test fun history_points_do_not_count_as_live_values() {
        val live = line(-1.0, 21)
        val history = List(5) { GlucoseReading(400, Trend.UNKNOWN, live[0].timestampEpochMillis + it * 5 * min + 1) }
        val info = TrendEngine().evaluate(live + history, live.last(), Settings())
        assertEquals(-1.0, info!!.ratePerMin, 0.05)
    }

    @Test fun `Tageszeit - Ortszeit in Minuten, mit Sommerzeit`() {
        val berlin = java.util.TimeZone.getTimeZone("Europe/Berlin")
        // 2026-11-28 00:30 UTC = 01:30 in Berlin (Winter); 2026-07-01 00:30 UTC = 02:30 (Sommer)
        assertEquals(90, ForecastModel.minuteOfDay(java.time.Instant.parse("2026-11-28T00:30:00Z").toEpochMilli(), berlin))
        assertEquals(150, ForecastModel.minuteOfDay(java.time.Instant.parse("2026-07-01T00:30:00Z").toEpochMilli(), berlin))
        assertEquals(0, ForecastModel.minuteOfDay(0L, java.util.TimeZone.getTimeZone("UTC")))
    }

    @Test fun `Tageszeit - kurz vor und kurz nach Mitternacht liegen nebeneinander`() {
        fun at(minute: Int) = FloatArray(ForecastModel.DIM).also { ForecastModel.fill(it, 0, 0.0, 120, 0.0, 120.0, minute, ForecastModel.DAY_WEIGHT) }
        fun dist(a: FloatArray, b: FloatArray): Float { var d = 0f; for (i in a.indices) d += (a[i] - b[i]) * (a[i] - b[i]); return d }
        val late = at(23 * 60 + 50)
        assertTrue(dist(late, at(10)) < dist(late, at(22 * 60)))          // 20 min ueber Mitternacht naeher als 110 min davor
        assertEquals(1.0, dist(at(0), at(12 * 60)).toDouble(), 0.001)              // 12 Stunden = groesster Abstand
        assertEquals(0.0, dist(at(1440 + 30), at(30)).toDouble(), 0.0001)
    }

    @Test fun `Tageszeit - gleiche Lage, andere Uhrzeit, andere Vorschau`() {
        // 14 Tage, ein Wert je Minute: jede Stunde 30 min ruhig bei 120, dann nachts (0-5 Uhr) 20 runter,
        // nachmittags (12-17 Uhr) 20 rauf, sonst weiter ruhig; danach zurueck auf 120.
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val n = 14 * 1440
        val ts = LongArray(n) { it * 60_000L }
        val values = IntArray(n) {
            val hour = (it / 60) % 24
            val m = it % 60
            val swing = when (hour) { in 0..5 -> -20; in 12..17 -> 20; else -> 0 }
            when {
                m < 30 -> 120
                m < 45 -> 120 + swing * (m - 30) / 15
                else -> 120 + swing * (60 - m) / 15
            }
        }
        val model = ForecastModel.build(ts, values, ts.last(), utc)
        val night = model.fan(0.0, 120, 0.0, 120.0, 80, 3 * 60 + 25)!!
        val day = model.fan(0.0, 120, 0.0, 120.0, 80, 15 * 60 + 25)!!
        assertTrue("nachts faellt es: ${night.mid[2]}", night.mid[2] < -4f)
        assertTrue("nachmittags steigt es: ${day.mid[2]}", day.mid[2] > 4f)
        // Ohne Gewicht fuer die Tageszeit ist beides dieselbe Lage -> dieselbe Vorschau.
        val blind = ForecastModel.build(ts, values, ts.last(), utc, 0.0)
        assertEquals(blind.fan(0.0, 120, 0.0, 120.0, 80, 3 * 60 + 25)!!.mid[2].toDouble(), blind.fan(0.0, 120, 0.0, 120.0, 80, 15 * 60 + 25)!!.mid[2].toDouble(), 0.0001)
        assertNotNull(model.pinball(80, 60, 50))
    }

    @Test fun `Bedingte Extremlinie spiegelt stark fallende Nachbarn statt flacher Naechte`() {
        val t0 = 1_000_000_000_000L
        // 3 Tage: meistens flach bei 130, aber alle 3 Stunden ein kraeftiger Sturz von 200 auf 110 (-2/min).
        val n = 3 * 1440
        val ts = LongArray(n) { t0 + it * min }
        val values = IntArray(n) { i ->
            val cyc = i % 180
            when {
                cyc < 30 -> 130 + (cyc * 70) / 30
                cyc < 75 -> (200 - (cyc - 30) * 2).coerceAtLeast(110)
                else -> 130
            }
        }
        val model = ForecastModel.build(ts, values, ts.last())
        val fastDrop = model.fan(-2.0, 170, -2.0, 170.0, 80, 600, extremePermille = 5)!!
        val calm = model.fan(0.0, 130, 0.0, 130.0, 80, 600, extremePermille = 5)!!
        assertNotNull(fastDrop.extreme)
        assertTrue("Steiler Abfall hat tiefere Extremlinie: ${fastDrop.extreme!![2]} vs ${calm.extreme!![2]}",
            fastDrop.extreme!![2] < calm.extreme!![2] - 10f)
        assertNotNull(model.pinball(80, 60, 40))
    }

    @Test fun `Fehlende prevRate bleibt stabil bei Abfrage`() {
        val t0 = 1_000_000_000_000L
        val data = line(-1.0, 2 * 1440, t0 = t0)
        val (ts, v) = arrays(data)
        val model = ForecastModel.build(ts, v, ts.last())
        val f = model.fan(-1.0, 130, prevRate = null, fitted = 130.0, coverage = 80, minuteOfDay = 720)
        assertNotNull(f)
        assertEquals(-15.0, f!!.mid[2].toDouble(), 2.0)
    }

    @Test fun `Kontext mit Sport und Rest-Bolus senkt Vorschau und erzeugt Kontext-Hinweis`() {
        val t0 = 1_000_000_000_000L
        val readings = List(30) { i -> GlucoseReading(130, Trend.STABLE, t0 + i * min) }
        val bolus = InsulinDose("b1", t0 + 5 * min, 4.0, InsulinKind.BOLUS)
        val sport = ActivityEvent("uhr-t-1", t0 + 10 * min, 0L, "Laufen", avgHr = 148, maxHr = 160, samples = 5, hrAt = t0 + 29 * min, lastAt = t0 + 29 * min)
        val journal = Journal(doses = listOf(bolus), activities = listOf(sport))
        val watch = LiveWatchSignal("EXERCISE", "ExerciseType(name=RUNNING)", 152, t0 + 29 * min, t0 + 29 * min)

        val engine = TrendEngine()
        val withCtx = engine.evaluate(readings, readings.last(), Settings(forecastContextEnabled = true), journal, watch)!!.forecast!!
        val withoutCtx = engine.evaluate(readings, readings.last(), Settings(forecastContextEnabled = false), journal, watch)!!.forecast!!

        assertNotNull(withCtx.contextNote)
        assertTrue(withCtx.contextNote!!.contains("Laufen"))
        assertTrue("Sport+IOB zeigt tiefere Vorschau (${withCtx.mid[2]} vs ${withoutCtx.mid[2]})", withCtx.mid[2] < withoutCtx.mid[2])
        assertNotNull("Extremlinie greift bei Sport+IOB auch bei Seitwaerts-Pfeil", withCtx.extreme)
        assertNotNull("30-min-Ausblick wird bei Sport+IOB erzeugt", withCtx.mid30)
        assertNull(withoutCtx.contextNote)
    }

    @Test fun hybrid_ridge_handles_partial_journal_and_learns_bolus_activity() {
        val t0 = 1_000_000_000_000L
        val n = 3 * 1440
        val ts = LongArray(n) { t0 + it * min }
        // 3 Tage: erste 2 Tage ohne Tagebuch, letzter Tag (ab Minute 2880) 6× Bolus (t % 240 == 0) -> Abfall,
        // und 6× Mahlzeit (t % 240 == 120) -> Anstieg.
        val values = IntArray(n) { i ->
            val phase = i % 240
            when {
                phase < 40 -> 130
                phase < 80 -> 130 - (phase - 40)       // Fiasp senkt
                phase < 120 -> 90 + (phase - 80)       // Ausgleich
                phase < 160 -> 130 + (phase - 120)     // KH heben
                else -> 170 - (phase - 160) / 2
            }
        }
        val doses = ArrayList<InsulinDose>()
        val meals = ArrayList<Meal>()
        for (cycStart in 2 * 1440 until n step 240) {
            doses.add(InsulinDose("b$cycStart", t0 + cycStart * min, 5.0, InsulinKind.BOLUS))
            meals.add(Meal("m$cycStart", t0 + (cycStart + 120) * min, listOf(MealItem.plainCarbs(50.0))))
        }
        val journal = Journal(doses = doses, meals = meals)
        val model = ForecastModel.build(ts, values, ts.last(), journal = journal)
        assertTrue(model.learned)
        assertNotNull(model.selfCheck(80, t0))
        assertNotNull(model.pinball(80, 60, 40))

        val bolusPeakCtx = ForecastContext(bolusIob = 3.5, activeCarbs = 0.0, bolusActivity15Min = 0.9)
        val carbCtx = ForecastContext(bolusIob = 0.0, activeCarbs = 50.0, bolusActivity15Min = 0.0)
        val fBolus = model.fan(0.0, 130, 0.0, 130.0, 80, 720, context = bolusPeakCtx)!!
        val fCarb = model.fan(0.0, 130, 0.0, 130.0, 80, 720, context = carbCtx)!!
        assertTrue(
            "Bolus-Wirkrate senkt 15-min-Vorhersage staerker als KH (${fBolus.mid[2]} vs ${fCarb.mid[2]})",
            fBolus.mid[2] < fCarb.mid[2]
        )
    }
}
