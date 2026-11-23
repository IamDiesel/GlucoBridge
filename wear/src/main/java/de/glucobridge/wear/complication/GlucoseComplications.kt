package de.glucobridge.wear.complication

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.SuspendingTimelineComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import de.glucobridge.wear.GlucoseStore
import de.glucobridge.wear.RefreshActivity
import de.glucobridge.wear.WearRequester
import de.glucobridge.wear.arrowOf
import java.time.Instant
import java.util.concurrent.TimeUnit

private fun plain(text: String): ComplicationText = PlainComplicationText.Builder(text).build()

/** Veraltet: Wert in Klammern und ohne Trendpfeil - ein alter Wert darf nicht aktuell aussehen. */
private fun valueGlyph(store: GlucoseStore, stale: Boolean): String = when {
    !store.has() -> "--"
    stale -> "(${store.display()})"
    else -> "${store.display()}${arrowOf(store.trend)}"
}

private fun arrowGlyph(store: GlucoseStore, stale: Boolean): String = when {
    !store.has() -> "--"
    stale -> "alt"
    else -> arrowOf(store.trend).ifBlank { "→" }
}

/** Selbst-tickendes Alter ("3m", "1h") – das System haelt es ohne Push aktuell. */
private fun ageText(store: GlucoseStore): ComplicationText =
    if (!store.has() || store.ts <= 0L) plain("--")
    else TimeDifferenceComplicationText.Builder(
        TimeDifferenceStyle.SHORT_SINGLE_UNIT,
        CountUpTimeReference(Instant.ofEpochMilli(store.ts))
    ).setMinimumTimeUnit(TimeUnit.MINUTES).build()

/** Basis: SHORT_TEXT (text + optionaler title), Tap oeffnet die App. */
abstract class BaseGlucoseComplication : SuspendingTimelineComplicationDataSourceService() {
    protected abstract fun text(store: GlucoseStore, stale: Boolean): ComplicationText
    protected open fun title(store: GlucoseStore, stale: Boolean): ComplicationText? = null
    protected open fun previewText(): ComplicationText = plain("112↗")
    protected open fun previewTitle(): ComplicationText? = null

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        if (type == ComplicationType.SHORT_TEXT) build(previewText(), previewTitle()) else null

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        // On-Demand: beim Rendern der Complication einen frischen Wert anfordern (no-op im Push-Modus).
        WearRequester.requestIfOnDemand(this)
        val store = GlucoseStore(this)
        // Standard = "veraltet". Die frische Darstellung gilt nur bis zur Veraltet-Schwelle; danach
        // schaltet das Zifferblatt von selbst um - ohne dass die Uhr dafuer geweckt werden muss.
        val staleData = build(text(store, true), title(store, true))
        if (!store.has() || store.ts <= 0L) return ComplicationDataTimeline(staleData, emptyList())
        val now = Instant.now()
        val staleAt = Instant.ofEpochMilli(store.ts + store.staleMs)
        if (!staleAt.isAfter(now)) return ComplicationDataTimeline(staleData, emptyList())
        val fresh = build(text(store, false), title(store, false))
        return ComplicationDataTimeline(
            staleData,
            listOf(TimelineEntry(TimeInterval(now.minusSeconds(60), staleAt), fresh))
        )
    }

    private fun build(text: ComplicationText, title: ComplicationText?): ShortTextComplicationData {
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, RefreshActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = ShortTextComplicationData.Builder(
            text = text,
            contentDescription = plain("Glukose")
        ).setTapAction(tap)
        if (title != null) b.setTitle(title)
        return b.build()
    }
}

/** Nur Wert (+Pfeil). */
class ValueComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = plain(valueGlyph(store, stale))
    override fun previewText() = plain("112↗")
}

/** Nur Alter (+Pfeil im Titel). */
class AgeComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = ageText(store)
    override fun title(store: GlucoseStore, stale: Boolean): ComplicationText? =
        if (store.has()) plain(arrowGlyph(store, stale)) else null
    override fun previewText() = plain("3m")
    override fun previewTitle() = plain("↗")
}

/** Wert (+Pfeil) im Text, Alter im Titel. */
class ValueAgeComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = plain(valueGlyph(store, stale))
    override fun title(store: GlucoseStore, stale: Boolean): ComplicationText? = if (store.has()) ageText(store) else null
    override fun previewText() = plain("112↗")
    override fun previewTitle() = plain("3m")
}

/** Alter im Text, Wert (+Pfeil) im Titel. */
class AgeValueComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = ageText(store)
    override fun title(store: GlucoseStore, stale: Boolean): ComplicationText? =
        if (store.has()) plain(valueGlyph(store, stale)) else null
    override fun previewText() = plain("3m")
    override fun previewTitle() = plain("112↗")
}

/** Aktualisiert alle vier Complications (aus Listener/App aufgerufen). */
internal fun requestComplicationUpdates(ctx: Context) {
    val classes = listOf(
        ValueComplicationService::class.java,
        AgeComplicationService::class.java,
        ValueAgeComplicationService::class.java,
        AgeValueComplicationService::class.java
    )
    for (cls in classes) {
        runCatching {
            ComplicationDataSourceUpdateRequester
                .create(ctx, ComponentName(ctx, cls))
                .requestUpdateAll()
        }
    }
}
