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
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import de.glucobridge.core.model.Trend
import de.glucobridge.wear.complication.requestComplicationUpdates
import de.glucobridge.wear.tile.GlucoseTileService
import java.util.concurrent.CopyOnWriteArraySet

data class WatchTimerItem(
    val id: String,
    val kind: String,
    val mealTitle: String,
    val plannedTime: Long,
    val units: Double,
    val partIndex: Int,
    val partTotal: Int,
    val penStep: Double,
    val snoozeMin: Int = 15
)

data class WatchBolusAlert(
    val id: String,
    val kind: String,
    val mealTitle: String,
    val units: Double,
    val partIndex: Int,
    val partTotal: Int,
    val penStep: Double,
    val plannedTime: Long,
    val glucoseMgDl: Int,
    val readingAgeMin: Int,
    val trend: String,
    val unit: String,
    val hasWarning: Boolean,
    val critical: Boolean,
    val warningText: String,
    val receivedAt: Long,
    val snoozeMin: Int = 15,
    val isUpcoming: Boolean = false
)

object WatchBolusTimer {
    const val PATH_TIMERS = "/bolus-timers"
    const val PATH_ALERT = "/bolus-timer-alert"
    const val PATH_ACTION = "/bolus-action"
    const val EXTRA_TIMER_ID = "timer_id"

    private const val CHANNEL_ID = "glucobridge_watch_bolus_timer"
    private const val NOTIF_ID = 2002
    private const val PREFS = "glucose_wear_bolus_timer"
    private const val EXPIRE_MS = 120L * 60_000L

    private val clearListeners = CopyOnWriteArraySet<(String?) -> Unit>()
    private val alertListeners = CopyOnWriteArraySet<(WatchBolusAlert?) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun addClearListener(listener: (String?) -> Unit) {
        clearListeners.add(listener)
    }

    fun removeClearListener(listener: (String?) -> Unit) {
        clearListeners.remove(listener)
    }

    fun addAlertListener(listener: (WatchBolusAlert?) -> Unit) {
        alertListeners.add(listener)
    }

    fun removeAlertListener(listener: (WatchBolusAlert?) -> Unit) {
        alertListeners.remove(listener)
    }

    private fun notifyCleared(id: String?) {
        mainHandler.post {
            clearListeners.forEach { runCatching { it(id) } }
            alertListeners.forEach { runCatching { it(null) } }
        }
    }

    fun saveTimers(context: Context, m: DataMap) {
        val ids = m.getStringArrayList("ids") ?: ArrayList()
        val kinds = m.getStringArrayList("kinds") ?: ArrayList()
        val titles = m.getStringArrayList("titles") ?: ArrayList()
        val times = m.getLongArray("times") ?: LongArray(0)
        val units = m.getStringArrayList("units") ?: ArrayList()
        val idx = m.getIntegerArrayList("partIdx") ?: ArrayList()
        val tot = m.getIntegerArrayList("partTot") ?: ArrayList()
        val steps = m.getStringArrayList("penSteps") ?: ArrayList()
        val snoozes = m.getIntegerArrayList("snoozeMins") ?: ArrayList()

        val encoded = ids.indices.joinToString("\n") { i ->
            listOf(
                clean(ids[i]),
                clean(kinds.getOrElse(i) { "SPLIT_BOLUS" }),
                clean(titles.getOrElse(i) { "" }),
                times.getOrElse(i) { 0L }.toString(),
                units.getOrElse(i) { "0.0" },
                idx.getOrElse(i) { 2 }.toString(),
                tot.getOrElse(i) { 2 }.toString(),
                steps.getOrElse(i) { "1.0" },
                snoozes.getOrElse(i) { 15 }.toString()
            ).joinToString("\t")
        }

        val nbId = m.getString("nbId").orEmpty()
        val nextBasalEncoded = if (nbId.isNotBlank()) {
            listOf(
                clean(nbId),
                "BASAL",
                clean(m.getString("nbTitle").orEmpty()),
                m.getLong("nbTime", 0L).toString(),
                m.getDouble("nbUnits", 0.0).toString(),
                "1",
                "1",
                m.getDouble("nbStep", 1.0).toString(),
                m.getInt("nbSnoozeMin", 15).toString()
            ).joinToString("\t")
        } else ""

        prefs(context).edit()
            .putString("timers_tsv", encoded)
            .putString("next_basal_tsv", nextBasalEncoded)
            .apply()

        // Falls ein aktiver Alert auf dem Handy bereits erledigt wurde (z. B. waehrend Uhr offline war),
        // hier sauber bereinigen, Benachrichtigung schliessen und offene Activity beenden.
        val cur = activeAlert(context)
        if (cur != null && cur.id !in ids && System.currentTimeMillis() - cur.receivedAt > 4_000L) {
            prefs(context).edit().remove("active_alert").apply()
            runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
            notifyCleared(cur.id)
        }
    }

    fun loadTimers(context: Context, now: Long = System.currentTimeMillis()): List<WatchTimerItem> {
        val raw = prefs(context).getString("timers_tsv", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { parseTimerLine(it, now) }
            .sortedBy { it.plannedTime }
            .toList()
    }

    fun loadNextBasal(context: Context, now: Long = System.currentTimeMillis()): WatchTimerItem? {
        val raw = prefs(context).getString("next_basal_tsv", "").orEmpty()
        if (raw.isBlank()) return null
        return parseTimerLine(raw, now)
    }

    private fun parseTimerLine(line: String, now: Long): WatchTimerItem? {
        val p = line.split('\t')
        if (p.size < 8 || p[0].isBlank()) return null
        val time = p[3].toLongOrNull() ?: return null
        if (time < now - EXPIRE_MS) return null
        return WatchTimerItem(
            id = p[0],
            kind = p[1],
            mealTitle = p[2],
            plannedTime = time,
            units = p[4].toDoubleOrNull() ?: 0.0,
            partIndex = p[5].toIntOrNull() ?: 2,
            partTotal = p[6].toIntOrNull() ?: 2,
            penStep = p[7].toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0,
            snoozeMin = p.getOrNull(8)?.toIntOrNull()?.coerceIn(1, 180) ?: 15
        )
    }

    fun handleAlert(context: Context, payload: ByteArray) {
        val map = runCatching { String(payload, Charsets.UTF_8) }.getOrDefault("")
            .lineSequence()
            .mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap()
        val cmd = map["cmd"].orEmpty()
        val nm = context.getSystemService(NotificationManager::class.java)
        if (cmd == "CLEAR") {
            val clearId = map["id"].orEmpty()
            val cur = activeAlert(context)
            if (clearId.isEmpty() || cur?.id == clearId) {
                prefs(context).edit().remove("active_alert").apply()
                runCatching { nm.cancel(NOTIF_ID) }
                notifyCleared(clearId.ifEmpty { null })
            }
            if (clearId.isEmpty() || loadNextBasal(context)?.id == clearId) {
                prefs(context).edit().remove("next_basal_tsv").apply()
            }
            refreshWatchSurfaces(context)
            return
        }
        if (cmd != "ALERT") return
        val id = map["id"].orEmpty()
        if (id.isEmpty()) return

        val alert = WatchBolusAlert(
            id = id,
            kind = map["kind"] ?: "SPLIT_BOLUS",
            mealTitle = map["mealTitle"] ?: "",
            units = map["units"]?.toDoubleOrNull() ?: 0.0,
            partIndex = map["partIndex"]?.toIntOrNull() ?: 2,
            partTotal = map["partTotal"]?.toIntOrNull() ?: 2,
            penStep = map["penStep"]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0,
            plannedTime = map["plannedTime"]?.toLongOrNull() ?: System.currentTimeMillis(),
            glucoseMgDl = map["glucoseMgDl"]?.toIntOrNull() ?: -1,
            readingAgeMin = map["readingAgeMin"]?.toIntOrNull() ?: -1,
            trend = map["trend"] ?: Trend.UNKNOWN.name,
            unit = map["unit"] ?: "MG_DL",
            hasWarning = map["hasWarning"] == "true",
            critical = map["critical"] == "true",
            warningText = map["warningText"] ?: "",
            receivedAt = System.currentTimeMillis(),
            snoozeMin = map["snoozeMin"]?.toIntOrNull()?.coerceIn(1, 180) ?: 15,
            isUpcoming = false
        )
        saveActiveAlert(context, alert)
        mainHandler.post { alertListeners.forEach { runCatching { it(alert) } } }
        vibrate(context, strong = alert.critical || alert.hasWarning)

        val inForegroundEntry = WatchEntryActivity.isForeground
        val show = Intent(context, BolusTimerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_TIMER_ID, alert.id)
        }
        if (runCatching { nm.areNotificationsEnabled() }.getOrDefault(false)) {
            runCatching {
                ensureChannel(nm)
                val pi = PendingIntent.getActivity(
                    context, NOTIF_ID, show, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val title = when {
                    alert.kind == "SEA_EAT" -> "SEA abgelaufen – essen!"
                    alert.kind == "BASAL" -> "Basal fällig: ${fmtUnits(alert.units)} IE"
                    alert.hasWarning -> "⚠️ Bolus ${alert.partIndex}/${alert.partTotal} prüfen"
                    else -> "Bolus ${alert.partIndex}/${alert.partTotal}: ${fmtUnits(alert.units)} IE"
                }
                val text = if (alert.hasWarning) alert.warningText else alert.mealTitle.ifBlank { "Mahlzeit" }
                val nb = Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                if (!inForegroundEntry) {
                    nb.setFullScreenIntent(pi, true)
                }
                nm.notify(NOTIF_ID, nb.build())
            }
        } else if (!inForegroundEntry) {
            runCatching { context.startActivity(show) }
        }
        refreshWatchSurfaces(context)
    }

    fun activeAlert(context: Context): WatchBolusAlert? {
        val raw = prefs(context).getString("active_alert", null) ?: return null
        val p = raw.split('\t')
        if (p.size < 16 || p[0].isBlank()) return null
        val rec = p[15].toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - rec > EXPIRE_MS) return null
        return WatchBolusAlert(
            id = p[0], kind = p[1], mealTitle = p[2],
            units = p[3].toDoubleOrNull() ?: 0.0,
            partIndex = p[4].toIntOrNull() ?: 2,
            partTotal = p[5].toIntOrNull() ?: 2,
            penStep = p[6].toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0,
            plannedTime = p[7].toLongOrNull() ?: 0L,
            glucoseMgDl = p[8].toIntOrNull() ?: -1,
            readingAgeMin = p[9].toIntOrNull() ?: -1,
            trend = p[10], unit = p[11],
            hasWarning = p[12] == "1",
            critical = p[13] == "1",
            warningText = p[14],
            receivedAt = rec,
            snoozeMin = p.getOrNull(16)?.toIntOrNull()?.coerceIn(1, 180) ?: 15,
            isUpcoming = false
        )
    }

    fun dueOrActiveAlert(context: Context, now: Long = System.currentTimeMillis()): WatchBolusAlert? {
        activeAlert(context)?.let { return it }
        val dueTimer = loadTimers(context, now).firstOrNull { it.plannedTime <= now + 5L * 60_000L } ?: return null
        return alertForTimer(context, dueTimer.id)
    }

    fun alertForTimer(context: Context, timerId: String?): WatchBolusAlert? {
        val existing = activeAlert(context)
        if (existing != null && (timerId == null || existing.id == timerId)) return existing
        val timers = loadTimers(context)
        val pendingItem = timers.firstOrNull { timerId == null || it.id == timerId }
        val upcomingBasal = loadNextBasal(context)
        val item = pendingItem ?: upcomingBasal?.takeIf { timerId == null || it.id == timerId } ?: return null
        val isUpcoming = pendingItem == null

        val gs = GlucoseStore(context)
        val now = System.currentTimeMillis()
        val hasG = gs.has()
        val ageMin = if (hasG && gs.ts > 0L) ((now - gs.ts).coerceAtLeast(0L) / 60_000L).toInt() else -1
        val stale = !hasG || gs.isStale(now)
        val outRange = hasG && gs.value !in 40..400
        val low = hasG && gs.value <= gs.low + 15
        val trend = runCatching { Trend.valueOf(gs.trend) }.getOrDefault(Trend.UNKNOWN)
        val falling = trend == Trend.FALLING || trend == Trend.FALLING_QUICK
        val warnParts = buildList {
            if (!hasG) add("kein aktueller Messwert")
            else {
                if (stale) add("Messwert $ageMin min alt")
                if (outRange) add("Wert unplausibel")
                if (low) add("niedrig (${gs.display()} ${gs.unitLabel()})")
                if (falling) add("fallender Trend")
            }
        }
        return WatchBolusAlert(
            id = item.id,
            kind = item.kind,
            mealTitle = item.mealTitle,
            units = item.units,
            partIndex = item.partIndex,
            partTotal = item.partTotal,
            penStep = item.penStep,
            plannedTime = item.plannedTime,
            glucoseMgDl = if (hasG) gs.value else -1,
            readingAgeMin = ageMin,
            trend = gs.trend,
            unit = gs.unit,
            hasWarning = item.kind == "SPLIT_BOLUS" && warnParts.isNotEmpty(),
            critical = item.kind == "SPLIT_BOLUS" && (!hasG || stale || outRange || low),
            warningText = if (warnParts.isEmpty()) "" else warnParts.joinToString(" · ") + " – vor dem Spritzen prüfen",
            receivedAt = now,
            snoozeMin = item.snoozeMin,
            isUpcoming = isUpcoming
        )
    }

    fun sendActionToPhone(
        context: Context,
        id: String,
        action: String,
        units: Double,
        snoozeMin: Int = 15,
        takenAtMs: Long = 0L,
        logDose: Boolean = true
    ) {
        val app = context.applicationContext
        // Lokal sofort bereinigen (Uhr zeigt direkt Ruhe), synchronisiere zum Handy per DataClient + MessageClient
        if (activeAlert(app)?.id == id) {
            prefs(app).edit().remove("active_alert").apply()
        }
        runCatching { app.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
        if (action == "TAKE" || action == "ALREADY_TAKEN" || action == "SKIP" || action == "CANCEL") {
            val remaining = loadTimers(app).filter { it.id != id }
            val encoded = remaining.joinToString("\n") { t ->
                listOf(clean(t.id), clean(t.kind), clean(t.mealTitle), t.plannedTime, t.units, t.partIndex, t.partTotal, t.penStep, t.snoozeMin).joinToString("\t")
            }
            val ed = prefs(app).edit().putString("timers_tsv", encoded)
            if (loadNextBasal(app)?.id == id) {
                ed.remove("next_basal_tsv")
            }
            ed.apply()
        }
        refreshWatchSurfaces(app)

        val ts = System.currentTimeMillis()
        runCatching {
            val req = PutDataMapRequest.create("$PATH_ACTION/$id").apply {
                dataMap.putString("id", id)
                dataMap.putString("action", action)
                dataMap.putDouble("units", units)
                dataMap.putInt("snoozeMin", snoozeMin)
                dataMap.putLong("takenAtMs", takenAtMs)
                dataMap.putBoolean("logDose", logDose)
                dataMap.putLong("ts", ts)
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req)
        }
        runCatching {
            val payload = listOf(
                "id=$id",
                "action=$action",
                "units=$units",
                "snoozeMin=$snoozeMin",
                "takenAtMs=$takenAtMs",
                "logDose=$logDose",
                "ts=$ts"
            ).joinToString("\n").toByteArray(Charsets.UTF_8)
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                for (n in nodes) runCatching { mc.sendMessage(n.id, "$PATH_ACTION/$id", payload) }
            }
        }
    }

    private fun refreshWatchSurfaces(context: Context) {
        val app = context.applicationContext
        runCatching { TileService.getUpdater(app).requestUpdate(GlucoseTileService::class.java) }
        requestComplicationUpdates(app)
    }

    private fun saveActiveAlert(context: Context, a: WatchBolusAlert) {
        val encoded = listOf(
            clean(a.id), clean(a.kind), clean(a.mealTitle), a.units.toString(),
            a.partIndex.toString(), a.partTotal.toString(), a.penStep.toString(),
            a.plannedTime.toString(), a.glucoseMgDl.toString(), a.readingAgeMin.toString(),
            clean(a.trend), clean(a.unit), if (a.hasWarning) "1" else "0",
            if (a.critical) "1" else "0", clean(a.warningText), a.receivedAt.toString(),
            a.snoozeMin.toString()
        ).joinToString("\t")
        prefs(context).edit().putString("active_alert", encoded).apply()
    }

    private fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun fmtUnits(u: Double): String = if (u % 1.0 == 0.0) String.format("%.0f", u) else String.format("%.1f", u)

    private fun ensureChannel(nm: NotificationManager) {
        val ch = NotificationChannel(CHANNEL_ID, "Bolus- & SEA-Timer", NotificationManager.IMPORTANCE_HIGH)
        ch.enableVibration(false)
        ch.setSound(null, null)
        nm.createNotificationChannel(ch)
    }

    private fun vibrate(context: Context, strong: Boolean) {
        runCatching {
            val vibrator = context.getSystemService(Vibrator::class.java) ?: return
            val pattern = if (strong) longArrayOf(0, 500, 200, 500, 200, 500) else longArrayOf(0, 350, 180, 350)
            val effect = VibrationEffect.createWaveform(pattern, -1)
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator.vibrate(effect, VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build())
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        }
    }
}
