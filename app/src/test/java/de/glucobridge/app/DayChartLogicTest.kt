package de.glucobridge.app

import de.glucobridge.app.ui.journal.clusterPoints
import de.glucobridge.app.ui.journal.mealContext
import de.glucobridge.app.ui.journal.mealTitle
import de.glucobridge.app.ui.journal.zoomOffset
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DayChartLogicTest {
    @Test fun mealTitle_prefers_explicit_name_and_falls_back_to_items() {
        val explicit = Meal(
            id = "m1",
            time = 1_000L,
            items = listOf(MealItem("Reis", 200.0, 28.0)),
            name = "  Butter Chicken  "
        )
        assertEquals("Butter Chicken", mealTitle(explicit))

        val single = Meal(
            id = "m2",
            time = 2_000L,
            items = listOf(MealItem("Apfel", 150.0, 11.4))
        )
        assertEquals("Apfel", mealTitle(single))

        val two = Meal(
            id = "m3",
            time = 3_000L,
            items = listOf(MealItem("Brot", 80.0, 48.0), MealItem("Käse", 30.0, 0.0))
        )
        assertEquals("Brot, Käse", mealTitle(two))

        val four = Meal(
            id = "m4",
            time = 4_000L,
            items = listOf(
                MealItem("Haferflocken", 50.0, 60.0),
                MealItem("Milch", 200.0, 4.8),
                MealItem("Banane", 120.0, 20.0),
                MealItem("Nüsse", 20.0, 10.0)
            )
        )
        assertEquals("Haferflocken, Milch +2", mealTitle(four))

        val plainCarbs = Meal(
            id = "m5",
            time = 5_000L,
            items = listOf(MealItem.plainCarbs(15.0))
        )
        assertEquals("Kohlenhydrate", mealTitle(plainCarbs))
    }

    @Test fun mealContext_formats_single_unnamed_multiple_named_carbs_and_flags() {
        val singleUnnamed = Meal(
            id = "m1",
            time = 1_000L,
            items = listOf(MealItem("Brezel", 85.0, 50.0)),
            note = "  vom Bäcker  "
        )
        val singleCtx = mealContext(singleUnnamed, linkedBolusUnits = 4.5)
        assertEquals("42,5 g KH · 85 g · Bolus 4,5 IE", singleCtx.metrics)
        assertEquals("", singleCtx.detail)
        assertEquals("vom Bäcker", singleCtx.note)

        val multiNamed = Meal(
            id = "m2",
            time = 2_000L,
            items = listOf(
                MealItem("Butter Chicken", 300.0, 8.2),
                MealItem("Basmatireis", 250.0, 40.0)
            ),
            name = "Butter Chicken"
        )
        val multiCtx = mealContext(multiNamed, linkedBolusUnits = null)
        assertEquals("124,6 g KH", multiCtx.metrics)
        assertEquals("Butter Chicken (300 g) · Basmatireis (250 g)", multiCtx.detail)
        assertEquals("", multiCtx.note)

        val importedAndEstimated = Meal(
            id = "m3",
            time = 3_000L,
            items = listOf(
                MealItem.namedCarbs("Snaq Wrap", 32.0),
                MealItem("Soße", 40.0, 15.0, MealItem.ESTIMATED),
                MealItem.plainCarbs(5.0)
            ),
            name = "Mittag"
        )
        val estCtx = mealContext(importedAndEstimated)
        assertTrue(estCtx.metrics.contains("43 g KH"))
        assertTrue(estCtx.metrics.contains("geschätzt"))
        assertEquals("Snaq Wrap (32 g KH) · Soße (40 g) · 5 g KH", estCtx.detail)

        val sevenItems = Meal(
            id = "m4",
            time = 4_000L,
            items = (1..7).map { MealItem("Zutat $it", 10.0, 10.0) },
            name = "Buffet"
        )
        val cappedCtx = mealContext(sevenItems)
        assertTrue(cappedCtx.detail.endsWith("+2 weitere"))
    }

    @Test fun clusterPoints_handles_empty_identical_overlapping_separated_and_chained_points() {
        data class Pt(val id: String, val x: Float, val y: Float)

        assertTrue(clusterPoints(emptyList<Pt>(), { it.x }, { it.y }, 12f).isEmpty())

        val pair = listOf(Pt("a", 100f, 50f), Pt("b", 100f, 50f))
        val pairClusters = clusterPoints(pair, { it.x }, { it.y }, thresholdPx = 12f)
        assertEquals(1, pairClusters.size)
        assertEquals(listOf("a", "b"), pairClusters[0].items.map { it.id })
        assertEquals(100f, pairClusters[0].centerX, 1e-4f)
        assertEquals(50f, pairClusters[0].centerY, 1e-4f)

        val trio = listOf(Pt("a", 100f, 50f), Pt("b", 104f, 52f), Pt("c", 108f, 51f))
        val trioClusters = clusterPoints(trio, { it.x }, { it.y }, thresholdPx = 12f)
        assertEquals(1, trioClusters.size)
        assertEquals(3, trioClusters[0].items.size)
        assertEquals(104f, trioClusters[0].centerX, 1e-4f)
        assertEquals(51f, trioClusters[0].centerY, 1e-4f)

        val far = listOf(Pt("a", 100f, 50f), Pt("b", 130f, 50f), Pt("c", 100f, 90f))
        val farClusters = clusterPoints(far, { it.x }, { it.y }, thresholdPx = 12f)
        assertEquals(3, farClusters.size)

        val chain = listOf(
            Pt("1", 0f, 10f),
            Pt("2", 10f, 10f),
            Pt("3", 20f, 10f),
            Pt("4", 30f, 10f),
            Pt("5", 40f, 10f)
        )
        val chainClusters = clusterPoints(chain, { it.x }, { it.y }, thresholdPx = 12f)
        assertEquals(3, chainClusters.size)
        assertEquals(listOf(2, 2, 1), chainClusters.map { it.items.size })
    }

    @Test fun zoomOffset_anchors_focal_point_and_clusterPoints_splits_when_zoomed() {
        assertEquals(0f, zoomOffset(1f, 1f, 0f, 150f, 300f), 1e-4f)
        assertEquals(-150f, zoomOffset(1f, 2f, 0f, 150f, 300f), 1e-4f)
        assertEquals(-300f, zoomOffset(1f, 2f, 0f, 300f, 300f), 1e-4f)
        assertEquals(0f, zoomOffset(2f, 1f, -200f, 150f, 300f), 1e-4f)

        data class Event(val id: String, val xBase: Float)
        val closeEvents = listOf(Event("e1", 100f), Event("e2", 105f))
        assertEquals(1, clusterPoints(closeEvents, { it.xBase }, { 50f }, thresholdPx = 12f).size)
        assertEquals(2, clusterPoints(closeEvents, { it.xBase * 4f }, { 50f }, thresholdPx = 12f).size)
    }
}
