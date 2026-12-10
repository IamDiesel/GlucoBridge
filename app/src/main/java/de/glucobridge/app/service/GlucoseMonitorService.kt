package de.glucobridge.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.car.app.connection.CarConnection
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.MainActivity
import de.glucobridge.app.R
import de.glucobridge.app.auto.AndroidAutoNotifier
import de.glucobridge.app.widget.GlucoAppWidgetProvider
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.PollPolicy
import de.glucobridge.domain.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Hält das Polling am Leben und zeigt den aktuellen Wert in einer dauerhaften Benachrichtigung:
 * als Zahl in der Statusleiste und mit vollem Inhalt auf dem Sperrbildschirm.
 */
@SuppressLint("MissingPermission")
class GlucoseMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repo get() = (application as GlucoBridgeApp).container.glucoseRepository

    /** Letzter gueltiger Messwert: bleibt bei einem einzelnen Abruffehler sichtbar (bis er veraltet). */
    private var lastReading: GlucoseReading? = null
    private var sessionAlertShown = false
    private var carConnected = false
    private var carConnectionType: LiveData<Int>? = null
    private val carObserver = Observer<Int> { type ->
        val connected = type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED
        if (carConnected != connected) {
            carConnected = connected
            render()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startInForeground(buildNotification(null, null, false))
        instance = this
        runCatching {
            CarConnection(this).type.also {
                carConnectionType = it
                it.observeForever(carObserver)
            }
        }
        scope.launch {
            combine(repo.state, repo.settings, repo.sessionLost) { _, _, _ -> }.collect { render() }
        }
        // Weck-Alarm planen (und bei geaendertem Intervall sofort neu planen).
        scope.launch {
            repo.settings.map { it.pollIntervalMin }.distinctUntilChanged().collect { min ->
                PollScheduler.schedule(this@GlucoseMonitorService, min * 60_000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        if (instance === this) instance = null
        runCatching { carConnectionType?.removeObserver(carObserver) }
        carConnectionType = null
        AndroidAutoNotifier.cancelSilentStatus(this)
        PollScheduler.cancel(this)
        scope.cancel()
        super.onDestroy()
    }

    /** Benachrichtigung aus dem aktuellen Zustand neu aufbauen (auch je Alarm-Takt -> Alter/"veraltet"). */
    private fun render() {
        val st = repo.state.value
        val se = repo.settings.value
        val lost = repo.sessionLost.value
        when (st) {
            is GlucoseState.Content -> lastReading = st.reading
            is GlucoseState.LoggedOut -> lastReading = null
            else -> Unit
        }
        val nm = NotificationManagerCompat.from(this)
        runCatching { nm.notify(NOTIF_ID, buildNotification(lastReading, se, lost)) }
        GlucoAppWidgetProvider.updateAll(this, st, se)
        if (carConnected && se.androidAutoStatusNotification && !lost && st !is GlucoseState.LoggedOut) {
            AndroidAutoNotifier.updateSilentStatus(this, st, se)
        } else {
            AndroidAutoNotifier.cancelSilentStatus(this)
        }
        if (lost && !sessionAlertShown) {
            sessionAlertShown = true
            runCatching { nm.notify(ALERT_ID, buildSessionAlert()) }
        } else if (!lost && (sessionAlertShown || st is GlucoseState.Content)) {
            // Wieder angemeldet (auch nach Dienst-Neustart): Hinweis entfernen.
            sessionAlertShown = false
            runCatching { nm.cancel(ALERT_ID) }
        }
    }

    private fun startInForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        // Sichtbarkeit auf dem Sperrbildschirm laesst sich an einem bestehenden Kanal nicht mehr
        // aendern -> neuer Kanal (v3), alte entfernen.
        LEGACY_CHANNEL_IDS.forEach { runCatching { nm.deleteNotificationChannel(it) } }
        val ch = NotificationChannel(CHANNEL_ID, "Glukose-Monitor", NotificationManager.IMPORTANCE_DEFAULT)
        ch.setShowBadge(false)
        ch.setSound(null, null)      // lautlos, aber Icon bleibt in der Statusleiste sichtbar
        ch.enableVibration(false)
        ch.enableLights(false)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC   // Wert auch gesperrt lesbar
        nm.createNotificationChannel(ch)

        val alerts = NotificationChannel(ALERT_CHANNEL_ID, "Hinweise (Anmeldung)", NotificationManager.IMPORTANCE_HIGH)
        alerts.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(alerts)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotification(reading: GlucoseReading?, settings: Settings?, sessionLost: Boolean): Notification {
        var title = "GlucoBridge"
        var text = "Aktualisiere…"
        var color = 0xFF2E7D32.toInt()
        var numberText: String? = null
        var whenMs = 0L
        if (sessionLost) {
            text = "Sitzung abgelaufen – zum Anmelden tippen"
            color = 0xFFD32F2F.toInt()
        } else if (reading != null && settings != null) {
            val unit = settings.unit
            val zone = settings.target.zoneFor(reading.valueMgDl)
            val ts = reading.timestampEpochMillis
            // Einen alten Wert nie wie einen aktuellen aussehen lassen.
            val stale = System.currentTimeMillis() - ts > PollPolicy.staleThresholdMs(settings)
            title = "${formatGlucose(reading.valueMgDl, unit)} ${unitLabel(unit)} ${arrow(reading.trend)}"
            whenMs = ts
            if (stale) {
                text = "Veraltet · ${age(ts)}"
                color = 0xFF757575.toInt()
            } else {
                text = "${age(ts)} · ${zoneText(zone)}"
                color = zoneColor(zone)
                numberText = formatGlucose(reading.valueMgDl, unit)
            }
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(color)
            .setContentIntent(openAppIntent())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)   // Sperrbildschirm: voller Inhalt
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        if (whenMs > 0L) builder.setWhen(whenMs).setShowWhen(true)   // Messzeit, vom System mitgezaehlt
        if (numberText != null) {
            // Zahl direkt in die Statusleiste (dynamisches Icon), analog zu CGM-Apps.
            builder.setSmallIcon(numberIcon(numberText))
        } else {
            builder.setSmallIcon(R.drawable.ic_stat_glucose)
        }
        return builder.build()
    }

    private fun buildSessionAlert(): Notification =
        NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setContentTitle("GlucoBridge: Sitzung abgelaufen")
            .setContentText("Es werden keine Werte mehr abgerufen. Bitte neu anmelden.")
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

    /** Erzeugt ein Statusleisten-Icon, das den Wert als Zahl zeigt (weiss, transparenter Grund). */
    private fun numberIcon(text: String): IconCompat {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        paint.textSize = size.toFloat()
        val target = size * 0.94f
        val w = paint.measureText(text)
        if (w > target) paint.textSize = size.toFloat() * (target / w)
        val fm = paint.fontMetrics
        val y = size / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, size / 2f, y, paint)
        return IconCompat.createWithBitmap(bmp)
    }

    private fun arrow(t: Trend): String = when (t) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }

    private fun zoneText(z: Zone): String = when (z) {
        Zone.LOW -> "Unter Zielbereich"
        Zone.HIGH -> "Über Zielbereich"
        Zone.IN_RANGE -> "Im Zielbereich"
    }

    private fun zoneColor(z: Zone): Int = when (z) {
        Zone.LOW -> 0xFFD32F2F.toInt()
        Zone.HIGH -> 0xFFF9A825.toInt()
        Zone.IN_RANGE -> 0xFF2E7D32.toInt()
    }

    private fun age(ts: Long): String {
        val m = (System.currentTimeMillis() - ts) / 60_000L
        return when {
            m < 1 -> "gerade eben"
            m == 1L -> "vor 1 min"
            m < 60 -> "vor $m min"
            else -> "vor ${m / 60} h ${m % 60} min"
        }
    }

    companion object {
        private const val CHANNEL_ID = "glucose_monitor_v3"
        private val LEGACY_CHANNEL_IDS = listOf("glucose_monitor", "glucose_monitor_v2")
        private const val ALERT_CHANNEL_ID = "glucose_alerts"
        private const val NOTIF_ID = 1001
        private const val ALERT_ID = 1002

        @Volatile private var instance: GlucoseMonitorService? = null
        val isRunning: Boolean get() = instance != null

        fun start(ctx: Context) {
            runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, GlucoseMonitorService::class.java))
            }
        }

        /** Vom Alarm-Takt aufgerufen: Alter/"veraltet" auch ohne neuen Wert aktualisieren. */
        fun refreshNotification() {
            val svc = instance ?: return
            svc.scope.launch { svc.render() }
        }
    }
}
