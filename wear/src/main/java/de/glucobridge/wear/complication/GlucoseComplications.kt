package de.glucobridge.wear.complication

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingTimelineComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import de.glucobridge.wear.BolusTimerActivity
import de.glucobridge.wear.GlucoseStore
import de.glucobridge.wear.MainActivity
import de.glucobridge.wear.RefreshActivity
import de.glucobridge.wear.WatchBolusAlert
import de.glucobridge.wear.WatchBolusTimer
import de.glucobridge.wear.WatchEntryActivity
import de.glucobridge.wear.WearRequester
import de.glucobridge.wear.arrowOf
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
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

/** Selbst-tickendes Alter ("3 min", "1 h") – das System haelt es ohne Push aktuell. */
private fun ageText(store: GlucoseStore): ComplicationText =
    if (!store.has() || store.ts <= 0L) plain("--")
    else TimeDifferenceComplicationText.Builder(
        TimeDifferenceStyle.SHORT_SINGLE_UNIT,
        CountUpTimeReference(Instant.ofEpochMilli(store.ts))
    ).setMinimumTimeUnit(TimeUnit.MINUTES).build()

private fun alertShortTitle(alert: WatchBolusAlert): String = when (alert.kind) {
    "BASAL" -> "Basal!"
    "SEA_EAT" -> "Essen!"
    else -> "Bolus!"
}

private fun timerTapIntent(context: Context, timerId: String, requestCode: Int): PendingIntent =
    PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, BolusTimerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(WatchBolusTimer.EXTRA_TIMER_ID, timerId)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

/**
 * Basis: SHORT_TEXT (text + optionaler title).
 * Im Normalbetrieb oeffnet ein Tipp das stille Aktualisieren (RefreshActivity); sobald eine
 * Basal-/Bolus-/SEA-Erinnerung faellig ist, zeigt sie einen kurzen Hinweis und oeffnet direkt BolusTimerActivity.
 */
abstract class BaseGlucoseComplication : SuspendingTimelineComplicationDataSourceService() {
    protected abstract fun text(store: GlucoseStore, stale: Boolean): ComplicationText
    protected open fun title(store: GlucoseStore, stale: Boolean): ComplicationText? = null
    protected open fun previewText(): ComplicationText = plain("112↗")
    protected open fun previewTitle(): ComplicationText? = null
    protected open fun textWithAlert(store: GlucoseStore, stale: Boolean, alert: WatchBolusAlert): ComplicationText =
        text(store, stale)
    protected open fun titleWithAlert(store: GlucoseStore, stale: Boolean, alert: WatchBolusAlert): ComplicationText? =
        title(store, stale) ?: plain(alertShortTitle(alert))

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        if (type == ComplicationType.SHORT_TEXT) build(previewText(), previewTitle(), null) else null

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        // On-Demand: beim Rendern der Complication einen frischen Wert anfordern (no-op im Push-Modus).
        WearRequester.requestIfOnDemand(this)
        val store = GlucoseStore(this)
        val dueAlert = WatchBolusTimer.dueOrActiveAlert(this)
        val staleText = dueAlert?.let { textWithAlert(store, true, it) } ?: text(store, true)
        val staleTitle = dueAlert?.let { titleWithAlert(store, true, it) } ?: title(store, true)
        // Standard = "veraltet". Die frische Darstellung gilt nur bis zur Veraltet-Schwelle; danach
        // schaltet das Zifferblatt von selbst um - ohne dass die Uhr dafuer geweckt werden muss.
        val staleData = build(staleText, staleTitle, dueAlert)
        if (!store.has() || store.ts <= 0L) return ComplicationDataTimeline(staleData, emptyList())
        val now = Instant.now()
        val staleAt = Instant.ofEpochMilli(store.ts + store.staleMs)
        if (!staleAt.isAfter(now)) return ComplicationDataTimeline(staleData, emptyList())
        val freshText = dueAlert?.let { textWithAlert(store, false, it) } ?: text(store, false)
        val freshTitle = dueAlert?.let { titleWithAlert(store, false, it) } ?: title(store, false)
        val fresh = build(freshText, freshTitle, dueAlert)
        return ComplicationDataTimeline(
            staleData,
            listOf(TimelineEntry(TimeInterval(now.minusSeconds(60), staleAt), fresh))
        )
    }

    private fun build(
        text: ComplicationText,
        title: ComplicationText?,
        dueAlert: WatchBolusAlert?
    ): ShortTextComplicationData {
        val tap = if (dueAlert != null) {
            timerTapIntent(this, dueAlert.id, requestCode = 2010)
        } else {
            PendingIntent.getActivity(
                this, 0, Intent(this, RefreshActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
        val b = ShortTextComplicationData.Builder(
            text = text,
            contentDescription = plain(if (dueAlert != null) "Glukose und offene Erinnerung" else "Glukose")
        ).setTapAction(tap)
        if (title != null) b.setTitle(title)
        return b.build()
    }
}

/** Nur Wert (+Pfeil). Zeigt bei faelliger Erinnerung den Hinweis im Titel. */
class ValueComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = plain(valueGlyph(store, stale))
    override fun previewText() = plain("112↗")
}

/** Nur Alter (+Pfeil im Titel). */
class AgeComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = ageText(store)
    override fun title(store: GlucoseStore, stale: Boolean): ComplicationText? =
        if (store.has()) plain(arrowGlyph(store, stale)) else null
    override fun titleWithAlert(store: GlucoseStore, stale: Boolean, alert: WatchBolusAlert): ComplicationText =
        plain("⏰ ${if (store.has()) arrowGlyph(store, stale) else alertShortTitle(alert)}")
    override fun previewText() = plain("3 min")
    override fun previewTitle() = plain("↗")
}

/** Wert (+Pfeil) im Text, Alter im Titel. */
class ValueAgeComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = plain(valueGlyph(store, stale))
    override fun textWithAlert(store: GlucoseStore, stale: Boolean, alert: WatchBolusAlert) =
        plain("⏰${valueGlyph(store, stale)}")
    override fun title(store: GlucoseStore, stale: Boolean): ComplicationText? = if (store.has()) ageText(store) else null
    override fun titleWithAlert(store: GlucoseStore, stale: Boolean, alert: WatchBolusAlert): ComplicationText? =
        title(store, stale)
    override fun previewText() = plain("112↗")
    override fun previewTitle() = plain("3 min")
}

/** Alter im Text, Wert (+Pfeil) im Titel. */
class AgeValueComplicationService : BaseGlucoseComplication() {
    override fun text(store: GlucoseStore, stale: Boolean) = ageText(store)
    override fun title(store: GlucoseStore, stale: Boolean): ComplicationText? =
        if (store.has()) plain(valueGlyph(store, stale)) else null
    override fun titleWithAlert(store: GlucoseStore, stale: Boolean, alert: WatchBolusAlert): ComplicationText =
        plain("⏰${if (store.has()) valueGlyph(store, stale) else alertShortTitle(alert)}")
    override fun previewText() = plain("3 min")
    override fun previewTitle() = plain("112↗")
}

/**
 * Eigene Zifferblatt-Complication fuer Basisinsulin & Bolus-Erinnerungen (SHORT_TEXT + LONG_TEXT):
 *  - Zeigt faellige Erinnerung ("Basal! / 18 IE"), laufenden Timer oder naechsten geplanten Basal-Termin ("Basal / 22:00")
 *  - Tipp darauf oeffnet direkt [BolusTimerActivity] (auch vorab, z. B. um 19:00 statt 22:00)
 */
class ReminderComplicationService : SuspendingTimelineComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? = when (type) {
        ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
            text = plain("18 IE"),
            contentDescription = plain("Basal-Erinnerung")
        ).setTitle(plain("Basal 22:00")).build()
        ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(
            text = plain("Basal 18 IE · 22:00"),
            contentDescription = plain("Basal-Erinnerung")
        ).setTitle(plain("Basisinsulin")).build()
        else -> null
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        val now = System.currentTimeMillis()
        val dueAlert = WatchBolusTimer.dueOrActiveAlert(this, now)
        val nextPending = WatchBolusTimer.loadTimers(this, now).firstOrNull()
        val nextBasal = WatchBolusTimer.loadNextBasal(this, now)

        val shortTitle: String
        val shortText: String
        val longTitle: String
        val longText: String
        val tap: PendingIntent

        when {
            dueAlert != null -> {
                shortTitle = alertShortTitle(dueAlert)
                shortText = if (dueAlert.kind == "SEA_EAT") "Essen!" else "${fmtUnits(dueAlert.units)} IE"
                longTitle = "Tippen zum Bestätigen"
                longText = when (dueAlert.kind) {
                    "BASAL" -> "Basal ${fmtUnits(dueAlert.units)} IE fällig"
                    "SEA_EAT" -> "SEA abgelaufen – essen!"
                    else -> "Bolus ${fmtUnits(dueAlert.units)} IE fällig"
                }
                tap = timerTapIntent(this, dueAlert.id, requestCode = 2011)
            }
            nextPending != null -> {
                val label = when (nextPending.kind) {
                    "BASAL" -> "Basal"
                    "SEA_EAT" -> "SEA"
                    else -> "Bolus"
                }
                val t = clock(nextPending.plannedTime)
                shortTitle = label
                shortText = t
                longTitle = "Geplante Erinnerung"
                longText = if (nextPending.kind == "SEA_EAT") "Essen um $t" else "$label ${fmtUnits(nextPending.units)} IE · $t"
                tap = timerTapIntent(this, nextPending.id, requestCode = 2011)
            }
            nextBasal != null -> {
                val t = clock(nextBasal.plannedTime)
                shortTitle = "Basal"
                shortText = t
                longTitle = nextBasal.mealTitle.ifBlank { "Basisinsulin" }
                longText = "Basal ${fmtUnits(nextBasal.units)} IE · $t"
                tap = timerTapIntent(this, nextBasal.id, requestCode = 2011)
            }
            else -> {
                shortTitle = "Basal"
                shortText = "✓"
                longTitle = "GlucoBridge"
                longText = "Keine offene Erinnerung"
                tap = PendingIntent.getActivity(
                    this,
                    2012,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }
        }

        val data: ComplicationData = if (request.complicationType == ComplicationType.LONG_TEXT) {
            LongTextComplicationData.Builder(
                text = plain(longText),
                contentDescription = plain(longText)
            ).setTitle(plain(longTitle)).setTapAction(tap).build()
        } else {
            ShortTextComplicationData.Builder(
                text = plain(shortText),
                contentDescription = plain("$shortTitle $shortText")
            ).setTitle(plain(shortTitle)).setTapAction(tap).build()
        }
        return ComplicationDataTimeline(data, emptyList())
    }

    private fun fmtUnits(u: Double): String =
        String.format(Locale.GERMANY, if (u % 1.0 == 0.0) "%.0f" else "%.1f", u)

    private fun clock(ts: Long): String =
        if (ts <= 0L) "--:--" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
}

/** Zifferblatt-Complication als 1-Tipp-Direktstart fuer Mahlzeit & Bolus ("+ Neu / Gluco"). */
class QuickEntryComplicationService : SuspendingTimelineComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        if (type == ComplicationType.SHORT_TEXT) {
            ShortTextComplicationData.Builder(
                text = plain("+ Neu"),
                contentDescription = plain("Mahlzeit oder Bolus eintragen")
            ).setTitle(plain("Gluco")).build()
        } else null

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        val tap = PendingIntent.getActivity(
            this,
            2013,
            Intent(this, WatchEntryActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(WatchEntryActivity.EXTRA_MODE, WatchEntryActivity.MODE_MENU)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val data = ShortTextComplicationData.Builder(
            text = plain("+ Neu"),
            contentDescription = plain("Mahlzeit oder Bolus eintragen")
        ).setTitle(plain("Gluco")).setTapAction(tap).build()
        return ComplicationDataTimeline(data, emptyList())
    }
}

/** Aktualisiert alle Watchface-Complications (aus Listener/App/Timer aufgerufen). */
internal fun requestComplicationUpdates(ctx: Context) {
    val classes = listOf(
        ValueComplicationService::class.java,
        AgeComplicationService::class.java,
        ValueAgeComplicationService::class.java,
        AgeValueComplicationService::class.java,
        ReminderComplicationService::class.java,
        QuickEntryComplicationService::class.java
    )
    for (cls in classes) {
        runCatching {
            ComplicationDataSourceUpdateRequester
                .create(ctx, ComponentName(ctx, cls))
                .requestUpdateAll()
        }
    }
}
