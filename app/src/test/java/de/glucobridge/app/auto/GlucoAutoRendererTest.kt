package de.glucobridge.app.auto

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlucoAutoRendererTest {

    @Test
    fun snapshot_formats_active_mgdl_reading_with_delta_age_and_zone_color() {
        val now = 1_700_000_000_000L
        val prev = GlucoseReading(valueMgDl = 112, trend = Trend.RISING, timestampEpochMillis = now - 5 * 60_000L)
        val curr = GlucoseReading(valueMgDl = 124, trend = Trend.RISING, timestampEpochMillis = now - 60_000L)
        val state = GlucoseState.Content(reading = curr, history = listOf(prev, curr))
        val settings = Settings(unit = GlucoseUnit.MG_DL, target = TargetRange(70, 180), staleThresholdMin = 10)

        val snap = GlucoAutoRenderer.snapshot(state, settings, now = now)

        assertFalse(snap.stale)
        assertEquals("124 ↗ mg/dL", snap.headline)
        assertEquals("+12 · vor 1 min", snap.subtitle)
        assertEquals(0xFF66BB6A.toInt(), snap.zoneColorInt)
    }

    @Test
    fun snapshot_marks_stale_reading_and_formats_mmol_units() {
        val now = 1_700_000_000_000L
        val old = GlucoseReading(valueMgDl = 180, trend = Trend.STABLE, timestampEpochMillis = now - 25 * 60_000L)
        val state = GlucoseState.Content(reading = old, history = listOf(old))
        val settings = Settings(unit = GlucoseUnit.MMOL_L, target = TargetRange(70, 180), staleThresholdMin = 10)

        val snap = GlucoAutoRenderer.snapshot(state, settings, now = now)

        assertTrue(snap.stale)
        assertEquals("10,0 mmol/L (veraltet)", snap.headline)
        assertTrue(snap.subtitle.contains("vor 25 min"))
        assertEquals(0xFF9E9E9E.toInt(), snap.zoneColorInt)
    }

    @Test
    fun snapshot_handles_loading_and_logged_out_fallbacks() {
        val settings = Settings()

        val loadingSnap = GlucoAutoRenderer.snapshot(GlucoseState.Loading, settings, now = 1_700_000_000_000L)
        assertNull(loadingSnap.reading)
        assertEquals("GlucoBridge", loadingSnap.headline)
        assertEquals("Lade aktuellen Wert …", loadingSnap.subtitle)

        val loggedOutSnap = GlucoAutoRenderer.snapshot(GlucoseState.LoggedOut, settings, now = 1_700_000_000_000L)
        assertNull(loggedOutSnap.reading)
        assertEquals("GlucoBridge", loggedOutSnap.headline)
        assertEquals("Nicht angemeldet", loggedOutSnap.subtitle)
    }
}
