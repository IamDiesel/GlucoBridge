package de.glucobridge.app.export

import de.glucobridge.app.data.ExportSettingsStore
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Schiebt jeden neuen Messwert automatisch an die aktivierten Ziele (Health Connect, Nightscout)
 * und importiert optional Regelmaessig Training/Schlaf aus Health Connect ins Tagebuch.
 */
class ExportSync(
    repo: GlucoseRepository,
    private val store: ExportSettingsStore,
    private val hc: HealthConnectExporter,
    private val ns: NightscoutUploader,
    private val journalRepo: JournalRepository? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    @Volatile private var lastHc = 0L
    @Volatile private var lastNs = 0L
    @Volatile private var lastHcImportAt = 0L

    init {
        scope.launch {
            repo.state.collect { st ->
                val r = (st as? GlucoseState.Content)?.reading ?: return@collect
                val cfg = store.load()
                if (cfg.healthConnectEnabled && r.timestampEpochMillis > lastHc) {
                    runCatching {
                        if (hc.hasPermission()) { hc.write(listOf(r)); lastHc = r.timestampEpochMillis }
                    }
                }
                if (cfg.nightscoutEnabled && cfg.nightscoutUrl.isNotBlank() && r.timestampEpochMillis > lastNs) {
                    ns.upload(cfg.nightscoutUrl, store.nightscoutSecret, listOf(r))
                        .onSuccess { lastNs = r.timestampEpochMillis }
                }
                val now = System.currentTimeMillis()
                if (journalRepo != null && cfg.healthConnectImportActivities &&
                    now - lastHcImportAt !in 0 until HC_IMPORT_INTERVAL_MS
                ) {
                    lastHcImportAt = now
                    runCatching {
                        if (hc.hasReadActivityPermission()) {
                            val events = hc.readActivities(now - HC_IMPORT_WINDOW_MS, now)
                            journalRepo.mergeExternalActivities(events)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val HC_IMPORT_INTERVAL_MS = 30L * 60_000L
        const val HC_IMPORT_WINDOW_MS = 7L * 24 * 60 * 60_000L
    }
}
