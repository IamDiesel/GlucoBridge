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
import androidx.car.app.connection.CarConnection
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.google.android.gms.wearable.Wearable
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.MainActivity
import de.glucobridge.app.R
import de.glucobridge.app.auto.AndroidAutoNotifier
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.AlarmKind
import de.glucobridge.domain.AlarmPolicy
import de.glucobridge.domain.bandAt
import de.glucobridge.domain.extremeAt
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
 * Dazu der Alarm "keine Werte": kommen in riskanter Lage (fallend, Tief-Grenze in Reichweite oder schon
 * im Tief) seit 5 Minuten keine Werte mehr, wird wie bei Unterzucker alarmiert - genau dann, wenn die
 * Anzeige des Sensors ausfaellt, ist sie am wichtigsten. Alarme werden nie automatisch unterdrueckt; ein
 * moeglicher Fehlalarm (sehr schneller Abfall) wird nur im Text gekennzeichnet.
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
    @Volatile private var carConnected = false
    private var carConnectionType: LiveData<Int>? = null
    private val carObserver = Observer<Int> { type ->
        val connected = type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED
        carConnected = connected
        if (!connected) AndroidAutoNotifier.cancel(app)
    }

    init {
        createChannels()
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                CarConnection(app).type.also {
                    carConnectionType = it
                    it.observeForever(carObserver)
                }
            }
        }
        scope.launch {
            combine(repo.state, repo.settings) { st, se -> st to se }.collect { (st, se) -> evaluate(st, se) }
        }
    }

    private fun isAndroidAutoActive(): Boolean = carConnected || AndroidAutoNotifier.isCarModeActive(app)

    private fun evaluate(st: GlucoseState, se: Settings) {
        if (st is GlucoseState.LoggedOut) { clear(); return }
        val now = System.currentTimeMillis()
        val c: GlucoseState.Content
        val kind: AlarmKind
        when (st) {
            is GlucoseState.Content -> {
                c = st
                // "Keine Werte" in riskanter Lage hat Vorrang vor dem Alarm zum (alternden) letzten Wert.
                kind = AlarmPolicy.gapKind(se, st.reading, st.trend, st.sensor.gap, now)
                    ?: AlarmPolicy.kindFor(se, st.reading, now)
                    ?: run { clear(); return }
            }
            is GlucoseState.Error -> {
                // Abruffehler: ein laufender Alarm bleibt stehen. Neu hinzu kommt nur "keine Werte".
                c = st.last ?: return
                kind = AlarmPolicy.gapKind(se, c.reading, c.trend, c.sensor.gap, now) ?: return
            }
            else -> return   // Loading: nichts aendern
        }
        val snoozed = now < snoozedUntil
        if (AlarmPolicy.shouldFire(se, kind, activeKind, lastFiredAt, snoozed, now)) {
            activeKind = kind
            lastFiredAt = now
            snoozedUntil = 0L
            if (se.alarmOnPhone) post(kind, c, se, now, alert = true) else cancelPhone()
            if (se.androidAutoAlerts && isAndroidAutoActive()) {
                val (title, text) = texts(kind, c, se, now)
                AndroidAutoNotifier.post(app, title, text)
            } else {
                AndroidAutoNotifier.cancel(app)
            }
            if (se.alarmOnWatch) {
                val (title, text) = texts(kind, c, se, now)
                val watchKind = when (kind) {
                    AlarmKind.HIGH -> "HIGH"
                    AlarmKind.LOW_HINT -> "LOW_HINT"
                    AlarmKind.LOW, AlarmKind.NO_DATA -> "LOW"
                }
                sendToWatch("$watchKind\n$title\n$text")
                watchNotified = true
            }
        } else {
            if (activeKind != kind) activeKind = kind
            if (!se.androidAutoAlerts || !isAndroidAutoActive()) AndroidAutoNotifier.cancel(app)
            if (!snoozed) {
                // Nur eine noch SICHTBARE Benachrichtigung still aktualisieren.
                if (!se.alarmOnPhone) cancelPhone()
                else if (isShowing()) post(kind, c, se, now, alert = false)
            }
        }
    }

    private fun isShowing(): Boolean = runCatching {
        app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIF_ID }
    }.getOrDefault(false)

    private fun cancelPhone() {
        runCatching { NotificationManagerCompat.from(app).cancel(NOTIF_ID) }
    }

    /** Titel und Text des Alarms (fuer Handy-Benachrichtigung und Uhr gleich). */
    private fun texts(kind: AlarmKind, c: GlucoseState.Content, se: Settings, now: Long): Pair<String, String> {
        val r = c.reading
        val value = "${formatGlucose(r.valueMgDl, se.unit)} ${unitLabel(se.unit)} ${arrow(r.trend)}".trim()
        if (kind == AlarmKind.NO_DATA) {
            val minutes = (now - r.timestampEpochMillis) / 60_000L
            val cause = if (c.sensor.gap?.serverReachable == false) "Keine Verbindung zum Server." else "Der Sensor meldet nichts."
            // Ueberbrueckung: wo der Wert im Extremfall (sonst: am unteren Rand der Vorschau) jetzt laege.
            val fc = c.trend?.forecast
            val worst = fc?.extremeAt(minutes.toDouble()) ?: fc?.bandAt(minutes.toDouble())?.first
            val estimate = if (worst != null) " Im ungünstigen Fall jetzt um ${formatGlucose(worst, se.unit)}." else ""
            return "Keine Werte seit $minutes min" to "Zuletzt $value. $cause$estimate Bitte blutig messen."
        }
        val lowFamily = kind == AlarmKind.LOW || kind == AlarmKind.LOW_HINT
        val limitMg = when (kind) {
            AlarmKind.LOW -> se.alarmLowMgDl
            AlarmKind.LOW_HINT -> se.alarmLowHintMgDl
            AlarmKind.HIGH -> se.alarmHighMgDl
            AlarmKind.NO_DATA -> se.alarmLowMgDl
        }
        val limit = formatGlucose(limitMg, se.unit)
        // Sehr schneller Abfall: kann echt sein oder Druck auf dem Sensor - alarmiert wird trotzdem.
        val hint = if (lowFamily && c.sensor.suddenDrop != null) {
            " · sehr schneller Abfall, evtl. Druck auf dem Sensor – im Zweifel blutig messen"
        } else ""
        return when (kind) {
            AlarmKind.LOW -> "Unterzucker-Warnung: $value" to "Warngrenze ≤ $limit ${unitLabel(se.unit)}$hint"
            AlarmKind.LOW_HINT -> "Unterzucker-Hinweis: $value" to "Hinweisgrenze ≤ $limit ${unitLabel(se.unit)}$hint"
            AlarmKind.HIGH -> "Überzucker: $value" to "Alarmgrenze ≥ $limit ${unitLabel(se.unit)}"
            AlarmKind.NO_DATA -> "" to ""
        }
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
        AndroidAutoNotifier.cancel(app)
    }

    private fun clear() {
        if (activeKind == null && snoozedUntil == 0L && !watchNotified) return
        activeKind = null
        snoozedUntil = 0L
        cancelPhone()
        AndroidAutoNotifier.cancel(app)
        if (watchNotified) { watchNotified = false; sendToWatch("CLEAR") }
    }

    private fun post(kind: AlarmKind, c: GlucoseState.Content, se: Settings, now: Long, alert: Boolean) {
        val r = c.reading
        // "Keine Werte" laeuft ueber den lauten Warn-Kanal: es geht um ein moegliches kritisches Tief.
        val channelId = when (kind) {
            AlarmKind.LOW, AlarmKind.NO_DATA -> CHANNEL_LOW
            AlarmKind.LOW_HINT -> CHANNEL_LOW_HINT
            AlarmKind.HIGH -> CHANNEL_HIGH
        }
        val accentColor = when (kind) {
            AlarmKind.LOW, AlarmKind.NO_DATA -> 0xFFD32F2F.toInt()
            AlarmKind.LOW_HINT -> 0xFFFF9800.toInt()
            AlarmKind.HIGH -> 0xFFF9A825.toInt()
        }
        val isHint = kind == AlarmKind.LOW_HINT
        val (title, text) = texts(kind, c, se, now)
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
        val n = NotificationCompat.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setColor(accentColor)
            .setWhen(r.timestampEpochMillis).setShowWhen(true)
            .setCategory(if (isHint) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(if (isHint) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_MAX)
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
        val low = NotificationChannel(CHANNEL_LOW, "Unterzucker-Warnung", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Kritisch – laut mit Alarm-Lautstärke, auch wenn der Klingelton stumm ist."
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
        val lowHint = NotificationChannel(CHANNEL_LOW_HINT, "Unterzucker-Hinweis", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Sanfte Vorwarnung mit normalem Benachrichtigungston, bevor die kritische Grenze erreicht wird."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val high = NotificationChannel(CHANNEL_HIGH, "Überzucker-Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Normaler Benachrichtigungston mit Vibration."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        runCatching { nm.createNotificationChannel(low); nm.createNotificationChannel(lowHint); nm.createNotificationChannel(high) }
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
        const val CHANNEL_LOW_HINT = "glucose_alarm_low_hint"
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
