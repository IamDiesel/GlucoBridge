package de.glucobridge.wear.tile

import android.util.Log
import androidx.concurrent.futures.ResolvableFuture
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import de.glucobridge.wear.GlucoseHistoryStore
import de.glucobridge.wear.GlucoseStore
import de.glucobridge.wear.FC_MAX_AGE_MS
import de.glucobridge.wear.SparkBitmap
import de.glucobridge.wear.STALE_COLOR_INT
import de.glucobridge.wear.arrowOf
import de.glucobridge.wear.zoneColorInt

/** Wear-Tile mit dem aktuellen Glukosewert (liest den lokalen Cache). */
class GlucoseTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        // Ein Fehler beim Aufbau darf nie eine schwarze Kachel hinterlassen: dann eine einfache
        // Ersatz-Kachel zeigen und den Grund ins Log schreiben (Tag "GlucoTile").
        val tile = try {
            buildTile()
        } catch (t: Throwable) {
            Log.e(TAG, "Kachel konnte nicht aufgebaut werden", t)
            TileBuilders.Tile.Builder()
                .setResourcesVersion("fallback")
                .setFreshnessIntervalMillis(0L)
                .setTileTimeline(
                    TimelineBuilders.Timeline.Builder()
                        .addTimelineEntry(entry(layout("—", "Anzeigefehler", 0xFFFFFFFF.toInt(), false), null))
                        .build()
                )
                .build()
        }
        return immediate(tile)
    }

    private fun buildTile(): TileBuilders.Tile {
        // On-Demand: beim Anzeigen des Tiles einen frischen Wert anfordern (no-op im Push-Modus).
        de.glucobridge.wear.WearRequester.requestIfOnDemand(this)
        val store = GlucoseStore(this)
        // Mini-Kurve nur, wenn es einen Verlauf gibt. Das Bild selbst kommt ueber onTileResourcesRequest.
        val histCount = runCatching { GlucoseHistoryStore(this).load().first.size }.getOrDefault(0)
        val spark = histCount >= 2
        val timeline = TimelineBuilders.Timeline.Builder()
        if (!store.has()) {
            timeline.addTimelineEntry(entry(layout("—", "keine Daten", 0xFFFFFFFF.toInt(), false), null))
        } else {
            val now = System.currentTimeMillis()
            val staleAt = store.ts + store.staleMs
            // Standard-Eintrag (ohne Gueltigkeit) = veraltet. Der frische Eintrag gilt nur bis zur
            // Veraltet-Schwelle -> das System schaltet danach von selbst um, ohne Aufwecken.
            timeline.addTimelineEntry(
                entry(layout("(${store.display()})", "veraltet · ${clock(store.ts)}", STALE_COLOR_INT, spark), null)
            )
            if (staleAt > now) {
                // Das Alter soll auch ohne neuen Push weiterlaufen: fuer jede Minute bis zur
                // Veraltet-Schwelle ein eigener Eintrag mit fester Gueltigkeit. Das System schaltet
                // selbst weiter, die Uhr-App muss dafuer nicht geweckt werden.
                val big = "${store.display()} ${arrowOf(store.trend)}".trim()
                val color = zoneColorInt(store.zone())
                var minute = ((now - store.ts) / 60_000L).coerceAtLeast(0L)
                var count = 0
                while (count < MAX_AGE_ENTRIES) {
                    // Der erste Eintrag beginnt etwas in der Vergangenheit, damit es keine Luecke gibt.
                    val start = if (count == 0) now - 60_000L else store.ts + minute * 60_000L
                    if (start >= staleAt) break
                    // Unter einer Stunde minutenweise, danach stundenweise (der Text aendert sich dann seltener).
                    val nextMinute = if (minute < 60) minute + 1 else (minute / 60 + 1) * 60
                    val end = minOf(store.ts + nextMinute * 60_000L, staleAt)
                    if (end > start) {
                        val validity = TimelineBuilders.TimeInterval.Builder()
                            .setStartMillis(start)
                            .setEndMillis(end)
                            .build()
                        timeline.addTimelineEntry(
                            entry(layout(big, "${store.unitLabel()} · ${ageLabel(minute)}", color, spark), validity)
                        )
                    }
                    minute = nextMinute
                    count++
                }
            }
        }

        return TileBuilders.Tile.Builder()
            // Neue Version bei jedem neuen Wert -> das System holt das Kurvenbild neu ab.
            .setResourcesVersion("g${store.ts}_${histCount}_${store.forecastKey()}")
            // Kein periodisches Aufwecken: das Tile wird nur bei echtem Push aktualisiert (Akku).
            .setFreshnessIntervalMillis(0L)
            .setTileTimeline(timeline.build())
            .build()
    }

    private fun ageLabel(minutes: Long): String = when {
        minutes < 1 -> "jetzt"
        minutes < 60 -> "vor $minutes min"
        else -> "vor ${minutes / 60} h"
    }

    /** Messzeit als Uhrzeit: bleibt richtig, auch wenn der Eintrag erst spaeter angezeigt wird. */
    private fun clock(ts: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))

    private fun entry(
        root: LayoutElementBuilders.LayoutElement,
        validity: TimelineBuilders.TimeInterval?
    ): TimelineBuilders.TimelineEntry {
        val b = TimelineBuilders.TimelineEntry.Builder()
            .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build())
        if (validity != null) b.setValidity(validity)
        return b.build()
    }

    private fun layout(big: String, sub: String, color: Int, spark: Boolean): LayoutElementBuilders.LayoutElement {
        val columnBuilder = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(
                Text.Builder(this, big)
                    .setTypography(Typography.TYPOGRAPHY_DISPLAY1)
                    .setColor(ColorBuilders.argb(color))
                    .build()
            )
            .addContent(
                Text.Builder(this, sub)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(ColorBuilders.argb(0xFFCCCCCC.toInt()))
                    .build()
            )
        if (spark) {
            columnBuilder
                .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(2f)).build())
                .addContent(
                    LayoutElementBuilders.Image.Builder()
                        .setResourceId(SPARK_ID)
                        .setWidth(DimensionBuilders.dp(SPARK_W_DP))
                        .setHeight(DimensionBuilders.dp(SPARK_H_DP))
                        .build()
                )
        }
        val column = columnBuilder.build()

        val openApp = ModifiersBuilders.Clickable.Builder()
            .setId("open_app")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(
                        ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(packageName)
                            .setClassName("de.glucobridge.wear.MainActivity")
                            .build()
                    ).build()
            ).build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder().setClickable(openApp).build()
            )
            .addContent(column)
            .build()
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> =
        immediate(
            ResourceBuilders.Resources.Builder()
                .setVersion(requestParams.version)
                .addIdToImageMapping(
                    SPARK_ID,
                    // Scheitert das Zeichnen, lieber ein leeres Bild liefern als gar keine Antwort
                    // (ohne Antwort bleibt die ganze Kachel schwarz).
                    try {
                        sparkImage()
                    } catch (t: Throwable) {
                        Log.e(TAG, "Kurvenbild der Kachel fehlgeschlagen", t)
                        emptyImage()
                    }
                )
                .build()
        )

    private fun emptyImage(): ResourceBuilders.ImageResource {
        val png = SparkBitmap.png(IntArray(0), LongArray(0), 70, 180, 1, 1, 1f) { it.toString() }
        return ResourceBuilders.ImageResource.Builder()
            .setInlineResource(
                ResourceBuilders.InlineImageResource.Builder()
                    .setData(png).setWidthPx(1).setHeightPx(1)
                    .setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED)
                    .build()
            )
            .build()
    }

    /** Rendert die Mini-Kurve aus dem 6-h-Cache der Uhr (immer vorhanden; ohne Daten ein leeres Bild). */
    private fun sparkImage(): ResourceBuilders.ImageResource {
        val density = resources.displayMetrics.density
        val w = (SPARK_W_DP * density).toInt().coerceAtLeast(1)
        val h = (SPARK_H_DP * density).toInt().coerceAtLeast(1)
        val store = GlucoseStore(this)
        val (ts, values) = runCatching { GlucoseHistoryStore(this).load() }.getOrDefault(LongArray(0) to IntArray(0))
        // Vorschau nur zu einem frischen Wert einzeichnen.
        val forecast = store.forecast()?.takeIf {
            !store.isStale() && System.currentTimeMillis() - it.anchorTs < FC_MAX_AGE_MS
        }
        val png = SparkBitmap.png(values, ts, store.low, store.high, w, h, density, forecast) { v ->
            if (store.unit == "MMOL_L") String.format("%.1f", v / 18.0182) else v.toString()
        }
        return ResourceBuilders.ImageResource.Builder()
            .setInlineResource(
                ResourceBuilders.InlineImageResource.Builder()
                    .setData(png)                                        // komprimiertes PNG
                    .setWidthPx(w)
                    .setHeightPx(h)
                    .setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED)  // = "selbst dekodieren"
                    .build()
            )
            .build()
    }

    private fun <T> immediate(v: T): ListenableFuture<T> =
        ResolvableFuture.create<T>().apply { set(v) }

    companion object {
        private const val TAG = "GlucoTile"
        private const val SPARK_ID = "spark"
        private const val SPARK_W_DP = 140f
        private const val SPARK_H_DP = 62f      // inkl. Platz fuer die Zahlen an Hoechst- und Tiefstwert
        private const val MAX_AGE_ENTRIES = 120   // Obergrenze der Minuten-/Stunden-Eintraege je Kachel
    }
}
