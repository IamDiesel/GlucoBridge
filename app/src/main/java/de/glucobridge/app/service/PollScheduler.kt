package de.glucobridge.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.domain.GlucoseState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Taktgeber fuer den Hintergrundbetrieb. Die Coroutine-Schleife im Repository steht still, sobald
 * das Handy schlaeft (delay() zaehlt im Tiefschlaf nicht weiter). Der AlarmManager weckt das Geraet
 * dagegen zuverlaessig - auch im Doze-Modus (dort ggf. seltener, solange die App akku-optimiert ist).
 */
object PollScheduler {
    const val ACTION_POLL = "de.glucobridge.app.action.POLL"
    private const val REQUEST_CODE = 4711
    private const val MIN_DELAY_MS = 15_000L

    private fun operation(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, REQUEST_CODE,
        Intent(ctx, PollAlarmReceiver::class.java).setAction(ACTION_POLL),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Plant den naechsten (einmaligen) Weck-Alarm; ein bereits geplanter wird ersetzt. */
    fun schedule(ctx: Context, delayMs: Long) {
        val app = ctx.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val at = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(MIN_DELAY_MS)
        val op = operation(app)
        val exact = Build.VERSION.SDK_INT < 31 || runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        val ok = exact && runCatching {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, op)
        }.isSuccess
        // Ohne Exakt-Berechtigung: ungenauer Alarm (kommt trotzdem, nur mit etwas Spielraum).
        if (!ok) runCatching { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, op) }
    }

    fun cancel(ctx: Context) {
        val app = ctx.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(operation(app)) }
    }
}

/** Wird vom Alarm geweckt: haelt das Geraet per WakeLock fuer genau einen Abruf wach. */
class PollAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PollScheduler.ACTION_POLL) return
        val app = context.applicationContext as GlucoBridgeApp
        val container = app.container
        val wakeLock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlucoBridge:poll")
            .apply { setReferenceCounted(false); acquire(WAKELOCK_MAX_MS) }

        scope.launch {
            var nextInMs = FALLBACK_DELAY_MS
            try {
                val repo = container.glucoseRepository
                // runCatching: ein Fehler hier darf weder die App beenden noch die Alarm-Kette abreissen.
                nextInMs = runCatching { withTimeoutOrNull(FETCH_TIMEOUT_MS) { repo.pollIfDue() } }
                    .getOrNull() ?: FALLBACK_DELAY_MS
                // Kurz wach bleiben, damit WearSyncer/Export den neuen Wert noch abgeben koennen.
                delay(HANDOVER_GRACE_MS)
            } finally {
                runCatching {
                    // Persistierte Einstellungen lesen (im frisch gestarteten Prozess ist der Flow evtl. noch Default).
                    val settings = container.settingsStore.load()
                    val loggedOut = container.glucoseRepository.state.value is GlucoseState.LoggedOut
                    if (settings.backgroundEnabled && !loggedOut) {
                        PollScheduler.schedule(app, nextInMs)
                        // Selbstheilung: Dienst wieder starten, falls das System ihn beendet hat.
                        if (!GlucoseMonitorService.isRunning) GlucoseMonitorService.start(app)
                    }
                }
                GlucoseMonitorService.refreshNotification()
                runCatching { if (wakeLock.isHeld) wakeLock.release() }
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        const val FETCH_TIMEOUT_MS = 25_000L
        const val HANDOVER_GRACE_MS = 1_500L
        const val WAKELOCK_MAX_MS = 40_000L
        const val FALLBACK_DELAY_MS = 60_000L
    }
}

/** Startet den Hintergrunddienst nach Geraete-Neustart und nach einem App-Update wieder. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        val app = context.applicationContext as GlucoBridgeApp
        // Bewusst synchron (kurzer Prefs-Zugriff): der Dienst muss noch innerhalb des Broadcasts starten.
        val wanted = runCatching {
            runBlocking { app.container.settingsStore.load().backgroundEnabled && app.container.hasSession() }
        }.getOrDefault(false)
        if (wanted) GlucoseMonitorService.start(app)
        runCatching { runBlocking { app.container.bolusTimerManager.rescheduleOnBoot() } }
    }
}
