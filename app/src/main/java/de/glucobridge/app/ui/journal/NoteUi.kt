package de.glucobridge.app.ui.journal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.SwitchRow
import de.glucobridge.domain.Bls
import de.glucobridge.domain.ContextTag
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.SwissDb

/** Freie Notiz oder markierte Ausnahme eintragen oder bearbeiten (z. B. "blutig gemessen 92", Krankheit, Alkohol). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteDialog(note: JournalNote, isNew: Boolean, onSave: (JournalNote) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var text by remember(note.id) { mutableStateOf(note.text) }
    var time by remember(note.id) { mutableStateOf(note.time) }
    var tag by remember(note.id) { mutableStateOf(note.tag) }
    var confirmDelete by remember(note.id) { mutableStateOf(false) }
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun selectTag(next: ContextTag?) {
        val prev = tag
        if (prev != null && text.trim().equals(prev.label, ignoreCase = true)) {
            text = ""
        }
        tag = next
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(
                if (isNew) "Notiz" else "Notiz bearbeiten",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                TimeRow(time) { time = it }
                Spacer(Modifier.height(10.dp))
                Text("Kontext / Ausnahme (optional)", style = small)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(selected = tag == null, onClick = { selectTag(null) }, label = { Text("Keine") })
                    ContextTag.entries.forEach { t ->
                        FilterChip(
                            selected = tag == t,
                            onClick = { selectTag(if (tag == t) null else t) },
                            label = { Text(t.label) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Text") })
                Spacer(Modifier.height(4.dp))
                Text("Ausnahmen (z. B. Krankheit oder Alkohol) werden in der Auswertung getrennt betrachtet.", style = small, color = muted)
                if (!isNew) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Notiz löschen", color = MaterialTheme.colorScheme.error)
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
                Button(enabled = text.isNotBlank() || tag != null, onClick = {
                    onSave(note.copy(time = time, text = text.trim(), tag = tag))
                }) { Text("Speichern") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Notiz löschen?") },
            text = { Text("Eintrag „${text.trim().ifBlank { tag?.label ?: "Notiz" }}“ endgültig entfernen?") },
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

/**
 * Lebensmittel-Datenbanken (Tagebuch > Einstellungen):
 * BLS 4.0 (DE, offline), Schweizer Naehrwertdatenbank (BLV, offline), sowie Online-Suche (OFF & USDA FDC).
 */
@Composable
internal fun FoodDatabasesSection(vm: JournalViewModel, j: Journal) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val blsUi by vm.blsUi.collectAsStateWithLifecycle()
    val swissUi by vm.swissUi.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadDbCounts() }

    val blsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.readBls(uri)
    }
    val swissPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.readSwiss(uri)
    }

    ReferenceDbBlock(
        title = "Bundeslebensmittelschlüssel (BLS 4.0)",
        subtitle = "Deutsche Referenztabelle unverpackter Lebensmittel & Gerichte (ca. 14 MB, offline auf dem Gerät).",
        statusLine = when {
            blsUi.count < 0 -> "…"
            blsUi.count == 0 -> "Noch nicht eingelesen."
            else -> "${blsUi.count} Lebensmittel eingelesen. ${Bls.CITATION}."
        },
        downloadLabel = if (blsUi.count > 0) "BLS neu herunterladen" else "BLS herunterladen und einlesen",
        fileLabel = "Geladene BLS-Datei wählen (ZIP oder XLSX)",
        removeLabel = "BLS-Daten entfernen",
        ui = blsUi,
        onDownload = vm::downloadBls,
        onPickFile = { blsPicker.launch(arrayOf("*/*")) },
        onRemove = vm::removeBls,
        onConfirm = vm::confirmBls,
        onDismiss = vm::dismissBls
    )

    ReferenceDbBlock(
        title = "Schweizer Nährwertdatenbank (BLV)",
        subtitle = "Alltagsnahe DACH-Lebensmittel & Markenprodukte (ca. 1 MB, offline). Duplikate zum BLS werden vereint.",
        statusLine = when {
            swissUi.count < 0 -> "…"
            swissUi.count == 0 -> "Noch nicht eingelesen."
            else -> "${swissUi.count} Lebensmittel eingelesen. ${SwissDb.CITATION}."
        },
        downloadLabel = if (swissUi.count > 0) "Schweizer DB neu laden" else "Schweizer DB laden und einlesen",
        fileLabel = "Geladene Schweizer-DB-Datei wählen (.xlsx)",
        removeLabel = "Schweizer DB entfernen",
        ui = swissUi,
        onDownload = vm::downloadSwiss,
        onPickFile = { swissPicker.launch(arrayOf("*/*")) },
        onRemove = vm::removeSwiss,
        onConfirm = vm::confirmSwiss,
        onDismiss = vm::dismissSwiss
    )

    SectionTitle("Online-Suche (Open Food Facts & USDA)")
    SwitchRow(
        title = "USDA FoodData Central mit abfragen",
        description = "Durchsucht zusätzlich Grundnahrungsmittel (Foundation / SR Legacy); verfügbare KH = Gesamt-KH minus Ballaststoffe.",
        checked = j.therapy.usdaEnabled,
        onChange = { on -> vm.updateTherapy { it.copy(usdaEnabled = on) } }
    )
    if (j.therapy.usdaEnabled) {
        var apiKey by remember { mutableStateOf(vm.usdaApiKey) }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it; vm.usdaApiKey = it },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            label = { Text("USDA API-Key (optional)") }
        )
        Text("Leer = öffentlicher DEMO_KEY (begrenzt). Eigener Key kostenlos auf api.data.gov.", style = small, color = muted)
    }
}

@Composable
private fun ReferenceDbBlock(
    title: String,
    subtitle: String,
    statusLine: String,
    downloadLabel: String,
    fileLabel: String,
    removeLabel: String,
    ui: JournalViewModel.BlsUi,
    onDownload: () -> Unit,
    onPickFile: () -> Unit,
    onRemove: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    var confirmRemove by remember { mutableStateOf(false) }
    SectionTitle(title)
    Text(subtitle, style = small, color = muted)
    Spacer(Modifier.height(4.dp))
    Text(statusLine, style = MaterialTheme.typography.bodyMedium)
    ui.status?.let {
        Spacer(Modifier.height(4.dp))
        if (ui.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = if (ui.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
    }
    Button(enabled = !ui.busy, onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
        Text(if (ui.busy) "Bitte warten …" else downloadLabel)
    }
    TextButton(enabled = !ui.busy, onClick = onPickFile) { Text(fileLabel) }
    if (ui.count > 0) {
        TextButton(enabled = !ui.busy, onClick = { confirmRemove = true }) {
            Text(removeLabel, color = MaterialTheme.colorScheme.error)
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("$title entfernen?") },
            text = { Text("Die lokal gespeicherten Referenzdaten ($statusLine) werden gelöscht und können jederzeit neu geladen werden.") },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; onRemove() }) {
                    Text("Entfernen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Abbrechen") } }
        )
    }

    ui.preview?.let { parsed ->
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Daten übernehmen?") },
            text = {
                Column {
                    Text("${parsed.foods.size} Lebensmittel gelesen.")
                    Text(parsed.info, style = small, color = muted)
                    Spacer(Modifier.height(8.dp))
                    Text("Zur Kontrolle (Kohlenhydrate je 100 g):", style = small)
                    val step = (parsed.foods.size / 5).coerceAtLeast(1)
                    parsed.foods.filterIndexed { i, _ -> i % step == step / 2 }.take(5).forEach {
                        Text("• ${it.name.take(40)}: ${num(it.carbsPer100g)} g", style = small)
                    }
                }
            },
            confirmButton = { TextButton(onClick = onConfirm) { Text("Übernehmen") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
        )
    }
}
