package de.glucobridge.wear.tile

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
import de.glucobridge.wear.GlucoseStore
import de.glucobridge.wear.STALE_COLOR_INT
import de.glucobridge.wear.ageShort
import de.glucobridge.wear.arrowOf
import de.glucobridge.wear.zoneColorInt

/** Wear-Tile mit dem aktuellen Glukosewert (liest den lokalen Cache). */
class GlucoseTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        // On-Demand: beim Anzeigen des Tiles einen frischen Wert anfordern (no-op im Push-Modus).
        de.glucobridge.wear.WearRequester.requestIfOnDemand(this)
        val store = GlucoseStore(this)
        val timeline = TimelineBuilders.Timeline.Builder()
        if (!store.has()) {
            timeline.addTimelineEntry(entry(layout("—", "keine Daten", 0xFFFFFFFF.toInt()), null))
        } else {
            val now = System.currentTimeMillis()
            val staleAt = store.ts + store.staleMs
            // Standard-Eintrag (ohne Gueltigkeit) = veraltet. Der frische Eintrag gilt nur bis zur
            // Veraltet-Schwelle -> das System schaltet danach von selbst um, ohne Aufwecken.
            timeline.addTimelineEntry(
                entry(layout("(${store.display()})", "veraltet · ${clock(store.ts)}", STALE_COLOR_INT), null)
            )
            if (staleAt > now) {
                val validity = TimelineBuilders.TimeInterval.Builder()
                    .setStartMillis(now - 60_000L)
                    .setEndMillis(staleAt)
                    .build()
                timeline.addTimelineEntry(
                    entry(
                        layout(
                            "${store.display()} ${arrowOf(store.trend)}".trim(),
                            "${store.unitLabel()} · ${ageShort(store.ts)}",
                            zoneColorInt(store.zone())
                        ),
                        validity
                    )
                )
            }
        }

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            // Kein periodisches Aufwecken: das Tile wird nur bei echtem Push aktualisiert (Akku).
            .setFreshnessIntervalMillis(0L)
            .setTileTimeline(timeline.build())
            .build()
        return immediate(tile)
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

    private fun layout(big: String, sub: String, color: Int): LayoutElementBuilders.LayoutElement {
        val column = LayoutElementBuilders.Column.Builder()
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
            .build()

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
        immediate(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    private fun <T> immediate(v: T): ListenableFuture<T> =
        ResolvableFuture.create<T>().apply { set(v) }

    companion object { private const val RES_VERSION = "1" }
}
