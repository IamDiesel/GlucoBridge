package de.glucobridge.app.ui.journal

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.BasalSchedulePlanner
import de.glucobridge.domain.BolusSafetyEvaluator
import de.glucobridge.domain.BolusSplitSpec
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.Journal
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PlannedBolusStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.roundToInt

/** Ein geplanter Folge-Teil im UI-Entwurf eines Split-Bolus. */
internal data class SplitDraftPart(
    val id: String,
    val units: Double?,
    val delayMin: Int,
    val reminder: Boolean = true,
    val unitsKey: Int = 0
)

/**
 * Schmale Live-Leiste fuer offene SEA- und Split-Bolus-Timer (nur sichtbar, solange mindestens
 * ein Timer aktiv ist).
 */
@Composable
internal fun ActiveBolusTimersBar(
    plannedBoluses: List<PlannedBolus>,
    onOpen: (PlannedBolus) -> Unit,
    modifier: Modifier = Modifier
) {
    val pending = remember(plannedBoluses) {
        plannedBoluses.filter { it.status == PlannedBolusStatus.PENDING }.sortedBy { it.plannedTime }
    }
    if (pending.isEmpty()) return

    val now by produceState(System.currentTimeMillis(), pending) {
        while (true) {
            value = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    val next = pending.first()
    val remMin = ((next.plannedTime - now) / 60_000.0).roundToInt()
    val due = remMin <= 0
    val title = when (next.kind) {
        PlannedBolusKind.SEA_EAT ->
            if (due) "SEA abgelaufen – jetzt essen!" else "SEA: essen in $remMin min (${clock(next.plannedTime)})"
        PlannedBolusKind.BASAL -> {
            val remText = when {
                due -> "jetzt fällig (${clock(next.plannedTime)})"
                remMin >= 60 -> "in ${remMin / 60} h ${remMin % 60} min (${clock(next.plannedTime)})"
                else -> "in $remMin min (${clock(next.plannedTime)})"
            }
            "Basisinsulin: ${num(next.units)} IE · $remText"
        }
        PlannedBolusKind.SPLIT_BOLUS -> {
            val remText = when {
                due -> "jetzt fällig (${clock(next.plannedTime)})"
                remMin >= 60 -> "in ${remMin / 60} h ${remMin % 60} min (${clock(next.plannedTime)})"
                else -> "in $remMin min (${clock(next.plannedTime)})"
            }
            "Bolus ${next.partIndex}/${next.partTotal}: ${num(next.units)} IE · $remText"
        }
    }
    val sub = buildString {
        if (next.mealTitle.isNotBlank()) append(next.mealTitle)
        if (pending.size > 1) {
            if (isNotEmpty()) append(" · ")
            append("+${pending.size - 1} weitere")
        }
    }

    Surface(
        color = if (due) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth().clickable { onOpen(next) }
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (due) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                )
                if (sub.isNotBlank()) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (due) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            Text(
                if (due) "Prüfen ›" else "Öffnen ›",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (due) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

/**
 * Pruef- & Bestaetigungs-Blatt fuer faellige oder vorzeitige SEA- / Split-Bolus-Timer.
 * Warnt explizit bei veraltetem, fehlendem, unplausiblem, niedrigem oder fallendem CGM-Wert.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BolusConfirmDialog(
    planned: PlannedBolus,
    vm: JournalViewModel,
    journal: Journal,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val glucoseState by vm.glucoseState.collectAsStateWithLifecycle()
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis(), planned.id) {
        while (true) {
            value = System.currentTimeMillis()
            delay(15_000L)
        }
    }
    var units by remember(planned.id) { mutableStateOf<Double?>(planned.units.takeIf { it > 0.0 }) }
    var unitsKey by remember(planned.id) { mutableIntStateOf(0) }
    var refreshing by remember(planned.id) { mutableStateOf(false) }

    val content = glucoseState as? GlucoseState.Content
    val safety = remember(content, glucoseSettings.target.lowMgDl, now) {
        BolusSafetyEvaluator.evaluate(content, glucoseSettings.target.lowMgDl, now)
    }
    val step = planned.penStep.takeIf { it > 0.0 } ?: journal.therapy.penStep.takeIf { it > 0.0 } ?: 1.0
    val unit = glucoseSettings.unit
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            if (planned.kind == PlannedBolusKind.SEA_EAT) {
                Text("SEA abgelaufen – jetzt essen", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (planned.mealTitle.isNotBlank()) {
                    Text(planned.mealTitle, style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                Text("Geplant für ${clock(planned.plannedTime)}", style = small, color = muted)
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = { vm.confirmPlannedBolus(planned.id, 0.0); onDismiss() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("✓ Jetzt essen") }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.snoozePlannedBolus(planned.id, 5); onDismiss() },
                        modifier = Modifier.weight(1f)
                    ) { Text("+5 min") }
                    OutlinedButton(
                        onClick = { vm.skipPlannedBolus(planned.id); onDismiss() },
                        modifier = Modifier.weight(1f)
                    ) { Text("Auslassen") }
                }
            } else {
                val isBasal = planned.kind == PlannedBolusKind.BASAL
                val showSafetyBlock = !isBasal && safety.hasWarning
                val snoozeMin = if (isBasal) glucoseSettings.basalReminderSnoozeMin else glucoseSettings.bolusTimerSnoozeMin
                Text(
                    if (isBasal) {
                        planned.mealTitle.ifBlank { "Basisinsulin" }
                    } else {
                        "Bolus ${planned.partIndex}/${planned.partTotal}" +
                            (planned.mealTitle.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text("Geplant für ${clock(planned.plannedTime)}", style = small, color = muted)
                Spacer(Modifier.height(10.dp))

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val gText = safety.glucoseMgDl?.let { g ->
                                "${formatGlucose(g, unit)} ${unitLabel(unit)} ${trendArrow(safety.trend)}".trim()
                            } ?: "Kein aktueller Messwert"
                            Text("Aktuell: $gText", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            val ageTxt = safety.readingAgeMin?.let { "Messwert vor $it min" } ?: "Verbindung/Sensor prüfen"
                            val iob = vm.activeInsulin(now)
                            val iobTxt = if (!isBasal && iob > 0.05) " · aktiv ${num(iob)} IE" else ""
                            Text("$ageTxt$iobTxt", style = small, color = muted)
                        }
                        if (refreshing) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(8.dp))
                        } else {
                            TextButton(onClick = {
                                scope.launch {
                                    refreshing = true
                                    try { vm.refreshGlucoseForConfirm() } finally { refreshing = false }
                                }
                            }) { Text("↻ Prüfen") }
                        }
                    }
                }

                if (showSafetyBlock) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = if (safety.isCritical) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                "⚠️ Sicherheitshinweis vor dem 2. Bolus",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (safety.isCritical) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                safety.summary,
                                style = small,
                                color = if (safety.isCritical) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                androidx.compose.runtime.key(unitsKey) {
                    NumberField(
                        if (isBasal) "Basaldosis" else "Dosis für Teil ${planned.partIndex}",
                        units,
                        { units = it },
                        Modifier.fillMaxWidth(),
                        "IE"
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = {
                        val cur = units ?: planned.units
                        units = (((cur - step) / step).roundToInt() * step).coerceAtLeast(step)
                        unitsKey++
                    }, modifier = Modifier.weight(1f)) { Text("− ${num(step)} IE") }
                    OutlinedButton(onClick = {
                        val cur = units ?: planned.units
                        units = (((cur + step) / step).roundToInt() * step).coerceAtMost(60.0)
                        unitsKey++
                    }, modifier = Modifier.weight(1f)) { Text("+ ${num(step)} IE") }
                }

                Spacer(Modifier.height(14.dp))
                val chosen = units ?: 0.0
                val ctx = LocalContext.current
                val matchedDose = if (isBasal) {
                    remember(planned.id, planned.plannedTime, journal.doses) {
                        BasalSchedulePlanner.findMatchingBasalDose(planned.plannedTime, journal.doses)
                    }
                } else null
                var showAlreadyTaken by remember(planned.id) { mutableStateOf(false) }
                var retroTimeMs by remember(planned.id) { mutableLongStateOf(System.currentTimeMillis() - 60L * 60_000L) }

                if (isBasal && matchedDose != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Bereits gespritztes Basisinsulin gefunden",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                "${num(matchedDose.units)} IE um ${clock(matchedDose.time)}",
                                style = small,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Button(
                                onClick = {
                                    vm.markBasalAlreadyTaken(planned.id, existingDoseId = matchedDose.id)
                                    onDismiss()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("✓ Zuordnen & Erinnerung beenden")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                Button(
                    enabled = chosen > 0.0,
                    colors = if (showSafetyBlock) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    } else ButtonDefaults.buttonColors(),
                    onClick = { vm.confirmPlannedBolus(planned.id, chosen); onDismiss() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (showSafetyBlock) "Trotzdem ${num(chosen)} IE gespritzt" else "✓ Jetzt ${num(chosen)} IE gespritzt")
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.snoozePlannedBolus(planned.id, snoozeMin); onDismiss() },
                        modifier = Modifier.weight(1f)
                    ) { Text("+$snoozeMin min") }
                    OutlinedButton(
                        onClick = { vm.skipPlannedBolus(planned.id); onDismiss() },
                        modifier = Modifier.weight(1f)
                    ) { Text(if (isBasal) "Heute auslassen" else "Auslassen") }
                }

                if (isBasal) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { showAlreadyTaken = !showAlreadyTaken },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (showAlreadyTaken) "Bereits gespritzt ausblenden ▴" else "✓ Bereits gespritzt (Uhrzeit & Menge) ▾")
                    }
                    if (showAlreadyTaken) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Wann wurde das Basisinsulin gespritzt?", style = small, fontWeight = FontWeight.SemiBold)
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        30 to "vor 30 min",
                                        60 to "vor 1 h",
                                        120 to "vor 2 h",
                                        180 to "vor 3 h",
                                        240 to "vor 4 h"
                                    ).forEach { (mins, label) ->
                                        val target = System.currentTimeMillis() - mins * 60_000L
                                        val selected = kotlin.math.abs(retroTimeMs - target) < 120_000L
                                        FilterChip(
                                            selected = selected,
                                            onClick = { retroTimeMs = System.currentTimeMillis() - mins * 60_000L },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        val cal = Calendar.getInstance().apply { timeInMillis = retroTimeMs }
                                        TimePickerDialog(
                                            ctx,
                                            { _, h, m ->
                                                val nowMs = System.currentTimeMillis()
                                                val nextCal = Calendar.getInstance().apply {
                                                    timeInMillis = nowMs
                                                    set(Calendar.HOUR_OF_DAY, h)
                                                    set(Calendar.MINUTE, m)
                                                    set(Calendar.SECOND, 0)
                                                    set(Calendar.MILLISECOND, 0)
                                                    if (timeInMillis > nowMs + 15L * 60_000L) {
                                                        add(Calendar.DAY_OF_YEAR, -1)
                                                    }
                                                }
                                                retroTimeMs = nextCal.timeInMillis
                                            },
                                            cal.get(Calendar.HOUR_OF_DAY),
                                            cal.get(Calendar.MINUTE),
                                            true
                                        ).show()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Uhrzeit wählen: ${clock(retroTimeMs)}")
                                }
                                Button(
                                    enabled = chosen > 0.0,
                                    onClick = {
                                        vm.markBasalAlreadyTaken(
                                            id = planned.id,
                                            units = chosen,
                                            takenAtMs = retroTimeMs,
                                            logDose = true
                                        )
                                        onDismiss()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("✓ Rückwirkend (${num(chosen)} IE um ${clock(retroTimeMs)}) speichern")
                                }
                                TextButton(
                                    onClick = {
                                        vm.markBasalAlreadyTaken(planned.id, logDose = false)
                                        onDismiss()
                                    },
                                    modifier = Modifier.align(Alignment.CenterHorizontally)
                                ) {
                                    Text("Nur als erledigt abhaken (ohne Eintrag)")
                                }
                            }
                        }
                    }
                }
            }
            if (planned.kind != PlannedBolusKind.BASAL) {
                TextButton(
                    onClick = { vm.cancelPlannedBolus(planned.id); onDismiss() },
                    modifier = Modifier.align(Alignment.End)
                ) { Text("Timer entfernen", color = MaterialTheme.colorScheme.error) }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/**
 * Auswahl des Spritz-Ess-Abstands (SEA) inkl. frei waehlbarer Minuten und optionalem Ess-Timer.
 */
@Composable
internal fun SeaTimingSelector(
    leadMin: Int,
    forwardMode: Boolean,
    seaTimerEnabled: Boolean,
    mealBaseTimeMs: Long,
    onLeadChange: (Int) -> Unit,
    onForwardModeChange: (Boolean) -> Unit,
    onSeaTimerChange: (Boolean) -> Unit
) {
    var customOpen by remember { mutableStateOf(false) }
    var customMin by remember(leadMin) { mutableStateOf<Double?>(leadMin.toDouble()) }
    var customKey by remember { mutableIntStateOf(0) }
    val presets = listOf(-15, 0, 10, 15, 20, 30)
    val allChips = (presets + leadMin).distinct().sorted()

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        allChips.forEach { m ->
            FilterChip(
                selected = leadMin == m && !customOpen,
                onClick = {
                    customOpen = false
                    onLeadChange(m)
                },
                label = {
                    Text(if (m == 0) "zum Essen" else if (m > 0) "$m min davor" else "${-m} min danach")
                }
            )
        }
        FilterChip(
            selected = customOpen || leadMin !in presets,
            onClick = {
                customOpen = !customOpen
                if (customOpen) { customMin = leadMin.toDouble(); customKey++ }
            },
            label = { Text("Eigene") }
        )
    }

    if (customOpen) {
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.runtime.key(customKey) {
                NumberField(
                    label = "SEA (+ davor)",
                    value = customMin,
                    onChange = { v ->
                        customMin = v
                        val rounded = (v ?: 0.0).roundToInt().coerceIn(-30, 90)
                        onLeadChange(rounded)
                    },
                    modifier = Modifier.weight(1f),
                    suffix = "min"
                )
            }
            TextButton(onClick = { customOpen = false }) { Text("OK") }
        }
    }

    if (leadMin > 0) {
        Spacer(Modifier.height(4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = forwardMode,
                onClick = { onForwardModeChange(true) },
                label = { Text("Jetzt spritzen → essen in $leadMin min") }
            )
            FilterChip(
                selected = !forwardMode,
                onClick = { onForwardModeChange(false) },
                label = { Text("Schon vorab / rückwirkend") }
            )
        }
        if (forwardMode) {
            val eatAt = System.currentTimeMillis() + leadMin * 60_000L
            FilterChip(
                selected = seaTimerEnabled,
                onClick = { onSeaTimerChange(!seaTimerEnabled) },
                label = {
                    Text(if (seaTimerEnabled) "⏱ Ess-Timer um ${clock(eatAt)} aktiv" else "Ohne Ess-Timer")
                }
            )
        } else {
            val doseAt = mealBaseTimeMs - leadMin * 60_000L
            Text(
                "Bolus wird auf ${clock(doseAt)} (vor dem Essen um ${clock(mealBaseTimeMs)}) datiert.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Einklappbarer Split-Bolus-Editor fuer beliebig viele Teile inkl. FPE-Orientierung und Erinnerungs-Timer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SplitBolusEditorSection(
    splitEnabled: Boolean,
    onSplitEnabledChange: (Boolean) -> Unit,
    part1Units: Double?,
    onPart1Change: (Double?) -> Unit,
    followUps: List<SplitDraftPart>,
    onFollowUpsChange: (List<SplitDraftPart>) -> Unit,
    penStep: Double,
    mealTimeMs: Long,
    fpe: Double?,
    carbFactor: Double?,
    newPartId: () -> String
) {
    val step = penStep.takeIf { it > 0.0 } ?: 1.0
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val currentTotal = (part1Units ?: 0.0) + if (splitEnabled) followUps.sumOf { it.units ?: 0.0 } else 0.0

    fun applyPreset(firstPct: Int, delayMin: Int = 120) {
        val baseTotal = currentTotal.takeIf { it > 0.0 } ?: step
        val parts = BolusSplitSpec.splitUnits(baseTotal, listOf(firstPct, 100 - firstPct), step)
        onPart1Change(parts.getOrElse(0) { baseTotal })
        val p2 = parts.getOrElse(1) { 0.0 }.takeIf { it > 0.0 }
        val existingId = followUps.firstOrNull()?.id ?: newPartId()
        onFollowUpsChange(
            listOf(
                SplitDraftPart(
                    id = existingId,
                    units = p2 ?: step,
                    delayMin = delayMin,
                    reminder = true,
                    unitsKey = (followUps.firstOrNull()?.unitsKey ?: 0) + 1
                )
            )
        )
        onSplitEnabledChange(true)
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = splitEnabled,
            onClick = {
                if (!splitEnabled) {
                    if (followUps.isEmpty()) applyPreset(60, 120) else onSplitEnabledChange(true)
                } else {
                    // Zurueck auf Einzelbolus: Gesamtsumme wieder in Teil 1 legen.
                    val summed = currentTotal.takeIf { it > 0.0 }
                    onPart1Change(summed)
                    onSplitEnabledChange(false)
                }
            },
            label = {
                Text(
                    if (splitEnabled) "Aufteilen (${1 + followUps.size} Teile)"
                    else "Bolus aufteilen (Split)"
                )
            }
        )
        if (fpe != null && fpe >= 1.5 && !splitEnabled) {
            Text("${num(fpe)} FPE", style = small, color = MaterialTheme.colorScheme.primary)
        }
    }

    if (splitEnabled) {
        Spacer(Modifier.height(6.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(50, 60, 70).forEach { pct ->
                        OutlinedButton(onClick = { applyPreset(pct) }) {
                            Text("$pct/${100 - pct}")
                        }
                    }
                }

                if (fpe != null && fpe >= 1.5) {
                    val fpeKh = (fpe * 10.0).roundToInt()
                    val fpeUnits = carbFactor?.takeIf { it > 0.0 }?.let { cf ->
                        (((fpe * cf) / step).roundToInt() * step).coerceAtLeast(step)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Info: ${num(fpe)} FPE (≈ $fpeKh g KH" +
                                (fpeUnits?.let { " · rechnerisch ~${num(it)} IE)" } ?: ")"),
                            style = small,
                            color = muted,
                            modifier = Modifier.weight(1f)
                        )
                        if (fpeUnits != null) {
                            OutlinedButton(onClick = {
                                val next = if (followUps.isEmpty()) {
                                    listOf(SplitDraftPart(newPartId(), fpeUnits, 120, true, 1))
                                } else {
                                    followUps.mapIndexed { idx, p ->
                                        if (idx == 0) p.copy(units = fpeUnits, unitsKey = p.unitsKey + 1) else p
                                    }
                                }
                                onFollowUpsChange(next)
                            }) { Text("+ ${num(fpeUnits)} IE") }
                        }
                    }
                }

                HorizontalDivider()
                followUps.forEachIndexed { idx, part ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            androidx.compose.runtime.key(part.unitsKey) {
                                NumberField(
                                    label = "Teil ${idx + 2} (später)",
                                    value = part.units,
                                    onChange = { v ->
                                        onFollowUpsChange(followUps.mapIndexed { k, old -> if (k == idx) old.copy(units = v) else old })
                                    },
                                    modifier = Modifier.weight(1f),
                                    suffix = "IE"
                                )
                            }
                            TextButton(onClick = {
                                val remaining = followUps.filterIndexed { k, _ -> k != idx }
                                onFollowUpsChange(remaining)
                                if (remaining.isEmpty()) onSplitEnabledChange(false)
                            }) { Text("✕") }
                        }
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(60 to "+1 h", 90 to "+1,5 h", 120 to "+2 h", 150 to "+2,5 h", 180 to "+3 h").forEach { (m, lbl) ->
                                FilterChip(
                                    selected = part.delayMin == m,
                                    onClick = {
                                        onFollowUpsChange(followUps.mapIndexed { k, old -> if (k == idx) old.copy(delayMin = m) else old })
                                    },
                                    label = { Text(lbl) }
                                )
                            }
                        }
                        val targetMs = mealTimeMs + part.delayMin * 60_000L
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Um ${clock(targetMs)} (Essen + ${part.delayMin} min)", style = small, color = muted, modifier = Modifier.weight(1f))
                            FilterChip(
                                selected = part.reminder,
                                onClick = {
                                    onFollowUpsChange(followUps.mapIndexed { k, old -> if (k == idx) old.copy(reminder = !old.reminder) else old })
                                },
                                label = { Text(if (part.reminder) "⏱ Timer an" else "Ohne Timer") }
                            )
                        }
                    }
                    HorizontalDivider()
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        val lastDelay = followUps.lastOrNull()?.delayMin ?: 120
                        val nextUnits = (followUps.lastOrNull()?.units ?: step).coerceAtLeast(step)
                        onFollowUpsChange(followUps + SplitDraftPart(newPartId(), nextUnits, (lastDelay + 60).coerceAtMost(360), true))
                    }) { Text("+ Weiterer Teil") }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Gesamt: ${num(currentTotal)} IE (${1 + followUps.count { (it.units ?: 0.0) > 0.0 }} Teile)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private fun trendArrow(t: Trend): String = when (t) {
    Trend.RISING_QUICK -> "↑"
    Trend.RISING -> "↗"
    Trend.STABLE -> "→"
    Trend.FALLING -> "↘"
    Trend.FALLING_QUICK -> "↓"
    Trend.UNKNOWN -> ""
}
