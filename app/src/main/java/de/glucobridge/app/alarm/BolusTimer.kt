package de.glucobridge.app.alarm

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.MainActivity
import de.glucobridge.app.R
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.domain.BasalSchedulePlanner
import de.glucobridge.domain.BolusSafetyEvaluator
import de.glucobridge.domain.BolusSafetyStatus
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PlannedBolusStatus
import de.glucobridge.domain.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/**
 * Verwaltet geplante SEA-, Split-Bolus- und Basisinsulin-Erinnerungen auf Handy und Pixel Watch:
 *  - Exakte Alarme via AlarmManager (+ Boot-Recovery)
 *  - Live-CGM-Plausibilitaets-, Alters- & Sicherheitspruefung ([BolusSafetyEvaluator]) fuer Split-Boli
 *  - Automatische Erkennung bereits dokumentierter Basal-Gaben (±2 h Smart-Skip)
 *  - Wahlweiser Benachrichtigungs- oder lauter Wecker-Kanal ([CHANNEL_ALARM_ID])
 */
@SuppressLint("MissingPermission")
class BolusTimerManager(
    context: Context,
    private val journalRepo: JournalRepository,
    private val glucoseRepo: GlucoseRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val app = context.applicationContext
    private val scheduleMutex = Mutex()
    private val actionMutex = Mutex()
    private val handledActionKeys = LinkedHashSet<String>()
    private val scheduledIds = HashSet<String>()
    private val scheduledBasalSlotIds = HashSet<String>()
    private val firedPlannedTime = HashMap<String, Long>()

    init {
        createChannels()
        scope.launch {
            combine(journalRepo.journal.filterNotNull(), glucoseRepo.settings) { j, s -> j to s }
                .collectLatest { scheduleAllPending() }
        }
    }

    suspend fun scheduleAllPending() {
        var j = journalRepo.journal.value ?: return
        val settings = glucoseRepo.settings.value
        val now = System.currentTimeMillis()
        val activeBasalSlots = if (settings.basalReminderEnabled) {
            j.therapy.effectiveBasalSchedule().filter { it.reminderEnabled && it.units > 0.0 }
        } else emptyList()
        val coverWindowMs = BasalSchedulePlanner.coverWindowMs(activeBasalSlots)

        // Bereits manuell gespritzte Basal-Dosen verknuepfen und offene Basal-Erinnerungen still beenden.
        val coveredBasals = j.plannedBoluses
            .filter { it.kind == PlannedBolusKind.BASAL && it.status == PlannedBolusStatus.PENDING }
            .mapNotNull { pb ->
                BasalSchedulePlanner.findMatchingBasalDose(pb.plannedTime, j.doses, coverWindowMs)?.let { dose -> pb.id to dose }
            }
        if (coveredBasals.isNotEmpty()) {
            for ((cid, dose) in coveredBasals) {
                journalRepo.linkExistingDoseToPlannedBolus(cid, dose.id, dose.units)
                cancelNotification(cid)
                cancelRepeatAlarm(cid)
                sendClearToWatch(cid)
            }
            j = journalRepo.journal.value ?: j
        }

        scheduleMutex.withLock {
            val pending = j.plannedBoluses.filter { it.status == PlannedBolusStatus.PENDING }
            val activeIds = pending.mapTo(HashSet()) { it.id }
            val am = app.getSystemService(AlarmManager::class.java)

            for (oldId in scheduledIds.toList()) {
                if (oldId !in activeIds) {
                    am?.let { runCatching { it.cancel(alarmOp(oldId)) } }
                    cancelRepeatAlarm(oldId)
                    cancelNotification(oldId)
                    scheduledIds.remove(oldId)
                    firedPlannedTime.remove(oldId)
                }
            }
            firedPlannedTime.keys.retainAll(activeIds)

            var earliestUpcomingBasal: PlannedBolus? = null
            if (am != null) {
                for (item in pending) {
                    if (item.plannedTime < now - OVERDUE_EXPIRE_MS) continue
                    if (item.plannedTime <= now && firedPlannedTime[item.id] == item.plannedTime) continue
                    scheduleExact(am, maxOf(item.plannedTime, now + 1_000L), alarmOp(item.id))
                    scheduledIds.add(item.id)
                }

                // Taegliche Basisinsulin-Slots planen (sofern aktiviert)
                val activeSlotIds = activeBasalSlots.mapTo(HashSet()) { it.id }
                for (oldSlot in scheduledBasalSlotIds.toList()) {
                    if (oldSlot !in activeSlotIds) {
                        runCatching { am.cancel(basalSlotOp(oldSlot, "", 0L)) }
                        scheduledBasalSlotIds.remove(oldSlot)
                    }
                }
                val resolvedBasalIds = j.plannedBoluses
                    .filter { it.kind == PlannedBolusKind.BASAL && (it.status != PlannedBolusStatus.PENDING || it.id in firedPlannedTime) }
                    .mapTo(HashSet()) { it.id }
                val basalCandidates = ArrayList<PlannedBolus>()
                for (slot in activeBasalSlots) {
                    val nextTrigger = BasalSchedulePlanner.nextTriggerEpochMs(
                        slot = slot,
                        nowMs = now,
                        doses = j.doses,
                        resolvedIds = resolvedBasalIds,
                        coverWindowMs = coverWindowMs
                    )
                    val occId = BasalSchedulePlanner.occurrenceId(slot.id, nextTrigger)
                    // Wenn ein PENDING/Snooze-Eintrag genau dafuer schon laeuft, nicht doppelt ueberscheiben
                    if (occId in activeIds && nextTrigger <= now) continue
                    scheduleExact(am, maxOf(nextTrigger, now + 1_000L), basalSlotOp(slot.id, occId, nextTrigger))
                    scheduledBasalSlotIds.add(slot.id)
                    if (occId !in activeIds) {
                        val title = "${j.therapy.basalName.trim().ifEmpty { "Basisinsulin" }} (${slot.label})"
                        basalCandidates += PlannedBolus(
                            id = occId,
                            mealId = "",
                            mealTitle = title,
                            kind = PlannedBolusKind.BASAL,
                            plannedTime = nextTrigger,
                            units = slot.units,
                            partIndex = 1,
                            partTotal = 1,
                            createdAt = now,
                            penStep = j.therapy.penStep
                        )
                    }
                }
                earliestUpcomingBasal = basalCandidates.minByOrNull { it.plannedTime }
            }
            syncTimersToWatch(pending, earliestUpcomingBasal, settings)
        }
    }

    suspend fun rescheduleOnBoot() {
        val j = withTimeoutOrNull(5_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        scheduleAllPending()
        val now = System.currentTimeMillis()
        j.plannedBoluses
            .filter { it.status == PlannedBolusStatus.PENDING && it.plannedTime in (now - OVERDUE_REFIRE_MS)..now }
            .forEach { handleTimerFired(it.id) }
    }

    suspend fun handleTimerFired(id: String) {
        val j = withTimeoutOrNull(5_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val item = j.plannedBoluses.firstOrNull { it.id == id && it.status == PlannedBolusStatus.PENDING } ?: return
        val alreadyFired = scheduleMutex.withLock {
            if (firedPlannedTime[id] == item.plannedTime) true
            else {
                firedPlannedTime[id] = item.plannedTime
                false
            }
        }
        if (alreadyFired) return

        val settings = glucoseRepo.settings.value
        if (item.kind == PlannedBolusKind.BASAL) {
            val activeSlots = if (settings.basalReminderEnabled) {
                j.therapy.effectiveBasalSchedule().filter { it.reminderEnabled && it.units > 0.0 }
            } else emptyList()
            val coverWindowMs = BasalSchedulePlanner.coverWindowMs(activeSlots)
            val matchedDose = BasalSchedulePlanner.findMatchingBasalDose(item.plannedTime, j.doses, coverWindowMs)
            if (!settings.basalReminderEnabled || matchedDose != null) {
                if (matchedDose != null) {
                    journalRepo.linkExistingDoseToPlannedBolus(item.id, matchedDose.id, matchedDose.units)
                    cancelNotification(item.id)
                    cancelRepeatAlarm(item.id)
                    sendClearToWatch(item.id)
                    scheduleAllPending()
                }
                return
            }
            val content = glucoseRepo.state.value as? GlucoseState.Content
            val info = BolusSafetyEvaluator.evaluate(content, settings.target.lowMgDl, System.currentTimeMillis())
            dispatchBasalReminder(item, info, settings, repeatCount = 0)
            return
        }

        if (item.kind == PlannedBolusKind.SPLIT_BOLUS) {
            val existing = glucoseRepo.state.value as? GlucoseState.Content
            val age = existing?.let { System.currentTimeMillis() - it.reading.timestampEpochMillis } ?: Long.MAX_VALUE
            if (existing == null || age > 2L * 60_000L) {
                withTimeoutOrNull(8_000L) { runCatching { glucoseRepo.refreshNow() } }
            }
        }

        val content = glucoseRepo.state.value as? GlucoseState.Content
        val now = System.currentTimeMillis()
        val safety = if (item.kind == PlannedBolusKind.SPLIT_BOLUS) {
            BolusSafetyEvaluator.evaluate(content, settings.target.lowMgDl, now)
        } else null

        if (settings.reminderOnPhone) postPhoneNotification(item, safety, settings)
        if (settings.reminderOnWatch) sendAlertToWatch(item, safety, settings, hasWarning = safety?.hasWarning == true)
    }

    suspend fun handleBasalSlotFired(slotId: String, occurrenceId: String, plannedTime: Long, repeatCount: Int = 0) {
        val j = withTimeoutOrNull(5_000L) { journalRepo.journal.filterNotNull().first() } ?: return
        val settings = glucoseRepo.settings.value
        if (!settings.basalReminderEnabled) return
        val activeBasalSlots = j.therapy.effectiveBasalSchedule().filter { it.reminderEnabled && it.units > 0.0 }
        val slot = activeBasalSlots.firstOrNull { it.id == slotId }
            ?: run { scheduleAllPending(); return }
        val coverWindowMs = BasalSchedulePlanner.coverWindowMs(activeBasalSlots)

        val targetTime = if (plannedTime > 0L) plannedTime else System.currentTimeMillis()
        val occId = occurrenceId.ifBlank { BasalSchedulePlanner.occurrenceId(slot.id, targetTime) }

        val matchedDose = BasalSchedulePlanner.findMatchingBasalDose(targetTime, j.doses, coverWindowMs)
        if (matchedDose != null) {
            journalRepo.linkExistingDoseToPlannedBolus(occId, matchedDose.id, matchedDose.units)
            cancelNotification(occId)
            cancelRepeatAlarm(occId)
            sendClearToWatch(occId)
            scheduleAllPending()
            return
        }

        val existing = j.plannedBoluses.firstOrNull { it.id == occId }
        if (existing != null && existing.status != PlannedBolusStatus.PENDING) {
            scheduleAllPending()
            return
        }

        val basalTitle = "${j.therapy.basalName.trim().ifEmpty { "Basisinsulin" }} (${slot.label})"
        val item = existing ?: PlannedBolus(
            id = occId,
            mealId = "",
            mealTitle = basalTitle,
            kind = PlannedBolusKind.BASAL,
            plannedTime = targetTime,
            units = slot.units,
            partIndex = 1,
            partTotal = 1,
            createdAt = System.currentTimeMillis(),
            penStep = j.therapy.penStep
        ).also { created ->
            scheduleMutex.withLock { firedPlannedTime[created.id] = created.plannedTime }
            journalRepo.savePlannedBoluses(listOf(created))
        }

        val content = glucoseRepo.state.value as? GlucoseState.Content
        val info = BolusSafetyEvaluator.evaluate(content, settings.target.lowMgDl, System.currentTimeMillis())
        dispatchBasalReminder(item, info, settings, repeatCount)
        scheduleAllPending()
    }

    private fun dispatchBasalReminder(item: PlannedBolus, info: BolusSafetyStatus?, settings: Settings, repeatCount: Int) {
        if (settings.reminderOnPhone) postPhoneNotification(item, info, settings)
        // Bei BASAL gibt es bewusst keine blockierende Warn-Sperre auf der Uhr (nur Wecker-Vibration bei Alarmmodus)
        if (settings.reminderOnWatch) sendAlertToWatch(item, info, settings, hasWarning = false)

        if (settings.basalReminderRepeatMin > 0 && repeatCount < MAX_BASAL_REPEATS) {
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            val nextAt = System.currentTimeMillis() + settings.basalReminderRepeatMin * 60_000L
            scheduleExact(am, nextAt, basalRepeatOp(item.id, repeatCount + 1))
        }
    }

    suspend fun applyAction(
        id: String,
        action: String,
        units: Double? = null,
        snoozeMin: Int = 15,
        takenAtMs: Long? = null,
        existingDoseId: String? = null,
        logDose: Boolean = true,
        actionTs: Long = 0L
    ) {
        actionMutex.withLock {
            if (actionTs > 0L) {
                val dedupKey = "$id:$action:$actionTs"
                if (!handledActionKeys.add(dedupKey)) return@withLock
                if (handledActionKeys.size > 80) {
                    val it = handledActionKeys.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
            }

            val j = withTimeoutOrNull(5_000L) { journalRepo.journal.filterNotNull().first() } ?: return@withLock
            val now = System.currentTimeMillis()
            var item = j.plannedBoluses.firstOrNull { it.id == id }
            // Vorzeitige Bestaetigung direkt vom Watchface/Dialog fuer noch nicht gefeuerten Basal-Termin:
            if (item == null && id.startsWith("basal:")) {
                val parsed = BasalSchedulePlanner.parseOccurrenceId(id)
                val slot = parsed?.let { (slotId, _) ->
                    j.therapy.effectiveBasalSchedule().firstOrNull { it.id == slotId && it.units > 0.0 }
                }
                if (parsed != null && slot != null) {
                    val plannedTime = parsed.second
                        .atStartOfDay(ZoneId.systemDefault())
                        .plusMinutes(slot.minuteOfDay.toLong())
                        .toInstant()
                        .toEpochMilli()
                    val created = PlannedBolus(
                        id = id,
                        mealId = "",
                        mealTitle = "${j.therapy.basalName.trim().ifEmpty { "Basisinsulin" }} (${slot.label})",
                        kind = PlannedBolusKind.BASAL,
                        plannedTime = plannedTime,
                        units = slot.units,
                        partIndex = 1,
                        partTotal = 1,
                        createdAt = now,
                        penStep = j.therapy.penStep
                    )
                    journalRepo.savePlannedBoluses(listOf(created))
                    item = created
                }
            }
            if (item == null) return@withLock

            when (action) {
                ACTION_TAKE -> {
                    if (item.status == PlannedBolusStatus.PENDING) {
                        journalRepo.confirmPlannedBolus(id, units ?: item.units, takenAtMs ?: now)
                    }
                }
                ACTION_ALREADY_TAKEN -> {
                    if (item.status == PlannedBolusStatus.PENDING) {
                        if (!existingDoseId.isNullOrBlank()) {
                            val existing = j.doses.firstOrNull { it.id == existingDoseId }
                            journalRepo.linkExistingDoseToPlannedBolus(id, existingDoseId, existing?.units)
                        } else if (!logDose) {
                            val matched = BasalSchedulePlanner.findMatchingBasalDose(item.plannedTime, j.doses)
                            journalRepo.linkExistingDoseToPlannedBolus(id, matched?.id, matched?.units)
                        } else {
                            val atTime = takenAtMs ?: now
                            val near = j.doses.firstOrNull {
                                it.kind == InsulinKind.BASAL && abs(it.time - atTime) <= 15L * 60_000L
                            }
                            if (near != null) {
                                journalRepo.linkExistingDoseToPlannedBolus(id, near.id, near.units)
                            } else {
                                journalRepo.confirmPlannedBolus(id, units ?: item.units, atTime)
                            }
                        }
                    }
                }
                ACTION_SNOOZE -> {
                    if (item.status == PlannedBolusStatus.PENDING) {
                        journalRepo.updatePlannedBolus(id) {
                            it.copy(plannedTime = now + snoozeMin.coerceIn(1, 180) * 60_000L)
                        }
                    }
                }
                ACTION_SKIP -> {
                    if (item.status == PlannedBolusStatus.PENDING) {
                        journalRepo.updatePlannedBolus(id) { it.copy(status = PlannedBolusStatus.SKIPPED) }
                    }
                }
                ACTION_CANCEL -> {
                    // BASAL-Termine niemals loeschen, sondern als SKIPPED behalten, damit
                    // scheduleAllPending() sie nicht sofort wieder fuer heute neu plant.
                    if (item.kind == PlannedBolusKind.BASAL) {
                        if (item.status == PlannedBolusStatus.PENDING) {
                            journalRepo.updatePlannedBolus(id) { it.copy(status = PlannedBolusStatus.SKIPPED) }
                        }
                    } else {
                        journalRepo.deletePlannedBolus(id)
                    }
                }
            }

            app.getSystemService(AlarmManager::class.java)?.let { am ->
                runCatching { am.cancel(alarmOp(id)) }
            }
            cancelRepeatAlarm(id)
            scheduleMutex.withLock { firedPlannedTime.remove(id) }
            cancelNotification(id)
            sendClearToWatch(id)
            scheduleAllPending()
        }
    }

    private fun scheduleExact(am: AlarmManager, triggerAt: Long, op: PendingIntent) {
        val exact = Build.VERSION.SDK_INT < 31 || runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        val ok = exact && runCatching {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, op)
        }.isSuccess
        if (!ok) runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, op) }
    }

    private fun postPhoneNotification(
        item: PlannedBolus,
        safety: BolusSafetyStatus?,
        settings: Settings
    ) {
        val unit = settings.unit
        val channelId = if (settings.reminderUseAlarmSound) CHANNEL_ALARM_ID else CHANNEL_ID
        val openIntent = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(EXTRA_CONFIRM_PLANNED_ID, item.id)
        }
        val openPi = PendingIntent.getActivity(
            app, notifIdFor(item.id), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_stat_glucose)
            .setCategory(if (settings.reminderUseAlarmSound) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(if (settings.reminderUseAlarmSound) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openPi)
            .setAutoCancel(false)
            // Watch hat eine eigene, interaktive Vollbild-Erinnerung (mit Stepper & Sicherheitsabfrage).
            .setLocalOnly(true)

        val mealLabel = item.mealTitle.ifBlank { "Mahlzeit" }
        when (item.kind) {
            PlannedBolusKind.SEA_EAT -> {
                builder
                    .setContentTitle("SEA abgelaufen – jetzt essen!")
                    .setContentText(mealLabel)
                    .addAction(0, "✓ Erledigt", actionBroadcast(item.id, ACTION_TAKE, item.units, 0, reqOffset = 1))
                    .addAction(0, "+5 min", actionBroadcast(item.id, ACTION_SNOOZE, item.units, 5, reqOffset = 2))
                    .addAction(0, "Auslassen", actionBroadcast(item.id, ACTION_SKIP, 0.0, 0, reqOffset = 3))
            }
            PlannedBolusKind.BASAL -> {
                val unitsLabel = num(item.units)
                val snoozeMin = settings.basalReminderSnoozeMin
                val glucoseNote = safety?.glucoseMgDl?.let { g ->
                    " · aktuell ${formatGlucose(g, unit)} ${unitLabel(unit)} ${arrow(safety.trend)}".trimEnd()
                }.orEmpty()
                val body = "$mealLabel$glucoseNote"
                builder
                    .setContentTitle("Basisinsulin fällig: $unitsLabel IE")
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .addAction(0, "✓ $unitsLabel IE gespritzt", actionBroadcast(item.id, ACTION_TAKE, item.units, 0, reqOffset = 1))
                    .addAction(0, "Bereits erfolgt", openPi)
                    .addAction(0, "+$snoozeMin min", actionBroadcast(item.id, ACTION_SNOOZE, item.units, snoozeMin, reqOffset = 2))
            }
            PlannedBolusKind.SPLIT_BOLUS -> {
                val unitsLabel = num(item.units)
                val snoozeMin = settings.bolusTimerSnoozeMin
                val glucoseText = safety?.glucoseMgDl?.let { g ->
                    val age = safety.readingAgeMin?.let { " (vor $it min)" }.orEmpty()
                    "${formatGlucose(g, unit)} ${unitLabel(unit)} ${arrow(safety.trend)}$age".trim()
                } ?: "kein Messwert"

                if (safety?.hasWarning == true) {
                    val color = if (safety.isCritical) 0xFFD32F2F.toInt() else 0xFFF9A825.toInt()
                    val body = "$mealLabel · $glucoseText\n⚠️ ${safety.summary}"
                    builder
                        .setContentTitle("⚠️ Bolus ${item.partIndex}/${item.partTotal} ($unitsLabel IE) prüfen!")
                        .setContentText("$mealLabel · ${safety.summary}")
                        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                        .setColor(color)
                        // Bei Warnung bewusst KEIN direktes 1-Klick-"Gespritzt", sondern erst Dialog pruefen!
                        .addAction(0, "Prüfen & spritzen", openPi)
                        .addAction(0, "+$snoozeMin min", actionBroadcast(item.id, ACTION_SNOOZE, item.units, snoozeMin, reqOffset = 2))
                        .addAction(0, "Auslassen", actionBroadcast(item.id, ACTION_SKIP, 0.0, 0, reqOffset = 3))
                } else {
                    val body = "$mealLabel · aktuell $glucoseText"
                    builder
                        .setContentTitle("Bolus ${item.partIndex}/${item.partTotal} fällig: $unitsLabel IE")
                        .setContentText(body)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                        .addAction(0, "✓ $unitsLabel IE gespritzt", actionBroadcast(item.id, ACTION_TAKE, item.units, 0, reqOffset = 1))
                        .addAction(0, "Anpassen", openPi)
                        .addAction(0, "+$snoozeMin min", actionBroadcast(item.id, ACTION_SNOOZE, item.units, snoozeMin, reqOffset = 2))
                }
            }
        }
        runCatching { NotificationManagerCompat.from(app).notify(notifIdFor(item.id), builder.build()) }
    }

    private fun actionBroadcast(id: String, action: String, units: Double, snoozeMin: Int, reqOffset: Int): PendingIntent {
        val intent = Intent(app, BolusTimerActionReceiver::class.java).apply {
            this.action = ACTION_NOTIFICATION_BUTTON
            data = Uri.parse("glucobridge://bolus-btn/$id/$reqOffset")
            putExtra(EXTRA_PLANNED_ID, id)
            putExtra(EXTRA_ACTION, action)
            putExtra(EXTRA_UNITS, units)
            putExtra(EXTRA_SNOOZE_MIN, snoozeMin)
        }
        return PendingIntent.getBroadcast(
            app, notifIdFor(id) * 10 + reqOffset, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun alarmOp(id: String): PendingIntent {
        val intent = Intent(app, BolusTimerReceiver::class.java).apply {
            action = ACTION_FIRE
            data = Uri.parse("glucobridge://bolus-timer/$id")
            putExtra(EXTRA_PLANNED_ID, id)
        }
        return PendingIntent.getBroadcast(
            app, notifIdFor(id), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun basalSlotOp(slotId: String, occurrenceId: String, plannedTime: Long): PendingIntent {
        val intent = Intent(app, BolusTimerReceiver::class.java).apply {
            action = ACTION_BASAL_SLOT
            data = Uri.parse("glucobridge://basal-slot/$slotId")
            putExtra(EXTRA_SLOT_ID, slotId)
            putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
            putExtra(EXTRA_PLANNED_TIME, plannedTime)
        }
        return PendingIntent.getBroadcast(
            app, BASAL_REQ_BASE + (slotId.hashCode() and 0x3FFF), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun basalRepeatOp(occurrenceId: String, repeatCount: Int): PendingIntent {
        val intent = Intent(app, BolusTimerReceiver::class.java).apply {
            action = ACTION_BASAL_REPEAT
            data = Uri.parse("glucobridge://basal-repeat/$occurrenceId")
            putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
            putExtra(EXTRA_REPEAT_COUNT, repeatCount)
        }
        return PendingIntent.getBroadcast(
            app, BASAL_REPEAT_BASE + (occurrenceId.hashCode() and 0x3FFF), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun cancelRepeatAlarm(occurrenceId: String) {
        app.getSystemService(AlarmManager::class.java)?.let { am ->
            runCatching { am.cancel(basalRepeatOp(occurrenceId, 1)) }
        }
    }

    private fun cancelNotification(id: String) {
        runCatching { NotificationManagerCompat.from(app).cancel(notifIdFor(id)) }
    }

    private fun syncTimersToWatch(
        pending: List<PlannedBolus>,
        nextUpcomingBasal: PlannedBolus? = null,
        settings: Settings = glucoseRepo.settings.value
    ) {
        runCatching {
            val req = PutDataMapRequest.create(PATH_TIMERS).apply {
                dataMap.putStringArrayList("ids", ArrayList(pending.map { it.id }))
                dataMap.putStringArrayList("kinds", ArrayList(pending.map { it.kind.name }))
                dataMap.putStringArrayList("titles", ArrayList(pending.map { it.mealTitle }))
                dataMap.putLongArray("times", pending.map { it.plannedTime }.toLongArray())
                dataMap.putStringArrayList("units", ArrayList(pending.map { it.units.toString() }))
                dataMap.putIntegerArrayList("partIdx", ArrayList(pending.map { it.partIndex }))
                dataMap.putIntegerArrayList("partTot", ArrayList(pending.map { it.partTotal }))
                dataMap.putStringArrayList("penSteps", ArrayList(pending.map { it.penStep.toString() }))
                dataMap.putIntegerArrayList(
                    "snoozeMins",
                    ArrayList(pending.map {
                        if (it.kind == PlannedBolusKind.BASAL) settings.basalReminderSnoozeMin else settings.bolusTimerSnoozeMin
                    })
                )
                if (nextUpcomingBasal != null) {
                    dataMap.putString("nbId", nextUpcomingBasal.id)
                    dataMap.putString("nbTitle", nextUpcomingBasal.mealTitle)
                    dataMap.putLong("nbTime", nextUpcomingBasal.plannedTime)
                    dataMap.putDouble("nbUnits", nextUpcomingBasal.units)
                    dataMap.putDouble("nbStep", nextUpcomingBasal.penStep)
                    dataMap.putInt("nbSnoozeMin", settings.basalReminderSnoozeMin)
                } else {
                    dataMap.putString("nbId", "")
                    dataMap.putString("nbTitle", "")
                    dataMap.putLong("nbTime", 0L)
                    dataMap.putDouble("nbUnits", 0.0)
                    dataMap.putDouble("nbStep", 1.0)
                    dataMap.putInt("nbSnoozeMin", settings.basalReminderSnoozeMin)
                }
                dataMap.putLong("nonce", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req)
        }
    }

    private fun sendAlertToWatch(item: PlannedBolus, safety: BolusSafetyStatus?, settings: Settings, hasWarning: Boolean) {
        val snoozeMin = if (item.kind == PlannedBolusKind.BASAL) settings.basalReminderSnoozeMin else settings.bolusTimerSnoozeMin
        val critical = (hasWarning && safety?.isCritical == true) || settings.reminderUseAlarmSound
        val lines = listOf(
            "cmd=ALERT",
            "id=${cleanField(item.id)}",
            "kind=${item.kind.name}",
            "mealTitle=${cleanField(item.mealTitle)}",
            "units=${item.units}",
            "partIndex=${item.partIndex}",
            "partTotal=${item.partTotal}",
            "penStep=${item.penStep}",
            "plannedTime=${item.plannedTime}",
            "glucoseMgDl=${safety?.glucoseMgDl ?: -1}",
            "readingAgeMin=${safety?.readingAgeMin ?: -1}",
            "trend=${(safety?.trend ?: Trend.UNKNOWN).name}",
            "unit=${settings.unit.name}",
            "hasWarning=$hasWarning",
            "critical=$critical",
            "warningText=${cleanField(if (hasWarning) safety?.summary.orEmpty() else "")}",
            "snoozeMin=$snoozeMin"
        ).joinToString("\n")
        sendToWatch(PATH_TIMER_ALERT, lines)
    }

    private fun sendClearToWatch(id: String) {
        sendToWatch(PATH_TIMER_ALERT, "cmd=CLEAR\nid=${cleanField(id)}")
    }

    private fun sendToWatch(path: String, payload: String) {
        runCatching {
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
                val mc = Wearable.getMessageClient(app)
                val bytes = payload.toByteArray(Charsets.UTF_8)
                for (n in nodes) runCatching { mc.sendMessage(n.id, path, bytes) }
            }
        }
    }

    private fun createChannels() {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val standard = NotificationChannel(CHANNEL_ID, "Insulin- & SEA-Erinnerungen", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Erinnert an Basisinsulin, das Essen nach Ablauf des SEA und geplante Split-Boli."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 350, 180, 350)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val alarm = NotificationChannel(CHANNEL_ALARM_ID, "Insulin-Wecker (Alarm-Lautstärke)", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Klingelt mit Wecker-Lautstärke, auch wenn der Klingelton stumm ist."
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        runCatching { nm.createNotificationChannel(standard); nm.createNotificationChannel(alarm) }
    }

    private fun notifIdFor(id: String): Int = NOTIF_BASE + (id.hashCode() and 0x7FFF)
    private fun cleanField(s: String): String = s.replace('\n', ' ').replace('\r', ' ')
    private fun num(v: Double): String = String.format(Locale.GERMANY, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)
    private fun arrow(t: Trend): String = when (t) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }

    companion object {
        const val CHANNEL_ID = "bolus_timer"
        const val CHANNEL_ALARM_ID = "bolus_timer_alarm"
        const val ACTION_FIRE = "de.glucobridge.app.action.BOLUS_TIMER"
        const val ACTION_BASAL_SLOT = "de.glucobridge.app.action.BASAL_SLOT_REMINDER"
        const val ACTION_BASAL_REPEAT = "de.glucobridge.app.action.BASAL_REPEAT_REMINDER"
        const val ACTION_NOTIFICATION_BUTTON = "de.glucobridge.app.action.BOLUS_TIMER_BTN"
        const val ACTION_TAKE = "TAKE"
        const val ACTION_ALREADY_TAKEN = "ALREADY_TAKEN"
        const val ACTION_SNOOZE = "SNOOZE"
        const val ACTION_SKIP = "SKIP"
        const val ACTION_CANCEL = "CANCEL"

        const val EXTRA_PLANNED_ID = "planned_id"
        const val EXTRA_SLOT_ID = "slot_id"
        const val EXTRA_OCCURRENCE_ID = "occurrence_id"
        const val EXTRA_PLANNED_TIME = "planned_time"
        const val EXTRA_REPEAT_COUNT = "repeat_count"
        const val EXTRA_ACTION = "bolus_action"
        const val EXTRA_UNITS = "bolus_units"
        const val EXTRA_SNOOZE_MIN = "snooze_min"
        const val EXTRA_CONFIRM_PLANNED_ID = "confirm_planned_id"

        const val PATH_TIMERS = "/bolus-timers"
        const val PATH_TIMER_ALERT = "/bolus-timer-alert"
        const val PATH_BOLUS_ACTION = "/bolus-action"

        private const val NOTIF_BASE = 2200
        private const val BASAL_REQ_BASE = 42000
        private const val BASAL_REPEAT_BASE = 59000
        private const val MAX_BASAL_REPEATS = 3
        private const val OVERDUE_EXPIRE_MS = 120L * 60_000L
        private const val OVERDUE_REFIRE_MS = 30L * 60_000L
    }
}

class BolusTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val act = intent.action ?: return
        val app = context.applicationContext as GlucoBridgeApp
        val wl = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlucoBridge:bolusTimer")
            .apply { setReferenceCounted(false); acquire(20_000L) }
        val pending = goAsync()
        scope.launch {
            try {
                when (act) {
                    BolusTimerManager.ACTION_FIRE -> {
                        val id = intent.getStringExtra(BolusTimerManager.EXTRA_PLANNED_ID) ?: return@launch
                        app.container.bolusTimerManager.handleTimerFired(id)
                    }
                    BolusTimerManager.ACTION_BASAL_SLOT -> {
                        val slotId = intent.getStringExtra(BolusTimerManager.EXTRA_SLOT_ID) ?: return@launch
                        val occId = intent.getStringExtra(BolusTimerManager.EXTRA_OCCURRENCE_ID).orEmpty()
                        val plannedTime = intent.getLongExtra(BolusTimerManager.EXTRA_PLANNED_TIME, 0L)
                        app.container.bolusTimerManager.handleBasalSlotFired(slotId, occId, plannedTime, repeatCount = 0)
                    }
                    BolusTimerManager.ACTION_BASAL_REPEAT -> {
                        val occId = intent.getStringExtra(BolusTimerManager.EXTRA_OCCURRENCE_ID) ?: return@launch
                        val j = app.container.journalRepository.journal.value
                        val p = j?.plannedBoluses?.firstOrNull { it.id == occId && it.status == PlannedBolusStatus.PENDING } ?: return@launch
                        val parts = occId.split(':')
                        val slotId = parts.getOrNull(1) ?: return@launch
                        val rep = intent.getIntExtra(BolusTimerManager.EXTRA_REPEAT_COUNT, 1)
                        app.container.bolusTimerManager.handleBasalSlotFired(slotId, occId, p.plannedTime, repeatCount = rep)
                    }
                }
            } finally {
                runCatching { if (wl.isHeld) wl.release() }
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

class BolusTimerActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BolusTimerManager.ACTION_NOTIFICATION_BUTTON) return
        val id = intent.getStringExtra(BolusTimerManager.EXTRA_PLANNED_ID) ?: return
        val action = intent.getStringExtra(BolusTimerManager.EXTRA_ACTION) ?: return
        val units = intent.getDoubleExtra(BolusTimerManager.EXTRA_UNITS, 0.0)
        val snoozeMin = intent.getIntExtra(BolusTimerManager.EXTRA_SNOOZE_MIN, 15)
        val app = context.applicationContext as GlucoBridgeApp
        val pending = goAsync()
        scope.launch {
            try {
                app.container.bolusTimerManager.applyAction(id, action, units, snoozeMin)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
