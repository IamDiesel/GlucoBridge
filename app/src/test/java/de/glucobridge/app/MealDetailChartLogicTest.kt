package de.glucobridge.app

import de.glucobridge.app.ui.journal.MealKeyPoint
import de.glucobridge.app.ui.journal.MealKeyPointKind
import de.glucobridge.app.ui.journal.MealChartHit
import de.glucobridge.app.ui.journal.MealSportBar
import de.glucobridge.app.ui.journal.clusterMealMarkers
import de.glucobridge.app.ui.journal.formatMinuteOffset
import de.glucobridge.app.ui.journal.hitTestMealChart
import de.glucobridge.app.ui.journal.interpolatedGlucoseAt
import de.glucobridge.app.ui.journal.keyPointsNearMinute
import de.glucobridge.app.ui.journal.markersNearMinute
import de.glucobridge.app.ui.journal.nearestPointMinute
import de.glucobridge.domain.MealTimelineMarker
import de.glucobridge.domain.TimelineMarkerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MealDetailChartLogicTest {

    @Test
    fun interpolatedGlucoseAt_exact_linear_ends_and_large_gap() {
        val pts = listOf(0 to 100, 20 to 140, 65 to 180)
        assertEquals(100, interpolatedGlucoseAt(pts, 0))
        assertEquals(120, interpolatedGlucoseAt(pts, 10))
        // Ends within 15 min
        assertEquals(100, interpolatedGlucoseAt(pts, -10))
        assertEquals(180, interpolatedGlucoseAt(pts, 75))
        // Beyond 15 min outside range -> null
        assertNull(interpolatedGlucoseAt(pts, -20))
        assertNull(interpolatedGlucoseAt(pts, 85))
        // Gap > 30 min (20..65 = 45 min) -> null inside gap, exact at boundaries
        assertNull(interpolatedGlucoseAt(pts, 40))
        assertEquals(140, interpolatedGlucoseAt(pts, 20))
        assertEquals(180, interpolatedGlucoseAt(pts, 65))
    }

    @Test
    fun nearestPointMinute_picks_closest_recorded_point() {
        val pts = listOf(-15 to 110, 0 to 115, 25 to 145, 60 to 170)
        assertEquals(0, nearestPointMinute(pts, 4))
        assertEquals(25, nearestPointMinute(pts, 20))
        assertEquals(60, nearestPointMinute(pts, 90))
        assertNull(nearestPointMinute(emptyList(), 10))
    }

    @Test
    fun clusterMealMarkers_groups_simultaneous_and_separates_distant() {
        val m1 = MealTimelineMarker(240, TimelineMarkerKind.EXTRA_MEAL, "Butter Chicken", "125 g KH")
        val m2 = MealTimelineMarker(242, TimelineMarkerKind.EXTRA_MEAL, "Dessert", "15 g KH")
        val m3 = MealTimelineMarker(300, TimelineMarkerKind.EXTRA_MEAL, "Apfel", "12 g KH")
        val clusters = clusterMealMarkers(
            markers = listOf(m3, m2, m1),
            xOf = { it.toFloat() },
            yOf = { 50f },
            thresholdPx = 12f
        )
        assertEquals(2, clusters.size)
        assertEquals(2, clusters[0].markers.size)
        assertEquals(241, clusters[0].minuteOffset)
        assertEquals(1, clusters[1].markers.size)
        assertEquals(300, clusters[1].minuteOffset)
    }

    @Test
    fun hitTestMealChart_finds_closest_cluster_keypoint_sport_or_null() {
        val kpPeak = MealKeyPoint("peak", 90, 180, "Maximum", "+60 -> 180", MealKeyPointKind.PEAK)
        val extraCluster = clusterMealMarkers(
            listOf(MealTimelineMarker(240, TimelineMarkerKind.EXTRA_MEAL, "Butter Chicken", "125 g KH")),
            xOf = { it.toFloat() },
            yOf = { 90f },
            thresholdPx = 12f
        )
        val laneCluster = clusterMealMarkers(
            listOf(MealTimelineMarker(240, TimelineMarkerKind.EXTRA_BOLUS, "Weiterer Bolus", "11,0 IE")),
            xOf = { it.toFloat() },
            yOf = { 210f },
            thresholdPx = 12f
        )
        val sportBar = MealSportBar(
            MealTimelineMarker(150, TimelineMarkerKind.SPORT, "Laufen", "30 min", endMinuteOffset = 180),
            x0 = 150f, x1 = 180f, centerY = 225f
        )

        val hitCurve = hitTestMealChart(
            tapX = 244f, tapY = 92f,
            keyPoints = listOf(kpPeak), keyX = { it.minuteOffset.toFloat() }, keyY = { 70f },
            curveClusters = extraCluster, laneClusters = laneCluster, sportBars = listOf(sportBar), reachPx = 26f
        )
        assertTrue(hitCurve is MealChartHit.MarkerClusterHit)
        assertEquals(TimelineMarkerKind.EXTRA_MEAL, (hitCurve as MealChartHit.MarkerClusterHit).cluster.markers.first().kind)

        val hitSport = hitTestMealChart(
            tapX = 165f, tapY = 228f,
            keyPoints = listOf(kpPeak), keyX = { it.minuteOffset.toFloat() }, keyY = { 70f },
            curveClusters = extraCluster, laneClusters = laneCluster, sportBars = listOf(sportBar), reachPx = 26f
        )
        assertTrue(hitSport is MealChartHit.SportBarHit)

        val hitPeak = hitTestMealChart(
            tapX = 91f, tapY = 72f,
            keyPoints = listOf(kpPeak), keyX = { it.minuteOffset.toFloat() }, keyY = { 70f },
            curveClusters = extraCluster, laneClusters = laneCluster, sportBars = listOf(sportBar), reachPx = 26f
        )
        assertTrue(hitPeak is MealChartHit.KeyPointHit)

        val miss = hitTestMealChart(
            tapX = 10f, tapY = 10f,
            keyPoints = listOf(kpPeak), keyX = { it.minuteOffset.toFloat() }, keyY = { 70f },
            curveClusters = extraCluster, laneClusters = laneCluster, sportBars = listOf(sportBar), reachPx = 26f
        )
        assertNull(miss)
    }

    @Test
    fun markersNearMinute_keyPointsNearMinute_and_formatMinuteOffset_work() {
        val mMeal = MealTimelineMarker(242, TimelineMarkerKind.EXTRA_MEAL, "Butter Chicken", "125 g KH")
        val mBolus = MealTimelineMarker(242, TimelineMarkerKind.EXTRA_BOLUS, "Weiterer Bolus", "11,0 IE")
        val mSport = MealTimelineMarker(100, TimelineMarkerKind.SPORT, "Laufen", "40 min", endMinuteOffset = 140)
        assertEquals(2, markersNearMinute(listOf(mMeal, mBolus, mSport), 240, windowMin = 5).size)
        assertEquals(listOf(mSport), markersNearMinute(listOf(mMeal, mBolus, mSport), 120, windowMin = 5))

        val kp = MealKeyPoint("peak", 129, 200, "Maximum", "detail", MealKeyPointKind.PEAK)
        assertEquals(listOf(kp), keyPointsNearMinute(listOf(kp), 126, windowMin = 5))
        assertTrue(keyPointsNearMinute(listOf(kp), 140, windowMin = 5).isEmpty())

        assertEquals("zur Mahlzeit", formatMinuteOffset(0))
        assertEquals("+15 min", formatMinuteOffset(15))
        assertEquals("+2 h 09", formatMinuteOffset(129))
        assertEquals("−15 min", formatMinuteOffset(-15))
    }
}
