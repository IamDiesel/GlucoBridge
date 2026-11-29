package de.glucobridge.app.ui.journal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.glucobridge.domain.CookEstimate
import de.glucobridge.domain.PhotoStatus
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Dialog zum einmaligen Abwiegen (roh <-> gekocht/zubereitet) sowie zum Zwischenspeichern des Rohgewichts,
 * wenn das Lebensmittel noch auf dem Herd steht.
 */
@Composable
internal fun CookWeighDialog(
    foodName: String,
    rawCarbsPer100g: Double,
    currentFactor: Double? = null,
    currentRawGrams: Double? = null,
    currentCookedGrams: Double? = null,
    pendingRawGrams: Double? = null,
    estimate: CookEstimate? = null,
    hasSavedConversion: Boolean = false,
    vm: JournalViewModel? = null,
    onSaveFactor: (factor: Double, rawGrams: Double?, cookedGrams: Double?) -> Unit,
    onSavePendingRaw: ((rawGrams: Double) -> Unit)? = null,
    onDeleteFactor: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val photoStatus by produceState<PhotoStatus?>(null, vm) { value = vm?.photoStatus() }

    val startRaw = pendingRawGrams?.takeIf { it > 0.0 } ?: currentRawGrams?.takeIf { it > 0.0 }
    val startCooked = if (pendingRawGrams != null && pendingRawGrams > 0.0) null else currentCookedGrams?.takeIf { it > 0.0 }

    var rawG by remember(foodName, startRaw) { mutableStateOf(startRaw) }
    var cookedG by remember(foodName, startCooked) { mutableStateOf(startCooked) }
    var directFactor by remember(foodName, currentFactor) { mutableStateOf(currentFactor) }
    var factorKey by remember { mutableStateOf(0) }
    var showDirectFactor by remember(currentFactor, startRaw) {
        mutableStateOf(currentFactor != null && startRaw == null)
    }
    var aiBusy by remember { mutableStateOf(false) }
    var aiNote by remember { mutableStateOf<String?>(null) }

    val rVal = rawG
    val cVal = cookedG
    val fromWeights = if (rVal != null && rVal > 0.0 && cVal != null && cVal > 0.0) cVal / rVal else null
    val activeFactor = fromWeights ?: directFactor
    val validFactor = activeFactor?.takeIf { it.isFinite() && it in 0.2..8.0 }
    val cookedCarbs = validFactor?.let { (rawCarbsPer100g / it).coerceIn(0.0, 100.0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Roh ↔ Gekocht wiegen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "${foodName.ifBlank { "Lebensmittel" }} · roh ${num(rawCarbsPer100g)} g KH/100 g",
                    style = small, color = muted
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Rohgewicht aus der Packung und Gewicht nach dem Kochen eingeben – die App merkt sich die Umrechnung dauerhaft.",
                    style = small, color = muted
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(
                        "Gewicht roh",
                        rawG,
                        { rawG = it },
                        Modifier.weight(1f),
                        "g"
                    )
                    NumberField(
                        "Gewicht gekocht",
                        cookedG,
                        { cookedG = it },
                        Modifier.weight(1f),
                        "g"
                    )
                }

                if (validFactor != null && cookedCarbs != null) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                "Faktor ${String.format(Locale.GERMANY, "%.2f", validFactor)}× → gekocht ${num(cookedCarbs)} g KH / 100 g",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "(aus 100 g roh werden ${num(validFactor * 100.0)} g zubereitet)",
                                style = small, color = muted
                            )
                        }
                    }
                } else if (activeFactor != null) {
                    Spacer(Modifier.height(4.dp))
                    Text("Bitte einen plausiblen Faktor zwischen 0,2 und 8,0 eingeben.", style = small, color = MaterialTheme.colorScheme.error)
                }

                if (onSavePendingRaw != null && rVal != null && rVal > 0.0 && (cVal == null || cVal <= 0.0)) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onSavePendingRaw(rVal) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Nur Rohgewicht (${num(rVal)} g) merken")
                    }
                    Text(
                        "Praktisch während es kocht: nach dem Abgießen einfach unter „Neu“ fertigwiegen.",
                        style = small, color = muted
                    )
                }

                if (estimate != null && (fromWeights == null && validFactor == null)) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            directFactor = estimate.factor
                            showDirectFactor = true
                            factorKey++
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Richtwert übernehmen (${String.format(Locale.GERMANY, "%.2f", estimate.factor)}× · ${estimate.category})")
                    }
                }

                if (vm != null && photoStatus == PhotoStatus.READY && foodName.isNotBlank()) {
                    TextButton(
                        enabled = !aiBusy,
                        onClick = {
                            aiBusy = true
                            aiNote = null
                            scope.launch {
                                val f = vm.estimateCookFactorWithAi(foodName, rawCarbsPer100g)
                                if (f != null) {
                                    directFactor = f
                                    cookedG = null
                                    showDirectFactor = true
                                    factorKey++
                                    aiNote = "On-Device KI schätzt Faktor ${String.format(Locale.GERMANY, "%.2f", f)}× (bitte bei Gelegenheit nachwiegen)."
                                } else {
                                    aiNote = "KI konnte für „$foodName“ keinen Faktor schätzen."
                                }
                                aiBusy = false
                            }
                        }
                    ) { Text(if (aiBusy) "Frage On-Device KI …" else "✨ Faktor mit KI schätzen") }
                }
                aiNote?.let { Text(it, style = small, color = muted) }

                if (!showDirectFactor) {
                    TextButton(onClick = { showDirectFactor = true }) { Text("Faktor direkt eingeben") }
                } else {
                    Spacer(Modifier.height(4.dp))
                    key(factorKey) {
                        NumberField(
                            "Garfaktor (gekocht / roh)",
                            directFactor,
                            { directFactor = it; if (it != null) cookedG = null },
                            Modifier.fillMaxWidth(),
                            "×"
                        )
                    }
                }

                if (hasSavedConversion && onDeleteFactor != null) {
                    TextButton(onClick = onDeleteFactor) {
                        Text("Gespeicherte Umrechnung löschen", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = validFactor != null,
                onClick = {
                    if (validFactor != null) {
                        onSaveFactor(validFactor, rVal?.takeIf { it > 0.0 }, cVal?.takeIf { it > 0.0 })
                    }
                }
            ) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}
