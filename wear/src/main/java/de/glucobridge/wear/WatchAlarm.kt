package de.glucobridge.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Eigener Alarm der Uhr (unabhaengig von der Handy-Benachrichtigung): das Handy schickt eine
 * Nachricht unter /glucose-alarm. Die Uhr vibriert und zeigt den GRUND an:
 *  - als Benachrichtigung mit Vollbild-Anzeige ([AlarmActivity]), wenn Benachrichtigungen erlaubt sind,
 *  - in jedem Fall in der Uhr-App (letzter Alarm wird gespeichert).
 * Nutzlast (UTF-8, zeilenweise): Art (LOW/HIGH/CLEAR), Titel, Text.
 */
object WatchAlarm {
    const val PATH = "/glucose-alarm"
    private const val CHANNEL_ID = "glucose_watch_alarm"
    private const val NOTIF_ID = 2001
    private const val PREFS = "glucose_wear_alarm"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Info?) -> Unit>()

    fun addListener(l: (Info?) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Info?) -> Unit) { listeners.remove(l) }

    private fun notifyListeners(info: Info?) {
        mainHandler.post { listeners.forEach { runCatching { it(info) } } }
    }

    /** Der zuletzt empfangene, noch nicht aufgehobene Alarm. */
    class Info(val kind: String, val title: String, val text: String, val at: Long) {
        val isLow: Boolean get() = kind == "LOW"
        val isLowHint: Boolean get() = kind == "LOW_HINT"
    }

    fun handle(context: Context, payload: ByteArray) {
        val lines = runCatching { String(payload, Charsets.UTF_8) }.getOrDefault("").split('\n')
        val kind = lines.getOrNull(0).orEmpty()
        val nm = context.getSystemService(NotificationManager::class.java)
        if (kind == "CLEAR") {
            // Wert wieder in Ordnung: Anzeige und Merker entfernen.
            prefs(context).edit().clear().apply()
            runCatching { nm.cancel(NOTIF_ID) }
            notifyListeners(null)
            return
        }
        if (kind != "LOW" && kind != "LOW_HINT" && kind != "HIGH") return
        val title = lines.getOrNull(1).orEmpty().ifBlank { "Glukose-Alarm" }
        val text = lines.getOrNull(2).orEmpty()
        val now = System.currentTimeMillis()
        // Zuerst merken: so zeigt die Uhr-App den Grund auch ohne Benachrichtigungs-Erlaubnis.
        prefs(context).edit()
            .putString("kind", kind).putString("title", title).putString("text", text)
            .putLong("at", now).apply()
        val info = Info(kind, title, text, now)
        notifyListeners(info)

        vibrate(context, strong = kind == "LOW")

        val inForegroundEntry = WatchEntryActivity.isForeground
        val show = Intent(context, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (runCatching { nm.areNotificationsEnabled() }.getOrDefault(false)) {
            runCatching {
                ensureChannel(nm)
                val pi = PendingIntent.getActivity(
                    context, 0, show, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val nb = Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                if (!inForegroundEntry && kind != "LOW_HINT") {
                    // Vollbild nur bei kritischem Alarm/Ueberzucker und wenn Nutzer nicht in der Eingabe ist
                    nb.setFullScreenIntent(pi, true)
                }
                nm.notify(NOTIF_ID, nb.build())
            }
        } else if (!inForegroundEntry && kind != "LOW_HINT") {
            // Ohne Erlaubnis keine Benachrichtigung: Bildschirm direkt oeffnen versuchen.
            runCatching { context.startActivity(show) }
        }
    }

    fun last(context: Context): Info? {
        val p = prefs(context)
        val kind = p.getString("kind", null) ?: return null
        return Info(kind, p.getString("title", "").orEmpty(), p.getString("text", "").orEmpty(), p.getLong("at", 0L))
    }

    /** "OK" im Alarm-Bildschirm: Benachrichtigung entfernen (der Merker bleibt, bis der Wert wieder passt). */
    fun dismissNotification(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ensureChannel(nm: NotificationManager) {
        // Ohne eigenen Ton/eigene Vibration: vibriert wird gezielt in vibrate().
        val ch = NotificationChannel(CHANNEL_ID, "Glukose-Alarm", NotificationManager.IMPORTANCE_HIGH)
        ch.enableVibration(false)
        ch.setSound(null, null)
        nm.createNotificationChannel(ch)
    }

    private fun vibrate(context: Context, strong: Boolean) {
        runCatching {
            val vibrator = context.getSystemService(Vibrator::class.java) ?: return
            val pattern = if (strong) longArrayOf(0, 600, 250, 600, 250, 600, 250, 600)
            else longArrayOf(0, 400, 200, 400)
            val effect = VibrationEffect.createWaveform(pattern, -1)
            // Nutzung "Alarm": darf auch aus dem Hintergrund vibrieren.
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator.vibrate(
                    effect,
                    VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build()
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(
                    effect,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                )
            }
        }
    }
}
