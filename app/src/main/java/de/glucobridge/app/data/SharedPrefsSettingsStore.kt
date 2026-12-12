package de.glucobridge.app.data

import android.content.Context
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.domain.BasalChartMode
import de.glucobridge.domain.DataSourceMode
import de.glucobridge.domain.QuickLaunchAction
import de.glucobridge.domain.Settings
import de.glucobridge.domain.WearHistoryMode
import de.glucobridge.domain.WearMode
import de.glucobridge.domain.WearUrgency
import de.glucobridge.domain.SettingsStore
import de.glucobridge.domain.ExtremeMode
import de.glucobridge.domain.TrendConfig
import de.glucobridge.domain.TrendSensitivity
import de.glucobridge.domain.TrendSource

/** Einfache, nicht-sensible Einstellungen in SharedPreferences (FR-P). */
class SharedPrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.applicationContext
        .getSharedPreferences("glucobridge_settings", Context.MODE_PRIVATE)

    override suspend fun load(): Settings {
        val d = Settings()
        return Settings(
            pollIntervalMin = prefs.getInt(K_POLL, d.pollIntervalMin),
            target = TargetRange(
                lowMgDl = prefs.getInt(K_LOW, d.target.lowMgDl),
                highMgDl = prefs.getInt(K_HIGH, d.target.highMgDl)
            ),
            unit = runCatching { GlucoseUnit.valueOf(prefs.getString(K_UNIT, d.unit.name)!!) }.getOrDefault(d.unit),
            dataSource = runCatching { DataSourceMode.valueOf(prefs.getString(K_SRC, d.dataSource.name)!!) }.getOrDefault(d.dataSource),
            staleThresholdMin = prefs.getInt(K_STALE, d.staleThresholdMin),
            backgroundEnabled = prefs.getBoolean(K_BG, d.backgroundEnabled),
            wearMode = runCatching { WearMode.valueOf(prefs.getString(K_WEAR, d.wearMode.name)!!) }.getOrDefault(d.wearMode),
            adaptivePolling = prefs.getBoolean(K_ADAPTIVE, d.adaptivePolling),
            sparseHistoryFetch = prefs.getBoolean(K_SPARSE_HIST, d.sparseHistoryFetch),
            nightMode = prefs.getBoolean(K_NIGHT, d.nightMode),
            nightStartHour = prefs.getInt(K_NIGHT_START, d.nightStartHour).coerceIn(0, 23),
            nightEndHour = prefs.getInt(K_NIGHT_END, d.nightEndHour).coerceIn(0, 23),
            nightIntervalMin = prefs.getInt(K_NIGHT_INTERVAL, d.nightIntervalMin).coerceIn(1, 60),
            wearPushIntervalMin = prefs.getInt(K_WEAR_INTERVAL, d.wearPushIntervalMin).coerceIn(0, 60),
            wearAdaptive = prefs.getBoolean(K_WEAR_ADAPTIVE, d.wearAdaptive),
            wearNightMode = prefs.getBoolean(K_WEAR_NIGHT, d.wearNightMode),
            wearNightStartHour = prefs.getInt(K_WEAR_NIGHT_START, d.wearNightStartHour).coerceIn(0, 23),
            wearNightEndHour = prefs.getInt(K_WEAR_NIGHT_END, d.wearNightEndHour).coerceIn(0, 23),
            wearNightIntervalMin = prefs.getInt(K_WEAR_NIGHT_INTERVAL, d.wearNightIntervalMin).coerceIn(1, 60),
            wearSignificantOnly = prefs.getBoolean(K_WEAR_SIGNIFICANT, d.wearSignificantOnly),
            wearHistoryMode = runCatching { WearHistoryMode.valueOf(prefs.getString(K_WEAR_HIST, d.wearHistoryMode.name)!!) }.getOrDefault(d.wearHistoryMode),
            wearUrgency = runCatching { WearUrgency.valueOf(prefs.getString(K_WEAR_URGENCY, d.wearUrgency.name)!!) }.getOrDefault(d.wearUrgency),
            wearSkipWhenDisconnected = prefs.getBoolean(K_WEAR_SKIP, d.wearSkipWhenDisconnected),
            alarmLowHintEnabled = prefs.getBoolean(K_ALARM_LOW_HINT_ON, d.alarmLowHintEnabled),
            alarmLowHintMgDl = prefs.getInt(K_ALARM_LOW_HINT, d.alarmLowHintMgDl),
            alarmLowEnabled = prefs.getBoolean(K_ALARM_LOW_ON, d.alarmLowEnabled),
            alarmLowMgDl = prefs.getInt(K_ALARM_LOW, d.alarmLowMgDl),
            alarmHighEnabled = prefs.getBoolean(K_ALARM_HIGH_ON, d.alarmHighEnabled),
            alarmHighMgDl = prefs.getInt(K_ALARM_HIGH, d.alarmHighMgDl),
            alarmRepeatMin = prefs.getInt(K_ALARM_REPEAT, d.alarmRepeatMin).coerceIn(0, 120),
            alarmOnPhone = prefs.getBoolean(K_ALARM_PHONE, d.alarmOnPhone),
            alarmOnWatch = prefs.getBoolean(K_ALARM_WATCH, d.alarmOnWatch),
            historyRetentionDays = prefs.getInt(K_RETENTION, d.historyRetentionDays).coerceAtLeast(0),
            trendSource = runCatching { TrendSource.valueOf(prefs.getString(K_TREND_SRC, d.trendSource.name)!!) }.getOrDefault(d.trendSource),
            trendSensitivity = runCatching { TrendSensitivity.valueOf(prefs.getString(K_TREND_SENS, d.trendSensitivity.name)!!) }.getOrDefault(d.trendSensitivity),
            trendFallEarlier = prefs.getBoolean(K_TREND_FALL_EARLIER, d.trendFallEarlier),
            trendRiseSlight = prefs.getFloat(K_TREND_RISE_1, d.trendRiseSlight),
            trendRiseStrong = prefs.getFloat(K_TREND_RISE_2, d.trendRiseStrong),
            trendFallSlight = prefs.getFloat(K_TREND_FALL_1, d.trendFallSlight),
            trendFallStrong = prefs.getFloat(K_TREND_FALL_2, d.trendFallStrong),
            forecastEnabled = prefs.getBoolean(K_FC_ON, d.forecastEnabled),
            forecastAlgorithm = runCatching {
                val raw = prefs.getString(K_FC_ALGO, d.forecastAlgorithm.name) ?: d.forecastAlgorithm.name
                de.glucobridge.domain.ForecastAlgorithm.valueOf(raw)
            }.getOrDefault(d.forecastAlgorithm),
            forecastHorizonMinutes = de.glucobridge.domain.TrendConfig.normalizeHorizon(
                prefs.getInt(K_FC_HORIZON, d.forecastHorizonMinutes)
            ),
            forecastContextEnabled = prefs.getBoolean(K_FC_CONTEXT, d.forecastContextEnabled),
            forecastOnWatch = prefs.getBoolean(K_FC_WATCH, d.forecastOnWatch),
            forecastCoverage = if (prefs.getInt(K_FC_COVERAGE, d.forecastCoverage) >= 90) 90 else 80,
            extremeEnabled = prefs.getBoolean(K_EX_ON, d.extremeEnabled),
            extremeMode = runCatching { ExtremeMode.valueOf(prefs.getString(K_EX_MODE, d.extremeMode.name)!!) }.getOrDefault(d.extremeMode),
            extremeRarityPermille = prefs.getInt(K_EX_RARITY, d.extremeRarityPermille).coerceIn(1, 100),
            extremeManualRate = prefs.getFloat(K_EX_RATE, d.extremeManualRate)
                .coerceIn(TrendConfig.EXTREME_RATE_MIN, TrendConfig.EXTREME_RATE_MAX),
            fastPollOnFall = prefs.getBoolean(K_FAST_FALL, d.fastPollOnFall),
            sensorCleanup = prefs.getBoolean(K_SENSOR_CLEANUP, d.sensorCleanup),
            gapAlarmEnabled = prefs.getBoolean(K_GAP_ALARM, d.gapAlarmEnabled),
            dynamicColor = prefs.getBoolean(K_DYNAMIC_COLOR, d.dynamicColor),
            chartShowMeals = prefs.getBoolean(K_CHART_MEALS, d.chartShowMeals),
            chartShowBolus = prefs.getBoolean(K_CHART_BOLUS, d.chartShowBolus),
            chartBasalMode = run {
                val raw = prefs.getString(K_CHART_BASAL_MODE, null)
                if (raw != null) {
                    runCatching { BasalChartMode.valueOf(raw) }.getOrDefault(d.chartBasalMode)
                } else {
                    if (prefs.getBoolean(K_CHART_BASAL, true)) d.chartBasalMode else BasalChartMode.OFF
                }
            },
            chartShowBasal = (prefs.getString(K_CHART_BASAL_MODE, null)?.let {
                runCatching { BasalChartMode.valueOf(it) }.getOrDefault(d.chartBasalMode) != BasalChartMode.OFF
            } ?: prefs.getBoolean(K_CHART_BASAL, d.chartShowBasal)),
            glucoseQuickFab = prefs.getBoolean(K_GLUCOSE_FAB, d.glucoseQuickFab),
            quickTriggerAction = runCatching { QuickLaunchAction.valueOf(prefs.getString(K_QUICK_ACTION, d.quickTriggerAction.name)!!) }.getOrDefault(d.quickTriggerAction),
            quickTapLauncherEnabled = prefs.getBoolean(K_QUICK_TAP_ALIAS, d.quickTapLauncherEnabled),
            androidAutoAlerts = prefs.getBoolean(K_AUTO_ALERTS, d.androidAutoAlerts),
            androidAutoMediaWidget = prefs.getBoolean(K_AUTO_MEDIA, d.androidAutoMediaWidget),
            androidAutoStatusNotification = prefs.getBoolean(K_AUTO_STATUS, d.androidAutoStatusNotification),
            basalReminderEnabled = prefs.getBoolean(K_BASAL_REM_ON, d.basalReminderEnabled),
            reminderOnPhone = prefs.getBoolean(K_REM_PHONE, d.reminderOnPhone),
            reminderOnWatch = prefs.getBoolean(K_REM_WATCH, d.reminderOnWatch),
            reminderUseAlarmSound = prefs.getBoolean(K_REM_ALARM_SOUND, d.reminderUseAlarmSound),
            basalReminderSnoozeMin = prefs.getInt(K_BASAL_SNOOZE, d.basalReminderSnoozeMin).coerceIn(1, 180),
            basalReminderRepeatMin = prefs.getInt(K_BASAL_REPEAT, d.basalReminderRepeatMin).coerceIn(0, 120),
            bolusTimerSnoozeMin = prefs.getInt(K_BOLUS_SNOOZE, d.bolusTimerSnoozeMin).coerceIn(1, 180)
        )
    }

    override suspend fun save(settings: Settings) {
        prefs.edit()
            .putInt(K_POLL, settings.pollIntervalMin)
            .putInt(K_LOW, settings.target.lowMgDl)
            .putInt(K_HIGH, settings.target.highMgDl)
            .putString(K_UNIT, settings.unit.name)
            .putString(K_SRC, settings.dataSource.name)
            .putInt(K_STALE, settings.staleThresholdMin)
            .putBoolean(K_BG, settings.backgroundEnabled)
            .putString(K_WEAR, settings.wearMode.name)
            .putBoolean(K_ADAPTIVE, settings.adaptivePolling)
            .putBoolean(K_SPARSE_HIST, settings.sparseHistoryFetch)
            .putBoolean(K_NIGHT, settings.nightMode)
            .putInt(K_NIGHT_START, settings.nightStartHour)
            .putInt(K_NIGHT_END, settings.nightEndHour)
            .putInt(K_NIGHT_INTERVAL, settings.nightIntervalMin)
            .putInt(K_WEAR_INTERVAL, settings.wearPushIntervalMin)
            .putBoolean(K_WEAR_ADAPTIVE, settings.wearAdaptive)
            .putBoolean(K_WEAR_NIGHT, settings.wearNightMode)
            .putInt(K_WEAR_NIGHT_START, settings.wearNightStartHour)
            .putInt(K_WEAR_NIGHT_END, settings.wearNightEndHour)
            .putInt(K_WEAR_NIGHT_INTERVAL, settings.wearNightIntervalMin)
            .putBoolean(K_WEAR_SIGNIFICANT, settings.wearSignificantOnly)
            .putString(K_WEAR_HIST, settings.wearHistoryMode.name)
            .putString(K_WEAR_URGENCY, settings.wearUrgency.name)
            .putBoolean(K_WEAR_SKIP, settings.wearSkipWhenDisconnected)
            .putBoolean(K_ALARM_LOW_HINT_ON, settings.alarmLowHintEnabled)
            .putInt(K_ALARM_LOW_HINT, settings.alarmLowHintMgDl)
            .putBoolean(K_ALARM_LOW_ON, settings.alarmLowEnabled)
            .putInt(K_ALARM_LOW, settings.alarmLowMgDl)
            .putBoolean(K_ALARM_HIGH_ON, settings.alarmHighEnabled)
            .putInt(K_ALARM_HIGH, settings.alarmHighMgDl)
            .putInt(K_ALARM_REPEAT, settings.alarmRepeatMin)
            .putBoolean(K_ALARM_PHONE, settings.alarmOnPhone)
            .putBoolean(K_ALARM_WATCH, settings.alarmOnWatch)
            .putInt(K_RETENTION, settings.historyRetentionDays)
            .putString(K_TREND_SRC, settings.trendSource.name)
            .putString(K_TREND_SENS, settings.trendSensitivity.name)
            .putBoolean(K_TREND_FALL_EARLIER, settings.trendFallEarlier)
            .putFloat(K_TREND_RISE_1, settings.trendRiseSlight)
            .putFloat(K_TREND_RISE_2, settings.trendRiseStrong)
            .putFloat(K_TREND_FALL_1, settings.trendFallSlight)
            .putFloat(K_TREND_FALL_2, settings.trendFallStrong)
            .putBoolean(K_FC_ON, settings.forecastEnabled)
            .putString(K_FC_ALGO, settings.forecastAlgorithm.name)
            .putInt(K_FC_HORIZON, de.glucobridge.domain.TrendConfig.normalizeHorizon(settings.forecastHorizonMinutes))
            .putBoolean(K_FC_CONTEXT, settings.forecastContextEnabled)
            .putBoolean(K_FC_WATCH, settings.forecastOnWatch)
            .putInt(K_FC_COVERAGE, settings.forecastCoverage)
            .putBoolean(K_EX_ON, settings.extremeEnabled)
            .putString(K_EX_MODE, settings.extremeMode.name)
            .putInt(K_EX_RARITY, settings.extremeRarityPermille)
            .putFloat(K_EX_RATE, settings.extremeManualRate)
            .putBoolean(K_FAST_FALL, settings.fastPollOnFall)
            .putBoolean(K_SENSOR_CLEANUP, settings.sensorCleanup)
            .putBoolean(K_GAP_ALARM, settings.gapAlarmEnabled)
            .putBoolean(K_DYNAMIC_COLOR, settings.dynamicColor)
            .putBoolean(K_CHART_MEALS, settings.chartShowMeals)
            .putBoolean(K_CHART_BOLUS, settings.chartShowBolus)
            .putBoolean(K_CHART_BASAL, settings.chartBasalMode != de.glucobridge.domain.BasalChartMode.OFF)
            .putString(K_CHART_BASAL_MODE, settings.chartBasalMode.name)
            .putBoolean(K_GLUCOSE_FAB, settings.glucoseQuickFab)
            .putString(K_QUICK_ACTION, settings.quickTriggerAction.name)
            .putBoolean(K_QUICK_TAP_ALIAS, settings.quickTapLauncherEnabled)
            .putBoolean(K_AUTO_ALERTS, settings.androidAutoAlerts)
            .putBoolean(K_AUTO_MEDIA, settings.androidAutoMediaWidget)
            .putBoolean(K_AUTO_STATUS, settings.androidAutoStatusNotification)
            .putBoolean(K_BASAL_REM_ON, settings.basalReminderEnabled)
            .putBoolean(K_REM_PHONE, settings.reminderOnPhone)
            .putBoolean(K_REM_WATCH, settings.reminderOnWatch)
            .putBoolean(K_REM_ALARM_SOUND, settings.reminderUseAlarmSound)
            .putInt(K_BASAL_SNOOZE, settings.basalReminderSnoozeMin)
            .putInt(K_BASAL_REPEAT, settings.basalReminderRepeatMin)
            .putInt(K_BOLUS_SNOOZE, settings.bolusTimerSnoozeMin)
            .apply()
    }

    /** Exportiert alle App-Einstellungen zeilenweise als getypte Schluessel-Wert-Paare. */
    fun exportLines(): List<String> =
        prefs.all.entries
            .sortedBy { it.key }
            .mapNotNull { (k, v) ->
                val cleanKey = k.replace('\n', ' ').replace('\r', ' ').replace('=', '_')
                when (v) {
                    is Boolean -> "B:$cleanKey=$v"
                    is Int -> "I:$cleanKey=$v"
                    is Long -> "L:$cleanKey=$v"
                    is Float -> "F:$cleanKey=$v"
                    is String -> "S:$cleanKey=${v.replace('\n', ' ').replace('\r', ' ')}"
                    else -> null
                }
            }

    /** Liest exportierte Einstellungen wieder ein und liefert den aktualisierten [Settings]-Stand. */
    suspend fun importLines(lines: List<String>): Settings {
        val e = prefs.edit()
        var applied = 0
        for (line in lines) {
            if (line.length < 4 || line[1] != ':') continue
            val eq = line.indexOf('=', startIndex = 2)
            if (eq <= 2) continue
            val key = line.substring(2, eq)
            val rawVal = line.substring(eq + 1)
            when (line[0]) {
                'B' -> { e.putBoolean(key, rawVal == "true"); applied++ }
                'I' -> rawVal.toIntOrNull()?.let { e.putInt(key, it); applied++ }
                'L' -> rawVal.toLongOrNull()?.let { e.putLong(key, it); applied++ }
                'F' -> rawVal.toFloatOrNull()?.let { e.putFloat(key, it); applied++ }
                'S' -> { e.putString(key, rawVal); applied++ }
            }
        }
        if (applied > 0) e.apply()
        return load()
    }

    private companion object {
        const val K_POLL = "poll_interval_min"
        const val K_LOW = "target_low"
        const val K_HIGH = "target_high"
        const val K_UNIT = "unit"
        const val K_SRC = "data_source"
        const val K_STALE = "stale_min"
        const val K_BG = "background_enabled"
        const val K_WEAR = "wear_mode"
        const val K_ADAPTIVE = "adaptive_polling"
        const val K_SPARSE_HIST = "sparse_history_fetch"
        const val K_NIGHT = "night_mode"
        const val K_NIGHT_START = "night_start_hour"
        const val K_NIGHT_END = "night_end_hour"
        const val K_NIGHT_INTERVAL = "night_interval_min"
        const val K_WEAR_INTERVAL = "wear_push_interval_min"
        const val K_WEAR_ADAPTIVE = "wear_adaptive"
        const val K_WEAR_NIGHT = "wear_night_mode"
        const val K_WEAR_NIGHT_START = "wear_night_start_hour"
        const val K_WEAR_NIGHT_END = "wear_night_end_hour"
        const val K_WEAR_NIGHT_INTERVAL = "wear_night_interval_min"
        const val K_WEAR_SIGNIFICANT = "wear_significant_only"
        const val K_WEAR_HIST = "wear_history_mode"
        const val K_WEAR_URGENCY = "wear_urgency"
        const val K_WEAR_SKIP = "wear_skip_disconnected"
        const val K_ALARM_LOW_HINT_ON = "alarm_low_hint_enabled"
        const val K_ALARM_LOW_HINT = "alarm_low_hint_mgdl"
        const val K_ALARM_LOW_ON = "alarm_low_enabled"
        const val K_ALARM_LOW = "alarm_low_mgdl"
        const val K_ALARM_HIGH_ON = "alarm_high_enabled"
        const val K_ALARM_HIGH = "alarm_high_mgdl"
        const val K_ALARM_REPEAT = "alarm_repeat_min"
        const val K_ALARM_PHONE = "alarm_on_phone"
        const val K_ALARM_WATCH = "alarm_on_watch"
        const val K_RETENTION = "history_retention_days"
        const val K_TREND_SRC = "trend_source"
        const val K_TREND_SENS = "trend_sensitivity"
        const val K_TREND_FALL_EARLIER = "trend_fall_earlier"
        const val K_TREND_RISE_1 = "trend_rise_slight"
        const val K_TREND_RISE_2 = "trend_rise_strong"
        const val K_TREND_FALL_1 = "trend_fall_slight"
        const val K_TREND_FALL_2 = "trend_fall_strong"
        const val K_FC_ON = "forecast_enabled"
        const val K_FC_ALGO = "forecast_algorithm"
        const val K_FC_HORIZON = "forecast_horizon_minutes"
        const val K_FC_CONTEXT = "forecast_context_enabled"
        const val K_FC_WATCH = "forecast_on_watch"
        const val K_FC_COVERAGE = "forecast_coverage"
        const val K_EX_ON = "extreme_enabled"
        const val K_EX_MODE = "extreme_mode"
        const val K_EX_RARITY = "extreme_rarity_permille"
        const val K_EX_RATE = "extreme_manual_rate"
        const val K_FAST_FALL = "fast_poll_on_fall"
        const val K_SENSOR_CLEANUP = "sensor_cleanup"
        const val K_GAP_ALARM = "gap_alarm_enabled"
        const val K_DYNAMIC_COLOR = "dynamic_color"
        const val K_CHART_MEALS = "chart_show_meals"
        const val K_CHART_BOLUS = "chart_show_bolus"
        const val K_CHART_BASAL = "chart_show_basal"
        const val K_CHART_BASAL_MODE = "chart_basal_mode"
        const val K_GLUCOSE_FAB = "glucose_quick_fab"
        const val K_QUICK_ACTION = "quick_trigger_action"
        const val K_QUICK_TAP_ALIAS = "quick_tap_launcher"
        const val K_AUTO_ALERTS = "android_auto_alerts"
        const val K_AUTO_MEDIA = "android_auto_media_widget"
        const val K_AUTO_STATUS = "android_auto_status_notif"
        const val K_BASAL_REM_ON = "basal_reminder_enabled"
        const val K_REM_PHONE = "reminder_on_phone"
        const val K_REM_WATCH = "reminder_on_watch"
        const val K_REM_ALARM_SOUND = "reminder_use_alarm_sound"
        const val K_BASAL_SNOOZE = "basal_reminder_snooze_min"
        const val K_BASAL_REPEAT = "basal_reminder_repeat_min"
        const val K_BOLUS_SNOOZE = "bolus_timer_snooze_min"
    }
}
