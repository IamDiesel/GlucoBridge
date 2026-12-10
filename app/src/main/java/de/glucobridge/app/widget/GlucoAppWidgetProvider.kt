package de.glucobridge.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.MainActivity
import de.glucobridge.app.R
import de.glucobridge.app.auto.GlucoAutoRenderer
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.Settings

/**
 * Startbildschirm- & Android-Auto-"Car Widgets"-Provider fuer den aktuellen Glukosewert
 * inklusive optionaler 3-Stunden-Kurve ab einer Widget-Hoehe von ~110 dp.
 */
class GlucoAppWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val (state, settings) = currentStateAndSettings(context)
        updateWidgetIds(context, appWidgetManager, appWidgetIds, state, settings)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val (state, settings) = currentStateAndSettings(context)
        updateWidgetIds(context, appWidgetManager, intArrayOf(appWidgetId), state, settings)
    }

    private fun currentStateAndSettings(context: Context): Pair<GlucoseState, Settings> {
        val repo = (context.applicationContext as? GlucoBridgeApp)?.container?.glucoseRepository
        return if (repo != null) repo.state.value to repo.settings.value
        else GlucoseState.Loading to Settings()
    }

    companion object {
        fun updateAll(context: Context, state: GlucoseState, settings: Settings) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(context, GlucoAppWidgetProvider::class.java))
                if (ids.isEmpty()) return
                updateWidgetIds(context, mgr, ids, state, settings)
            }
        }

        private fun updateWidgetIds(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            state: GlucoseState,
            settings: Settings
        ) {
            if (appWidgetIds.isEmpty()) return
            val snap = GlucoAutoRenderer.snapshot(state, settings)
            var cachedSparkline: Bitmap? = null
            var sparklineComputed = false

            val openIntent = PendingIntent.getActivity(
                context,
                301,
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                ),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            appWidgetIds.forEach { widgetId ->
                val options = runCatching { appWidgetManager.getAppWidgetOptions(widgetId) }.getOrNull()
                val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160) ?: 160
                val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60) ?: 60
                val showChart = minH >= 110 && minW >= 180

                val views = RemoteViews(context.packageName, R.layout.widget_glucose)
                views.setOnClickPendingIntent(R.id.widget_root, openIntent)
                views.setInt(R.id.widget_accent, "setBackgroundColor", snap.zoneColorInt)

                val reading = snap.reading
                if (reading != null) {
                    val valTxt = formatGlucose(reading.valueMgDl, settings.unit)
                    val arrowTxt = if (snap.stale) "" else " ${GlucoAutoRenderer.trendGlyph(reading.trend)}".trimEnd()
                    views.setTextViewText(R.id.widget_value, "$valTxt$arrowTxt")
                    views.setTextColor(R.id.widget_value, snap.zoneColorInt)
                    views.setTextViewTextSize(
                        R.id.widget_value,
                        TypedValue.COMPLEX_UNIT_SP,
                        if (minW < 140) 24f else 30f
                    )
                    val unitTxt = if (snap.stale) "${unitLabel(settings.unit)} · veraltet" else unitLabel(settings.unit)
                    views.setTextViewText(R.id.widget_unit, unitTxt)
                    views.setViewVisibility(R.id.widget_unit, View.VISIBLE)
                    views.setTextViewText(R.id.widget_subtitle, snap.subtitle)
                } else {
                    views.setTextViewText(R.id.widget_value, snap.headline)
                    views.setTextColor(R.id.widget_value, Color.WHITE)
                    views.setTextViewTextSize(R.id.widget_value, TypedValue.COMPLEX_UNIT_SP, 20f)
                    views.setViewVisibility(R.id.widget_unit, View.GONE)
                    views.setTextViewText(R.id.widget_subtitle, snap.subtitle)
                }

                if (showChart) {
                    if (!sparklineComputed) {
                        cachedSparkline = GlucoAutoRenderer.renderWidgetSparklineBitmap(snap)
                        sparklineComputed = true
                    }
                    val bmp = cachedSparkline
                    if (bmp != null) {
                        views.setImageViewBitmap(R.id.widget_chart, bmp)
                        views.setViewVisibility(R.id.widget_chart, View.VISIBLE)
                    } else {
                        views.setViewVisibility(R.id.widget_chart, View.GONE)
                    }
                } else {
                    views.setViewVisibility(R.id.widget_chart, View.GONE)
                }

                runCatching { appWidgetManager.updateAppWidget(widgetId, views) }
            }
        }
    }
}
