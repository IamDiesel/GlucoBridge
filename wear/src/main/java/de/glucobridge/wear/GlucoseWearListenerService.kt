package de.glucobridge.wear

import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import de.glucobridge.wear.complication.requestComplicationUpdates
import de.glucobridge.wear.tile.GlucoseTileService

/** Empfaengt /glucose-Updates auch ohne offene App und frischt Tile + Complication auf. */
class GlucoseWearListenerService : WearableListenerService() {
    /** Alarm vom Handy: Uhr vibriert selbst (unabhaengig von der Handy-Benachrichtigung). */
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WatchAlarm.PATH -> WatchAlarm.handle(this, event.data)
            WatchBolusTimer.PATH_ALERT -> WatchBolusTimer.handleAlert(this, event.data)
            WatchEntryStore.PATH_DOSE_REPLY,
            WatchEntryStore.PATH_VOICE_REPLY,
            WatchEntryStore.PATH_VOICE_STATE,
            WatchEntryStore.PATH_WATCH_ENTRY_ACK,
            WatchEntryStore.PATH_DRAFT_SYNC -> WatchEntryStore.handleMessage(this, event.path, event.data)
        }
    }

    override fun onDataChanged(events: DataEventBuffer) {
        var changed = false
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED) continue
            val path = e.dataItem.uri.path
            if (path == WatchEntryStore.PATH_CATALOG) {
                WatchEntryStore.saveCatalog(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                continue
            }
            if (path == WatchEntryStore.PATH_VOICE_STATE) {
                WatchEntryStore.handleVoiceStateDataMap(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                continue
            }
            if (path == WatchEntryStore.PATH_DRAFT_SYNC) {
                WatchEntryStore.handleRemoteDraftDataMap(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                continue
            }
            if (path == WatchBolusTimer.PATH_TIMERS) {
                WatchBolusTimer.saveTimers(this, DataMapItem.fromDataItem(e.dataItem).dataMap)
                changed = true
                continue
            }
            if (path == "/glucose") {
                val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                GlucoseStore(this).save(
                    m.getInt("value"), m.getString("trend") ?: "UNKNOWN", m.getLong("ts"),
                    m.getInt("targetLow", 70), m.getInt("targetHigh", 180), m.getString("unit") ?: "MG_DL",
                    m.getString("mode") ?: "PUSH",
                    m.getLong("staleMs", GlucoseStore.DEFAULT_STALE_MS)
                )
                GlucoseStore(this).saveAlarmLimits(m.getInt("alarmLow", 0), m.getInt("alarmHigh", 0))
                GlucoseStore(this).saveForecast(
                    fan = m.getLongArray("fcFan"),
                    extreme = m.getLongArray("fcExtreme"),
                    stepMinutes = m.getLongArray("fcMinutes"),
                    stepFan = m.getLongArray("fcStepFan"),
                    stepExtreme = m.getLongArray("fcStepExtreme")
                )
                // Verlauf in den 6h-Cache der Uhr einmischen (fuer Sparkline nach Kaltstart).
                val hts = m.getLongArray("histTs") ?: LongArray(0)
                val hvl = m.getLongArray("histVal")?.let { a -> IntArray(a.size) { a[it].toInt() } } ?: IntArray(0)
                runCatching { GlucoseHistoryStore(this).merge(hts, hvl) }
                changed = true
            }
        }
        if (changed) {
            // Regelmaessiger Anlass, um die Anmeldung fuer Bewegung/Training zu pruefen (billig, wenn sie steht).
            runCatching { ActivityMonitor.ensureRegistered(this) }
            runCatching { TileService.getUpdater(this).requestUpdate(GlucoseTileService::class.java) }
            requestComplicationUpdates(this)
        }
    }
}
