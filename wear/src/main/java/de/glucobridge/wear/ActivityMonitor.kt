package de.glucobridge.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * BEWEGUNG UND TRAINING VON DER UHR (erster Versuch - Parameter sind Schaetzwerte, siehe unten).
 *
 * Health Services meldet im Hintergrund, auch ohne offene App:
 *  - den Zustand des Nutzers: ruhig / Training / schlaeft. Laut Dokumentation auch dann, wenn das Training
 *    in einer anderen App laeuft (z. B. im Sportprogramm der Uhr).
 *  - Puls und Schritte, gebuendelt (nicht sekundengenau).
 * Die Uhr reicht das als kleines Datenpaket (/activity) ans Handy weiter. Das Handy schreibt mit, was wann
 * ankommt - daran sieht man, wie schnell und wie zuverlaessig die Uhr meldet.
 *
 * Anmeldungen ueberleben keinen Neustart der Uhr. Deshalb wird nach Neustart, nach App-Update, beim Oeffnen
 * der App und bei jedem eingehenden Glukosewert geprueft, ob die Anmeldung noch steht.
 */

/** Hintergrund-Dienst, den Health Services aufruft. */
class ActivityListenerService : PassiveListenerService() {
    override fun onUserActivityInfoReceived(info: UserActivityInfo) {
        runCatching { ActivityRelay.onState(applicationContext, info) }
            .onFailure { Log.w(ActivityMonitor.TAG, "Zustand nicht verarbeitet", it) }
    }

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        runCatching { ActivityRelay.onData(applicationContext, dataPoints) }
            .onFailure { Log.w(ActivityMonitor.TAG, "Daten nicht verarbeitet", it) }
    }
}

object ActivityMonitor {
    const val TAG = "GlucoActivity"
    private const val PREFS = "activity_monitor"
    private const val REFRESH_MS = 6L * 60 * 60 * 1000    // Anmeldung spaetestens alle 6 h auffrischen
    private const val SAME_BOOT_TOLERANCE_MS = 120_000L
    private val direct = Executor { it.run() }

    /** Puls: ab Wear OS 6 (API 36) die feinere Gesundheits-Erlaubnis, davor BODY_SENSORS. */
    fun heartPermission(): String =
        if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS

    /** Puls im Hintergrund: eigene Erlaubnis, erst nach der fuer den Puls selbst anfragbar. */
    fun backgroundPermission(): String? = when {
        Build.VERSION.SDK_INT >= 36 -> "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"
        Build.VERSION.SDK_INT >= 33 -> "android.permission.BODY_SENSORS_BACKGROUND"
        else -> null
    }

    fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun activityGranted(context: Context): Boolean = granted(context, Manifest.permission.ACTIVITY_RECOGNITION)

    fun heartGranted(context: Context): Boolean {
        if (!granted(context, heartPermission())) return false
        val background = backgroundPermission() ?: return true
        return granted(context, background)
    }

    /**
     * Naechste Erlaubnis, die noch fehlt (in sinnvoller Reihenfolge), oder null. [asked] = in diesem
     * App-Start schon gefragt - nicht zweimal hintereinander fragen.
     */
    fun nextMissingPermission(context: Context, asked: Set<String>): String? {
        val order = ArrayList<String>()
        order.add(Manifest.permission.ACTIVITY_RECOGNITION)
        order.add(heartPermission())
        // Hintergrund erst, wenn der Puls selbst erlaubt ist.
        val background = backgroundPermission()
        if (background != null && granted(context, heartPermission())) order.add(background)
        return order.firstOrNull { it !in asked && !granted(context, it) }
    }

    /**
     * Anmeldung bei Health Services herstellen bzw. auffrischen. Billig, wenn nichts zu tun ist - darf
     * deshalb oft aufgerufen werden. [force] = auf jeden Fall neu anmelden (nach Neustart, neuer Erlaubnis).
     */
    fun ensureRegistered(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        val activityOk = activityGranted(app)
        val heartOk = heartGranted(app)
        if (!activityOk && !heartOk) return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val bootAt = now - SystemClock.elapsedRealtime()
        val key = "$activityOk|$heartOk"
        val sameBoot = abs(prefs.getLong("bootAt", 0L) - bootAt) < SAME_BOOT_TOLERANCE_MS
        val fresh = now - prefs.getLong("registeredAt", 0L) in 0 until REFRESH_MS
        if (!force && sameBoot && fresh && prefs.getString("key", "") == key) return
        // Sofort vermerken, damit dichte Aufrufe nicht mehrfach anmelden; bei Fehlschlag wieder loeschen.
        prefs.edit().putLong("bootAt", bootAt).putLong("registeredAt", now).putString("key", key).apply()

        runCatching {
            val client = HealthServices.getClient(app).passiveMonitoringClient
            val capabilities = client.getCapabilitiesAsync()
            capabilities.addListener({
                // Nur anfordern, was die Uhr im Hintergrund auch liefern kann.
                val supported = runCatching { capabilities.get().supportedDataTypesPassiveMonitoring }.getOrNull()
                val wantHeart = heartOk && (supported == null || DataType.HEART_RATE_BPM in supported)
                val wantSteps = activityOk && (supported == null || DataType.STEPS_DAILY in supported)
                val types: Set<DataType<*, *>> = when {
                    wantHeart && wantSteps -> setOf(DataType.HEART_RATE_BPM, DataType.STEPS_DAILY)
                    wantHeart -> setOf(DataType.HEART_RATE_BPM)
                    wantSteps -> setOf(DataType.STEPS_DAILY)
                    else -> emptySet()
                }
                if (types.isEmpty() && !activityOk) {
                    prefs.edit().remove("registeredAt").apply()
                    return@addListener
                }
                runCatching {
                    val config = PassiveListenerConfig.builder()
                        .setDataTypes(types)
                        .setShouldUserActivityInfoBeRequested(activityOk)
                        .build()
                    val registration = client.setPassiveListenerServiceAsync(ActivityListenerService::class.java, config)
                    registration.addListener({
                        val ok = runCatching { registration.get() }.isSuccess
                        Log.i(TAG, "Anmeldung ${if (ok) "steht" else "fehlgeschlagen"}: Zustand=$activityOk Puls=$wantHeart Schritte=$wantSteps")
                        if (!ok) prefs.edit().remove("registeredAt").apply()
                        prefs.edit().putBoolean("lastOk", ok).putBoolean("heart", wantHeart).apply()
                    }, direct)
                }.onFailure {
                    Log.w(TAG, "Anmeldung nicht moeglich", it)
                    prefs.edit().remove("registeredAt").apply()
                }
            }, direct)
        }.onFailure {
            Log.w(TAG, "Health Services nicht erreichbar", it)
            prefs.edit().remove("registeredAt").apply()
        }
    }
}

/** Verdichtet, was Health Services liefert, und schickt es ans Handy. */
object ActivityRelay {
    const val PATH = "/activity"
    private const val PREFS = "activity_state"

    // --- Schaetzwerte fuer den ersten Versuch ---
    /** Ab diesem Puls gilt ein Paket als eilig (sofort senden statt gebuendelt). */
    private const val HR_URGENT_BPM = 110
    /** Eilige Puls-Pakete hoechstens so oft. */
    private const val HR_URGENT_GAP_MS = 2L * 60_000L
    /** Sonst hoechstens so oft senden (nicht eilig - das System darf buendeln). */
    private const val PERIODIC_GAP_MS = 5L * 60_000L
    /** Puls = Mittel ueber diese Spanne vor dem juengsten Messpunkt. */
    private const val HR_WINDOW_MS = 60_000L

    private fun stateName(state: UserActivityState): String = when (state) {
        UserActivityState.USER_ACTIVITY_EXERCISE -> "EXERCISE"
        UserActivityState.USER_ACTIVITY_ASLEEP -> "ASLEEP"
        UserActivityState.USER_ACTIVITY_PASSIVE -> "PASSIVE"
        else -> "UNKNOWN"
    }

    /** Zustandswechsel: immer sofort ans Handy. */
    fun onState(context: Context, info: UserActivityInfo) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val state = stateName(info.userActivityState)
        val since = info.stateChangeTime.toEpochMilli()
        val exercise = info.exerciseInfo?.exerciseType?.toString().orEmpty()
        val changed = prefs.getString("state", "") != state || prefs.getLong("since", 0L) != since
        prefs.edit().putString("state", state).putLong("since", since).putString("exercise", exercise).apply()
        Log.i(ActivityMonitor.TAG, "Zustand $state seit $since $exercise")
        if (changed) send(context, "state", urgent = true)
    }

    /** Puls und Schritte: verdichten, gedrosselt senden. */
    fun onData(context: Context, data: DataPointContainer) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val bootAt = now - SystemClock.elapsedRealtime()
        val edit = prefs.edit()

        // Puls: Mittel der letzten Minute des Pakets (0 = Sensor hatte keinen Wert).
        var newest = 0L
        val samples = ArrayList<Pair<Long, Double>>()
        for (p in data.sampleDataPoints) {
            if (p.dataType != DataType.HEART_RATE_BPM) continue
            val bpm = (p.value as? Number)?.toDouble() ?: continue
            if (bpm <= 0.0) continue
            val t = bootAt + p.timeDurationFromBoot.toMillis()
            samples.add(t to bpm)
            if (t > newest) newest = t
        }
        var hr = 0
        if (samples.isNotEmpty()) {
            var sum = 0.0
            var n = 0
            for ((t, bpm) in samples) if (newest - t <= HR_WINDOW_MS) { sum += bpm; n++ }
            hr = (sum / n).roundToInt()
            edit.putInt("hr", hr).putLong("hrAt", newest).putInt("hrN", samples.size)
        }

        // Schritte heute: juengster Stand.
        var stepsEnd = 0L
        for (p in data.intervalDataPoints) {
            if (p.dataType != DataType.STEPS_DAILY) continue
            val steps = (p.value as? Number)?.toLong() ?: continue
            val t = bootAt + p.endDurationFromBoot.toMillis()
            if (t >= stepsEnd) {
                stepsEnd = t
                edit.putLong("steps", steps).putLong("stepsAt", t)
            }
        }
        edit.apply()

        val lastSent = prefs.getLong("sentAt", 0L)
        val lastUrgent = prefs.getLong("urgentAt", 0L)
        when {
            hr >= HR_URGENT_BPM && now - lastUrgent !in 0 until HR_URGENT_GAP_MS -> {
                prefs.edit().putLong("urgentAt", now).apply()
                send(context, "hr", urgent = true)
            }
            now - lastSent !in 0 until PERIODIC_GAP_MS -> send(context, "periodic", urgent = false)
        }
    }

    private fun send(context: Context, reason: String, urgent: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        runCatching {
            val request = PutDataMapRequest.create(PATH).apply {
                dataMap.putString("state", prefs.getString("state", "") ?: "")
                dataMap.putLong("since", prefs.getLong("since", 0L))
                dataMap.putString("exercise", prefs.getString("exercise", "") ?: "")
                dataMap.putInt("hr", prefs.getInt("hr", 0))
                dataMap.putLong("hrAt", prefs.getLong("hrAt", 0L))
                dataMap.putInt("hrN", prefs.getInt("hrN", 0))
                dataMap.putLong("steps", prefs.getLong("steps", -1L))
                dataMap.putLong("stepsAt", prefs.getLong("stepsAt", 0L))
                dataMap.putString("reason", reason)
                dataMap.putBoolean("urgent", urgent)
                // Sendezeit: macht jedes Paket einzigartig und zeigt dem Handy die Laufzeit.
                dataMap.putLong("sentAt", now)
            }.asPutDataRequest()
            if (urgent) request.setUrgent()
            Wearable.getDataClient(context).putDataItem(request)
            prefs.edit().putLong("sentAt", now).apply()
        }.onFailure { Log.w(ActivityMonitor.TAG, "Senden fehlgeschlagen", it) }
    }
}
