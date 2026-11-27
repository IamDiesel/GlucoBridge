package de.glucobridge.app

import android.app.Application
import android.content.pm.ApplicationInfo
import de.glucobridge.core.api.SourceLog
import de.glucobridge.app.di.AppContainer
import de.glucobridge.app.data.SensorTrendLog
import de.glucobridge.core.api.SensorTrendProbe

class GlucoBridgeApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Diagnose-Logs der Datenquellen nur in Debug-Builds.
        SourceLog.enabled = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // Diagnose: mitzaehlen, welchen Trendpfeil die Datenquelle liefert (Reiter "Trend").
        val trendLog = SensorTrendLog(this)
        SensorTrendProbe.listener = { present, raw -> trendLog.record(present, raw) }
        container = AppContainer(this)
    }
}
