package de.glucobridge.app.alarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.wearable.Wearable
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.MainActivity
import de.glucobridge.app.R
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.AlarmKind
import de.glucobridge.domain.AlarmPolicy
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Unter-/Ueberzucker-Alarm. Zwei unabhaengige Ziele:
 *  - Handy: eigene, laute Benachrichtigung (getrennt von der stillen Dauer-Benachrichtigung).
 *    Je Art ein eigener Kanal -> Ton, Vibration und "Nicht stoeren"-Ausnahme stellt der Nutzer
 *    in den System-Einstellungen des Kanals ein.
 *  - Uhr: Nachricht an die Uhr-App, die selbst vibriert (siehe WatchAlarm in :wear).
 * Die Handy-Benachrichtigung wird NICHT auf die Uhr gespiegelt, damit beides getrennt schaltbar ist.
 */
@SuppressLint("MissingPermission")
class GlucoseAlerter(
    context: Context,
    repo: GlucoseRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val app = context.applicationContext

    @Volatile private var activeKind: AlarmKind? = null
    @Volatile private var lastFiredAt = 0L
    @Volatile private var snoozedUntil = 0L
    @Volatile private var watchNotified = false

    init {
        createChannels()
        scope.launch {
            combine(repo.state, repo.settings) { st, se -> st to se }.collect { (st, se) -> evaluate(st, se) }
        }
    }

    private fun evaluate(st: GlucoseState, se: Settings) {
        if (st is GlucoseState.LoggedOut) { clear(); return }
        // Loading/Error: nichts aendern - ein laufender Alarm bleibt stehen.
        val r = (st as? GlucoseState.Content)?.reading ?: return
        val now = System.currentTimeMillis()
        val kind = AlarmPolicy.kindFor(se, r, now) ?: run { clear(); return }
        val snoozed = now < snoozedUntil
        if (AlarmPolicy.shouldFire(se, kind, activeKind, lastFiredAt, snoozed, now)) {
            activeKind = kind
            lastFiredAt = now
            snoozedUntil = 0L
            if (se.alarmOnPhone) post(kind, r, se, alert = true) else cancelPhone()
            if (se.alarmOnWatch) {
                val (title, text) = texts(kind, r, se)
                sendToWatch("${kind.name}\n$title\n$text")
                watchNotified = true
            }
        } else if (!snoozed) {
            // Nur eine noch SICHTBARE Benachrichtigung still aktualisieren. Hat der Nutzer sie
            // weggewischt, waere ein erneutes Posten eine neue Benachrichtigung - und damit wieder laut,
            // bei jedem neuen Wert. Dann erst zur Wiederholzeit wieder melden.
            if (!se.alarmOnPhone) cancelPhone()
            else if (isShowing()) post(kind, r, se, alert = false)
        }
    }

    private fun isShowing(): Boolean = runCatching {
        app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIF_ID }
    }.getOrDefault(false)

    private fun cancelPhone() {
        runCatching { NotificationManagerCompat.from(app).cancel(NOTIF_ID) }
    }

    /** Titel und Text des Alarms (fuer Handy-Benachrichtigung und Uhr gleich). */
    private fun texts(kind: AlarmKind, r: GlucoseReading, se: Settings): Pair<String, String> {
        val low = kind == AlarmKind.LOW
        val value = "${formatGlucose(r.valueMgDl, se.unit)} ${unitLabel(se.unit)} ${arrow(r.trend)}".trim()
        val limit = formatGlucose(if (low) se.alarmLowMgDl else se.alarmHighMgDl, se.unit)
        return if (low) "Unterzucker: $value" to "Alarmgrenze ≤ $limit ${unitLabel(se.unit)}"
        else "Überzucker: $value" to "Alarmgrenze ≥ $limit ${unitLabel(se.unit)}"
    }

    /** Alarm (oder "CLEAR") an alle verbundenen Uhren schicken. Ohne Verbindung kommt nichts an. */
    private fun sendToWatch(payload: String) {
        runCatching {
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, PATH_WATCH_ALARM, payload.toByteArray(Charsets.UTF_8)) }
            }
        }
    }

    /** Vom "Stumm"-Button der Benachrichtigung. */
    fun snooze() {
        snoozedUntil = System.currentTimeMillis() + SNOOZE_MS
        runCatching { NotificationManagerCompat.from(app).cancel(NOTIF_ID) }
    }

    private fun clear() {
        if (activeKind == null && snoozedUntil == 0L && !watchNotified) return
        activeKind = null
        snoozedUntil = 0L
        cancelPhone()
        if (watchNotified) { watchNotified = false; sendToWatch("CLEAR") }
    }

    private fun post(kind: AlarmKind, r: GlucoseReading, se: Settings, alert: Boolean) {
        val low = kind == AlarmKind.LOW
        val (title, text) = texts(kind, r, se)
        val open = PendingIntent.getActivity(
            app, 0,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val snooze = PendingIntent.getBroadcast(
            app, 1,
            Intent(app, AlarmActionReceiver::class.java).setAction(AlarmActionReceiver.ACTION_SNOOZE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(app, if (low) CHANNEL_LOW else CHANNEL_HIGH)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(if (low) 0xFFD32F2F.toInt() else 0xFFF9A825.toInt())
            .setWhen(r.timestampEpochMillis).setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOnlyAlertOnce(!alert)
            .setContentIntent(open)
            .addAction(0, "30 min stumm", snooze)
            // Nie auf die Uhr spiegeln: die Uhr hat ihren eigenen, getrennt schaltbaren Alarm.
            .setLocalOnly(true)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(NOTIF_ID, n) }
    }

    private fun createChannels() {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val pattern = longArrayOf(0, 600, 250, 600, 250, 600)
        val low = NotificationChannel(CHANNEL_LOW, "Unterzucker-Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Laut, mit Alarm-Lautstärke – auch wenn der Klingelton stumm ist."
            // Alarm-Stream: ertoent mit der Wecker-Lautstaerke, unabhaengig vom Klingelton-Stummschalter.
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = pattern
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val high = NotificationChannel(CHANNEL_HIGH, "Überzucker-Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Normaler Benachrichtigungston mit Vibration."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        runCatching { nm.createNotificationChannel(low); nm.createNotificationChannel(high) }
    }

    private fun arrow(t: Trend): String = when (t) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }

    companion object {
        const val CHANNEL_LOW = "glucose_alarm_low"
        const val CHANNEL_HIGH = "glucose_alarm_high"
        const val PATH_WATCH_ALARM = "/glucose-alarm"
        private const val NOTIF_ID = 1003
        private const val SNOOZE_MS = 30L * 60_000L
    }
}

/** "30 min stumm" aus der Alarm-Benachrichtigung. */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SNOOZE) return
        (context.applicationContext as GlucoBridgeApp).container.glucoseAlerter.snooze()
    }

    companion object { const val ACTION_SNOOZE = "de.glucobridge.app.action.ALARM_SNOOZE" }
}
