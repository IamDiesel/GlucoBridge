package de.glucobridge.app.wear

import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.data.WatchActivityLog
import de.glucobridge.domain.WatchPacket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handy-Seite des On-Demand-Modus: die Uhr fragt beim Hinschauen unter /glucose-request an.
 * Wir holen hoechstens einmal pro Minute frisch vom Server (sonst Cache) und pushen das Ergebnis
 * ueber den bestehenden /glucose-Kanal zurueck an die Uhr.
 *
 * Dazu der Rueckkanal fuer Bewegung und Training: die Uhr legt unter /activity ab, was Health Services
 * meldet (Zustand, Puls, Schritte); hier wird es mitgeschrieben (siehe [WatchActivityLog]) und als
 * Bewegungs-Eintrag ins Tagebuch uebernommen (siehe ActivityTracker).
 */
class PhoneWearRequestService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != PATH_REQUEST) return
        val container = (applicationContext as GlucoBridgeApp).container
        val repo = container.glucoseRepository
        val syncer = container.wearSyncer

        val now = System.currentTimeMillis()
        val doFetch = now - lastFetchAt >= MIN_FETCH_INTERVAL_MS
        if (doFetch) {
            lastFetchAt = now
            // Blockiert diesen Binder-Thread kurz, damit der Service bis zur Antwort lebt.
            runBlocking { withTimeoutOrNull(FETCH_TIMEOUT_MS) { runCatching { repo.refreshNow() } } }
        }
        // Frischen Wert oder (bei Rate-Limit) den Cache an die Uhr schicken.
        syncer.pushCurrent()
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED || e.dataItem.uri.path != PATH_ACTIVITY) continue
            runCatching {
                val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                val log = WatchActivityLog(applicationContext)
                // Schrittstand des Pakets davor: daraus ergibt sich das Gehtempo.
                val before = log.snapshot().current
                val now = System.currentTimeMillis()
                val packet = WatchPacket(
                    state = m.getString("state") ?: "", since = m.getLong("since"),
                    exercise = m.getString("exercise") ?: "",
                    hr = m.getInt("hr"), hrAt = m.getLong("hrAt"),
                    steps = m.getLong("steps", -1L), stepsAt = m.getLong("stepsAt"),
                    prevSteps = before?.steps ?: -1L, prevStepsAt = before?.stepsAt ?: 0L,
                    receivedAt = now
                )
                val fresh = log.record(
                    state = packet.state, since = packet.since, exercise = packet.exercise,
                    hr = packet.hr, hrAt = packet.hrAt, steps = packet.steps, stepsAt = packet.stepsAt,
                    reason = m.getString("reason") ?: "", urgent = m.getBoolean("urgent"),
                    sentAt = m.getLong("sentAt"), receivedAt = now
                )
                // Als Bewegung ins Tagebuch (Training, Schlaf, Gehen). Kurz warten, damit der Eintrag geschrieben ist.
                if (fresh) {
                    val journal = (applicationContext as GlucoBridgeApp).container.journalRepository
                    runBlocking { withTimeoutOrNull(WRITE_TIMEOUT_MS) { journal.onWatchPacket(packet) } }
                }
            }
        }
    }

    companion object {
        const val PATH_REQUEST = "/glucose-request"
        const val PATH_ACTIVITY = "/activity"
        private const val MIN_FETCH_INTERVAL_MS = 60_000L
        private const val FETCH_TIMEOUT_MS = 12_000L
        private const val WRITE_TIMEOUT_MS = 3_000L
        @Volatile private var lastFetchAt = 0L
    }
}
