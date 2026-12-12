package de.glucobridge.wear

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.OutlinedChip
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.SwipeToDismissBox
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import de.glucobridge.core.model.Trend
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

private const val ENTRY_CROWN_PX_PER_STEP = 34f
private val SURFACE_COLOR = Color(0xFF202833)
private val SURFACE_BORDER = Color(0xFF47586E)
private val ACCENT_COLOR = Color(0xFF90CAF9)
private val PRIMARY_BG = Color(0xFF1967B2)
private val POT_BG = Color(0xFF3E3018)
private val POT_BORDER = Color(0xFFFFCA28)

private enum class EntryStep {
    MENU, DRAFT, ADD_INGREDIENT, ITEM_EDIT,
    FAVORITES, RECENTS, OPEN_POTS, POT_FINISH, POT_SCOOP, MANAGE_SLOTS, CARBS,
    VOICE, VOICE_QUESTION, CONFIRM, DONE
}

private data class ScoopTarget(
    val potId: String,
    val potName: String,
    val carbsPer100g: Double,
    val netGrams: Double,
    val remainingGrams: Double,
    val templateId: String,
    val originStep: EntryStep
)

/**
 * Schnelle, schrittweise Mahlzeiten-, Koch- & Bolus-Eingabe auf der Pixel Watch:
 *  - Persistenter gemeinsamer Entwurf ("Teller" & "Topf") mit Live-Sync zum Handy
 *  - Krone dreht KH (5 g), Zutat-Gramm (5 g), Topf-Brutto (50 g), Schöpf-Gramm (10 g) und Bolus (penStep IE)
 *  - Gespeicherte Topf-Taras, Anteils-Schöpfen (1/2..1/5) & offene 48h-Töpfe für Reste/Nachschlag
 *  - Störungsfreie Alarme & Timer als wegklickbares Inline-Banner im Vordergrund
 */
class WatchEntryActivity : ComponentActivity() {

    private var step by mutableStateOf(EntryStep.MENU)
    private var favoritesList by mutableStateOf<List<WatchCatalogItem>>(emptyList())
    private var recentsList by mutableStateOf<List<WatchCatalogItem>>(emptyList())
    private var quickFoodsList by mutableStateOf<List<WatchFoodQuick>>(emptyList())
    private var vesselsList by mutableStateOf<List<WatchPotVessel>>(emptyList())
    private var openPotsList by mutableStateOf<List<WatchOpenPot>>(emptyList())
    private var pinnedSlots by mutableStateOf<List<WatchCatalogItem>>(emptyList())
    private var nextBasal by mutableStateOf<WatchTimerItem?>(null)
    private var meta by mutableStateOf(WatchCatalogMeta())

    // Persistenter gemeinsamer Entwurf (Mahlzeit)
    private var activeDraft by mutableStateOf<WatchDraftState?>(null)
    private var staleDraftPrompt by mutableStateOf<WatchDraftState?>(null)
    private var addIngredientTab by mutableStateOf("FOOD") // FOOD | FAV | POT | KH
    private var addIngredientOrigin by mutableStateOf(EntryStep.DRAFT)
    private var editingDraftItem by mutableStateOf<WatchDraftItem?>(null)
    private var editGrams by mutableDoubleStateOf(100.0)
    private var editCooked by mutableStateOf(false)
    private var editCarbsPer100g by mutableDoubleStateOf(0.0)
    private var editAltCarbsPer100g by mutableDoubleStateOf(0.0)

    // Topf-Abschluss & Schoepfen
    private var potFinishMode by mutableStateOf("WEIGH") // WEIGH | SHARE
    private var potBruttoGrams by mutableDoubleStateOf(1000.0)
    private var selectedTareGrams by mutableDoubleStateOf(0.0)
    private var selectedTareLabel by mutableStateOf("Netto (0 g)")
    private var saveTareToggle by mutableStateOf(false)
    private var savePotRecipeToggle by mutableStateOf(false)
    private var scoopTarget by mutableStateOf<ScoopTarget?>(null)
    private var scoopGrams by mutableDoubleStateOf(300.0)
    private var activePotIdForEntry by mutableStateOf("")
    private var activePotScoopGrams by mutableDoubleStateOf(0.0)

    // Slots & Zurueck-Ziel
    private var slotTab by mutableStateOf("FAV") // FAV | REC
    private var launchedForSlots by mutableStateOf(false)
    private var returnStepBeforeConfirm by mutableStateOf(EntryStep.MENU)
    private var optionsExpanded by mutableStateOf(false)

    // Bestaetigung / Bolus
    private var mealTitle by mutableStateOf("")
    private var templateId by mutableStateOf("")
    private var voiceText by mutableStateOf("")
    private var selectedCarbs by mutableDoubleStateOf(0.0)
    private var favoriteBaseCarbs by mutableDoubleStateOf(0.0)
    private var favoriteDefaultSea by mutableStateOf<Int?>(null)
    private var favoriteDefaultSplit by mutableStateOf("")
    private var selectedUnits by mutableDoubleStateOf(0.0)
    private var calculatedUnits by mutableStateOf<Double?>(null)
    private var unitsManuallyEdited by mutableStateOf(false)
    private var timeOffsetMin by mutableIntStateOf(0)
    private var seaMin by mutableIntStateOf(0)
    private var splitSpec by mutableStateOf("")
    private var warningAcknowledged by mutableStateOf(false)
    private var confirmItems by mutableStateOf<List<WatchDraftItem>>(emptyList())
    private var confirmSaveAsFavorite by mutableStateOf(false)

    // RPC State: Dose suggestion
    private var activeDoseReqId by mutableStateOf("")
    private var doseLoading by mutableStateOf(false)
    private var doseReply by mutableStateOf<WatchDoseReply?>(null)

    // Interaktiver Sprach-Assistent
    private var activeVoiceSessionId by mutableStateOf("")
    private var voiceSession by mutableStateOf<WatchVoiceSessionState?>(null)
    private var speechTarget by mutableStateOf("START") // START | APPEND | ANSWER | MODIFY
    private var voiceSpoken by mutableStateOf("")
    private var voiceLoading by mutableStateOf(false)
    private var voiceError by mutableStateOf<String?>(null)
    private var pendingVoiceRetryNonce by mutableIntStateOf(0)
    private var pendingVoiceOp: (() -> Unit)? = null

    // Vordergrund-Alarm / Timer (unterbricht Eingabe nicht mehr!)
    private var foregroundAlarm by mutableStateOf<WatchAlarm.Info?>(null)
    private var foregroundTimerAlert by mutableStateOf<WatchBolusAlert?>(null)

    // Undo / Ack State
    private var lastEntryId by mutableStateOf("")
    private var lastSavedSummary by mutableStateOf("")
    private var lastEntryAcked by mutableStateOf(false)

    private val alarmListener: (WatchAlarm.Info?) -> Unit = { info ->
        foregroundAlarm = info
    }

    private val timerAlertListener: (WatchBolusAlert?) -> Unit = { alert ->
        foregroundTimerAlert = alert
    }

    private val remoteDraftListener: (WatchDraftState?) -> Unit = { incoming ->
        if (incoming == null) {
            val cur = activeDraft
            if (cur != null && step == EntryStep.DRAFT) {
                activeDraft = null
                step = EntryStep.MENU
            } else {
                activeDraft = null
            }
        } else {
            val cur = activeDraft
            if (cur == null || incoming.draftId != cur.draftId || incoming.rev > cur.rev) {
                activeDraft = incoming
            }
        }
    }

    private val doseListener: (WatchDoseReply) -> Unit = { reply ->
        if (reply.reqId == activeDoseReqId) {
            doseLoading = false
            doseReply = reply
            if (!unitsManuallyEdited && reply.available && reply.rounded != null) {
                selectedUnits = reply.rounded
                calculatedUnits = reply.total ?: reply.rounded
            }
        }
    }

    private val voiceSessionListener: (WatchVoiceSessionState) -> Unit = { state ->
        if (state.sessionId == activeVoiceSessionId) {
            voiceLoading = false
            pendingVoiceOp = null
            if (state.offline) {
                voiceError = "${state.note.ifBlank { "Handy nicht verbunden" }} – nochmal versuchen?"
                step = EntryStep.VOICE
            } else {
                voiceError = null
                voiceSession = state
                val q = state.question
                if (q != null) {
                    if (q.kind == "PICK_AMOUNT") {
                        editGrams = q.gramsHint ?: 100.0
                    }
                    step = EntryStep.VOICE_QUESTION
                } else if (state.items.isNotEmpty() || state.totalCarbs > 0.0) {
                    applyVoiceStateToDraft(state, replaceExisting = (speechTarget == "START"))
                    step = EntryStep.DRAFT
                } else {
                    voiceError = "„$voiceSpoken“ nicht erkannt – bitte deutlicher sprechen oder manuell eingeben."
                    step = EntryStep.VOICE
                }
            }
        }
    }

    private val ackListener: (String) -> Unit = { ackedId ->
        if (ackedId == lastEntryId) {
            lastEntryAcked = true
        }
    }

    private val speechLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val results = if (res.resultCode == Activity.RESULT_OK) {
            res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.mapNotNull { it.trim().takeIf(String::isNotBlank) }
                .orEmpty()
        } else emptyList()
        val spoken = results.firstOrNull().orEmpty()
        val altResults = results.drop(1).take(2)
        if (spoken.isBlank()) {
            voiceLoading = false
            when (speechTarget) {
                "START" -> {
                    if (voiceError == null) voiceError = "Keine Spracheingabe erkannt."
                    step = EntryStep.VOICE
                }
                "APPEND" -> {
                    step = if (activeDraft?.items?.isNotEmpty() == true) EntryStep.DRAFT else EntryStep.MENU
                }
                else -> {
                    if (voiceError == null && step == EntryStep.VOICE) {
                        step = if (activeDraft?.items?.isNotEmpty() == true) EntryStep.DRAFT else EntryStep.MENU
                    }
                }
            }
            return@registerForActivityResult
        }

        voiceSpoken = spoken
        voiceError = null
        when (speechTarget) {
            "ANSWER" -> {
                val vs = voiceSession
                val q = vs?.question
                if (vs != null && q != null) {
                    dispatchVoiceWithRetry {
                        WatchEntryStore.sendVoiceAnswer(this, vs.sessionId, q.id, optionId = "", spokenAnswer = spoken)
                    }
                }
            }
            "MODIFY" -> {
                val vs = voiceSession
                if (vs != null) {
                    dispatchVoiceWithRetry {
                        WatchEntryStore.sendVoiceModify(this, vs.sessionId, spoken)
                    }
                }
            }
            "APPEND" -> {
                val curDraft = ensureDraft("PLATE")
                val sid = UUID.randomUUID().toString().take(8)
                activeVoiceSessionId = sid
                dispatchVoiceWithRetry {
                    WatchEntryStore.sendDraftVoice(this, sid, curDraft, spoken, altResults)
                }
            }
            else -> {
                val sid = UUID.randomUUID().toString().take(8)
                activeVoiceSessionId = sid
                voiceSession = null
                dispatchVoiceWithRetry {
                    WatchEntryStore.startVoiceSession(this, sid, spoken, altResults)
                }
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                navigateBack()
            }
        })
        WatchEntryStore.addDoseReplyListener(doseListener)
        WatchEntryStore.addVoiceSessionListener(voiceSessionListener)
        WatchEntryStore.addEntryAckListener(ackListener)
        WatchEntryStore.addDraftListener(remoteDraftListener)
        WatchAlarm.addListener(alarmListener)
        WatchBolusTimer.addAlertListener(timerAlertListener)
        reloadLocalAndRoute(intent)

        setContent {
            val haptic = LocalHapticFeedback.current
            val view = LocalView.current
            val scrollState = rememberScrollState()
            val focusRequester = remember { FocusRequester() }
            val rotaryRest = remember { floatArrayOf(0f) }

            LaunchedEffect(step, voiceSession?.rev, activeDraft?.rev) {
                scrollState.scrollTo(0)
                runCatching { focusRequester.requestFocus() }
            }

            // Automatischer Retry nach 3,5 s + Timeout nach 12 s fuer Sprach-RPCs
            LaunchedEffect(voiceLoading, pendingVoiceRetryNonce) {
                if (voiceLoading && pendingVoiceRetryNonce > 0) {
                    delay(3_500L)
                    if (voiceLoading) pendingVoiceOp?.invoke()
                    delay(8_500L)
                    if (voiceLoading) {
                        voiceLoading = false
                        voiceError = "Handy antwortet gerade nicht – nochmal versuchen oder manuell eingeben."
                        step = EntryStep.VOICE
                    }
                }
            }

            // Live Dosisvorschlag vom Handy anfragen, sobald CONFIRM aktiv ist oder KH/Zeit geaendert wurden
            LaunchedEffect(step, selectedCarbs, timeOffsetMin) {
                if (step == EntryStep.CONFIRM && meta.suggestionEnabled) {
                    delay(180L)
                    val reqId = UUID.randomUUID().toString().take(8)
                    activeDoseReqId = reqId
                    doseLoading = true
                    val entryMs = System.currentTimeMillis() - timeOffsetMin * 60_000L
                    WatchEntryStore.requestDoseSuggestion(
                        this@WatchEntryActivity,
                        reqId,
                        selectedCarbs.takeIf { it > 0.0 },
                        entryMs
                    )
                }
            }

            // 5-Sekunden-Undo-Countdown nach dem Speichern
            var undoRemaining by remember(lastEntryId, step) { mutableIntStateOf(5) }
            LaunchedEffect(step, lastEntryId) {
                if (step == EntryStep.DONE && lastEntryId.isNotBlank()) {
                    undoRemaining = 5
                    while (undoRemaining > 0 && step == EntryStep.DONE) {
                        delay(1_000L)
                        undoRemaining -= 1
                    }
                    if (step == EntryStep.DONE && undoRemaining <= 0) {
                        finish()
                    }
                }
            }

            val penStep = meta.penStep.takeIf { it > 0.0 } ?: 1.0
            val rotaryActive = step == EntryStep.CARBS ||
                step == EntryStep.ITEM_EDIT ||
                step == EntryStep.POT_SCOOP ||
                (step == EntryStep.POT_FINISH && potFinishMode == "WEIGH") ||
                (step == EntryStep.VOICE_QUESTION && voiceSession?.question?.kind == "PICK_AMOUNT") ||
                step == EntryStep.CONFIRM

            MaterialTheme {
                key(step) {
                    SwipeToDismissBox(
                        onDismissed = { navigateBack() },
                        modifier = Modifier.fillMaxSize()
                    ) { isBackground ->
                        if (isBackground) {
                            Box(Modifier.fillMaxSize().background(Color.Black))
                        } else {
                            Scaffold(
                                timeText = { TimeText() },
                                positionIndicator = { PositionIndicator(scrollState = scrollState) }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black)
                                        .onRotaryScrollEvent { ev ->
                                            if (!rotaryActive) return@onRotaryScrollEvent false
                                            rotaryRest[0] += ev.verticalScrollPixels
                                            val steps = (rotaryRest[0] / ENTRY_CROWN_PX_PER_STEP).toInt()
                                            if (steps != 0) {
                                                rotaryRest[0] -= steps * ENTRY_CROWN_PX_PER_STEP
                                                val dir = steps
                                                var changed = false
                                                when {
                                                    step == EntryStep.CARBS -> {
                                                        val next = (((selectedCarbs + dir * 5.0) / 5.0).roundToInt() * 5.0).coerceIn(5.0, 200.0)
                                                        if (next != selectedCarbs) {
                                                            selectedCarbs = next
                                                            changed = true
                                                        }
                                                    }
                                                    step == EntryStep.ITEM_EDIT ||
                                                        (step == EntryStep.VOICE_QUESTION && voiceSession?.question?.kind == "PICK_AMOUNT") -> {
                                                        val next = (((editGrams + dir * 5.0) / 5.0).roundToInt() * 5.0).coerceIn(5.0, 1500.0)
                                                        if (next != editGrams) {
                                                            editGrams = next
                                                            changed = true
                                                        }
                                                    }
                                                    step == EntryStep.POT_FINISH && potFinishMode == "WEIGH" -> {
                                                        val minB = (selectedTareGrams + 50.0).coerceAtLeast(50.0)
                                                        val next = (((potBruttoGrams + dir * 50.0) / 50.0).roundToInt() * 50.0).coerceIn(minB, 10_000.0)
                                                        if (next != potBruttoGrams) {
                                                            potBruttoGrams = next
                                                            changed = true
                                                        }
                                                    }
                                                    step == EntryStep.POT_SCOOP -> {
                                                        val maxG = scoopTarget?.remainingGrams?.takeIf { it > 0.0 } ?: 2000.0
                                                        val next = (((scoopGrams + dir * 10.0) / 10.0).roundToInt() * 10.0).coerceIn(10.0, maxG)
                                                        if (next != scoopGrams) {
                                                            scoopGrams = next
                                                            changed = true
                                                        }
                                                    }
                                                    step == EntryStep.CONFIRM -> {
                                                        val next = (((selectedUnits + dir * penStep) / penStep).roundToInt() * penStep).coerceIn(0.0, 40.0)
                                                        if (next != selectedUnits) {
                                                            selectedUnits = next
                                                            unitsManuallyEdited = true
                                                            warningAcknowledged = false
                                                            changed = true
                                                        }
                                                    }
                                                }
                                                if (changed) {
                                                    val tick = if (Build.VERSION.SDK_INT >= 34) {
                                                        HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                                                    } else {
                                                        HapticFeedbackConstants.CLOCK_TICK
                                                    }
                                                    view.performHapticFeedback(tick)
                                                }
                                            }
                                            true
                                        }
                                        .focusRequester(focusRequester)
                                        .focusable()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(scrollState)
                                            .padding(start = 14.dp, end = 14.dp, top = 28.dp, bottom = 36.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        // Störungsfreie Alarm-/Timer-Meldungen direkt in der Eingabe (kein Vollbild-Abbruch!)
                                        foregroundAlarm?.let { al ->
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(if (al.isLow) Color(0xFF6B1B1B) else Color(0xFF4A3718), RoundedCornerShape(14.dp))
                                                    .border(1.dp, if (al.isLow) Color(0xFFFF8A80) else Color(0xFFFFCA28), RoundedCornerShape(14.dp))
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Text(
                                                    "${al.title} · ${al.text}",
                                                    color = Color.White,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 2,
                                                    textAlign = TextAlign.Center
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    if (al.isLow || al.isLowHint) {
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(26.dp)
                                                                .background(if (al.isLow) Color(0xFF8E2424) else Color(0xFF6E4B16), RoundedCornerShape(13.dp))
                                                                .clickable {
                                                                    WatchAlarm.dismissNotification(this@WatchEntryActivity)
                                                                    foregroundAlarm = null
                                                                    openHypoCarbs()
                                                                },
                                                            contentAlignment = Alignment.Center
                                                        ) { Text("15 g Hypo", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(26.dp)
                                                            .background(Color(0xFF202833), RoundedCornerShape(13.dp))
                                                            .clickable {
                                                                WatchAlarm.dismissNotification(this@WatchEntryActivity)
                                                                foregroundAlarm = null
                                                            },
                                                        contentAlignment = Alignment.Center
                                                    ) { Text("OK", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                                }
                                            }
                                        }

                                        foregroundTimerAlert?.let { ta ->
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(Color(0xFF1B3047), RoundedCornerShape(14.dp))
                                                    .border(1.dp, Color(0xFF64B5F6), RoundedCornerShape(14.dp))
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Text(
                                                    if (ta.kind == "BASAL") "Basal fällig (${fmtUnits(ta.units)} IE)"
                                                    else if (ta.kind == "SEA_EAT") "SEA abgelaufen – essen!"
                                                    else "Folge-Bolus (${fmtUnits(ta.units)} IE)",
                                                    color = Color.White,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(26.dp)
                                                            .background(PRIMARY_BG, RoundedCornerShape(13.dp))
                                                            .clickable {
                                                                foregroundTimerAlert = null
                                                                startActivity(
                                                                    Intent(this@WatchEntryActivity, BolusTimerActivity::class.java)
                                                                        .putExtra(WatchBolusTimer.EXTRA_TIMER_ID, ta.id)
                                                                )
                                                            },
                                                        contentAlignment = Alignment.Center
                                                    ) { Text("Öffnen", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(26.dp)
                                                            .background(SURFACE_COLOR, RoundedCornerShape(13.dp))
                                                            .clickable { foregroundTimerAlert = null },
                                                        contentAlignment = Alignment.Center
                                                    ) { Text("Später", color = Color.White, fontSize = 11.sp) }
                                                }
                                            }
                                        }

                                        when (step) {
                                            EntryStep.MENU -> {
                                                val gs = GlucoseStore(this@WatchEntryActivity)
                                                val now = System.currentTimeMillis()
                                                val isLowNow = gs.has() && !gs.isStale(now) && gs.value <= gs.low + 10
                                                if (isLowNow) {
                                                    Chip(
                                                        onClick = { openHypoCarbs() },
                                                        label = { Text("15 g Hypo-KH", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        secondaryLabel = { Text("Sofort ohne Bolus", maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(
                                                            backgroundColor = Color(0xFF6B1B1B),
                                                            contentColor = Color.White,
                                                            secondaryContentColor = Color(0xFFFFCDD2)
                                                        ),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }

                                                val curDraft = activeDraft?.takeIf { it.items.isNotEmpty() }
                                                if (curDraft != null) {
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(Color(0xFF16324F), RoundedCornerShape(18.dp))
                                                            .border(1.dp, Color(0xFF64B5F6), RoundedCornerShape(18.dp))
                                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                                    ) {
                                                        Text(
                                                            text = curDraft.title.ifBlank { "Offene Mahlzeit" },
                                                            color = Color.White,
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = "${curDraft.items.size} ${if (curDraft.items.size == 1) "Zutat" else "Zutaten"} · ${fmtCarbs(curDraft.totalCarbs)} g KH",
                                                            color = Color(0xFFBBDEFB),
                                                            fontSize = 11.sp,
                                                            maxLines = 1
                                                        )
                                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .height(34.dp)
                                                                    .background(PRIMARY_BG, RoundedCornerShape(17.dp))
                                                                    .clickable { openExistingOrPromptDraft(curDraft) },
                                                                contentAlignment = Alignment.Center
                                                            ) { Text("Öffnen", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                                                            Box(
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .height(34.dp)
                                                                    .background(SURFACE_COLOR, RoundedCornerShape(17.dp))
                                                                    .border(1.dp, Color(0xFF64B5F6), RoundedCornerShape(17.dp))
                                                                    .clickable { startVoiceCapture("APPEND", "Zutat oder Menge") },
                                                                contentAlignment = Alignment.Center
                                                            ) { Text("+ Sprechen", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                                                        }
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .height(28.dp)
                                                                .background(Color(0xFF4A1B1B), RoundedCornerShape(14.dp))
                                                                .clickable {
                                                                    staleDraftPrompt = null
                                                                    activeDraft = null
                                                                    WatchEntryStore.clearLocalDraft(this@WatchEntryActivity, syncToPhone = true)
                                                                },
                                                            contentAlignment = Alignment.Center
                                                        ) { Text("Verwerfen", color = Color(0xFFFFCDD2), fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
                                                    }
                                                }

                                                // Abschnitt 1: Mahlzeit (Reihenfolge wie in der Handy-App)
                                                Text(
                                                    "Mahlzeit",
                                                    color = Color(0xFF9AA7B2),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
                                                )

                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(54.dp)
                                                            .background(PRIMARY_BG, RoundedCornerShape(18.dp))
                                                            .border(1.dp, Color(0xFF64B5F6), RoundedCornerShape(18.dp))
                                                            .clickable { startVoiceCapture("START", "Was isst du?") }
                                                            .padding(horizontal = 8.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text("Sprache", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                            Text("Diktieren", color = Color(0xFFBBDEFB), fontSize = 10.sp, maxLines = 1)
                                                        }
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(54.dp)
                                                            .background(SURFACE_COLOR, RoundedCornerShape(18.dp))
                                                            .border(1.dp, SURFACE_BORDER, RoundedCornerShape(18.dp))
                                                            .clickable { step = EntryStep.FAVORITES }
                                                            .padding(horizontal = 8.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text("Favoriten", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                            Text("Gerichte, Essen", color = ACCENT_COLOR, fontSize = 10.sp, maxLines = 1)
                                                        }
                                                    }
                                                }

                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(54.dp)
                                                            .background(SURFACE_COLOR, RoundedCornerShape(18.dp))
                                                            .border(1.dp, SURFACE_BORDER, RoundedCornerShape(18.dp))
                                                            .clickable { step = EntryStep.RECENTS }
                                                            .padding(horizontal = 8.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text("Zuletzt", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                            Text("Gegessenes", color = Color(0xFF9AA7B2), fontSize = 10.sp, maxLines = 1)
                                                        }
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(54.dp)
                                                            .background(SURFACE_COLOR, RoundedCornerShape(18.dp))
                                                            .border(1.dp, SURFACE_BORDER, RoundedCornerShape(18.dp))
                                                            .clickable {
                                                                addIngredientTab = "FOOD"
                                                                addIngredientOrigin = EntryStep.MENU
                                                                step = EntryStep.ADD_INGREDIENT
                                                            }
                                                            .padding(horizontal = 8.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text("Suchen", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                            Text("Lebensmittel", color = Color(0xFF9AA7B2), fontSize = 10.sp, maxLines = 1)
                                                        }
                                                    }
                                                }

                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(34.dp)
                                                        .background(Color(0xFF1A222C), RoundedCornerShape(17.dp))
                                                        .border(1.dp, SURFACE_BORDER, RoundedCornerShape(17.dp))
                                                        .clickable { openQuickCarbs(30.0) },
                                                    contentAlignment = Alignment.Center
                                                ) { Text("nur Kohlenhydrate", color = ACCENT_COLOR, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1) }

                                                // Abschnitt 2: Ohne Mahlzeit (Reihenfolge wie in der Handy-App)
                                                Text(
                                                    "Ohne Mahlzeit",
                                                    color = Color(0xFF9AA7B2),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp)
                                                )

                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(48.dp)
                                                            .background(SURFACE_COLOR, RoundedCornerShape(18.dp))
                                                            .border(1.dp, Color(0xFF64B5F6), RoundedCornerShape(18.dp))
                                                            .clickable { openBolusOnly() }
                                                            .padding(horizontal = 8.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text("Bolus", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                            Text(
                                                                if (meta.suggestionEnabled) "Vorschlag" else "Insulin",
                                                                color = ACCENT_COLOR,
                                                                fontSize = 10.sp,
                                                                maxLines = 1
                                                            )
                                                        }
                                                    }
                                                    nextBasal?.let { nb ->
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(48.dp)
                                                                .background(SURFACE_COLOR, RoundedCornerShape(18.dp))
                                                                .border(1.dp, SURFACE_BORDER, RoundedCornerShape(18.dp))
                                                                .clickable {
                                                                    startActivity(
                                                                        Intent(this@WatchEntryActivity, BolusTimerActivity::class.java)
                                                                            .putExtra(WatchBolusTimer.EXTRA_TIMER_ID, nb.id)
                                                                    )
                                                                    finish()
                                                                }
                                                                .padding(horizontal = 8.dp),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                Text("Basal", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                                Text(clock(nb.plannedTime), color = Color(0xFF9AA7B2), fontSize = 10.sp, maxLines = 1)
                                                            }
                                                        }
                                                    }
                                                }

                                                if (openPotsList.isNotEmpty()) {
                                                    Chip(
                                                        onClick = { step = EntryStep.OPEN_POTS },
                                                        label = { Text("Reste schöpfen (${openPotsList.size})", maxLines = 1) },
                                                        secondaryLabel = { Text("Gekochte Töpfe (48 h)", maxLines = 1) },
                                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }

                                                Chip(
                                                    onClick = {
                                                        launchedForSlots = false
                                                        step = EntryStep.MANAGE_SLOTS
                                                    },
                                                    label = {
                                                        Text(
                                                            "Kachel-Slots (${pinnedSlots.size}/${WatchEntryStore.MAX_PINNED_SLOTS})",
                                                            maxLines = 1
                                                        )
                                                    },
                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.DRAFT -> {
                                                val stale = staleDraftPrompt
                                                if (stale != null) {
                                                    Text(
                                                        "Offene Mahlzeit von ${clock(stale.updatedAt)}?",
                                                        color = Color.White,
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    Text(
                                                        "${stale.title.ifBlank { "Mahlzeit" }} · ${stale.items.size} Zutaten (${fmtCarbs(stale.totalCarbs)} g KH)",
                                                        color = ACCENT_COLOR,
                                                        fontSize = 11.sp,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    Chip(
                                                        onClick = {
                                                            val touched = stale.copy(updatedAt = System.currentTimeMillis())
                                                            activeDraft = touched
                                                            staleDraftPrompt = null
                                                            WatchEntryStore.saveLocalDraft(this@WatchEntryActivity, touched, syncToPhone = true)
                                                        },
                                                        label = { Text("✓ Fortsetzen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    Chip(
                                                        onClick = {
                                                            staleDraftPrompt = null
                                                            activeDraft = null
                                                            WatchEntryStore.clearLocalDraft(this@WatchEntryActivity, syncToPhone = true)
                                                            step = EntryStep.MENU
                                                        },
                                                        label = { Text("Verwerfen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF6B1B1B), contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                } else {
                                                    val draft = ensureDraft("PLATE")
                                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                        Text(
                                                            text = draft.title.ifBlank { "Mahlzeit" },
                                                            color = Color.White,
                                                            fontSize = 15.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            textAlign = TextAlign.Center
                                                        )
                                                        Text(
                                                            text = "${fmtCarbs(draft.totalCarbs)} g KH · ${draft.items.size} ${if (draft.items.size == 1) "Zutat" else "Zutaten"}",
                                                            color = ACCENT_COLOR,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            maxLines = 1
                                                        )
                                                    }

                                                    // Immer sofort erreichbar ohne Scrollen (ideal zum schrittweisen Nachziehen)
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(40.dp)
                                                                .background(PRIMARY_BG, RoundedCornerShape(20.dp))
                                                                .border(1.dp, Color(0xFF64B5F6), RoundedCornerShape(20.dp))
                                                                .clickable { startVoiceCapture("APPEND", "Zutat oder Menge") },
                                                            contentAlignment = Alignment.Center
                                                        ) { Text("+ Sprechen", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(40.dp)
                                                                .background(SURFACE_COLOR, RoundedCornerShape(20.dp))
                                                                .border(1.dp, SURFACE_BORDER, RoundedCornerShape(20.dp))
                                                                .clickable {
                                                                    addIngredientTab = "FOOD"
                                                                    addIngredientOrigin = EntryStep.DRAFT
                                                                    step = EntryStep.ADD_INGREDIENT
                                                                },
                                                            contentAlignment = Alignment.Center
                                                        ) { Text("+ Zutat", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                                                    }

                                                    if (draft.items.isEmpty()) {
                                                        Text(
                                                            "Zutaten Stück für Stück einsprechen oder über + Zutat hinzufügen.",
                                                            color = Color(0xFF9AA7B2),
                                                            fontSize = 11.sp,
                                                            textAlign = TextAlign.Center
                                                        )
                                                    } else {
                                                        draft.items.forEach { item ->
                                                            val check = if (item.source != "FAVORITE_DEFAULT") "✓ " else ""
                                                            val stateTag = if (item.altCarbsPer100g > 0.0) {
                                                                if (item.cooked) " · gekocht" else " · roh"
                                                            } else ""
                                                            Chip(
                                                                onClick = {
                                                                    editingDraftItem = item
                                                                    editGrams = item.grams.coerceAtLeast(5.0)
                                                                    editCooked = item.cooked
                                                                    editCarbsPer100g = item.carbsPer100g
                                                                    editAltCarbsPer100g = item.altCarbsPer100g
                                                                    step = EntryStep.ITEM_EDIT
                                                                },
                                                                label = {
                                                                    Text(
                                                                        "$check${item.name}",
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis
                                                                    )
                                                                },
                                                                secondaryLabel = {
                                                                    Text(
                                                                        "${fmtCarbs(item.grams)} g · ${fmtCarbs(item.carbsPer100g)} g/100g$stateTag",
                                                                        color = Color(0xFFCCE4FF),
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis
                                                                    )
                                                                },
                                                                colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                                modifier = Modifier.fillMaxWidth()
                                                            )
                                                        }

                                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .height(34.dp)
                                                                    .background(Color(0xFF1A222C), RoundedCornerShape(17.dp))
                                                                    .border(1.dp, SURFACE_BORDER, RoundedCornerShape(17.dp))
                                                                    .clickable { openPotFinish(draft) },
                                                                contentAlignment = Alignment.Center
                                                            ) { Text("Topf teilen", color = Color.White, fontSize = 11.sp, maxLines = 1) }
                                                            Box(
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .height(34.dp)
                                                                    .background(if (draft.saveAsFavorite) PRIMARY_BG else Color(0xFF1A222C), RoundedCornerShape(17.dp))
                                                                    .border(1.dp, if (draft.saveAsFavorite) ACCENT_COLOR else SURFACE_BORDER, RoundedCornerShape(17.dp))
                                                                    .clickable {
                                                                        updateDraft(draft.copy(saveAsFavorite = !draft.saveAsFavorite))
                                                                    },
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                Text(
                                                                    if (draft.saveAsFavorite) "★ Als Gericht" else "☆ Als Gericht",
                                                                    color = Color.White,
                                                                    fontSize = 11.sp,
                                                                    maxLines = 1
                                                                )
                                                            }
                                                        }

                                                        Chip(
                                                            onClick = { proceedFromDraftToConfirm(draft) },
                                                            label = { Text("Weiter → Bolus", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                            colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }

                                                    Chip(
                                                        onClick = {
                                                            staleDraftPrompt = null
                                                            activeDraft = null
                                                            WatchEntryStore.clearLocalDraft(this@WatchEntryActivity, syncToPhone = true)
                                                            step = EntryStep.MENU
                                                        },
                                                        label = { Text("Verwerfen", fontWeight = FontWeight.SemiBold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(
                                                            backgroundColor = Color(0xFF5A1D1D),
                                                            contentColor = Color.White
                                                        ),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }

                                            EntryStep.ADD_INGREDIENT -> {
                                                Text(
                                                    if (addIngredientOrigin == EntryStep.MENU) "Suchen" else "+ Zutat",
                                                    color = ACCENT_COLOR,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                val tabList = buildList {
                                                    add("FOOD" to "Essen")
                                                    add("FAV" to "Favorit")
                                                    if (openPotsList.isNotEmpty()) add("POT" to "Reste")
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    tabList.forEach { (k, lbl) ->
                                                        val active = addIngredientTab == k
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(32.dp)
                                                                .background(if (active) PRIMARY_BG else SURFACE_COLOR, RoundedCornerShape(16.dp))
                                                                .border(1.dp, if (active) ACCENT_COLOR else SURFACE_BORDER, RoundedCornerShape(16.dp))
                                                                .clickable { addIngredientTab = k },
                                                            contentAlignment = Alignment.Center
                                                        ) { Text(lbl, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                                                    }
                                                }

                                                when (addIngredientTab) {
                                                    "FAV" -> {
                                                        if (favoritesList.isEmpty()) {
                                                            Text("Keine Favoriten.", color = Color(0xFF9AA7B2), fontSize = 11.sp)
                                                        } else {
                                                            favoritesList.forEach { fav ->
                                                                Chip(
                                                                    onClick = {
                                                                        appendCatalogItemToDraft(fav)
                                                                        step = EntryStep.DRAFT
                                                                    },
                                                                    label = { Text(fav.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                                    secondaryLabel = { Text("${fmtCarbs(fav.carbs)} g KH", maxLines = 1) },
                                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                                    modifier = Modifier.fillMaxWidth()
                                                                )
                                                            }
                                                        }
                                                    }
                                                    "POT" -> {
                                                        if (openPotsList.isEmpty()) {
                                                            Text("Keine Reste.", color = Color(0xFF9AA7B2), fontSize = 11.sp)
                                                        } else {
                                                            openPotsList.forEach { pot ->
                                                                Chip(
                                                                    onClick = { openPotScoopFromOpenPot(pot, EntryStep.ADD_INGREDIENT) },
                                                                    label = { Text(pot.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                                    secondaryLabel = {
                                                                        Text("Rest ~${fmtCarbs(pot.remainingGrams)} g · ${fmtCarbs(pot.carbsPer100g)} g/100g", maxLines = 1)
                                                                    },
                                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = POT_BG),
                                                                    modifier = Modifier.fillMaxWidth()
                                                                )
                                                            }
                                                        }
                                                    }
                                                    else -> {
                                                        Chip(
                                                            onClick = {
                                                                val custom = WatchDraftItem(
                                                                    id = "kh_${UUID.randomUUID().toString().take(6)}",
                                                                    name = "Kohlenhydrate (direkt)",
                                                                    grams = 20.0,
                                                                    carbsPer100g = 100.0,
                                                                    source = "WEIGHED"
                                                                )
                                                                val cur = ensureDraft("PLATE")
                                                                updateDraft(cur.copy(items = cur.items + custom))
                                                                editingDraftItem = custom
                                                                editGrams = 20.0
                                                                editCooked = false
                                                                editCarbsPer100g = 100.0
                                                                editAltCarbsPer100g = 0.0
                                                                step = EntryStep.ITEM_EDIT
                                                            },
                                                            label = { Text("nur Kohlenhydrate", maxLines = 1) },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                        if (quickFoodsList.isEmpty()) {
                                                            Text("Noch keine Lebensmittel synchronisiert.", color = Color(0xFF9AA7B2), fontSize = 11.sp, textAlign = TextAlign.Center)
                                                        } else {
                                                            quickFoodsList.forEach { food ->
                                                                val useCooked = food.cookedCarbsPer100g > 0.0 && food.defaultCooked
                                                                val startC100 = if (useCooked) food.cookedCarbsPer100g else food.carbsPer100g
                                                                val altC100 = if (food.cookedCarbsPer100g > 0.0) {
                                                                    if (useCooked) food.carbsPer100g else food.cookedCarbsPer100g
                                                                } else 0.0
                                                                Chip(
                                                                    onClick = {
                                                                        val startG = if (food.portionGrams > 0.0) food.portionGrams else 100.0
                                                                        val newItem = WatchDraftItem(
                                                                            id = "qf_${UUID.randomUUID().toString().take(6)}",
                                                                            name = food.name,
                                                                            grams = startG,
                                                                            carbsPer100g = startC100,
                                                                            foodId = food.id,
                                                                            source = "WEIGHED",
                                                                            cooked = useCooked,
                                                                            altCarbsPer100g = altC100
                                                                        )
                                                                        val cur = ensureDraft("PLATE")
                                                                        updateDraft(cur.copy(items = cur.items + newItem))
                                                                        editingDraftItem = newItem
                                                                        editGrams = startG
                                                                        editCooked = useCooked
                                                                        editCarbsPer100g = startC100
                                                                        editAltCarbsPer100g = altC100
                                                                        step = EntryStep.ITEM_EDIT
                                                                    },
                                                                    label = { Text(food.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                                    secondaryLabel = { Text("${fmtCarbs(startC100)} g KH/100g", maxLines = 1) },
                                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                                    modifier = Modifier.fillMaxWidth()
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                OutlinedChip(
                                                    onClick = { step = addIngredientOrigin },
                                                    label = { Text("← Zurück", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.ITEM_EDIT -> {
                                                val item = editingDraftItem
                                                if (item == null) {
                                                    step = EntryStep.DRAFT
                                                } else {
                                                    val activeC100 = editCarbsPer100g.takeIf { it > 0.0 || editAltCarbsPer100g > 0.0 } ?: item.carbsPer100g
                                                    val liveCarbs = ((editGrams * activeC100 / 100.0) * 10.0).roundToInt() / 10.0
                                                    Text(
                                                        text = item.name,
                                                        color = Color.White,
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        textAlign = TextAlign.Center,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "${fmtCarbs(liveCarbs)} g KH · ${fmtCarbs(activeC100)} g KH/100g",
                                                        color = ACCENT_COLOR,
                                                        fontSize = 12.sp
                                                    )

                                                    if (editAltCarbsPer100g > 0.0) {
                                                        Chip(
                                                            onClick = {
                                                                val prevC = activeC100
                                                                editCarbsPer100g = editAltCarbsPer100g
                                                                editAltCarbsPer100g = prevC
                                                                editCooked = !editCooked
                                                            },
                                                            label = {
                                                                Text(
                                                                    if (editCooked) "Zustand: Gekocht" else "Zustand: Roh",
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    maxLines = 1
                                                                )
                                                            },
                                                            secondaryLabel = {
                                                                Text(
                                                                    if (editCooked) "Tippen → Roh (${fmtCarbs(editAltCarbsPer100g)} g/100g)"
                                                                    else "Tippen → Gekocht (${fmtCarbs(editAltCarbsPer100g)} g/100g)",
                                                                    maxLines = 1
                                                                )
                                                            },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }

                                                    Column(
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(SURFACE_COLOR, RoundedCornerShape(22.dp))
                                                            .border(BorderStroke(1.dp, SURFACE_BORDER), RoundedCornerShape(22.dp))
                                                            .padding(horizontal = 8.dp, vertical = 8.dp)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.SpaceBetween
                                                        ) {
                                                            Button(
                                                                onClick = { editGrams = (editGrams - 5.0).coerceAtLeast(5.0) },
                                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                modifier = Modifier.size(44.dp)
                                                            ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                Text(
                                                                    text = "${fmtCarbs(editGrams)} g",
                                                                    color = Color.White,
                                                                    fontSize = 22.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                )
                                                                Text("Krone", color = Color(0xFF9AA7B2), fontSize = 10.sp)
                                                            }
                                                            Button(
                                                                onClick = { editGrams = (editGrams + 5.0).coerceAtMost(1500.0) },
                                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                modifier = Modifier.size(44.dp)
                                                            ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                        }
                                                    }

                                                    Chip(
                                                        onClick = {
                                                            val cur = ensureDraft("PLATE")
                                                            val nextItems = cur.items.map {
                                                                if (it.id == item.id) {
                                                                    it.copy(
                                                                        grams = ((editGrams * 10.0).roundToInt() / 10.0),
                                                                        carbsPer100g = activeC100,
                                                                        cooked = editCooked,
                                                                        altCarbsPer100g = editAltCarbsPer100g,
                                                                        source = "WEIGHED"
                                                                    )
                                                                } else it
                                                            }
                                                            updateDraft(cur.copy(items = nextItems))
                                                            editingDraftItem = null
                                                            step = EntryStep.DRAFT
                                                        },
                                                        label = { Text("✓ ${fmtCarbs(editGrams)} g übernehmen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    Chip(
                                                        onClick = {
                                                            val cur = activeDraft
                                                            if (cur != null) {
                                                                updateDraft(cur.copy(items = cur.items.filterNot { it.id == item.id }))
                                                            }
                                                            editingDraftItem = null
                                                            step = EntryStep.DRAFT
                                                        },
                                                        label = { Text("Entfernen", maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF6B1B1B), contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    OutlinedChip(
                                                        onClick = {
                                                            editingDraftItem = null
                                                            step = EntryStep.DRAFT
                                                        },
                                                        label = { Text("← Zurück", maxLines = 1) },
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }

                                            EntryStep.POT_FINISH -> {
                                                val draft = activeDraft
                                                if (draft == null || draft.items.isEmpty()) {
                                                    step = EntryStep.MENU
                                                } else {
                                                    Text("Topf teilen", color = POT_BORDER, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                    Text(
                                                        "${draft.title.ifBlank { "Mahlzeit" }} · ${fmtCarbs(draft.totalCarbs)} g KH gesamt",
                                                        color = Color.White,
                                                        fontSize = 11.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        "Endgewicht wiegen (Roh→Gekocht automatisch) oder Anteil wählen.",
                                                        color = Color(0xFF9AA7B2),
                                                        fontSize = 10.sp,
                                                        textAlign = TextAlign.Center
                                                    )

                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        listOf("WEIGH" to "Wiegen", "SHARE" to "Anteil").forEach { (k, lbl) ->
                                                            val active = potFinishMode == k
                                                            Box(
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .height(34.dp)
                                                                    .background(if (active) POT_BG else SURFACE_COLOR, RoundedCornerShape(17.dp))
                                                                    .border(1.dp, if (active) POT_BORDER else SURFACE_BORDER, RoundedCornerShape(17.dp))
                                                                    .clickable { potFinishMode = k },
                                                                contentAlignment = Alignment.Center
                                                            ) { Text(lbl, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                                        }
                                                    }

                                                    if (potFinishMode == "WEIGH") {
                                                        val net = (potBruttoGrams - selectedTareGrams).coerceAtLeast(10.0)
                                                        val c100 = (draft.totalCarbs / net) * 100.0
                                                        Column(
                                                            horizontalAlignment = Alignment.CenterHorizontally,
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .background(SURFACE_COLOR, RoundedCornerShape(20.dp))
                                                                .border(1.dp, SURFACE_BORDER, RoundedCornerShape(20.dp))
                                                                .padding(horizontal = 8.dp, vertical = 8.dp)
                                                        ) {
                                                            Text("Brutto (mit Topf)", color = Color(0xFF9AA7B2), fontSize = 10.sp)
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.SpaceBetween
                                                            ) {
                                                                Button(
                                                                    onClick = { potBruttoGrams = (potBruttoGrams - 50.0).coerceAtLeast(selectedTareGrams + 50.0) },
                                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                    modifier = Modifier.size(40.dp)
                                                                ) { Text("−", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                    Text("${fmtCarbs(potBruttoGrams)} g", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                                                    Text("Krone ±50 g", color = Color(0xFF9AA7B2), fontSize = 10.sp)
                                                                }
                                                                Button(
                                                                    onClick = { potBruttoGrams = (potBruttoGrams + 50.0).coerceAtMost(10_000.0) },
                                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                    modifier = Modifier.size(40.dp)
                                                                ) { Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                            }
                                                        }

                                                        Text(
                                                            "Tara: $selectedTareLabel → Netto ${fmtCarbs(net)} g (${fmtCarbs(c100)} g KH/100g)",
                                                            color = POT_BORDER,
                                                            fontSize = 11.sp,
                                                            textAlign = TextAlign.Center
                                                        )

                                                        // Tara-Auswahl (Netto 0g + gespeicherte Töpfe + +-50g)
                                                        Chip(
                                                            onClick = {
                                                                selectedTareGrams = 0.0
                                                                selectedTareLabel = "Netto (0 g)"
                                                            },
                                                            label = { Text("Ohne Topf (Netto 0 g)", maxLines = 1) },
                                                            colors = ChipDefaults.secondaryChipColors(
                                                                backgroundColor = if (selectedTareGrams == 0.0) PRIMARY_BG else SURFACE_COLOR
                                                            ),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                        vesselsList.forEach { v ->
                                                            val sel = abs(selectedTareGrams - v.tareGrams) < 1.0
                                                            Chip(
                                                                onClick = {
                                                                    selectedTareGrams = v.tareGrams
                                                                    selectedTareLabel = "${v.name} (${fmtCarbs(v.tareGrams)} g)"
                                                                    if (potBruttoGrams <= v.tareGrams + 50.0) potBruttoGrams = v.tareGrams + 500.0
                                                                },
                                                                label = { Text("${v.name} · ${fmtCarbs(v.tareGrams)} g", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                                colors = ChipDefaults.secondaryChipColors(
                                                                    backgroundColor = if (sel) PRIMARY_BG else SURFACE_COLOR
                                                                ),
                                                                modifier = Modifier.fillMaxWidth()
                                                            )
                                                        }
                                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            Button(
                                                                onClick = {
                                                                    selectedTareGrams = (selectedTareGrams - 50.0).coerceAtLeast(0.0)
                                                                    selectedTareLabel = "${fmtCarbs(selectedTareGrams)} g"
                                                                },
                                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = SURFACE_COLOR),
                                                                modifier = Modifier.weight(1f).height(34.dp)
                                                            ) { Text("Tara −50", fontSize = 11.sp) }
                                                            Button(
                                                                onClick = {
                                                                    selectedTareGrams = (selectedTareGrams + 50.0).coerceAtMost(5000.0)
                                                                    selectedTareLabel = "${fmtCarbs(selectedTareGrams)} g"
                                                                    if (potBruttoGrams <= selectedTareGrams + 50.0) potBruttoGrams = selectedTareGrams + 500.0
                                                                },
                                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = SURFACE_COLOR),
                                                                modifier = Modifier.weight(1f).height(34.dp)
                                                            ) { Text("Tara +50", fontSize = 11.sp) }
                                                        }
                                                        if (selectedTareGrams > 0.0 && vesselsList.none { abs(it.tareGrams - selectedTareGrams) < 1.0 }) {
                                                            Chip(
                                                                onClick = { saveTareToggle = !saveTareToggle },
                                                                label = {
                                                                    Text(
                                                                        if (saveTareToggle) "✓ Topf-Tara merken" else "Topf-Tara für nächstes Mal merken",
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis
                                                                    )
                                                                },
                                                                colors = ChipDefaults.secondaryChipColors(
                                                                    backgroundColor = if (saveTareToggle) PRIMARY_BG else Color(0xFF1A222C)
                                                                ),
                                                                modifier = Modifier.fillMaxWidth()
                                                            )
                                                        }

                                                        Chip(
                                                            onClick = { savePotRecipeToggle = !savePotRecipeToggle },
                                                            label = {
                                                                Text(
                                                                    if (savePotRecipeToggle) "★ Als Topf-Rezept speichern" else "☆ Optional als Rezept merken",
                                                                    maxLines = 1
                                                                )
                                                            },
                                                            colors = ChipDefaults.secondaryChipColors(
                                                                backgroundColor = if (savePotRecipeToggle) PRIMARY_BG else Color(0xFF1A222C)
                                                            ),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )

                                                        Chip(
                                                            onClick = {
                                                                val potTitle = draft.title.ifBlank {
                                                                    draft.items.firstOrNull()?.name ?: "Topf"
                                                                }
                                                                val vesselName = if (saveTareToggle && selectedTareGrams > 0.0) {
                                                                    "Topf ${fmtCarbs(selectedTareGrams)}g"
                                                                } else ""
                                                                if (vesselName.isNotBlank()) {
                                                                    WatchEntryStore.saveVesselLocally(this@WatchEntryActivity, vesselName, selectedTareGrams)
                                                                    vesselsList = WatchEntryStore.loadVessels(this@WatchEntryActivity)
                                                                }
                                                                WatchEntryStore.recordLocalOpenPot(
                                                                    this@WatchEntryActivity,
                                                                    name = potTitle,
                                                                    carbsPer100g = c100,
                                                                    netGrams = net,
                                                                    scoopedGrams = 0.0,
                                                                    templateId = draft.templateId
                                                                )
                                                                openPotsList = WatchEntryStore.loadOpenPots(this@WatchEntryActivity)
                                                                WatchEntryStore.sendPotFinish(
                                                                    context = this@WatchEntryActivity,
                                                                    potName = potTitle,
                                                                    totalCarbs = draft.totalCarbs,
                                                                    netGrams = net,
                                                                    tareGrams = selectedTareGrams,
                                                                    saveVesselName = vesselName,
                                                                    scoopGrams = 0.0,
                                                                    saveAsRecipe = savePotRecipeToggle,
                                                                    templateId = draft.templateId,
                                                                    items = draft.items,
                                                                    clearDraft = false
                                                                )
                                                                scoopTarget = ScoopTarget(
                                                                    potId = openPotsList.firstOrNull()?.id.orEmpty(),
                                                                    potName = potTitle,
                                                                    carbsPer100g = c100,
                                                                    netGrams = net,
                                                                    remainingGrams = net,
                                                                    templateId = draft.templateId,
                                                                    originStep = EntryStep.POT_FINISH
                                                                )
                                                                scoopGrams = (net / 3.0).coerceIn(50.0, 500.0).let { ((it / 10.0).roundToInt() * 10.0) }
                                                                step = EntryStep.POT_SCOOP
                                                            },
                                                            label = { Text("Weiter → Schöpfen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                            colors = ChipDefaults.chipColors(backgroundColor = POT_BG, contentColor = Color.White),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    } else {
                                                        // Anteil ohne Waage
                                                        Text("Welchen Anteil vom Topf schöpfst du?", color = Color(0xFF9AA7B2), fontSize = 11.sp, textAlign = TextAlign.Center)
                                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            listOf(2 to "1/2", 3 to "1/3", 4 to "1/4", 5 to "1/5").forEach { (div, lbl) ->
                                                                val partC = ((draft.totalCarbs / div) * 10.0).roundToInt() / 10.0
                                                                Box(
                                                                    modifier = Modifier
                                                                        .weight(1f)
                                                                        .height(50.dp)
                                                                        .background(SURFACE_COLOR, RoundedCornerShape(16.dp))
                                                                        .border(1.dp, SURFACE_BORDER, RoundedCornerShape(16.dp))
                                                                        .clickable {
                                                                            val potTitle = draft.title.ifBlank { "Topf ($lbl)" }
                                                                            val rawW = draft.items.sumOf { it.grams }.coerceAtLeast(100.0)
                                                                            val shareG = ((rawW / div) * 10.0).roundToInt() / 10.0
                                                                            val shareC100 = (partC / shareG) * 100.0
                                                                            val portionItem = WatchDraftItem(
                                                                                id = "pot_${UUID.randomUUID().toString().take(6)}",
                                                                                name = "$potTitle ($lbl)",
                                                                                grams = shareG,
                                                                                carbsPer100g = shareC100,
                                                                                foodId = "~pot",
                                                                                source = "WEIGHED"
                                                                            )
                                                                            proceedSingleItemToConfirm(
                                                                                title = portionItem.name,
                                                                                item = portionItem,
                                                                                origin = EntryStep.POT_FINISH,
                                                                                tplId = draft.templateId
                                                                            )
                                                                        },
                                                                    contentAlignment = Alignment.Center
                                                                ) {
                                                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                        Text(lbl, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                                                        Text("${fmtCarbs(partC)}g", color = POT_BORDER, fontSize = 10.sp)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                    OutlinedChip(
                                                        onClick = { step = EntryStep.DRAFT },
                                                        label = { Text("← Zurück", maxLines = 1) },
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }

                                            EntryStep.POT_SCOOP -> {
                                                val st = scoopTarget
                                                if (st == null) {
                                                    step = EntryStep.MENU
                                                } else {
                                                    val scoopCarbs = ((scoopGrams * st.carbsPer100g / 100.0) * 10.0).roundToInt() / 10.0
                                                    Text(st.potName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(
                                                        "${fmtCarbs(scoopCarbs)} g KH · ${fmtCarbs(st.carbsPer100g)} g/100g",
                                                        color = POT_BORDER,
                                                        fontSize = 12.sp
                                                    )

                                                    Column(
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(SURFACE_COLOR, RoundedCornerShape(22.dp))
                                                            .border(1.dp, SURFACE_BORDER, RoundedCornerShape(22.dp))
                                                            .padding(horizontal = 8.dp, vertical = 8.dp)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.SpaceBetween
                                                        ) {
                                                            Button(
                                                                onClick = { scoopGrams = (scoopGrams - 10.0).coerceAtLeast(10.0) },
                                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                modifier = Modifier.size(44.dp)
                                                            ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                Text("${fmtCarbs(scoopGrams)} g", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                                                Text("geschöpft · Krone", color = Color(0xFF9AA7B2), fontSize = 10.sp)
                                                            }
                                                            Button(
                                                                onClick = { scoopGrams = (scoopGrams + 10.0).coerceAtMost(st.remainingGrams.coerceAtLeast(500.0)) },
                                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                modifier = Modifier.size(44.dp)
                                                            ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                        }
                                                    }

                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                        listOf(150, 250, 350, 450).forEach { g ->
                                                            val sel = scoopGrams.roundToInt() == g
                                                            Button(
                                                                onClick = { scoopGrams = g.toDouble() },
                                                                colors = ButtonDefaults.buttonColors(
                                                                    backgroundColor = if (sel) POT_BG else SURFACE_COLOR,
                                                                    contentColor = Color.White
                                                                ),
                                                                modifier = Modifier.weight(1f).height(36.dp)
                                                            ) { Text("$g", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                                        }
                                                    }

                                                    val portionItem = WatchDraftItem(
                                                        id = "scoop_${UUID.randomUUID().toString().take(6)}",
                                                        name = st.potName,
                                                        grams = scoopGrams,
                                                        carbsPer100g = st.carbsPer100g,
                                                        foodId = st.templateId.takeIf { it.isNotBlank() }?.let { "~pot:$it" } ?: "~pot",
                                                        source = "WEIGHED"
                                                    )

                                                    Chip(
                                                        onClick = {
                                                            activePotIdForEntry = st.potId
                                                            activePotScoopGrams = scoopGrams
                                                            proceedSingleItemToConfirm(
                                                                title = st.potName,
                                                                item = portionItem,
                                                                origin = EntryStep.POT_SCOOP,
                                                                tplId = st.templateId
                                                            )
                                                        },
                                                        label = { Text("Weiter → Bolus (${fmtCarbs(scoopCarbs)} g)", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    Chip(
                                                        onClick = {
                                                            if (st.potId.isNotBlank()) {
                                                                WatchEntryStore.consumeLocalOpenPot(this@WatchEntryActivity, st.potId, scoopGrams)
                                                                openPotsList = WatchEntryStore.loadOpenPots(this@WatchEntryActivity)
                                                            }
                                                            val cur = activeDraft?.takeIf { it.items.isNotEmpty() && it.mode != "POT" }
                                                            val nextDraft = if (cur != null) {
                                                                cur.copy(
                                                                    rev = cur.rev + 1,
                                                                    updatedAt = System.currentTimeMillis(),
                                                                    items = cur.items + portionItem
                                                                )
                                                            } else {
                                                                WatchDraftState(
                                                                    draftId = UUID.randomUUID().toString().take(8),
                                                                    rev = 1,
                                                                    updatedAt = System.currentTimeMillis(),
                                                                    mode = "PLATE",
                                                                    title = st.potName,
                                                                    templateId = st.templateId,
                                                                    items = listOf(portionItem)
                                                                )
                                                            }
                                                            activeDraft = nextDraft
                                                            WatchEntryStore.saveLocalDraft(this@WatchEntryActivity, nextDraft, syncToPhone = true)
                                                            step = EntryStep.DRAFT
                                                        },
                                                        label = { Text("+ Zur Mahlzeit", maxLines = 1) },
                                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    OutlinedChip(
                                                        onClick = { step = st.originStep },
                                                        label = { Text("← Zurück", maxLines = 1) },
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }

                                            EntryStep.OPEN_POTS -> {
                                                Text("Reste schöpfen", color = POT_BORDER, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                Text("Gekochte Töpfe (48 h)", color = Color(0xFF9AA7B2), fontSize = 11.sp)
                                                if (openPotsList.isEmpty()) {
                                                    Text("Keine Reste gespeichert.", color = Color(0xFF9AA7B2), fontSize = 12.sp)
                                                } else {
                                                    openPotsList.forEach { pot ->
                                                        Chip(
                                                            onClick = { openPotScoopFromOpenPot(pot, EntryStep.OPEN_POTS) },
                                                            label = { Text(pot.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            secondaryLabel = {
                                                                Text(
                                                                    "Rest ${fmtCarbs(pot.remainingGrams)} g · ${fmtCarbs(pot.carbsPer100g)} g/100g",
                                                                    color = Color(0xFFCCE4FF),
                                                                    maxLines = 1
                                                                )
                                                            },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = POT_BG),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                }
                                                OutlinedChip(
                                                    onClick = { step = EntryStep.MENU },
                                                    label = { Text("← Menü", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.FAVORITES -> {
                                                Text("Favoriten", color = ACCENT_COLOR, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                Text("Nach Häufigkeit sortiert", color = Color(0xFF8C97A3), fontSize = 11.sp)
                                                if (favoritesList.isEmpty()) {
                                                    Text(
                                                        "Noch keine Favoriten synchronisiert.",
                                                        color = Color(0xFF9AA7B2),
                                                        fontSize = 12.sp,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    Chip(
                                                        onClick = { openQuickCarbs(30.0) },
                                                        label = { Text("Schnell-KH eingeben", maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                } else {
                                                    favoritesList.forEach { item ->
                                                        val extra = buildList {
                                                            add("${fmtCarbs(item.carbs)} g KH")
                                                            if (item.items.size >= 2) add("${item.items.size} Zutaten")
                                                            else if (item.uses > 0) add("${item.uses}×")
                                                        }.joinToString(" · ")
                                                        Chip(
                                                            onClick = { selectCatalogItem(item, EntryStep.FAVORITES) },
                                                            label = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            secondaryLabel = { Text(extra, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                }
                                                OutlinedChip(
                                                    onClick = { step = EntryStep.MENU },
                                                    label = { Text("← Menü", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.RECENTS -> {
                                                Text("Zuletzt", color = ACCENT_COLOR, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                Text("Letzte Mahlzeiten", color = Color(0xFF8C97A3), fontSize = 11.sp)
                                                if (recentsList.isEmpty()) {
                                                    Text(
                                                        "Noch keine letzten Mahlzeiten synchronisiert.",
                                                        color = Color(0xFF9AA7B2),
                                                        fontSize = 12.sp,
                                                        textAlign = TextAlign.Center
                                                    )
                                                } else {
                                                    recentsList.forEach { item ->
                                                        val whenTxt = formatRecentTime(item.lastUsed)
                                                        val extra = buildList {
                                                            add("${fmtCarbs(item.carbs)} g KH")
                                                            if (whenTxt.isNotBlank()) add(whenTxt)
                                                        }.joinToString(" · ")
                                                        Chip(
                                                            onClick = { selectCatalogItem(item, EntryStep.RECENTS) },
                                                            label = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            secondaryLabel = { Text(extra, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                }
                                                OutlinedChip(
                                                    onClick = { step = EntryStep.MENU },
                                                    label = { Text("← Menü", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.MANAGE_SLOTS -> {
                                                Text(
                                                    "Kachel-Slots (${pinnedSlots.size}/${WatchEntryStore.MAX_PINNED_SLOTS})",
                                                    color = ACCENT_COLOR,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                if (pinnedSlots.isNotEmpty()) {
                                                    pinnedSlots.forEach { slot ->
                                                        Chip(
                                                            onClick = {
                                                                WatchEntryStore.removePinnedSlot(this@WatchEntryActivity, slot.id)
                                                                pinnedSlots = WatchEntryStore.loadPinnedSlots(this@WatchEntryActivity)
                                                            },
                                                            label = { Text(slot.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            secondaryLabel = { Text("${fmtCarbs(slot.carbs)} g · Tippen = entfernen", maxLines = 1) },
                                                            colors = ChipDefaults.chipColors(
                                                                backgroundColor = PRIMARY_BG,
                                                                contentColor = Color.White,
                                                                secondaryContentColor = Color(0xFFBBDEFB)
                                                            ),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                } else {
                                                    Text("Noch kein Slot auf der Kachel.", color = Color(0xFF9AA7B2), fontSize = 11.sp)
                                                }

                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    listOf("FAV" to "Favoriten", "REC" to "Zuletzt").forEach { (key, lbl) ->
                                                        val active = slotTab == key
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(34.dp)
                                                                .background(if (active) PRIMARY_BG else SURFACE_COLOR, RoundedCornerShape(17.dp))
                                                                .border(1.dp, if (active) ACCENT_COLOR else SURFACE_BORDER, RoundedCornerShape(17.dp))
                                                                .clickable { slotTab = key },
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Text(lbl, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                        }
                                                    }
                                                }

                                                if (pinnedSlots.size >= WatchEntryStore.MAX_PINNED_SLOTS) {
                                                    Text(
                                                        "Maximal 3 Slots belegt – oben antippen zum Freigeben.",
                                                        color = Color(0xFF9AA7B2),
                                                        fontSize = 11.sp,
                                                        textAlign = TextAlign.Center
                                                    )
                                                } else {
                                                    val pinnedIds = pinnedSlots.map { it.id }.toSet()
                                                    val pool = (if (slotTab == "REC") recentsList else favoritesList).filter { it.id !in pinnedIds }
                                                    pool.forEach { item ->
                                                        Chip(
                                                            onClick = {
                                                                WatchEntryStore.addPinnedSlot(this@WatchEntryActivity, item)
                                                                pinnedSlots = WatchEntryStore.loadPinnedSlots(this@WatchEntryActivity)
                                                            },
                                                            label = { Text("+ ${item.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            secondaryLabel = { Text("${fmtCarbs(item.carbs)} g KH", maxLines = 1) },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                }

                                                OutlinedChip(
                                                    onClick = { if (launchedForSlots) finish() else step = EntryStep.MENU },
                                                    label = { Text(if (launchedForSlots) "Fertig" else "← Zurück", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.CARBS -> {
                                                Text("Schnell-KH", color = ACCENT_COLOR, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(SURFACE_COLOR, RoundedCornerShape(22.dp))
                                                        .border(BorderStroke(1.dp, SURFACE_BORDER), RoundedCornerShape(22.dp))
                                                        .padding(horizontal = 8.dp, vertical = 8.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Button(
                                                            onClick = { selectedCarbs = (selectedCarbs - 5.0).coerceAtLeast(5.0) },
                                                            colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                            modifier = Modifier.size(44.dp)
                                                        ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text("${fmtCarbs(selectedCarbs)} g", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                                            Text("Krone drehen", color = Color(0xFF9AA7B2), fontSize = 10.sp)
                                                        }
                                                        Button(
                                                            onClick = { selectedCarbs = (selectedCarbs + 5.0).coerceAtMost(200.0) },
                                                            colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                            modifier = Modifier.size(44.dp)
                                                        ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                    }
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    listOf(15, 30, 45, 60).forEach { g ->
                                                        val sel = selectedCarbs.roundToInt() == g
                                                        Button(
                                                            onClick = { selectedCarbs = g.toDouble() },
                                                            colors = ButtonDefaults.buttonColors(
                                                                backgroundColor = if (sel) PRIMARY_BG else SURFACE_COLOR,
                                                                contentColor = Color.White
                                                            ),
                                                            modifier = Modifier.weight(1f).height(36.dp)
                                                        ) { Text("$g", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                                                    }
                                                }
                                                Chip(
                                                    onClick = {
                                                        confirmItems = emptyList()
                                                        confirmSaveAsFavorite = false
                                                        activePotIdForEntry = ""
                                                        activePotScoopGrams = 0.0
                                                        mealTitle = "Schnell-KH"
                                                        templateId = ""
                                                        voiceText = ""
                                                        favoriteBaseCarbs = 0.0
                                                        unitsManuallyEdited = false
                                                        selectedUnits = 0.0
                                                        calculatedUnits = null
                                                        warningAcknowledged = false
                                                        optionsExpanded = false
                                                        returnStepBeforeConfirm = EntryStep.CARBS
                                                        step = EntryStep.CONFIRM
                                                    },
                                                    label = { Text("Weiter → Bolus", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                    colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                Chip(
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        confirmItems = emptyList()
                                                        mealTitle = "Schnell-KH"
                                                        selectedUnits = 0.0
                                                        saveEntryNow()
                                                    },
                                                    label = { Text("Nur ${fmtCarbs(selectedCarbs)} g speichern", maxLines = 1) },
                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                OutlinedChip(
                                                    onClick = { step = EntryStep.MENU },
                                                    label = { Text("← Menü", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.VOICE -> {
                                                Text("Sprache", color = ACCENT_COLOR, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                if (voiceLoading) {
                                                    Text("Analysiere „$voiceSpoken“…", color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
                                                    Text("Favoriten & Datenbank", color = Color(0xFF9AA7B2), fontSize = 11.sp, textAlign = TextAlign.Center)
                                                } else {
                                                    Text(
                                                        voiceError ?: "Zutat, Menge oder Favorit sprechen.",
                                                        color = if (voiceError != null) Color(0xFFFFCA28) else Color(0xFFCFD8DC),
                                                        fontSize = 12.sp,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    if (pendingVoiceOp != null) {
                                                        Chip(
                                                            onClick = { pendingVoiceOp?.let { dispatchVoiceWithRetry(it) } },
                                                            label = { Text("↻ Nochmal versuchen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                            colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                    Chip(
                                                        onClick = { startVoiceCapture("START", "Was isst du?") },
                                                        label = { Text("Neu sprechen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                                Chip(
                                                    onClick = { openQuickCarbs(30.0) },
                                                    label = { Text("Manuell (KH)", maxLines = 1) },
                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                OutlinedChip(
                                                    onClick = {
                                                        voiceLoading = false
                                                        pendingVoiceOp = null
                                                        step = if (activeDraft?.items?.isNotEmpty() == true) EntryStep.DRAFT else EntryStep.MENU
                                                    },
                                                    label = { Text("Abbrechen", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.VOICE_QUESTION -> {
                                                val vs = voiceSession
                                                val q = vs?.question
                                                if (vs == null || q == null) {
                                                    step = if (activeDraft?.items?.isNotEmpty() == true) EntryStep.DRAFT else EntryStep.VOICE
                                                } else {
                                                    val rem = if (q.remainingCount > 1) "Rückfrage (noch ${q.remainingCount})" else "Rückfrage"
                                                    Text(rem, color = ACCENT_COLOR, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                    Text(q.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                                                    if (q.subtitle.isNotBlank()) {
                                                        Text(q.subtitle, color = Color(0xFF9AA7B2), fontSize = 11.sp, textAlign = TextAlign.Center)
                                                    }

                                                    if (q.kind == "PICK_AMOUNT") {
                                                        Column(
                                                            horizontalAlignment = Alignment.CenterHorizontally,
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .background(SURFACE_COLOR, RoundedCornerShape(22.dp))
                                                                .border(1.dp, SURFACE_BORDER, RoundedCornerShape(22.dp))
                                                                .padding(horizontal = 8.dp, vertical = 8.dp)
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.SpaceBetween
                                                            ) {
                                                                Button(
                                                                    onClick = { editGrams = (editGrams - 5.0).coerceAtLeast(5.0) },
                                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                    modifier = Modifier.size(44.dp)
                                                                ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                                    Text("${fmtCarbs(editGrams)} g", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                                                    Text("Krone", color = Color(0xFF9AA7B2), fontSize = 10.sp)
                                                                }
                                                                Button(
                                                                    onClick = { editGrams = (editGrams + 5.0).coerceAtMost(1000.0) },
                                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                                    modifier = Modifier.size(44.dp)
                                                                ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                            }
                                                        }
                                                        Chip(
                                                            onClick = {
                                                                dispatchVoiceWithRetry {
                                                                    WatchEntryStore.sendVoiceAnswer(
                                                                        this@WatchEntryActivity, vs.sessionId, q.id, optionId = "custom", customGrams = editGrams
                                                                    )
                                                                }
                                                            },
                                                            label = { Text("✓ ${fmtCarbs(editGrams)} g übernehmen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                            colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    } else {
                                                        q.options.forEach { opt ->
                                                            Chip(
                                                                onClick = {
                                                                    dispatchVoiceWithRetry {
                                                                        WatchEntryStore.sendVoiceAnswer(this@WatchEntryActivity, vs.sessionId, q.id, opt.id)
                                                                    }
                                                                },
                                                                label = { Text(opt.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                                secondaryLabel = if (opt.detail.isNotBlank()) {
                                                                    { Text(opt.detail, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                                                } else null,
                                                                colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                                modifier = Modifier.fillMaxWidth()
                                                            )
                                                        }
                                                        Chip(
                                                            onClick = { startVoiceCapture("ANSWER", q.title) },
                                                            label = { Text("Per Sprache antworten", maxLines = 1) },
                                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                    OutlinedChip(
                                                        onClick = {
                                                            dispatchVoiceWithRetry {
                                                                WatchEntryStore.sendVoiceAnswer(this@WatchEntryActivity, vs.sessionId, q.id, optionId = "__skip__")
                                                            }
                                                        },
                                                        label = { Text("Überspringen", maxLines = 1) },
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }

                                            EntryStep.CONFIRM -> {
                                                val gs = GlucoseStore(this@WatchEntryActivity)
                                                val now = System.currentTimeMillis()
                                                val hasG = gs.has()
                                                val ageMin = if (hasG && gs.ts > 0L) ((now - gs.ts).coerceAtLeast(0L) / 60_000L).toInt() else -1
                                                val stale = !hasG || gs.isStale(now)
                                                val outRange = hasG && gs.value !in 40..400
                                                val low = hasG && gs.value <= gs.low + 15
                                                val trendEnum = runCatching { Trend.valueOf(gs.trend) }.getOrDefault(Trend.UNKNOWN)
                                                val falling = trendEnum == Trend.FALLING || trendEnum == Trend.FALLING_QUICK
                                                val warnParts = if (selectedUnits > 0.0) buildList {
                                                    if (!hasG) add("kein Messwert")
                                                    else {
                                                        if (stale) add("Messwert $ageMin min alt")
                                                        if (outRange) add("Wert unplausibel")
                                                        if (low) add("niedrig (${gs.display()} ${gs.unitLabel()})")
                                                        if (falling) add("fallender Trend")
                                                    }
                                                } else emptyList()
                                                val hasSafetyWarning = warnParts.isNotEmpty()
                                                val criticalWarning = selectedUnits > 0.0 && (!hasG || stale || outRange || low)

                                                val titleLine = when {
                                                    mealTitle.isNotBlank() -> mealTitle
                                                    selectedCarbs > 0.0 -> "Mahlzeit"
                                                    else -> "Bolus"
                                                }
                                                val iobVal = doseReply?.iob ?: meta.iob
                                                val subLine = buildList {
                                                    if (selectedCarbs > 0.0) add("${fmtCarbs(selectedCarbs)} g KH")
                                                    if (hasG) add("${gs.display()} ${arrow(gs.trend)}".trim()) else add("kein BZ")
                                                    if (iobVal >= 0.1) add("IOB ${fmtUnits(iobVal)}")
                                                }.joinToString(" · ")

                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(
                                                        text = titleLine,
                                                        color = Color.White,
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    Text(
                                                        text = subLine,
                                                        color = ACCENT_COLOR,
                                                        fontSize = 11.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        textAlign = TextAlign.Center
                                                    )
                                                }

                                                if (hasSafetyWarning) {
                                                    Text(
                                                        text = "⚠ ${warnParts.joinToString(" · ")}",
                                                        color = if (criticalWarning) Color(0xFFFF8A80) else Color(0xFFFFE082),
                                                        fontSize = 11.sp,
                                                        textAlign = TextAlign.Center,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(Color(0xFF2B1818), RoundedCornerShape(14.dp))
                                                            .border(1.dp, Color(0xFF6B2828), RoundedCornerShape(14.dp))
                                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                                    )
                                                }

                                                val dr = doseReply
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(SURFACE_COLOR, RoundedCornerShape(22.dp))
                                                        .border(BorderStroke(1.dp, SURFACE_BORDER), RoundedCornerShape(22.dp))
                                                        .padding(horizontal = 8.dp, vertical = 8.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Button(
                                                            onClick = {
                                                                selectedUnits = (((selectedUnits - penStep) / penStep).roundToInt() * penStep).coerceAtLeast(0.0)
                                                                unitsManuallyEdited = true
                                                                warningAcknowledged = false
                                                            },
                                                            colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                            modifier = Modifier.size(44.dp)
                                                        ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                        Column(
                                                            horizontalAlignment = Alignment.CenterHorizontally,
                                                            modifier = Modifier.clickable(
                                                                enabled = dr != null && dr.available && dr.rounded != null
                                                            ) {
                                                                dr?.rounded?.let { r ->
                                                                    selectedUnits = r
                                                                    unitsManuallyEdited = false
                                                                }
                                                            }
                                                        ) {
                                                            Text("${fmtUnits(selectedUnits)} IE", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                                            val hint = when {
                                                                doseLoading -> "Berechne…"
                                                                dr != null && dr.available && dr.rounded != null -> {
                                                                    if (unitsManuallyEdited && abs(selectedUnits - dr.rounded) > 0.05) {
                                                                        "Tippen = ${fmtUnits(dr.rounded)} IE"
                                                                    } else {
                                                                        "Vorschlag · Krone"
                                                                    }
                                                                }
                                                                else -> "Krone drehen"
                                                            }
                                                            Text(hint, color = ACCENT_COLOR, fontSize = 10.sp, maxLines = 1)
                                                        }
                                                        Button(
                                                            onClick = {
                                                                selectedUnits = (((selectedUnits + penStep) / penStep).roundToInt() * penStep).coerceAtMost(40.0)
                                                                unitsManuallyEdited = true
                                                                warningAcknowledged = false
                                                            },
                                                            colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF283342)),
                                                            modifier = Modifier.size(44.dp)
                                                        ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                    }
                                                }

                                                val canSave = selectedCarbs > 0.0 || selectedUnits > 0.0
                                                if (hasSafetyWarning && !warningAcknowledged) {
                                                    Chip(
                                                        onClick = { warningAcknowledged = true },
                                                        label = { Text("Warnung bestätigen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF8E2424), contentColor = Color.White),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                } else {
                                                    val primaryTxt = when {
                                                        selectedCarbs > 0.0 && selectedUnits > 0.0 -> "✓ Speichern (${fmtUnits(selectedUnits)} IE)"
                                                        selectedCarbs > 0.0 -> "✓ ${fmtCarbs(selectedCarbs)} g speichern"
                                                        else -> "✓ ${fmtUnits(selectedUnits)} IE speichern"
                                                    }
                                                    Chip(
                                                        onClick = {
                                                            if (canSave) {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                saveEntryNow()
                                                            }
                                                        },
                                                        enabled = canSave,
                                                        label = { Text(primaryTxt, fontWeight = FontWeight.Bold, maxLines = 1) },
                                                        colors = ChipDefaults.chipColors(
                                                            backgroundColor = if (hasSafetyWarning) Color(0xFF8E2424) else PRIMARY_BG,
                                                            contentColor = Color.White
                                                        ),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }

                                                if (confirmItems.isNotEmpty()) {
                                                    Chip(
                                                        onClick = {
                                                            val d = WatchDraftState(
                                                                draftId = activeDraft?.draftId ?: UUID.randomUUID().toString().take(8),
                                                                rev = (activeDraft?.rev ?: 0) + 1,
                                                                updatedAt = System.currentTimeMillis(),
                                                                mode = "PLATE",
                                                                title = mealTitle,
                                                                templateId = templateId,
                                                                saveAsFavorite = confirmSaveAsFavorite,
                                                                defaultSeaMin = favoriteDefaultSea,
                                                                defaultSplitSpec = favoriteDefaultSplit,
                                                                items = confirmItems
                                                            )
                                                            activeDraft = d
                                                            WatchEntryStore.saveLocalDraft(this@WatchEntryActivity, d, syncToPhone = true)
                                                            step = EntryStep.DRAFT
                                                        },
                                                        label = { Text("Zutaten anpassen (${confirmItems.size})", maxLines = 1) },
                                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }

                                                val optBadges = buildList {
                                                    if (timeOffsetMin > 0) add("−$timeOffsetMin min")
                                                    if (seaMin > 0 && selectedCarbs > 0.0 && selectedUnits > 0.0) add("SEA $seaMin min")
                                                    if (splitSpec.isNotBlank() && selectedCarbs > 0.0 && selectedUnits > 0.0) add("Split")
                                                }
                                                val optLabel = buildString {
                                                    append(if (optionsExpanded) "Optionen ▴" else "Optionen ▾")
                                                    if (!optionsExpanded && optBadges.isNotEmpty()) {
                                                        append(" · ")
                                                        append(optBadges.joinToString(", "))
                                                    }
                                                }
                                                Chip(
                                                    onClick = { optionsExpanded = !optionsExpanded },
                                                    label = { Text(optLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                                    modifier = Modifier.fillMaxWidth()
                                                )

                                                if (optionsExpanded) {
                                                    if (dr != null && dr.summary.isNotBlank()) {
                                                        Text(dr.summary, color = Color(0xFF9AA7B2), fontSize = 11.sp, textAlign = TextAlign.Center)
                                                    }
                                                    if (selectedCarbs > 0.0) {
                                                        if (favoriteBaseCarbs > 0.0) {
                                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                                listOf(0.5 to "0,5×", 1.0 to "1×", 1.5 to "1,5×", 2.0 to "2×").forEach { (factor, lbl) ->
                                                                    val targetC = ((favoriteBaseCarbs * factor) * 10.0).roundToInt() / 10.0
                                                                    val active = abs(selectedCarbs - targetC) < 0.3
                                                                    Button(
                                                                        onClick = {
                                                                            selectedCarbs = targetC
                                                                            unitsManuallyEdited = false
                                                                        },
                                                                        colors = ButtonDefaults.buttonColors(
                                                                            backgroundColor = if (active) PRIMARY_BG else SURFACE_COLOR,
                                                                            contentColor = Color.White
                                                                        ),
                                                                        modifier = Modifier.weight(1f).height(34.dp)
                                                                    ) { Text(lbl, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                                                }
                                                            }
                                                        } else {
                                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                                Button(
                                                                    onClick = {
                                                                        selectedCarbs = (selectedCarbs - 5.0).coerceAtLeast(5.0)
                                                                        unitsManuallyEdited = false
                                                                    },
                                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = SURFACE_COLOR),
                                                                    modifier = Modifier.weight(1f).height(34.dp)
                                                                ) { Text("−5 g KH", fontSize = 11.sp) }
                                                                Button(
                                                                    onClick = {
                                                                        selectedCarbs = (selectedCarbs + 5.0).coerceAtMost(200.0)
                                                                        unitsManuallyEdited = false
                                                                    },
                                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = SURFACE_COLOR),
                                                                    modifier = Modifier.weight(1f).height(34.dp)
                                                                ) { Text("+5 g KH", fontSize = 11.sp) }
                                                            }
                                                        }
                                                    }
                                                    Chip(
                                                        onClick = {
                                                            timeOffsetMin = when (timeOffsetMin) {
                                                                0 -> 15
                                                                15 -> 30
                                                                else -> 0
                                                            }
                                                        },
                                                        label = {
                                                            Text(
                                                                if (timeOffsetMin == 0) "Zeitpunkt: Jetzt" else "Zeitpunkt: vor $timeOffsetMin min",
                                                                maxLines = 1
                                                            )
                                                        },
                                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    if (selectedCarbs > 0.0 && selectedUnits > 0.0) {
                                                        val seaOptions = listOfNotNull(0, favoriteDefaultSea?.takeIf { it > 0 }, 10, 15, 20).distinct().sorted()
                                                        Chip(
                                                            onClick = {
                                                                val idx = seaOptions.indexOf(seaMin)
                                                                seaMin = seaOptions[(idx + 1) % seaOptions.size]
                                                            },
                                                            label = {
                                                                Text(
                                                                    if (seaMin == 0) "SEA: keiner" else "SEA: $seaMin min (${if (timeOffsetMin == 0) "Ess-Timer" else "davor"})",
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis
                                                                )
                                                            },
                                                            colors = ChipDefaults.secondaryChipColors(
                                                                backgroundColor = if (seaMin > 0) PRIMARY_BG else SURFACE_COLOR
                                                            ),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                        val presetSplit = favoriteDefaultSplit.ifBlank { "60:0,40:120" }
                                                        Chip(
                                                            onClick = { splitSpec = if (splitSpec.isBlank()) presetSplit else "" },
                                                            label = {
                                                                Text(
                                                                    if (splitSpec.isBlank()) "Split: aus" else "Split: $splitSpec",
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis
                                                                )
                                                            },
                                                            colors = ChipDefaults.secondaryChipColors(
                                                                backgroundColor = if (splitSpec.isNotBlank()) PRIMARY_BG else SURFACE_COLOR
                                                            ),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                }

                                                OutlinedChip(
                                                    onClick = { step = returnStepBeforeConfirm },
                                                    label = { Text("← Zurück", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                val hasActiveMeal = activeDraft != null || confirmItems.isNotEmpty()
                                                Chip(
                                                    onClick = {
                                                        optionsExpanded = false
                                                        if (hasActiveMeal) {
                                                            staleDraftPrompt = null
                                                            activeDraft = null
                                                            WatchEntryStore.clearLocalDraft(this@WatchEntryActivity, syncToPhone = true)
                                                        }
                                                        step = EntryStep.MENU
                                                    },
                                                    label = {
                                                        Text(
                                                            if (hasActiveMeal) "Verwerfen" else "Abbrechen",
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1
                                                        )
                                                    },
                                                    colors = ChipDefaults.chipColors(
                                                        backgroundColor = Color(0xFF5A1D1D),
                                                        contentColor = Color.White
                                                    ),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }

                                            EntryStep.DONE -> {
                                                Spacer(Modifier.height(10.dp))
                                                Text("✓ Gespeichert", color = ACCENT_COLOR, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                                Text(lastSavedSummary, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
                                                Text(
                                                    if (lastEntryAcked) "Synchronisiert" else "Gesendet",
                                                    color = Color(0xFF9AA7B2),
                                                    fontSize = 11.sp
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Chip(
                                                    onClick = {
                                                        if (lastEntryId.isNotBlank()) WatchEntryStore.undoEntry(this@WatchEntryActivity, lastEntryId)
                                                        lastEntryId = ""
                                                        step = EntryStep.MENU
                                                    },
                                                    label = { Text("↩ Rückgängig (${undoRemaining} s)", fontWeight = FontWeight.Bold, maxLines = 1) },
                                                    colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF5D2A2A), contentColor = Color.White),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                OutlinedChip(
                                                    onClick = { finish() },
                                                    label = { Text("Fertig", maxLines = 1) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        refreshLocalStores()
        if (activeVoiceSessionId.isNotBlank() && voiceLoading) {
            runCatching {
                Wearable.getDataClient(this).dataItems.addOnSuccessListener { buf ->
                    for (item in buf) {
                        if (item.uri.path == WatchEntryStore.PATH_VOICE_STATE) {
                            WatchEntryStore.handleVoiceStateDataMap(this, DataMapItem.fromDataItem(item).dataMap)
                        }
                    }
                    buf.release()
                }
            }
        }
    }

    override fun onPause() {
        isForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        isForeground = false
        WatchEntryStore.removeDoseReplyListener(doseListener)
        WatchEntryStore.removeVoiceSessionListener(voiceSessionListener)
        WatchEntryStore.removeEntryAckListener(ackListener)
        WatchEntryStore.removeDraftListener(remoteDraftListener)
        WatchAlarm.removeListener(alarmListener)
        WatchBolusTimer.removeAlertListener(timerAlertListener)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reloadLocalAndRoute(intent)
    }

    private fun refreshLocalStores() {
        favoritesList = WatchEntryStore.loadFavorites(this)
        recentsList = WatchEntryStore.loadRecents(this)
        quickFoodsList = WatchEntryStore.loadQuickFoods(this)
        vesselsList = WatchEntryStore.loadVessels(this)
        openPotsList = WatchEntryStore.loadOpenPots(this)
        pinnedSlots = WatchEntryStore.loadPinnedSlots(this)
        meta = WatchEntryStore.loadMeta(this)
        nextBasal = WatchBolusTimer.loadNextBasal(this)
        activeDraft = WatchEntryStore.loadDraft(this)
    }

    private fun reloadLocalAndRoute(i: Intent?) {
        refreshLocalStores()
        launchedForSlots = false
        staleDraftPrompt = null

        val favId = i?.getStringExtra(EXTRA_FAV_ID).orEmpty()
        if (favId.isNotBlank()) {
            val match = WatchEntryStore.findCatalogItemById(this, favId)
            if (match != null) {
                selectCatalogItem(match, if (match.kind == "RECENT") EntryStep.RECENTS else EntryStep.FAVORITES)
                return
            }
        }
        when (i?.getStringExtra(EXTRA_MODE).orEmpty()) {
            MODE_DRAFT -> {
                val cur = activeDraft
                if (cur != null && cur.items.isNotEmpty()) openExistingOrPromptDraft(cur)
                else step = EntryStep.MENU
            }
            MODE_BOLUS -> openBolusOnly()
            MODE_FAVORITES -> step = EntryStep.FAVORITES
            MODE_RECENTS -> step = EntryStep.RECENTS
            MODE_OPEN_POTS -> step = EntryStep.OPEN_POTS
            MODE_POT -> startNewPotDraft()
            MODE_MANAGE_SLOTS -> {
                launchedForSlots = true
                step = EntryStep.MANAGE_SLOTS
            }
            MODE_CARBS -> openQuickCarbs(30.0)
            MODE_HYPO -> openHypoCarbs()
            MODE_VOICE -> startVoiceCapture("START", "Was isst du?")
            else -> step = EntryStep.MENU
        }
    }

    private fun ensureDraft(defaultMode: String): WatchDraftState {
        val cur = activeDraft
        if (cur != null) return cur
        val created = WatchDraftState(
            draftId = UUID.randomUUID().toString().take(8),
            rev = 1,
            updatedAt = System.currentTimeMillis(),
            mode = defaultMode
        )
        activeDraft = created
        return created
    }

    private fun updateDraft(next: WatchDraftState) {
        val bumped = next.copy(rev = next.rev + 1, updatedAt = System.currentTimeMillis())
        activeDraft = bumped
        WatchEntryStore.saveLocalDraft(this, bumped, syncToPhone = true)
    }

    private fun openExistingOrPromptDraft(draft: WatchDraftState) {
        staleDraftPrompt = if (draft.isStale()) draft else null
        step = EntryStep.DRAFT
    }

    private fun startNewPotDraft() {
        val cur = activeDraft
        if (cur != null && cur.items.isNotEmpty() && cur.mode == "POT") {
            openExistingOrPromptDraft(cur)
            return
        }
        val pot = WatchDraftState(
            draftId = UUID.randomUUID().toString().take(8),
            rev = 1,
            updatedAt = System.currentTimeMillis(),
            mode = "POT",
            title = "Topf"
        )
        activeDraft = pot
        staleDraftPrompt = null
        step = EntryStep.DRAFT
    }

    private fun appendCatalogItemToDraft(item: WatchCatalogItem) {
        val cur = ensureDraft("PLATE")
        val added = if (item.items.isNotEmpty()) {
            item.items.map {
                it.copy(
                    id = "d_${UUID.randomUUID().toString().take(6)}",
                    source = "FAVORITE_DEFAULT"
                )
            }
        } else {
            listOf(
                WatchDraftItem(
                    id = "d_${UUID.randomUUID().toString().take(6)}",
                    name = item.name,
                    grams = 100.0,
                    carbsPer100g = item.carbs.coerceIn(0.0, 100.0),
                    source = "FAVORITE_DEFAULT"
                )
            )
        }
        val nextTitle = cur.title.ifBlank { item.name }
        updateDraft(cur.copy(title = nextTitle, items = cur.items + added))
    }

    private fun openPotFinish(draft: WatchDraftState) {
        val rawSum = draft.items.sumOf { it.grams }.coerceAtLeast(100.0)
        potFinishMode = "WEIGH"
        saveTareToggle = false
        savePotRecipeToggle = false
        val firstVessel = vesselsList.firstOrNull()
        if (firstVessel != null) {
            selectedTareGrams = firstVessel.tareGrams
            selectedTareLabel = "${firstVessel.name} (${fmtCarbs(firstVessel.tareGrams)} g)"
        } else {
            selectedTareGrams = 0.0
            selectedTareLabel = "Netto (0 g)"
        }
        potBruttoGrams = ((((selectedTareGrams + rawSum * 0.9) / 50.0).roundToInt()) * 50.0).coerceAtLeast(selectedTareGrams + 100.0)
        step = EntryStep.POT_FINISH
    }

    private fun openPotScoopFromOpenPot(pot: WatchOpenPot, origin: EntryStep) {
        scoopTarget = ScoopTarget(
            potId = pot.id,
            potName = pot.name,
            carbsPer100g = pot.carbsPer100g,
            netGrams = pot.netGrams,
            remainingGrams = pot.remainingGrams,
            templateId = pot.templateId,
            originStep = origin
        )
        scoopGrams = (pot.remainingGrams.coerceAtMost(300.0)).let { ((it / 10.0).roundToInt() * 10.0).coerceAtLeast(10.0) }
        step = EntryStep.POT_SCOOP
    }

    private fun applyVoiceStateToDraft(vs: WatchVoiceSessionState, replaceExisting: Boolean = false) {
        val cur = if (replaceExisting) null else activeDraft
        val draftItems = vs.items.map { vi ->
            val fallbackC100 = if (vi.grams > 0.0) ((vi.carbs / vi.grams * 100.0) * 10.0).roundToInt() / 10.0 else 0.0
            val c100 = vi.carbsPer100g.takeIf { it >= 0.0 } ?: fallbackC100
            WatchDraftItem(
                id = vi.id,
                name = vi.itemNameClean(),
                grams = vi.grams,
                carbsPer100g = c100.coerceIn(0.0, 100.0),
                foodId = vi.foodId,
                source = vi.source,
                cooked = vi.cooked,
                altCarbsPer100g = vi.altCarbsPer100g
            )
        }
        val nextDraft = WatchDraftState(
            draftId = cur?.draftId ?: UUID.randomUUID().toString().take(8),
            rev = (cur?.rev ?: 0) + 1,
            updatedAt = System.currentTimeMillis(),
            mode = cur?.mode ?: "PLATE",
            title = vs.title.ifBlank { cur?.title.orEmpty() },
            templateId = vs.baseTemplateId.ifBlank { cur?.templateId.orEmpty() },
            saveAsFavorite = vs.saveAsFavorite,
            defaultSeaMin = vs.defaultSeaMin ?: cur?.defaultSeaMin,
            defaultSplitSpec = vs.defaultSplitSpec.ifBlank { cur?.defaultSplitSpec.orEmpty() },
            items = draftItems
        )
        activeDraft = nextDraft
        WatchEntryStore.saveLocalDraft(this, nextDraft, syncToPhone = true)
    }

    private fun WatchVoiceItem.itemNameClean(): String = name

    private fun openBolusOnly() {
        confirmItems = emptyList()
        confirmSaveAsFavorite = false
        activePotIdForEntry = ""
        activePotScoopGrams = 0.0
        mealTitle = ""
        templateId = ""
        voiceText = ""
        selectedCarbs = 0.0
        favoriteBaseCarbs = 0.0
        favoriteDefaultSea = null
        favoriteDefaultSplit = ""
        timeOffsetMin = 0
        seaMin = 0
        splitSpec = ""
        unitsManuallyEdited = false
        selectedUnits = 0.0
        calculatedUnits = null
        doseReply = null
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = EntryStep.MENU
        step = EntryStep.CONFIRM
    }

    private fun openQuickCarbs(initialCarbs: Double) {
        confirmItems = emptyList()
        confirmSaveAsFavorite = false
        activePotIdForEntry = ""
        activePotScoopGrams = 0.0
        mealTitle = "Schnell-KH"
        templateId = ""
        voiceText = ""
        selectedCarbs = initialCarbs
        favoriteBaseCarbs = 0.0
        favoriteDefaultSea = null
        favoriteDefaultSplit = ""
        timeOffsetMin = 0
        seaMin = 0
        splitSpec = ""
        unitsManuallyEdited = false
        selectedUnits = 0.0
        calculatedUnits = null
        doseReply = null
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = EntryStep.CARBS
        step = EntryStep.CARBS
    }

    private fun openHypoCarbs() {
        confirmItems = emptyList()
        confirmSaveAsFavorite = false
        activePotIdForEntry = ""
        activePotScoopGrams = 0.0
        mealTitle = "Hypo-KH"
        templateId = ""
        voiceText = ""
        selectedCarbs = 15.0
        favoriteBaseCarbs = 0.0
        favoriteDefaultSea = null
        favoriteDefaultSplit = ""
        timeOffsetMin = 0
        seaMin = 0
        splitSpec = ""
        unitsManuallyEdited = true
        selectedUnits = 0.0
        calculatedUnits = null
        doseReply = null
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = EntryStep.MENU
        step = EntryStep.CONFIRM
    }

    private fun selectCatalogItem(item: WatchCatalogItem, origin: EntryStep) {
        // Mehr-Zutaten-Favorit oder Gericht zuerst als Teller öffnen, damit man direkt Mengen anpassen kann!
        if (item.items.size >= 2) {
            val loaded = WatchDraftState(
                draftId = UUID.randomUUID().toString().take(8),
                rev = 1,
                updatedAt = System.currentTimeMillis(),
                mode = "PLATE",
                title = item.name,
                templateId = item.templateId,
                defaultSeaMin = item.defaultSeaMin,
                defaultSplitSpec = item.defaultSplitSpec,
                items = item.items.mapIndexed { idx, di ->
                    di.copy(id = "fi_${idx + 1}", source = "FAVORITE_DEFAULT")
                }
            )
            activeDraft = loaded
            staleDraftPrompt = null
            WatchEntryStore.saveLocalDraft(this, loaded, syncToPhone = true)
            step = EntryStep.DRAFT
            return
        }

        // Einzel-Lebensmittel (z. B. Kaffee / Brötchen unterwegs) -> direkt Bolus, aber Zutaten per 1 Tipp anpassbar
        confirmItems = item.items
        confirmSaveAsFavorite = false
        activePotIdForEntry = ""
        activePotScoopGrams = 0.0
        mealTitle = item.name
        templateId = item.templateId
        voiceText = ""
        selectedCarbs = item.carbs
        favoriteBaseCarbs = item.carbs
        favoriteDefaultSea = item.defaultSeaMin
        favoriteDefaultSplit = item.defaultSplitSpec
        timeOffsetMin = 0
        seaMin = item.defaultSeaMin ?: 0
        splitSpec = item.defaultSplitSpec
        unitsManuallyEdited = false
        selectedUnits = 0.0
        calculatedUnits = null
        doseReply = null
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = origin
        step = EntryStep.CONFIRM
    }

    private fun proceedFromDraftToConfirm(draft: WatchDraftState) {
        confirmItems = draft.items
        confirmSaveAsFavorite = draft.saveAsFavorite
        activePotIdForEntry = ""
        activePotScoopGrams = 0.0
        mealTitle = draft.title.ifBlank { draft.items.firstOrNull()?.name ?: "Mahlzeit" }
        templateId = draft.templateId
        voiceText = voiceSpoken
        selectedCarbs = draft.totalCarbs
        favoriteBaseCarbs = if (draft.templateId.isNotBlank()) draft.totalCarbs else 0.0
        favoriteDefaultSea = draft.defaultSeaMin
        favoriteDefaultSplit = draft.defaultSplitSpec
        timeOffsetMin = 0
        seaMin = draft.defaultSeaMin ?: 0
        splitSpec = draft.defaultSplitSpec
        unitsManuallyEdited = false
        selectedUnits = 0.0
        calculatedUnits = null
        doseReply = null
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = EntryStep.DRAFT
        step = EntryStep.CONFIRM
    }

    private fun proceedSingleItemToConfirm(
        title: String,
        item: WatchDraftItem,
        origin: EntryStep,
        tplId: String = ""
    ) {
        confirmItems = listOf(item)
        confirmSaveAsFavorite = false
        mealTitle = title
        templateId = tplId
        voiceText = ""
        selectedCarbs = item.carbs
        favoriteBaseCarbs = 0.0
        favoriteDefaultSea = null
        favoriteDefaultSplit = ""
        timeOffsetMin = 0
        seaMin = 0
        splitSpec = ""
        unitsManuallyEdited = false
        selectedUnits = 0.0
        calculatedUnits = null
        doseReply = null
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = origin
        step = EntryStep.CONFIRM
    }

    private fun navigateBack() {
        when (step) {
            EntryStep.ITEM_EDIT -> {
                editingDraftItem = null
                step = EntryStep.DRAFT
            }
            EntryStep.ADD_INGREDIENT -> step = addIngredientOrigin
            EntryStep.POT_FINISH -> step = EntryStep.DRAFT
            EntryStep.POT_SCOOP -> step = scoopTarget?.originStep ?: EntryStep.MENU
            EntryStep.OPEN_POTS -> step = EntryStep.MENU
            EntryStep.CONFIRM -> {
                optionsExpanded = false
                step = returnStepBeforeConfirm
            }
            EntryStep.VOICE_QUESTION -> {
                step = if (activeDraft?.items?.isNotEmpty() == true) EntryStep.DRAFT else EntryStep.MENU
            }
            EntryStep.VOICE -> {
                voiceLoading = false
                pendingVoiceOp = null
                step = if (activeDraft?.items?.isNotEmpty() == true) EntryStep.DRAFT else EntryStep.MENU
            }
            EntryStep.DRAFT, EntryStep.FAVORITES, EntryStep.RECENTS, EntryStep.CARBS -> step = EntryStep.MENU
            EntryStep.MANAGE_SLOTS -> if (launchedForSlots) finish() else step = EntryStep.MENU
            EntryStep.MENU, EntryStep.DONE -> finish()
        }
    }

    private fun startVoiceCapture(target: String, prompt: String) {
        speechTarget = target
        voiceError = null
        voiceLoading = false
        if (target == "START") {
            activeVoiceSessionId = ""
            voiceSession = null
            pendingVoiceOp = null
            editingDraftItem = null
            voiceSpoken = ""
            step = EntryStep.VOICE
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        window.decorView.post {
            val launched = runCatching { speechLauncher.launch(intent) }.isSuccess
            if (!launched) {
                voiceError = "Spracherkennung auf dieser Uhr nicht verfügbar."
                step = EntryStep.VOICE
            }
        }
    }

    private fun dispatchVoiceWithRetry(op: () -> Unit) {
        pendingVoiceOp = op
        voiceError = null
        voiceLoading = true
        step = EntryStep.VOICE
        pendingVoiceRetryNonce += 1
        op()
    }

    private fun saveEntryNow() {
        val entryId = UUID.randomUUID().toString().take(12)
        val nowMs = System.currentTimeMillis() - timeOffsetMin * 60_000L
        val usedDraft = confirmItems.isNotEmpty()
        if (activePotIdForEntry.isNotBlank() && activePotScoopGrams > 0.0) {
            WatchEntryStore.consumeLocalOpenPot(this, activePotIdForEntry, activePotScoopGrams)
            openPotsList = WatchEntryStore.loadOpenPots(this)
        }
        val payload = WatchEntryPayload(
            entryId = entryId,
            mealTitle = mealTitle,
            carbs = selectedCarbs,
            templateId = templateId,
            voiceText = voiceText,
            bolusUnits = selectedUnits,
            calculatedUnits = calculatedUnits,
            entryTimeMs = nowMs,
            seaMin = seaMin,
            forwardSea = timeOffsetMin == 0,
            splitSpec = splitSpec,
            voiceSessionId = activeVoiceSessionId,
            saveAsFavorite = confirmSaveAsFavorite,
            items = confirmItems,
            potId = activePotIdForEntry,
            potScoopGrams = activePotScoopGrams,
            clearDraft = usedDraft
        )
        WatchEntryStore.submitEntry(this, payload)
        if (usedDraft) {
            activeDraft = null
            WatchEntryStore.clearLocalDraft(this, syncToPhone = true)
        }
        lastEntryId = entryId
        lastEntryAcked = false
        lastSavedSummary = buildList {
            if (selectedCarbs > 0.0) add("${mealTitle.ifBlank { "KH" }} (${fmtCarbs(selectedCarbs)} g)")
            if (selectedUnits > 0.0) add("${fmtUnits(selectedUnits)} IE")
            if (seaMin > 0 && selectedCarbs > 0.0 && selectedUnits > 0.0) add("SEA $seaMin min")
            if (confirmSaveAsFavorite && selectedCarbs > 0.0) add("★ Favorit")
        }.joinToString(" · ")
        step = EntryStep.DONE
    }

    private fun clock(ts: Long): String =
        if (ts <= 0L) "--:--" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

    private fun formatRecentTime(ts: Long): String {
        if (ts <= 0L) return ""
        val calNow = Calendar.getInstance()
        val calThen = Calendar.getInstance().apply { timeInMillis = ts }
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
        if (calNow.get(Calendar.YEAR) == calThen.get(Calendar.YEAR) &&
            calNow.get(Calendar.DAY_OF_YEAR) == calThen.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Heute $time"
        }
        calNow.add(Calendar.DAY_OF_YEAR, -1)
        if (calNow.get(Calendar.YEAR) == calThen.get(Calendar.YEAR) &&
            calNow.get(Calendar.DAY_OF_YEAR) == calThen.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Gestern $time"
        }
        return SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault()).format(Date(ts))
    }

    private fun fmtUnits(u: Double): String =
        String.format(Locale.GERMANY, if (u % 1.0 == 0.0) "%.0f" else "%.1f", u)

    private fun fmtCarbs(c: Double): String =
        String.format(Locale.GERMANY, if (c % 1.0 == 0.0) "%.0f" else "%.1f", c)

    private fun arrow(trend: String): String = when (runCatching { Trend.valueOf(trend) }.getOrDefault(Trend.UNKNOWN)) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }

    companion object {
        @Volatile
        var isForeground: Boolean = false
            private set

        const val EXTRA_MODE = "entry_mode"
        const val EXTRA_FAV_ID = "entry_fav_id"
        const val MODE_MENU = "MENU"
        const val MODE_DRAFT = "DRAFT"
        const val MODE_BOLUS = "BOLUS"
        const val MODE_FAVORITES = "FAVORITES"
        const val MODE_RECENTS = "RECENTS"
        const val MODE_OPEN_POTS = "OPEN_POTS"
        const val MODE_POT = "POT"
        const val MODE_MANAGE_SLOTS = "MANAGE_SLOTS"
        const val MODE_CARBS = "CARBS"
        const val MODE_HYPO = "HYPO"
        const val MODE_VOICE = "VOICE"
    }
}
