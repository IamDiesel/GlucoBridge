package de.glucobridge.app.data

import android.content.Context
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.domain.DataSourceMode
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
            dynamicColor = prefs.getBoolean(K_DYNAMIC_COLOR, d.dynamicColor)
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
            .apply()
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
    }
}
