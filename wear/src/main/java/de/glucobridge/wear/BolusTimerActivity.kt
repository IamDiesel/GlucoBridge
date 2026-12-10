package de.glucobridge.wear

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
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
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.Trend
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val CROWN_PX_PER_STEP = 34f

/**
 * Moderne Wear-OS-Ansicht fuer Basisinsulin-, Split-Bolus- & SEA-Erinnerungen:
 *  - Drehrad / Krone aendert die Dosis in penStep-Schritten mit Haptik
 *  - Vollbreite Wear-Chips (nie abgeschnitten), grosser Haupt-Button direkt im ersten Blickfeld
 *  - Basal-Untermenue "Bereits gespritzt" (zuordnen oder rueckwirkend buchen)
 *  - Schliesst sich automatisch, sobald der Termin auf dem Handy bestaetigt/erledigt wird
 */
class BolusTimerActivity : ComponentActivity() {
    private var alert by mutableStateOf<WatchBolusAlert?>(null)
    private var selectedUnits by mutableDoubleStateOf(0.0)
    private var warningAcknowledged by mutableStateOf(false)
    private var alreadyTakenMode by mutableStateOf(false)

    private val clearListener: (String?) -> Unit = { clearedId ->
        val curId = alert?.id
        if (clearedId == null || curId == null || clearedId == curId) {
            finish()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchBolusTimer.addClearListener(clearListener)
        loadAlert(intent?.getStringExtra(WatchBolusTimer.EXTRA_TIMER_ID))

        setContent {
            val haptic = LocalHapticFeedback.current
            val view = LocalView.current
            val scrollState = rememberScrollState()
            val focusRequester = remember { FocusRequester() }
            val rotaryRest = remember { floatArrayOf(0f) }

            LaunchedEffect(alert?.id, alreadyTakenMode) {
                runCatching { focusRequester.requestFocus() }
            }

            MaterialTheme {
                val a = alert
                Scaffold(
                    timeText = { TimeText() },
                    positionIndicator = { PositionIndicator(scrollState = scrollState) }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black)
                            .onRotaryScrollEvent { ev ->
                                val cur = a ?: return@onRotaryScrollEvent false
                                if (alreadyTakenMode || cur.kind == "SEA_EAT") return@onRotaryScrollEvent false
                                val step = cur.penStep.takeIf { it > 0.0 } ?: 1.0
                                rotaryRest[0] += ev.verticalScrollPixels
                                val steps = (rotaryRest[0] / CROWN_PX_PER_STEP).toInt()
                                if (steps != 0) {
                                    rotaryRest[0] -= steps * CROWN_PX_PER_STEP
                                    // Krone nach rechts/oben -> Dosis erhoehen; nach links/unten -> reduzieren
                                    val delta = -steps * step
                                    val updated = (((selectedUnits + delta) / step).roundToInt() * step).coerceIn(step, 60.0)
                                    if (updated != selectedUnits) {
                                        selectedUnits = updated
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
                            if (a == null) {
                                Spacer(Modifier.height(24.dp))
                                Text(
                                    "Kein aktiver Timer",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(6.dp))
                                Chip(
                                    onClick = { finish() },
                                    label = { Text("Schließen", maxLines = 1) },
                                    colors = ChipDefaults.secondaryChipColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else if (a.kind == "SEA_EAT") {
                                Box(
                                    modifier = Modifier
                                        .background(Color(0xFF1B3520), RoundedCornerShape(50))
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        "SEA abgelaufen",
                                        color = Color(0xFF81C784),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    "Jetzt essen!",
                                    color = Color.White,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                                if (a.mealTitle.isNotBlank()) {
                                    Text(
                                        a.mealTitle,
                                        color = Color(0xFFCFD8DC),
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Chip(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        WatchBolusTimer.sendActionToPhone(this@BolusTimerActivity, a.id, "TAKE", 0.0)
                                        finish()
                                    },
                                    label = { Text("✓ Jetzt essen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                    colors = ChipDefaults.chipColors(
                                        backgroundColor = Color(0xFF2E7D32),
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Chip(
                                    onClick = {
                                        WatchBolusTimer.sendActionToPhone(this@BolusTimerActivity, a.id, "SNOOZE", 0.0, snoozeMin = 5)
                                        finish()
                                    },
                                    label = { Text("⏰ +5 min später", maxLines = 1) },
                                    colors = ChipDefaults.secondaryChipColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedChip(
                                    onClick = {
                                        WatchBolusTimer.sendActionToPhone(this@BolusTimerActivity, a.id, "SKIP", 0.0)
                                        finish()
                                    },
                                    label = { Text("Auslassen", maxLines = 1) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else if (alreadyTakenMode && a.kind == "BASAL") {
                                val step = a.penStep.takeIf { it > 0.0 } ?: 1.0
                                Text(
                                    "Bereits gespritzt (${fmtUnits(selectedUnits)} IE)",
                                    color = Color(0xFF81C784),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    "Zeitpunkt wählen oder schon eingetragenes Basal zuordnen:",
                                    color = Color(0xFFB0BEC5),
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center
                                )
                                Chip(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        WatchBolusTimer.sendActionToPhone(
                                            this@BolusTimerActivity,
                                            a.id,
                                            "ALREADY_TAKEN",
                                            selectedUnits,
                                            logDose = false
                                        )
                                        finish()
                                    },
                                    label = {
                                        Text(
                                            "✓ Schon eingetragen",
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                    },
                                    secondaryLabel = { Text("Nur Erinnerung beenden", maxLines = 1) },
                                    colors = ChipDefaults.chipColors(
                                        backgroundColor = Color(0xFF1F3A26),
                                        contentColor = Color.White,
                                        secondaryContentColor = Color(0xFFB9F6CA)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                listOf(
                                    30L * 60_000L to "Vor 30 min",
                                    60L * 60_000L to "Vor 1 h",
                                    120L * 60_000L to "Vor 2 h",
                                    180L * 60_000L to "Vor 3 h",
                                    240L * 60_000L to "Vor 4 h"
                                ).forEach { (offsetMs, label) ->
                                    val unitsRounded = ((selectedUnits / step).roundToInt() * step).coerceAtLeast(step)
                                    Chip(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            WatchBolusTimer.sendActionToPhone(
                                                this@BolusTimerActivity,
                                                a.id,
                                                "ALREADY_TAKEN",
                                                unitsRounded,
                                                takenAtMs = System.currentTimeMillis() - offsetMs,
                                                logDose = true
                                            )
                                            finish()
                                        },
                                        label = { Text("$label (${fmtUnits(unitsRounded)} IE)", maxLines = 1) },
                                        colors = ChipDefaults.secondaryChipColors(),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                OutlinedChip(
                                    onClick = { alreadyTakenMode = false },
                                    label = { Text("← Zurück", maxLines = 1) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                val isBasal = a.kind == "BASAL"
                                val timeStr = clock(a.plannedTime)
                                val pillBg = when {
                                    isBasal -> Color(0xFF1B3322)
                                    a.critical -> Color(0xFF3E1818)
                                    a.hasWarning -> Color(0xFF3B2E12)
                                    else -> Color(0xFF182940)
                                }
                                val pillFg = when {
                                    isBasal -> Color(0xFF81C784)
                                    a.critical -> Color(0xFFEF5350)
                                    a.hasWarning -> Color(0xFFFFCA28)
                                    else -> Color(0xFF8AB4F8)
                                }
                                val headTitle = when {
                                    isBasal && a.isUpcoming -> "Basal · geplant $timeStr"
                                    isBasal -> "Basisinsulin · $timeStr"
                                    else -> "Bolus ${a.partIndex}/${a.partTotal} · $timeStr"
                                }

                                Box(
                                    modifier = Modifier
                                        .background(pillBg, RoundedCornerShape(50))
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = headTitle,
                                        color = pillFg,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (a.mealTitle.isNotBlank()) {
                                    Text(
                                        text = a.mealTitle,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val gLine = if (a.glucoseMgDl > 0) {
                                    val age = if (a.readingAgeMin >= 0) " · vor ${a.readingAgeMin} min" else ""
                                    "${fmtGlucose(a.glucoseMgDl, a.unit)} ${arrow(a.trend)}$age"
                                } else {
                                    "Kein aktueller Messwert"
                                }
                                Text(
                                    text = gLine,
                                    color = if (a.hasWarning) Color(0xFFFFCA28) else Color(0xFFB0BEC5),
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )

                                if (a.hasWarning && a.warningText.isNotBlank()) {
                                    Text(
                                        text = "⚠️ ${a.warningText}",
                                        color = if (a.critical) Color(0xFFFF8A80) else Color(0xFFFFE082),
                                        fontSize = 11.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Color(0xFF2B1A1A), RoundedCornerShape(12.dp))
                                            .border(1.dp, Color(0xFF5C2B2B), RoundedCornerShape(12.dp))
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }

                                // Moderne Dosis-Steuerkarte mit grossen +/- Kreisen & Kronen-Steuerung
                                val step = a.penStep.takeIf { it > 0.0 } ?: 1.0
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF14191D), RoundedCornerShape(22.dp))
                                        .border(BorderStroke(1.dp, Color(0xFF263238)), RoundedCornerShape(22.dp))
                                        .padding(horizontal = 8.dp, vertical = 8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Button(
                                            onClick = {
                                                selectedUnits = (((selectedUnits - step) / step).roundToInt() * step).coerceAtLeast(step)
                                            },
                                            colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF263238)),
                                            modifier = Modifier.size(44.dp)
                                        ) {
                                            Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = "${fmtUnits(selectedUnits)} IE",
                                                color = Color.White,
                                                fontSize = 22.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "⟳ Krone",
                                                color = Color(0xFF90A4AE),
                                                fontSize = 10.sp
                                            )
                                        }
                                        Button(
                                            onClick = {
                                                selectedUnits = (((selectedUnits + step) / step).roundToInt() * step).coerceAtMost(60.0)
                                            },
                                            colors = ButtonDefaults.secondaryButtonColors(backgroundColor = Color(0xFF263238)),
                                            modifier = Modifier.size(44.dp)
                                        ) {
                                            Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                    }
                                }

                                // Primaerer Aktions-Chip (immer vollbreit, hoher Kontrast)
                                if (a.hasWarning && !warningAcknowledged) {
                                    Chip(
                                        onClick = { warningAcknowledged = true },
                                        label = { Text("⚠️ Warnung prüfen & spritzen", fontWeight = FontWeight.Bold, maxLines = 1) },
                                        colors = ChipDefaults.chipColors(
                                            backgroundColor = Color(0xFFB71C1C),
                                            contentColor = Color.White
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    val primaryColor = when {
                                        a.hasWarning -> Color(0xFFB71C1C)
                                        isBasal -> Color(0xFF2E7D32)
                                        else -> Color(0xFF1565C0)
                                    }
                                    Chip(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            WatchBolusTimer.sendActionToPhone(this@BolusTimerActivity, a.id, "TAKE", selectedUnits)
                                            finish()
                                        },
                                        label = {
                                            Text(
                                                if (a.hasWarning) "✓ Ja, ${fmtUnits(selectedUnits)} IE gespritzt"
                                                else "✓ ${fmtUnits(selectedUnits)} IE gespritzt",
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1
                                            )
                                        },
                                        colors = ChipDefaults.chipColors(
                                            backgroundColor = primaryColor,
                                            contentColor = Color.White
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (warningAcknowledged) {
                                        OutlinedChip(
                                            onClick = { warningAcknowledged = false },
                                            label = { Text("Zurück", maxLines = 1) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }

                                if (!a.isUpcoming) {
                                    Chip(
                                        onClick = {
                                            WatchBolusTimer.sendActionToPhone(
                                                this@BolusTimerActivity,
                                                a.id,
                                                "SNOOZE",
                                                selectedUnits,
                                                snoozeMin = a.snoozeMin
                                            )
                                            finish()
                                        },
                                        label = { Text("⏰ +${a.snoozeMin} min später", maxLines = 1) },
                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF222A30)),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                if (isBasal) {
                                    Chip(
                                        onClick = { alreadyTakenMode = true },
                                        label = { Text("✓ Bereits gespritzt", maxLines = 1) },
                                        secondaryLabel = { Text("Zuordnen / Uhrzeit wählen", maxLines = 1) },
                                        colors = ChipDefaults.secondaryChipColors(backgroundColor = Color(0xFF1D2922)),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                OutlinedChip(
                                    onClick = {
                                        WatchBolusTimer.sendActionToPhone(this@BolusTimerActivity, a.id, "SKIP", 0.0)
                                        finish()
                                    },
                                    label = { Text(if (isBasal) "Heute auslassen" else "Auslassen", maxLines = 1) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        WatchBolusTimer.removeClearListener(clearListener)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        loadAlert(intent.getStringExtra(WatchBolusTimer.EXTRA_TIMER_ID))
    }

    private fun loadAlert(timerId: String?) {
        val loaded = WatchBolusTimer.alertForTimer(this, timerId)
        alert = loaded
        selectedUnits = loaded?.units ?: 0.0
        warningAcknowledged = false
        alreadyTakenMode = false
    }

    private fun clock(ts: Long): String =
        if (ts <= 0L) "--:--" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

    private fun fmtUnits(u: Double): String =
        String.format(Locale.GERMANY, if (u % 1.0 == 0.0) "%.0f" else "%.1f", u)

    private fun fmtGlucose(mgdl: Int, unit: String): String =
        if (unit == GlucoseUnit.MMOL_L.name) String.format(Locale.GERMANY, "%.1f", mgdl / 18.0182) else mgdl.toString()

    private fun arrow(trend: String): String = when (runCatching { Trend.valueOf(trend) }.getOrDefault(Trend.UNKNOWN)) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }
}
