package de.glucobridge.app.ui.journal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.Bls
import de.glucobridge.domain.JournalNote

/** Freie Notiz eintragen oder bearbeiten (z. B. "blutig gemessen 92"). */
@Composable
internal fun NoteDialog(note: JournalNote, isNew: Boolean, onSave: (JournalNote) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(note.text) }
    var time by remember { mutableStateOf(note.time) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Notiz" else "Notiz bearbeiten") },
        text = {
            Column {
                TimeRow(time) { time = it }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Text") })
                if (!isNew) TextButton(onClick = onDelete) { Text("Notiz löschen") }
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSave(note.copy(time = time, text = text.trim())) }) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

/**
 * Bundeslebensmittelschluessel einlesen (Tagebuch > Einstellungen): die App holt den Datensatz beim
 * Max Rubner-Institut (oder liest eine selbst geladene Datei) und legt ihn als Nachschlagetabelle im
 * App-Speicher ab. Der Stand liegt im ViewModel; die Meldung steht direkt ueber dem Knopf.
 */
@Composable
internal fun BlsSection(vm: JournalViewModel) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val ui by vm.blsUi.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadBlsCount() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.readBls(uri)
    }

    SectionTitle("Bundeslebensmittelschlüssel (BLS)")
    Text(
        "Nährwerte unverpackter Lebensmittel und Gerichte – nach dem Einlesen ohne Internet durchsuchbar, die Treffer " +
            "erscheinen bei der Lebensmittel-Suche. Die App holt den Datensatz auf Tippen beim Max Rubner-Institut " +
            "(blsdb.de, rund 14 MB) und zeigt vor dem Übernehmen eine Vorschau. Übertragen wird dabei nichts von dir.",
        style = small, color = muted
    )
    Spacer(Modifier.height(4.dp))
    Text(
        when {
            ui.count < 0 -> "…"
            ui.count == 0 -> "Noch nicht eingelesen."
            else -> "${ui.count} Lebensmittel eingelesen. Quelle: ${Bls.CITATION}."
        },
        style = MaterialTheme.typography.bodyMedium
    )
    // Meldung bewusst ueber dem Knopf: darunter rutscht sie am unteren Bildschirmrand aus dem Blick.
    ui.status?.let {
        Spacer(Modifier.height(4.dp))
        if (ui.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = if (ui.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
    }
    Button(enabled = !ui.busy, onClick = { vm.downloadBls() }, modifier = Modifier.fillMaxWidth()) {
        Text(if (ui.busy) "Bitte warten …" else if (ui.count > 0) "BLS neu herunterladen" else "BLS herunterladen und einlesen")
    }
    TextButton(enabled = !ui.busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("Stattdessen eine geladene Datei wählen (ZIP oder Excel)") }
    if (ui.count > 0) TextButton(enabled = !ui.busy, onClick = { vm.removeBls() }) { Text("BLS-Daten entfernen") }

    ui.preview?.let { parsed ->
        AlertDialog(
            onDismissRequest = { vm.dismissBls() },
            title = { Text("BLS übernehmen?") },
            text = {
                Column {
                    Text("${parsed.foods.size} Lebensmittel gelesen.")
                    Text(parsed.info, style = small, color = muted)
                    Spacer(Modifier.height(8.dp))
                    Text("Zur Kontrolle (Kohlenhydrate je 100 g):", style = small)
                    // Ein paar Stichproben aus der Mitte der Tabelle - stimmen sie nicht, ist die falsche Spalte erkannt.
                    val step = (parsed.foods.size / 5).coerceAtLeast(1)
                    parsed.foods.filterIndexed { i, _ -> i % step == step / 2 }.take(5).forEach {
                        Text("• ${it.name.take(40)}: ${num(it.carbsPer100g)} g", style = small)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.confirmBls() }) { Text("Übernehmen") } },
            dismissButton = { TextButton(onClick = { vm.dismissBls() }) { Text("Abbrechen") } }
        )
    }
}
