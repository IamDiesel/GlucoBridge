package de.glucobridge.app.auto

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.car.app.model.CarColor
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarNotificationManager
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import de.glucobridge.app.R
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.Settings

/**
 * Benachrichtigungen fuer Android Auto (parallel zu Maps & Spotify):
 *  - [post]: Heads-Up-Banner bei Unter-/Ueberzucker (`IMPORTANCE_HIGH`).
 *  - [updateSilentStatus]: Stille Live-Statuskarte nur im Auto-Benachrichtigungscenter (`IMPORTANCE_LOW`,
 *    kein Popup-Overlay, automatisch aktiv solange Android Auto verbunden ist).
 */
@SuppressLint("MissingPermission")
object AndroidAutoNotifier {
    const val CHANNEL_ID = "glucose_auto_alerts"
    const val CHANNEL_STATUS_ID = "glucose_auto_status"
    private const val NOTIF_ID = 1004
    private const val STATUS_NOTIF_ID = 1005

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_ID, "Android Auto Hinweise", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Blendet kritische Glukose-Alarme als Banner in Android Auto ein."
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    fun ensureStatusChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_STATUS_ID, "Android Auto Status (still)", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Stille Status-Karte unter der Android-Auto-Glocke ohne Popup-Overlay."
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    fun post(context: Context, title: String, text: String) {
        ensureChannel(context)
        val app = context.applicationContext
        val readPi = PendingIntent.getBroadcast(
            app,
            201,
            Intent(app, AutoAlertActionReceiver::class.java).setAction(AutoAlertActionReceiver.ACTION_READ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val replyPi = PendingIntent.getBroadcast(
            app,
            202,
            Intent(app, AutoAlertActionReceiver::class.java).setAction(AutoAlertActionReceiver.ACTION_REPLY),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val remoteInput = RemoteInput.Builder("extra_auto_reply").setLabel("OK").build()
        val markAsRead = NotificationCompat.Action.Builder(0, "Gelesen", readPi)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
        val replyAction = NotificationCompat.Action.Builder(0, "OK", replyPi)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .addRemoteInput(remoteInput)
            .build()
        val sender = Person.Builder().setName("GlucoBridge").setImportant(true).build()
        val style = NotificationCompat.MessagingStyle(sender)
            .setConversationTitle("GlucoBridge Alarm")
            .addMessage("$title – $text", System.currentTimeMillis(), sender)

        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(markAsRead)
            .addAction(replyAction)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(NOTIF_ID, n) }
    }

    fun cancel(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIF_ID) }
    }

    fun updateSilentStatus(context: Context, state: GlucoseState, settings: Settings) {
        val snap = GlucoAutoRenderer.snapshot(state, settings)
        val reading = snap.reading
        if (reading == null) {
            cancelSilentStatus(context)
            return
        }
        val app = context.applicationContext
        ensureStatusChannel(app)
        val carIntent = runCatching {
            CarPendingIntent.getCarApp(
                app,
                203,
                Intent(Intent.ACTION_MAIN).setComponent(ComponentName(app, GlucoCarAppService::class.java)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }.getOrNull()
        val zone = settings.target.zoneFor(reading.valueMgDl)
        val carColor = when {
            snap.stale -> CarColor.DEFAULT
            zone == Zone.LOW -> CarColor.RED
            zone == Zone.HIGH -> CarColor.YELLOW
            else -> CarColor.GREEN
        }
        val extender = CarAppExtender.Builder()
            .setContentTitle(snap.headline)
            .setContentText(snap.subtitle)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setColor(carColor)
            .setImportance(NotificationManagerCompat.IMPORTANCE_LOW)
            .apply { if (carIntent != null) setContentIntent(carIntent) }
            .build()

        val builder = NotificationCompat.Builder(app, CHANNEL_STATUS_ID)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setContentTitle(snap.headline)
            .setContentText(snap.subtitle)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(false)
            .setShowWhen(true)
            .setWhen(reading.timestampEpochMillis)
            .extend(extender)
        runCatching { CarNotificationManager.from(app).notify(STATUS_NOTIF_ID, builder) }
    }

    fun cancelSilentStatus(context: Context) {
        val app = context.applicationContext
        runCatching { CarNotificationManager.from(app).cancel(STATUS_NOTIF_ID) }
        runCatching { NotificationManagerCompat.from(app).cancel(STATUS_NOTIF_ID) }
    }
}

class AutoAlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AndroidAutoNotifier.cancel(context)
    }

    companion object {
        const val ACTION_READ = "de.glucobridge.app.action.AUTO_ALERT_READ"
        const val ACTION_REPLY = "de.glucobridge.app.action.AUTO_ALERT_REPLY"
    }
}
