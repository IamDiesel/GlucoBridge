package de.glucobridge.wear.tile

import android.util.Log
import androidx.concurrent.futures.ResolvableFuture
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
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
import de.glucobridge.wear.WatchEntryActivity
import de.glucobridge.wear.WatchEntryStore
import de.glucobridge.wear.arrowOf
import de.glucobridge.wear.zoneColorInt
import java.util.Locale

/**
 * Eigene Wear-Kachel (Tile) fuer die Schnelleingabe von Bolus, Favoriten, Schnell-KH & Spracheingabe.
 */
class QuickEntryTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        val screenW = requestParams.deviceConfiguration.screenWidthDp.takeIf { it > 0 } ?: 192
        val tile = try {
            buildTile(screenW)
        } catch (t: Throwable) {
            Log.e(TAG, "Quick-Entry-Tile fehlgeschlagen", t)
            TileBuilders.Tile.Builder()
                .setResourcesVersion("qe_fallback")
                .setFreshnessIntervalMillis(0L)
                .setTileTimeline(
                    TimelineBuilders.Timeline.Builder()
                        .addTimelineEntry(
                            TimelineBuilders.TimelineEntry.Builder()
                                .setLayout(
                                    LayoutElementBuilders.Layout.Builder()
                                        .setRoot(actionPill("GlucoBridge +", 0xFF1967B2.toInt(), WatchEntryActivity.MODE_MENU, null))
                                        .build()
                                )
                                .build()
                        )
                        .build()
                )
                .build()
        }
        return immediate(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> =
        immediate(ResourceBuilders.Resources.Builder().setVersion(requestParams.version).build())

    private fun buildTile(screenW: Int): TileBuilders.Tile {
        val scale = (screenW / 192f).coerceIn(1.0f, 1.22f)
        val gs = GlucoseStore(this)
        val activeDraft = WatchEntryStore.loadDraft(this)?.takeIf { it.items.isNotEmpty() && !it.isStale() }
        val pinned = WatchEntryStore.loadPinnedSlots(this)
        val headerTxt: String
        val headerColor: Int
        if (gs.has() && !gs.isStale()) {
            headerTxt = "${gs.display()} ${arrowOf(gs.trend)}".trim()
            headerColor = zoneColorInt(gs.zone())
        } else {
            headerTxt = "GlucoBridge"
            headerColor = 0xFF90CAF9.toInt()
        }

        val col = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)

        val headerTextEl = Text.Builder(this, headerTxt)
            .setTypography(Typography.TYPOGRAPHY_TITLE3)
            .setColor(ColorBuilders.argb(headerColor))
            .setMaxLines(1)
            .build()

        if (pinned.size >= WatchEntryStore.MAX_PINNED_SLOTS) {
            col.addContent(
                LayoutElementBuilders.Row.Builder()
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .addContent(headerTextEl)
                    .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(8f)).build())
                    .addContent(
                        slotPill(
                            label = "Slots",
                            widthDp = 48f * scale,
                            heightDp = 26f,
                            bgColor = 0xFF1B3047.toInt(),
                            borderColor = 0xFF64B5F6.toInt(),
                            textColor = 0xFFE3F2FD.toInt(),
                            mode = WatchEntryActivity.MODE_MANAGE_SLOTS,
                            favId = null,
                            clickId = "manage_slots_top",
                            typography = Typography.TYPOGRAPHY_CAPTION2
                        )
                    )
                    .build()
            )
        } else {
            col.addContent(headerTextEl)
        }

        if (activeDraft != null) {
            val draftLabel = "Mahlzeit offen · ${activeDraft.items.size} · ${formatCarbs(activeDraft.totalCarbs)}g"
            col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
            col.addContent(
                slotPill(
                    label = draftLabel,
                    widthDp = 166f * scale,
                    heightDp = 34f,
                    bgColor = 0xFF1967B2.toInt(),
                    borderColor = 0xFF64B5F6.toInt(),
                    textColor = 0xFFFFFFFF.toInt(),
                    mode = WatchEntryActivity.MODE_DRAFT,
                    favId = null,
                    clickId = "open_draft_${activeDraft.rev}",
                    typography = Typography.TYPOGRAPHY_CAPTION1
                )
            )
        }

        val btnH = if (activeDraft != null) 36f * scale else 40f * scale
        col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
            .addContent(
                LayoutElementBuilders.Row.Builder()
                    .addContent(
                        tileButton(
                            label = "Bolus",
                            widthDp = 54f * scale,
                            heightDp = btnH,
                            bgColor = 0xFF1967B2.toInt(),
                            borderColor = 0xFF64B5F6.toInt(),
                            mode = WatchEntryActivity.MODE_BOLUS,
                            typography = Typography.TYPOGRAPHY_CAPTION1
                        )
                    )
                    .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(4f)).build())
                    .addContent(
                        tileButton(
                            label = "Sprache",
                            widthDp = 66f * scale,
                            heightDp = btnH,
                            bgColor = 0xFF263241.toInt(),
                            borderColor = 0xFF566B85.toInt(),
                            mode = WatchEntryActivity.MODE_VOICE,
                            typography = Typography.TYPOGRAPHY_CAPTION1
                        )
                    )
                    .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(4f)).build())
                    .addContent(
                        tileButton(
                            label = "+",
                            widthDp = 38f * scale,
                            heightDp = btnH,
                            bgColor = 0xFF263241.toInt(),
                            borderColor = 0xFF566B85.toInt(),
                            mode = WatchEntryActivity.MODE_MENU,
                            typography = Typography.TYPOGRAPHY_TITLE3
                        )
                    )
                    .build()
            )

        val visiblePinned = if (activeDraft != null) pinned.take(2) else pinned
        when {
            activeDraft != null && visiblePinned.isEmpty() -> Unit
            activeDraft != null && visiblePinned.size == 1 -> {
                val slot = visiblePinned[0]
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
                col.addContent(
                    slotPill(
                        label = "${slot.name.take(15)} · ${formatCarbs(slot.carbs)}g",
                        widthDp = 156f * scale,
                        heightDp = 34f,
                        bgColor = 0xFF232E3C.toInt(),
                        borderColor = 0xFF566B85.toInt(),
                        textColor = 0xFFFFFFFF.toInt(),
                        mode = WatchEntryActivity.MODE_FAVORITES,
                        favId = slot.id,
                        clickId = "slot_0_${slot.id}",
                        typography = Typography.TYPOGRAPHY_CAPTION1
                    )
                )
            }
            activeDraft != null -> {
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
                col.addContent(
                    LayoutElementBuilders.Row.Builder()
                        .addContent(twoLineSlotCard(visiblePinned[0], 0, 72f * scale, 36f))
                        .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(5f)).build())
                        .addContent(twoLineSlotCard(visiblePinned[1], 1, 72f * scale, 36f))
                        .build()
                )
            }
            visiblePinned.isEmpty() -> {
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6f)).build())
                col.addContent(
                    slotPill(
                        label = "+ Slot hinzufügen (0/3)",
                        widthDp = 156f * scale,
                        heightDp = 38f,
                        bgColor = 0xFF1B3047.toInt(),
                        borderColor = 0xFF64B5F6.toInt(),
                        textColor = 0xFFE3F2FD.toInt(),
                        mode = WatchEntryActivity.MODE_MANAGE_SLOTS,
                        favId = null,
                        clickId = "manage_slots",
                        typography = Typography.TYPOGRAPHY_CAPTION1
                    )
                )
            }
            visiblePinned.size == 1 -> {
                val slot = visiblePinned[0]
                val cStr = formatCarbs(slot.carbs)
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6f)).build())
                col.addContent(
                    slotPill(
                        label = "${slot.name.take(15)} · ${cStr}g",
                        widthDp = 166f * scale,
                        heightDp = 38f,
                        bgColor = 0xFF232E3C.toInt(),
                        borderColor = 0xFF566B85.toInt(),
                        textColor = 0xFFFFFFFF.toInt(),
                        mode = WatchEntryActivity.MODE_FAVORITES,
                        favId = slot.id,
                        clickId = "slot_0_${slot.id}",
                        typography = Typography.TYPOGRAPHY_CAPTION1
                    )
                )
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
                col.addContent(
                    slotPill(
                        label = "+ Slot (1/${WatchEntryStore.MAX_PINNED_SLOTS})",
                        widthDp = 126f * scale,
                        heightDp = 34f,
                        bgColor = 0xFF1B3047.toInt(),
                        borderColor = 0xFF64B5F6.toInt(),
                        textColor = 0xFFE3F2FD.toInt(),
                        mode = WatchEntryActivity.MODE_MANAGE_SLOTS,
                        favId = null,
                        clickId = "manage_slots",
                        typography = Typography.TYPOGRAPHY_CAPTION1
                    )
                )
            }
            visiblePinned.size == 2 -> {
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6f)).build())
                col.addContent(
                    LayoutElementBuilders.Row.Builder()
                        .addContent(twoLineSlotCard(visiblePinned[0], 0, 80f * scale, 42f))
                        .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(5f)).build())
                        .addContent(twoLineSlotCard(visiblePinned[1], 1, 80f * scale, 42f))
                        .build()
                )
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
                col.addContent(
                    slotPill(
                        label = "+ Slot (2/${WatchEntryStore.MAX_PINNED_SLOTS})",
                        widthDp = 124f * scale,
                        heightDp = 34f,
                        bgColor = 0xFF1B3047.toInt(),
                        borderColor = 0xFF64B5F6.toInt(),
                        textColor = 0xFFE3F2FD.toInt(),
                        mode = WatchEntryActivity.MODE_MANAGE_SLOTS,
                        favId = null,
                        clickId = "manage_slots",
                        typography = Typography.TYPOGRAPHY_CAPTION1
                    )
                )
            }
            else -> {
                val first = visiblePinned[0]
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6f)).build())
                col.addContent(
                    slotPill(
                        label = "${first.name.take(15)} · ${formatCarbs(first.carbs)}g",
                        widthDp = 166f * scale,
                        heightDp = 36f,
                        bgColor = 0xFF232E3C.toInt(),
                        borderColor = 0xFF566B85.toInt(),
                        textColor = 0xFFFFFFFF.toInt(),
                        mode = WatchEntryActivity.MODE_FAVORITES,
                        favId = first.id,
                        clickId = "slot_0_${first.id}",
                        typography = Typography.TYPOGRAPHY_CAPTION1
                    )
                )
                col.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5f)).build())
                col.addContent(
                    LayoutElementBuilders.Row.Builder()
                        .addContent(twoLineSlotCard(visiblePinned[1], 1, 66f * scale, 38f))
                        .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(5f)).build())
                        .addContent(twoLineSlotCard(visiblePinned[2], 2, 66f * scale, 38f))
                        .build()
                )
            }
        }

        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(col.build())
            .build()

        val entry = TimelineBuilders.TimelineEntry.Builder()
            .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build())
            .build()

        val versionSig = "${screenW}_${gs.ts}_${activeDraft?.draftId}_${activeDraft?.rev}_${activeDraft?.items?.size}_${pinned.joinToString(",") { it.id }}"
        return TileBuilders.Tile.Builder()
            .setResourcesVersion("qe_${versionSig.hashCode()}")
            .setFreshnessIntervalMillis(0L)
            .setTileTimeline(TimelineBuilders.Timeline.Builder().addTimelineEntry(entry).build())
            .build()
    }

    private fun formatCarbs(carbs: Double): String =
        String.format(Locale.GERMANY, if (carbs % 1.0 == 0.0) "%.0f" else "%.1f", carbs)

    private fun tileButton(
        label: String,
        widthDp: Float,
        heightDp: Float,
        bgColor: Int,
        borderColor: Int,
        mode: String,
        typography: Int
    ): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.dp(widthDp))
            .setHeight(DimensionBuilders.dp(heightDp))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(ColorBuilders.argb(bgColor))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(heightDp / 2f)).build())
                            .build()
                    )
                    .setBorder(
                        ModifiersBuilders.Border.Builder()
                            .setWidth(DimensionBuilders.dp(1f))
                            .setColor(ColorBuilders.argb(borderColor))
                            .build()
                    )
                    .setClickable(launchClickable("btn_$mode", mode, null))
                    .build()
            )
            .addContent(
                Text.Builder(this, label)
                    .setTypography(typography)
                    .setColor(ColorBuilders.argb(0xFFFFFFFF.toInt()))
                    .setMaxLines(1)
                    .build()
            )
            .build()

    private fun twoLineSlotCard(
        slot: de.glucobridge.wear.WatchCatalogItem,
        idx: Int,
        widthDp: Float,
        heightDp: Float
    ): LayoutElementBuilders.LayoutElement {
        val cStr = formatCarbs(slot.carbs)
        return LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.dp(widthDp))
            .setHeight(DimensionBuilders.dp(heightDp))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(ColorBuilders.argb(0xFF232E3C.toInt()))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(14f)).build())
                            .build()
                    )
                    .setBorder(
                        ModifiersBuilders.Border.Builder()
                            .setWidth(DimensionBuilders.dp(1f))
                            .setColor(ColorBuilders.argb(0xFF566B85.toInt()))
                            .build()
                    )
                    .setClickable(launchClickable("slot_${idx}_${slot.id}", WatchEntryActivity.MODE_FAVORITES, slot.id))
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(
                        Text.Builder(this, slot.name.take(9))
                            .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                            .setColor(ColorBuilders.argb(0xFFFFFFFF.toInt()))
                            .setMaxLines(1)
                            .build()
                    )
                    .addContent(
                        Text.Builder(this, "$cStr g")
                            .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                            .setColor(ColorBuilders.argb(0xFFB8D4F5.toInt()))
                            .setMaxLines(1)
                            .build()
                    )
                    .build()
            )
            .build()
    }

    private fun slotPill(
        label: String,
        widthDp: Float,
        heightDp: Float,
        bgColor: Int,
        borderColor: Int,
        textColor: Int,
        mode: String,
        favId: String?,
        clickId: String,
        typography: Int
    ): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.dp(widthDp))
            .setHeight(DimensionBuilders.dp(heightDp))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(ColorBuilders.argb(bgColor))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(heightDp / 2f)).build())
                            .build()
                    )
                    .setBorder(
                        ModifiersBuilders.Border.Builder()
                            .setWidth(DimensionBuilders.dp(1f))
                            .setColor(ColorBuilders.argb(borderColor))
                            .build()
                    )
                    .setClickable(launchClickable(clickId, mode, favId))
                    .build()
            )
            .addContent(
                Text.Builder(this, label)
                    .setTypography(typography)
                    .setColor(ColorBuilders.argb(textColor))
                    .setMaxLines(1)
                    .build()
            )
            .build()

    private fun actionPill(
        label: String,
        bgColor: Int,
        mode: String,
        favId: String?
    ): LayoutElementBuilders.LayoutElement =
        slotPill(
            label = label,
            widthDp = 156f,
            heightDp = 38f,
            bgColor = bgColor,
            borderColor = 0xFF64B5F6.toInt(),
            textColor = 0xFFFFFFFF.toInt(),
            mode = mode,
            favId = favId,
            clickId = "fallback_$mode",
            typography = Typography.TYPOGRAPHY_CAPTION1
        )

    private fun launchClickable(id: String, mode: String, favId: String?): ModifiersBuilders.Clickable {
        val actBuilder = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName("de.glucobridge.wear.WatchEntryActivity")
            .addKeyToExtraMapping(
                WatchEntryActivity.EXTRA_MODE,
                ActionBuilders.AndroidStringExtra.Builder().setValue(mode).build()
            )
        if (!favId.isNullOrBlank()) {
            actBuilder.addKeyToExtraMapping(
                WatchEntryActivity.EXTRA_FAV_ID,
                ActionBuilders.AndroidStringExtra.Builder().setValue(favId).build()
            )
        }
        return ModifiersBuilders.Clickable.Builder()
            .setId(id)
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(actBuilder.build())
                    .build()
            )
            .build()
    }

    private fun <T> immediate(v: T): ListenableFuture<T> =
        ResolvableFuture.create<T>().apply { set(v) }

    companion object {
        private const val TAG = "QuickEntryTile"
    }
}
