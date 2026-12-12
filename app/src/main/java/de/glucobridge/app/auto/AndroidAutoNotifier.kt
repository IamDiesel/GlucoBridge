package de.glucobridge.app.auto

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.graphics.drawable.IconCompat
import de.glucobridge.app.R
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.Settings

/**
 * Benachrichtigungen fuer Android Auto (parallel zu Maps & Spotify):
 *  - [post]: Heads-Up-Banner bei Unter-/Ueberzucker (`IMPORTANCE_HIGH`).
 *  - [updateSilentStatus]: Stille Live-Statuskarte nur im Auto-Benachrichtigungscenter (`IMPORTANCE_LOW`,
 *    kein Popup-Overlay) per MessagingStyle mit Glukosewert direkt im Absender-/Titel-Feld.
 */
@SuppressLint("MissingPermission")
object AndroidAutoNotifier {
    const val CHANNEL_ID = "glucose_auto_alerts"
    const val CHANNEL_STATUS_ID = "glucose_auto_status_v2"
    private const val LEGACY_CHANNEL_STATUS_ID = "glucose_auto_status"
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
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_STATUS_ID) }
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
        val now = System.currentTimeMillis()
        val sender = Person.Builder()
            .setName(title)
            .setKey("glucobridge_auto_alarm")
            .setImportant(true)
            .build()
        val notification = buildMessagingNotification(
            app = app,
            channelId = CHANNEL_ID,
            sender = sender,
            header = title,
            contentText = text,
            messageBody = "$title – $text",
            timestampMs = now,
            readRequestCode = 201,
            readAction = AutoAlertActionReceiver.ACTION_READ,
            replyRequestCode = 202,
            replyAction = AutoAlertActionReceiver.ACTION_REPLY,
            replyInputKey = "extra_auto_reply",
            priority = NotificationCompat.PRIORITY_HIGH,
            silent = false,
            onlyAlertOnce = false,
            autoCancel = true
        )
        runCatching { NotificationManagerCompat.from(app).notify(NOTIF_ID, notification) }
    }

    fun isCarModeActive(context: Context): Boolean = runCatching {
        val ui = context.applicationContext.getSystemService(UiModeManager::class.java)
        ui?.currentModeType == Configuration.UI_MODE_TYPE_CAR
    }.getOrDefault(false)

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
        val header = snap.headline
        val detail = snap.subtitle
        val avatar = IconCompat.createWithBitmap(GlucoAutoRenderer.renderStatusBadgeBitmap(snap))
        val sender = Person.Builder()
            .setName(header)
            .setKey("glucobridge_auto_status")
            .setIcon(avatar)
            .setImportant(false)
            .build()

        val notification = buildMessagingNotification(
            app = app,
            channelId = CHANNEL_STATUS_ID,
            sender = sender,
            header = header,
            contentText = detail,
            messageBody = "$header · $detail",
            timestampMs = reading.timestampEpochMillis,
            readRequestCode = 204,
            readAction = AutoAlertActionReceiver.ACTION_STATUS_READ,
            replyRequestCode = 205,
            replyAction = AutoAlertActionReceiver.ACTION_STATUS_REPLY,
            replyInputKey = "extra_auto_status_reply",
            priority = NotificationCompat.PRIORITY_LOW,
            silent = true,
            onlyAlertOnce = true,
            autoCancel = false
        )
        runCatching { NotificationManagerCompat.from(app).notify(STATUS_NOTIF_ID, notification) }
    }

    fun cancelSilentStatus(context: Context) {
        val app = context.applicationContext
        runCatching { NotificationManagerCompat.from(app).cancel(STATUS_NOTIF_ID) }
    }

    private fun buildMessagingNotification(
        app: Context,
        channelId: String,
        sender: Person,
        header: String,
        contentText: String,
        messageBody: String,
        timestampMs: Long,
        readRequestCode: Int,
        readAction: String,
        replyRequestCode: Int,
        replyAction: String,
        replyInputKey: String,
        priority: Int,
        silent: Boolean,
        onlyAlertOnce: Boolean,
        autoCancel: Boolean
    ): Notification {
        val readPi = PendingIntent.getBroadcast(
            app,
            readRequestCode,
            Intent(app, AutoAlertActionReceiver::class.java).setAction(readAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val replyPi = PendingIntent.getBroadcast(
            app,
            replyRequestCode,
            Intent(app, AutoAlertActionReceiver::class.java).setAction(replyAction),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val remoteInput = RemoteInput.Builder(replyInputKey).setLabel("OK").build()
        val markAsRead = NotificationCompat.Action.Builder(0, "Gelesen", readPi)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
        val reply = NotificationCompat.Action.Builder(0, "OK", replyPi)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .addRemoteInput(remoteInput)
            .build()
        val style = NotificationCompat.MessagingStyle(sender)
            .setGroupConversation(false)
            .addMessage(messageBody, timestampMs, sender)

        return NotificationCompat.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setContentTitle(header)
            .setContentText(contentText)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(priority)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(silent)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setOngoing(false)
            .setShowWhen(true)
            .setWhen(timestampMs)
            .setAutoCancel(autoCancel)
            .addAction(markAsRead)
            .addAction(reply)
            .build()
    }
}

class AutoAlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STATUS_READ, ACTION_STATUS_REPLY -> AndroidAutoNotifier.cancelSilentStatus(context)
            else -> AndroidAutoNotifier.cancel(context)
        }
    }

    companion object {
        const val ACTION_READ = "de.glucobridge.app.action.AUTO_ALERT_READ"
        const val ACTION_REPLY = "de.glucobridge.app.action.AUTO_ALERT_REPLY"
        const val ACTION_STATUS_READ = "de.glucobridge.app.action.AUTO_STATUS_READ"
        const val ACTION_STATUS_REPLY = "de.glucobridge.app.action.AUTO_STATUS_REPLY"
    }
}
