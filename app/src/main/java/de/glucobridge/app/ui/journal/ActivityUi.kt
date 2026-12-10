package de.glucobridge.app.ui.journal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityTracker

/* Bewegung im Tagebuch: Eintraege kommen von der Uhr (Training, Schlaf, Gehen) oder von Hand. */

/** Zweite Zeile eines Bewegungs-Eintrags in der Tagesliste. */
internal fun activityDetail(a: ActivityEvent): String = listOfNotNull(
    if (a.ongoing) "läuft" else null,
    if (a.avgHr > 0) "Puls Ø ${a.avgHr}" + (if (a.maxHr > 0) ", max ${a.maxHr}" else "") else null,
    if (ActivityTracker.isFromWatch(a)) "von der Uhr" else null
).joinToString(" · ")

/** Bewegung von Hand eintragen oder einen Eintrag der Uhr nachbessern (Art, Beginn, Dauer) bzw. loeschen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityDialog(
    event: ActivityEvent, isNew: Boolean,
    onSave: (ActivityEvent) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit
) {
    var type by remember(event.id) { mutableStateOf(event.type) }
    var start by remember(event.id) { mutableStateOf(event.start) }
    var minutes by remember(event.id) { mutableStateOf<Double?>(if (event.end > event.start) (event.end - event.start) / 60_000.0 else null) }
    var confirmDelete by remember(event.id) { mutableStateOf(false) }
    val m = minutes
    // Ein laufender Eintrag der Uhr darf ohne Dauer bleiben - die Uhr beendet ihn.
    val valid = type.isNotBlank() && (m == null && event.ongoing && !isNew || m != null && m > 0.0 && m <= 24 * 60)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(
                if (isNew) "Bewegung eintragen" else "Bewegung bearbeiten",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = type, onValueChange = { type = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Art (z. B. Spaziergang, Kickboxen)") }
                )
                Spacer(Modifier.height(10.dp))
                Text("Beginn", style = MaterialTheme.typography.bodySmall)
                TimeRow(start) { start = it }
                Spacer(Modifier.height(10.dp))
                NumberField("Dauer", minutes, { minutes = it }, Modifier.fillMaxWidth(), "Minuten")
                if (event.ongoing && !isNew) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Läuft noch – die Uhr trägt das Ende ein. Eine Dauer hier beendet den Eintrag sofort.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!isNew) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Eintrag löschen", color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.weight(1f))
                Button(enabled = valid, onClick = {
                    onSave(event.copy(type = type.trim(), start = start, end = if (m != null) start + (m * 60_000.0).toLong() else 0L))
                }) { Text("Speichern") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Bewegung löschen?") },
            text = { Text("Eintrag „${type.trim().ifBlank { "Bewegung" }}“ endgültig entfernen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}
