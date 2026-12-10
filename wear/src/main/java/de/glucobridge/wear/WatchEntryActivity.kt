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
import androidx.compose.foundation.layout.PaddingValues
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

private enum class EntryStep {
    MENU, FAVORITES, RECENTS, MANAGE_SLOTS, CARBS,
    VOICE, VOICE_QUESTION, VOICE_REVIEW, VOICE_ITEM_EDIT,
    CONFIRM, DONE
}

/**
 * Schnelle Mahlzeiten- & Bolus-Eingabe auf der Pixel Watch:
 *  - Krone dreht KH (5 g), Zutat-Gramm (5 g) oder Bolus (penStep IE) mit feiner Haptik
 *  - Tageszeit-sortierte Favoriten, Schnell-KH, automatische Hypo-KH
 *  - Interaktiver Sprach-Assistent mit Favoriten-Standardwerten, gezielten Rueckfragen & bearbeitbarer Uebersicht
 *  - Live-Dosisvorschlag exakt ueber den Handy-DoseSuggester, SEA/Split-Timer, Sicherheitscheck & 5s-Undo
 */
class WatchEntryActivity : ComponentActivity() {

    private var step by mutableStateOf(EntryStep.MENU)
    private var favoritesList by mutableStateOf<List<WatchCatalogItem>>(emptyList())
    private var recentsList by mutableStateOf<List<WatchCatalogItem>>(emptyList())
    private var pinnedSlots by mutableStateOf<List<WatchCatalogItem>>(emptyList())
    private var nextBasal by mutableStateOf<WatchTimerItem?>(null)

    private var slotTab by mutableStateOf("FAV") // FAV | REC
    private var launchedForSlots by mutableStateOf(false)
    private var returnStepBeforeConfirm by mutableStateOf(EntryStep.MENU)
    private var optionsExpanded by mutableStateOf(false)

    private var meta by mutableStateOf(WatchCatalogMeta())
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

    // RPC State: Dose suggestion
    private var activeDoseReqId by mutableStateOf("")
    private var doseLoading by mutableStateOf(false)
    private var doseReply by mutableStateOf<WatchDoseReply?>(null)

    // Interaktiver Sprach-Assistent
    private var activeVoiceSessionId by mutableStateOf("")
    private var voiceSession by mutableStateOf<WatchVoiceSessionState?>(null)
    private var speechTarget by mutableStateOf("START") // START | ANSWER | MODIFY
    private var voiceSpoken by mutableStateOf("")
    private var voiceLoading by mutableStateOf(false)
    private var voiceError by mutableStateOf<String?>(null)
    private var pendingVoiceRetryNonce by mutableIntStateOf(0)
    private var pendingVoiceOp: (() -> Unit)? = null

    private var editingItem by mutableStateOf<WatchVoiceItem?>(null)
    private var editGrams by mutableDoubleStateOf(100.0)
    private var saveAsFavoriteToggle by mutableStateOf(false)

    // Undo / Ack State
    private var lastEntryId by mutableStateOf("")
    private var lastSavedSummary by mutableStateOf("")
    private var lastEntryAcked by mutableStateOf(false)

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
                    saveAsFavoriteToggle = state.baseTemplateId.isBlank() && state.saveAsFavorite
                    if (step == EntryStep.VOICE || step == EntryStep.VOICE_QUESTION || step == EntryStep.VOICE_REVIEW || step == EntryStep.VOICE_ITEM_EDIT) {
                        step = EntryStep.VOICE_REVIEW
                    }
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
        val spoken = if (res.resultCode == Activity.RESULT_OK) {
            res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        } else ""
        if (spoken.isBlank()) {
            voiceLoading = false
            if (speechTarget == "START") {
                if (voiceError == null) {
                    voiceError = "Keine Spracheingabe erkannt."
                }
                step = EntryStep.VOICE
            } else if (voiceError == null && step == EntryStep.VOICE) {
                step = if (voiceSession != null) EntryStep.VOICE_REVIEW else EntryStep.MENU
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
            else -> {
                val sid = UUID.randomUUID().toString().take(8)
                activeVoiceSessionId = sid
                voiceSession = null
                dispatchVoiceWithRetry {
                    WatchEntryStore.startVoiceSession(this, sid, spoken)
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
        reloadLocalAndRoute(intent)

        setContent {
            val haptic = LocalHapticFeedback.current
            val view = LocalView.current
            val scrollState = rememberScrollState()
            val focusRequester = remember { FocusRequester() }
            val rotaryRest = remember { floatArrayOf(0f) }

            LaunchedEffect(step, voiceSession?.rev) {
                scrollState.scrollTo(0)
                runCatching { focusRequester.requestFocus() }
            }

            // Automatischer Retry nach 3,5 s + Timeout nach 12 s fuer Sprach-RPCs
            LaunchedEffect(voiceLoading, pendingVoiceRetryNonce) {
                if (voiceLoading && pendingVoiceRetryNonce > 0) {
                    delay(3_500L)
                    if (voiceLoading) {
                        pendingVoiceOp?.invoke()
                    }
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
            val rotaryAmountActive = step == EntryStep.CARBS ||
                step == EntryStep.VOICE_ITEM_EDIT ||
                (step == EntryStep.VOICE_QUESTION && voiceSession?.question?.kind == "PICK_AMOUNT")
            val rotaryBolusActive = step == EntryStep.CONFIRM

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
                                if (!rotaryAmountActive && !rotaryBolusActive) {
                                    return@onRotaryScrollEvent false
                                }
                                rotaryRest[0] += ev.verticalScrollPixels
                                val steps = (rotaryRest[0] / ENTRY_CROWN_PX_PER_STEP).toInt()
                                if (steps != 0) {
                                    rotaryRest[0] -= steps * ENTRY_CROWN_PX_PER_STEP
                                    val dir = -steps
                                    var changed = false
                                    when {
                                        step == EntryStep.CARBS -> {
                                            val next = (((selectedCarbs + dir * 5.0) / 5.0).roundToInt() * 5.0).coerceIn(5.0, 200.0)
                                            if (next != selectedCarbs) {
                                                selectedCarbs = next
                                                changed = true
                                            }
                                        }
                                        step == EntryStep.VOICE_ITEM_EDIT || (step == EntryStep.VOICE_QUESTION && voiceSession?.question?.kind == "PICK_AMOUNT") -> {
                                            val next = (((editGrams + dir * 5.0) / 5.0).roundToInt() * 5.0).coerceIn(5.0, 1000.0)
                                            if (next != editGrams) {
                                                editGrams = next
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

                                    // Ruhiges 2x2 Schnellstart-Raster
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(54.dp)
                                                .background(PRIMARY_BG, RoundedCornerShape(18.dp))
                                                .clickable { openBolusOnly() }
                                                .padding(horizontal = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text("Bolus", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                Text(
                                                    if (meta.suggestionEnabled) "Vorschlag" else "Insulin",
                                                    color = Color(0xFFBBDEFB),
                                                    fontSize = 10.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(54.dp)
                                                .background(SURFACE_COLOR, RoundedCornerShape(18.dp))
                                                .border(1.dp, SURFACE_BORDER, RoundedCornerShape(18.dp))
                                                .clickable { startVoiceCapture("START", "Was isst du?") }
                                                .padding(horizontal = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text("Sprache", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                Text("Diktieren", color = Color(0xFF9AA7B2), fontSize = 10.sp, maxLines = 1)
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
                                                .clickable { step = EntryStep.FAVORITES }
                                                .padding(horizontal = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text("Favoriten", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                Text(
                                                    if (favoritesList.isEmpty()) "leer" else "${favoritesList.size} nach ★",
                                                    color = ACCENT_COLOR,
                                                    fontSize = 10.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        }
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
                                                Text(
                                                    if (recentsList.isEmpty()) "leer" else "${recentsList.size} Mahlzeiten",
                                                    color = Color(0xFF9AA7B2),
                                                    fontSize = 10.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }

                                    Chip(
                                        onClick = { openQuickCarbs(30.0) },
                                        label = { Text("Schnell-KH (Gramm)", fontWeight = FontWeight.Medium, maxLines = 1) },
                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                        modifier = Modifier.fillMaxWidth()
                                    )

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

                                    nextBasal?.let { nb ->
                                        Chip(
                                            onClick = {
                                                startActivity(
                                                    Intent(this@WatchEntryActivity, BolusTimerActivity::class.java)
                                                        .putExtra(WatchBolusTimer.EXTRA_TIMER_ID, nb.id)
                                                )
                                                finish()
                                            },
                                            label = { Text("Basisinsulin · ${clock(nb.plannedTime)}", maxLines = 1) },
                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1A222C)),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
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
                                                if (item.uses > 0) add("${item.uses}×")
                                                item.defaultSeaMin?.let { add("SEA $it min") }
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
                                        Chip(
                                            onClick = { step = EntryStep.FAVORITES },
                                            label = { Text("Zu den Favoriten", maxLines = 1) },
                                            colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                            modifier = Modifier.fillMaxWidth()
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
                                        Text(
                                            "Noch kein Slot auf der Kachel.",
                                            color = Color(0xFF9AA7B2),
                                            fontSize = 11.sp,
                                            textAlign = TextAlign.Center
                                        )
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
                                        val pool = (if (slotTab == "REC") recentsList else favoritesList)
                                            .filter { it.id !in pinnedIds }
                                        if (pool.isEmpty()) {
                                            Text(
                                                "Keine weiteren Einträge verfügbar.",
                                                color = Color(0xFF8C97A3),
                                                fontSize = 11.sp,
                                                textAlign = TextAlign.Center
                                            )
                                        } else {
                                            pool.forEach { item ->
                                                val metaLine = buildList {
                                                    add("${fmtCarbs(item.carbs)} g KH")
                                                    if (slotTab == "FAV" && item.uses > 0) add("${item.uses}×")
                                                    if (slotTab == "REC") formatRecentTime(item.lastUsed).takeIf { it.isNotBlank() }?.let(::add)
                                                }.joinToString(" · ")
                                                Chip(
                                                    onClick = {
                                                        WatchEntryStore.addPinnedSlot(this@WatchEntryActivity, item)
                                                        pinnedSlots = WatchEntryStore.loadPinnedSlots(this@WatchEntryActivity)
                                                    },
                                                    label = { Text("+ ${item.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                    secondaryLabel = { Text(metaLine, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                    colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }

                                    OutlinedChip(
                                        onClick = {
                                            if (launchedForSlots) finish() else step = EntryStep.MENU
                                        },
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
                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
                                                modifier = Modifier.size(44.dp)
                                            ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(
                                                    text = "${fmtCarbs(selectedCarbs)} g",
                                                    color = Color.White,
                                                    fontSize = 22.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text("Krone drehen", color = Color(0xFF8C97A3), fontSize = 10.sp)
                                            }
                                            Button(
                                                onClick = { selectedCarbs = (selectedCarbs + 5.0).coerceAtMost(200.0) },
                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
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
                                            activeVoiceSessionId = ""
                                            voiceSession = null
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
                                            activeVoiceSessionId = ""
                                            voiceSession = null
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
                                        Text(
                                            "Analysiere „$voiceSpoken“…",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            "Favoriten & Datenbank",
                                            color = Color(0xFF8C97A3),
                                            fontSize = 11.sp,
                                            textAlign = TextAlign.Center
                                        )
                                    } else {
                                        Text(
                                            voiceError ?: "Favorit, Zutaten & Mengen sprechen.",
                                            color = if (voiceError != null) Color(0xFFFFCA28) else Color(0xFFCFD8DC),
                                            fontSize = 12.sp,
                                            textAlign = TextAlign.Center
                                        )
                                        if (pendingVoiceOp != null) {
                                            Chip(
                                                onClick = {
                                                    val op = pendingVoiceOp
                                                    if (op != null) dispatchVoiceWithRetry(op)
                                                },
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
                                            step = if (voiceSession != null) EntryStep.VOICE_REVIEW else EntryStep.MENU
                                        },
                                        label = { Text("Abbrechen", maxLines = 1) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                EntryStep.VOICE_QUESTION -> {
                                    val vs = voiceSession
                                    val q = vs?.question
                                    if (vs == null || q == null) {
                                        step = if (vs != null) EntryStep.VOICE_REVIEW else EntryStep.VOICE
                                    } else {
                                        val rem = if (q.remainingCount > 1) "Rückfrage (noch ${q.remainingCount})" else "Rückfrage"
                                        Text(rem, color = ACCENT_COLOR, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

                                        Text(
                                            text = q.title,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = TextAlign.Center
                                        )
                                        if (q.subtitle.isNotBlank()) {
                                            Text(
                                                text = q.subtitle,
                                                color = Color(0xFF9AA7B2),
                                                fontSize = 11.sp,
                                                textAlign = TextAlign.Center
                                            )
                                        }

                                        if (q.kind == "PICK_AMOUNT") {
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
                                                        colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
                                                        modifier = Modifier.size(44.dp)
                                                    ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                        Text(
                                                            text = "${fmtCarbs(editGrams)} g",
                                                            color = Color.White,
                                                            fontSize = 22.sp,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                        Text("Krone", color = Color(0xFF8C97A3), fontSize = 10.sp)
                                                    }
                                                    Button(
                                                        onClick = { editGrams = (editGrams + 5.0).coerceAtMost(1000.0) },
                                                        colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
                                                        modifier = Modifier.size(44.dp)
                                                    ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                }
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf(50, 100, 150, 200).forEach { g ->
                                                    val sel = editGrams.roundToInt() == g
                                                    Button(
                                                        onClick = { editGrams = g.toDouble() },
                                                        colors = ButtonDefaults.buttonColors(
                                                            backgroundColor = if (sel) PRIMARY_BG else SURFACE_COLOR,
                                                            contentColor = Color.White
                                                        ),
                                                        modifier = Modifier.weight(1f).height(36.dp)
                                                    ) { Text("$g", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                                                }
                                            }
                                            Chip(
                                                onClick = {
                                                    dispatchVoiceWithRetry {
                                                        WatchEntryStore.sendVoiceAnswer(
                                                            this@WatchEntryActivity,
                                                            vs.sessionId,
                                                            q.id,
                                                            optionId = "custom",
                                                            customGrams = editGrams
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
                                                            WatchEntryStore.sendVoiceAnswer(
                                                                this@WatchEntryActivity,
                                                                vs.sessionId,
                                                                q.id,
                                                                opt.id
                                                            )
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
                                                    WatchEntryStore.sendVoiceAnswer(
                                                        this@WatchEntryActivity,
                                                        vs.sessionId,
                                                        q.id,
                                                        optionId = "__skip__"
                                                    )
                                                }
                                            },
                                            label = { Text("Überspringen", maxLines = 1) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }

                                EntryStep.VOICE_REVIEW -> {
                                    val vs = voiceSession
                                    if (vs == null) {
                                        step = EntryStep.VOICE
                                    } else {
                                        val isFromFav = vs.baseTemplateId.isNotBlank()
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = vs.title.ifBlank { "Sprach-Mahlzeit" },
                                                color = Color.White,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Center
                                            )
                                            val subHead = buildList {
                                                add("${fmtCarbs(vs.totalCarbs)} g KH")
                                                vs.suggestedUnits?.let { add("~${fmtUnits(it)} IE") }
                                            }.joinToString(" · ")
                                            Text(
                                                text = subHead,
                                                color = ACCENT_COLOR,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1
                                            )
                                        }

                                        vs.items.forEach { item ->
                                            val carbsPer100g = if (item.grams > 0.0) {
                                                ((item.carbs / item.grams * 100.0) * 10.0).roundToInt() / 10.0
                                            } else 0.0
                                            Chip(
                                                onClick = {
                                                    editingItem = item
                                                    editGrams = item.grams.coerceAtLeast(5.0)
                                                    step = EntryStep.VOICE_ITEM_EDIT
                                                },
                                                label = {
                                                    Text(
                                                        item.name,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                },
                                                secondaryLabel = {
                                                    Text(
                                                        "${fmtCarbs(item.grams)} g · ${fmtCarbs(carbsPer100g)} g KH/100g",
                                                        color = Color(0xFFCCE4FF),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                },
                                                colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }

                                        Chip(
                                            onClick = { proceedFromVoiceReview(vs) },
                                            enabled = vs.items.isNotEmpty() || vs.totalCarbs > 0.0,
                                            label = {
                                                Text(
                                                    "Weiter → Bolus",
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                            },
                                            colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(38.dp)
                                                    .background(SURFACE_COLOR, RoundedCornerShape(19.dp))
                                                    .border(1.dp, SURFACE_BORDER, RoundedCornerShape(19.dp))
                                                    .clickable { startVoiceCapture("MODIFY", "Ändern oder ergänzen") },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("Ändern", color = Color.White, fontSize = 12.sp, maxLines = 1)
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(38.dp)
                                                    .background(if (saveAsFavoriteToggle) PRIMARY_BG else SURFACE_COLOR, RoundedCornerShape(19.dp))
                                                    .border(1.dp, if (saveAsFavoriteToggle) ACCENT_COLOR else SURFACE_BORDER, RoundedCornerShape(19.dp))
                                                    .clickable { saveAsFavoriteToggle = !saveAsFavoriteToggle },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    if (isFromFav) (if (saveAsFavoriteToggle) "★ Update" else "☆ Favorit")
                                                    else (if (saveAsFavoriteToggle) "★ Favorit" else "☆ Favorit"),
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        }

                                        Chip(
                                            onClick = { startVoiceCapture("START", "Was isst du?") },
                                            label = { Text("Neu sprechen", fontWeight = FontWeight.Medium, maxLines = 1) },
                                            colors = ChipDefaults.secondaryChipColors(backgroundColor = SURFACE_COLOR),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }

                                EntryStep.VOICE_ITEM_EDIT -> {
                                    val vs = voiceSession
                                    val item = editingItem
                                    if (vs == null || item == null) {
                                        step = EntryStep.VOICE_REVIEW
                                    } else {
                                        val carbsPerGram = if (item.grams > 0.0) item.carbs / item.grams else 0.0
                                        val carbsPer100g = ((carbsPerGram * 100.0) * 10.0).roundToInt() / 10.0
                                        val liveCarbs = ((editGrams * carbsPerGram) * 10.0).roundToInt() / 10.0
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
                                            text = "${fmtCarbs(liveCarbs)} g KH · ${fmtCarbs(carbsPer100g)} g KH/100g",
                                            color = ACCENT_COLOR,
                                            fontSize = 12.sp
                                        )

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
                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
                                                    modifier = Modifier.size(44.dp)
                                                ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(
                                                        text = "${fmtCarbs(editGrams)} g",
                                                        color = Color.White,
                                                        fontSize = 22.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text("Krone", color = Color(0xFF8C97A3), fontSize = 10.sp)
                                                }
                                                Button(
                                                    onClick = { editGrams = (editGrams + 5.0).coerceAtMost(1000.0) },
                                                    colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
                                                    modifier = Modifier.size(44.dp)
                                                ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                            }
                                        }

                                        Chip(
                                            onClick = {
                                                applyOptimisticVoiceEdit(item.id, editGrams)
                                                WatchEntryStore.sendVoiceEdit(this@WatchEntryActivity, vs.sessionId, item.id, editGrams)
                                                editingItem = null
                                                step = EntryStep.VOICE_REVIEW
                                            },
                                            label = { Text("✓ ${fmtCarbs(editGrams)} g übernehmen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                            colors = ChipDefaults.chipColors(backgroundColor = PRIMARY_BG, contentColor = Color.White),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Chip(
                                            onClick = {
                                                applyOptimisticVoiceEdit(item.id, 0.0)
                                                WatchEntryStore.sendVoiceEdit(this@WatchEntryActivity, vs.sessionId, item.id, 0.0)
                                                editingItem = null
                                                step = EntryStep.VOICE_REVIEW
                                            },
                                            label = { Text("Entfernen", maxLines = 1) },
                                            colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF6B1B1B), contentColor = Color.White),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedChip(
                                            onClick = {
                                                editingItem = null
                                                step = EntryStep.VOICE_REVIEW
                                            },
                                            label = { Text("← Zurück", maxLines = 1) },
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

                                    // Aufgeräumter 2-Zeilen-Kopf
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

                                    // Ruhige Kronen-Bolus-Karte mit integriertem Vorschlag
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
                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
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
                                                Text(
                                                    text = "${fmtUnits(selectedUnits)} IE",
                                                    color = Color.White,
                                                    fontSize = 22.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                val hint = when {
                                                    doseLoading -> "Berechne…"
                                                    dr != null && dr.available && dr.rounded != null -> {
                                                        if (unitsManuallyEdited && abs(selectedUnits - dr.rounded) > 0.05) {
                                                            "Tippen = Vorschlag ${fmtUnits(dr.rounded)} IE"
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
                                                colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF202731)),
                                                modifier = Modifier.size(44.dp)
                                            ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                        }
                                    }

                                    // Eine klare Hauptaktion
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

                                    // Alle Zusatzoptionen kompakt unter einem ausklappbaren Punkt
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
                                            Text(
                                                dr.summary,
                                                color = Color(0xFF9AA7B2),
                                                fontSize = 11.sp,
                                                textAlign = TextAlign.Center
                                            )
                                        }

                                        if (selectedCarbs > 0.0 && activeVoiceSessionId.isBlank()) {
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
                                }

                                EntryStep.DONE -> {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        "✓ Gespeichert",
                                        color = ACCENT_COLOR,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        lastSavedSummary,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center
                                    )
                                    Text(
                                        if (lastEntryAcked) "Synchronisiert" else "Gesendet",
                                        color = Color(0xFF8C97A3),
                                        fontSize = 11.sp
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Chip(
                                        onClick = {
                                            if (lastEntryId.isNotBlank()) {
                                                WatchEntryStore.undoEntry(this@WatchEntryActivity, lastEntryId)
                                            }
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
        // Falls Display waehrend Handy-Verarbeitung kurz abgedunkelt war, letzten State aus DataClient nachladen:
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

    override fun onDestroy() {
        WatchEntryStore.removeDoseReplyListener(doseListener)
        WatchEntryStore.removeVoiceSessionListener(voiceSessionListener)
        WatchEntryStore.removeEntryAckListener(ackListener)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reloadLocalAndRoute(intent)
    }

    private fun reloadLocalAndRoute(i: Intent?) {
        favoritesList = WatchEntryStore.loadFavorites(this)
        recentsList = WatchEntryStore.loadRecents(this)
        pinnedSlots = WatchEntryStore.loadPinnedSlots(this)
        meta = WatchEntryStore.loadMeta(this)
        nextBasal = WatchBolusTimer.loadNextBasal(this)
        launchedForSlots = false

        val favId = i?.getStringExtra(EXTRA_FAV_ID).orEmpty()
        if (favId.isNotBlank()) {
            val match = WatchEntryStore.findCatalogItemById(this, favId)
            if (match != null) {
                selectCatalogItem(match, if (match.kind == "RECENT") EntryStep.RECENTS else EntryStep.FAVORITES)
                return
            }
        }
        when (i?.getStringExtra(EXTRA_MODE).orEmpty()) {
            MODE_BOLUS -> openBolusOnly()
            MODE_FAVORITES -> step = EntryStep.FAVORITES
            MODE_RECENTS -> step = EntryStep.RECENTS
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

    private fun openBolusOnly() {
        activeVoiceSessionId = ""
        voiceSession = null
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
        activeVoiceSessionId = ""
        voiceSession = null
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
        activeVoiceSessionId = ""
        voiceSession = null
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
        activeVoiceSessionId = ""
        voiceSession = null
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

    private fun proceedFromVoiceReview(vs: WatchVoiceSessionState) {
        mealTitle = vs.title.ifBlank { "Sprach-Mahlzeit" }
        templateId = vs.baseTemplateId
        voiceText = voiceSpoken
        selectedCarbs = vs.totalCarbs
        favoriteBaseCarbs = if (vs.baseTemplateId.isNotBlank()) vs.totalCarbs else 0.0
        favoriteDefaultSea = vs.defaultSeaMin
        favoriteDefaultSplit = vs.defaultSplitSpec
        timeOffsetMin = 0
        seaMin = vs.defaultSeaMin ?: 0
        splitSpec = vs.defaultSplitSpec
        unitsManuallyEdited = false
        selectedUnits = vs.suggestedUnits ?: 0.0
        calculatedUnits = vs.suggestedUnits
        doseReply = WatchDoseReply(
            reqId = "voice_rev_${vs.rev}",
            available = vs.suggestedUnits != null,
            total = vs.suggestedUnits,
            rounded = vs.suggestedUnits,
            summary = vs.doseSummary,
            note = vs.doseNote,
            iob = vs.iob
        )
        doseLoading = false
        warningAcknowledged = false
        optionsExpanded = false
        returnStepBeforeConfirm = EntryStep.VOICE_REVIEW
        step = EntryStep.CONFIRM
    }

    private fun applyOptimisticVoiceEdit(itemId: String, newGrams: Double) {
        val cur = voiceSession ?: return
        val nextItems = if (newGrams <= 0.0) {
            cur.items.filterNot { it.id == itemId }
        } else {
            cur.items.map { it ->
                if (it.id == itemId) {
                    val cpg = if (it.grams > 0.0) it.carbs / it.grams else 0.0
                    val nextC = ((newGrams * cpg) * 10.0).roundToInt() / 10.0
                    val nextSrc = if (it.source == "FAVORITE_DEFAULT") "FAVORITE_OVERRIDE" else it.source
                    it.copy(grams = newGrams, carbs = nextC, source = nextSrc)
                } else it
            }
        }
        val nextTotal = ((nextItems.sumOf { it.carbs }) * 10.0).roundToInt() / 10.0
        voiceSession = cur.copy(items = nextItems, totalCarbs = nextTotal)
    }

    private fun navigateBack() {
        when (step) {
            EntryStep.VOICE_ITEM_EDIT -> {
                editingItem = null
                step = EntryStep.VOICE_REVIEW
            }
            EntryStep.CONFIRM -> {
                optionsExpanded = false
                step = returnStepBeforeConfirm
            }
            EntryStep.VOICE_QUESTION -> {
                val vs = voiceSession
                step = if (vs != null && vs.items.isNotEmpty()) EntryStep.VOICE_REVIEW else EntryStep.MENU
            }
            EntryStep.VOICE_REVIEW -> step = EntryStep.MENU
            EntryStep.VOICE -> {
                voiceLoading = false
                pendingVoiceOp = null
                step = if (voiceSession != null) EntryStep.VOICE_REVIEW else EntryStep.MENU
            }
            EntryStep.FAVORITES, EntryStep.RECENTS, EntryStep.CARBS -> step = EntryStep.MENU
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
            editingItem = null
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
            saveAsFavorite = saveAsFavoriteToggle
        )
        WatchEntryStore.submitEntry(this, payload)
        lastEntryId = entryId
        lastEntryAcked = false
        lastSavedSummary = buildList {
            if (selectedCarbs > 0.0) add("${mealTitle.ifBlank { "KH" }} (${fmtCarbs(selectedCarbs)} g)")
            if (selectedUnits > 0.0) add("${fmtUnits(selectedUnits)} IE")
            if (seaMin > 0 && selectedCarbs > 0.0 && selectedUnits > 0.0) add("SEA $seaMin min")
            if (saveAsFavoriteToggle && selectedCarbs > 0.0) add("★ Favorit")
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
        const val EXTRA_MODE = "entry_mode"
        const val EXTRA_FAV_ID = "entry_fav_id"
        const val MODE_MENU = "MENU"
        const val MODE_BOLUS = "BOLUS"
        const val MODE_FAVORITES = "FAVORITES"
        const val MODE_RECENTS = "RECENTS"
        const val MODE_MANAGE_SLOTS = "MANAGE_SLOTS"
        const val MODE_CARBS = "CARBS"
        const val MODE_HYPO = "HYPO"
        const val MODE_VOICE = "VOICE"
    }
}
