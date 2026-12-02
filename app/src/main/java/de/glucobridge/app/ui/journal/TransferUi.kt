package de.glucobridge.app.ui.journal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalTransfers
import kotlinx.coroutines.launch

/*
 * UEBERTRAG VON TAGEBUCH-EINTRAEGEN IN EINE ANDERE APP - nur die neutrale Oberflaeche. Was wohin uebertragen wird,
 * bestimmt ein privates Zusatzmodul hinter [de.glucobridge.domain.JournalTransfer]; ohne es ist hier nichts zu sehen.
 */

private fun copy(context: android.content.Context, text: String) {
    runCatching {
        val board = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        board.setPrimaryClip(android.content.ClipData.newPlainText("GlucoBridge", text))
    }
}

/**
 * "Heute": was noch nicht uebertragen ist, mit einem Knopf zum Uebertragen. Vor dem Eintragen zeigt ein Dialog
 * jeden Eintrag zur Bestaetigung; danach steht da, was gespeichert wurde und was nicht.
 */
@Composable
internal fun TransferCard(j: Journal) {
    val export = JournalTransfers.current ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var version by remember { mutableStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val pending = remember(j.meals, j.doses, version) { export.pending(j, System.currentTimeMillis()) }
    if (!export.connected() || (pending.isEmpty() && status == null)) return
    val small = MaterialTheme.typography.bodySmall
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            if (pending.isNotEmpty()) {
                Text("Noch nicht in ${export.target}: ${pending.size}", style = MaterialTheme.typography.titleSmall)
                pending.take(6).forEach { Text(it.label, style = small) }
                if (pending.size > 6) Text("… und ${pending.size - 6} weitere", style = small)
                Spacer(Modifier.height(4.dp))
                Button(enabled = !busy, onClick = { confirm = true }) { Text(if (busy) "Übertrage …" else "Nach ${export.target} übertragen") }
            }
            status?.let {
                Text(it, style = small, color = if (it.startsWith("Abgebrochen")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (it.startsWith("Abgebrochen")) TextButton(onClick = { copy(context, it + "\n\n" + export.lastReport()) }) { Text("Fehlertext und Prüfbericht kopieren") }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("In ${export.target} eintragen?") },
            text = {
                Column {
                    pending.forEach { Text("• " + it.label, style = MaterialTheme.typography.bodyMedium) }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "GlucoBridge trägt diese Einträge dort ein, einen nach dem anderen. Bitte das Handy währenddessen nicht " +
                            "bedienen und den Bildschirm anlassen. Jeder Wert wird vor dem Speichern zurückgelesen; passt etwas nicht, wird der Eintrag verworfen.",
                        style = small
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    status = "Übertrage …"
                    scope.launch {
                        val r = export.run(j, pending) { status = it }
                        status = if (r.reason == null) "${r.done} in ${export.target} eingetragen."
                        else "Abgebrochen bei „${r.failedLabel}“: ${r.reason} Eingetragen: ${r.done}, offen: ${r.open}."
                        busy = false
                        version++
                    }
                }) { Text("Eintragen") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Nicht jetzt") } }
        )
    }
}

/** Einstellungen: was der Uebertrag tut, ob er bereit ist, der Weg zur Einrichtung und ein Pruefbericht. */
@Composable
internal fun TransferSettingsSection() {
    val export = JournalTransfers.current ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<String?>(null) }
    val small = MaterialTheme.typography.bodySmall
    SectionTitle(export.title)
    Text(export.description, style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(if (export.connected()) "Dienst ist eingeschaltet." else "Dienst ist ausgeschaltet.", style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = { export.openSetup() }) { Text(export.setupLabel) }
    if (export.connected()) {
        OutlinedButton(enabled = report != "…", onClick = {
            report = "…"
            scope.launch { report = export.diagnose() }
        }) { Text(if (report == "…") "Prüfe … (ca. 10 s, Handy nicht bedienen)" else "Diagnose: Prüfbericht erstellen") }
        report?.takeIf { it != "…" }?.let {
            Text("Prüfbericht fertig (${it.lines().size} Zeilen, ohne Texte und Werte).", style = small)
            OutlinedButton(onClick = { copy(context, it) }) { Text("Prüfbericht kopieren") }
        }
    }
}
