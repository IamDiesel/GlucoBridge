package de.glucobridge.app.wear

import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.alarm.BolusTimerManager
import de.glucobridge.app.data.WatchActivityLog
import de.glucobridge.domain.WatchPacket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handy-Seite des On-Demand-Modus: die Uhr fragt beim Hinschauen unter /glucose-request an.
 * Wir holen hoechstens einmal pro Minute frisch vom Server (sonst Cache) und pushen das Ergebnis
 * ueber den bestehenden /glucose-Kanal zurueck an die Uhr.
 *
 * Dazu der Rueckkanal fuer Bewegung und Training (unter /activity) sowie Bolus-Timer-Bestaetigungen
 * von der Pixel Watch (unter /bolus-action).
 */
class PhoneWearRequestService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val container = (applicationContext as GlucoBridgeApp).container
        when {
            event.path == WatchEntryBridge.PATH_DOSE_SUGGEST -> {
                runBlocking {
                    withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleDoseSuggest(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_VOICE_MEAL -> {
                runBlocking {
                    withTimeoutOrNull(VOICE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleVoiceMeal(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_VOICE_START -> {
                runBlocking {
                    withTimeoutOrNull(VOICE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleVoiceStart(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_VOICE_ANSWER -> {
                runBlocking {
                    withTimeoutOrNull(VOICE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleVoiceAnswer(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_VOICE_MODIFY -> {
                runBlocking {
                    withTimeoutOrNull(VOICE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleVoiceModify(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_VOICE_EDIT -> {
                runBlocking {
                    withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleVoiceEdit(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_DRAFT_SYNC -> {
                runBlocking {
                    withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleDraftSync(event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_DRAFT_VOICE -> {
                runBlocking {
                    withTimeoutOrNull(VOICE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleDraftVoice(event.sourceNodeId, event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_POT_FINISH -> {
                runBlocking {
                    withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                        container.watchEntryBridge.handlePotFinish(event.data)
                    }
                }
                return
            }
            event.path == WatchEntryBridge.PATH_POT_SCOOP -> {
                container.watchEntryBridge.handlePotScoop(event.data)
                return
            }
            event.path.startsWith(WatchEntryBridge.PATH_WATCH_UNDO) -> {
                val map = parseLines(event.data)
                val entryId = map["entryId"].orEmpty().ifBlank {
                    event.path.substringAfter("${WatchEntryBridge.PATH_WATCH_UNDO}/", "")
                }
                if (entryId.isNotEmpty()) {
                    runBlocking { withTimeoutOrNull(WRITE_TIMEOUT_MS) { container.watchEntryBridge.handleWatchUndo(entryId) } }
                }
                return
            }
            event.path.startsWith(WatchEntryBridge.PATH_WATCH_ENTRY) -> {
                runBlocking {
                    withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                        container.watchEntryBridge.handleWatchEntry(event.data, event.sourceNodeId)
                    }
                }
                return
            }
            event.path.startsWith(BolusTimerManager.PATH_BOLUS_ACTION) -> {
                val map = parseLines(event.data)
                val id = map["id"].orEmpty()
                val action = map["action"].orEmpty()
                val units = map["units"]?.toDoubleOrNull()
                val snooze = map["snoozeMin"]?.toIntOrNull() ?: 15
                val takenAtMs = map["takenAtMs"]?.toLongOrNull()?.takeIf { it > 0L }
                val logDose = map["logDose"]?.let { it != "false" } ?: true
                val actionTs = map["ts"]?.toLongOrNull() ?: 0L
                if (id.isNotEmpty() && action.isNotEmpty()) {
                    runBlocking {
                        withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                            container.bolusTimerManager.applyAction(
                                id = id,
                                action = action,
                                units = units,
                                snoozeMin = snooze,
                                takenAtMs = takenAtMs,
                                logDose = logDose,
                                actionTs = actionTs
                            )
                        }
                    }
                }
                return
            }
            event.path != PATH_REQUEST -> return
        }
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
            if (e.type != DataEvent.TYPE_CHANGED) continue
            val path = e.dataItem.uri.path.orEmpty()
            if (path.startsWith(WatchEntryBridge.PATH_WATCH_UNDO)) {
                runCatching {
                    val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                    val entryId = m.getString("entryId").orEmpty().ifBlank {
                        path.substringAfter("${WatchEntryBridge.PATH_WATCH_UNDO}/", "")
                    }
                    if (entryId.isNotEmpty()) {
                        val bridge = (applicationContext as GlucoBridgeApp).container.watchEntryBridge
                        runBlocking { withTimeoutOrNull(WRITE_TIMEOUT_MS) { bridge.handleWatchUndo(entryId) } }
                    }
                }
                continue
            }
            if (path.startsWith(WatchEntryBridge.PATH_WATCH_ENTRY)) {
                runCatching {
                    val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                    val bridge = (applicationContext as GlucoBridgeApp).container.watchEntryBridge
                    runBlocking { withTimeoutOrNull(WRITE_TIMEOUT_MS) { bridge.handleWatchEntry(m) } }
                }
                continue
            }
            if (path == WatchEntryBridge.PATH_DRAFT_SYNC) {
                runCatching {
                    val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                    (applicationContext as GlucoBridgeApp).container.watchEntryBridge.handleDraftSync(m)
                }
                continue
            }
            if (path.startsWith(BolusTimerManager.PATH_BOLUS_ACTION)) {
                runCatching {
                    val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                    val id = m.getString("id").orEmpty()
                    val action = m.getString("action").orEmpty()
                    val units = m.getDouble("units")
                    val snooze = m.getInt("snoozeMin", 15)
                    val takenAtMs = m.getLong("takenAtMs", 0L).takeIf { it > 0L }
                    val logDose = m.getBoolean("logDose", true)
                    val actionTs = m.getLong("ts", 0L)
                    if (id.isNotEmpty() && action.isNotEmpty()) {
                        val mgr = (applicationContext as GlucoBridgeApp).container.bolusTimerManager
                        runBlocking {
                            withTimeoutOrNull(WRITE_TIMEOUT_MS) {
                                mgr.applyAction(
                                    id = id,
                                    action = action,
                                    units = units,
                                    snoozeMin = snooze,
                                    takenAtMs = takenAtMs,
                                    logDose = logDose,
                                    actionTs = actionTs
                                )
                            }
                        }
                    }
                }
                continue
            }
            if (path != PATH_ACTIVITY) continue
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

    private fun parseLines(data: ByteArray): Map<String, String> =
        runCatching { String(data, Charsets.UTF_8) }.getOrDefault("")
            .lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
            }.toMap()

    companion object {
        const val PATH_REQUEST = "/glucose-request"
        const val PATH_ACTIVITY = "/activity"
        private const val MIN_FETCH_INTERVAL_MS = 60_000L
        private const val FETCH_TIMEOUT_MS = 12_000L
        private const val VOICE_TIMEOUT_MS = 12_000L
        private const val WRITE_TIMEOUT_MS = 3_000L
        @Volatile private var lastFetchAt = 0L
    }
}
