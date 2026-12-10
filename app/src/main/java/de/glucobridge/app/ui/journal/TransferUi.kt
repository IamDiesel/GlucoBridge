package de.glucobridge.app.ui.journal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalTransfer
import de.glucobridge.domain.JournalTransfers
import de.glucobridge.domain.TransferItem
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
 * Kompakte Status-Pille fuer den Tagebuch-Kopf:
 * - Dienst getrennt nach vorheriger Einrichtung -> Warn-Pille zum direkt Einschalten
 * - Offene Eintraege -> Pille oeffnet das TransferSheet mit Einzelauswahl, "geaendert"-Badge und "Erledigt"-Aktion
 */
@Composable
internal fun TransferStatusPill(
    j: Journal,
    onOpenSettings: (() -> Unit)? = null
) {
    val export = JournalTransfers.current ?: return
    var version by remember { mutableIntStateOf(0) }
    var sheetOpen by remember { mutableStateOf(false) }
    val connected = export.connected()
    val pending = remember(j.meals, j.doses, version, connected) {
        if (connected) export.pending(j, System.currentTimeMillis()) else emptyList()
    }

    when {
        !connected && export.wasEverConnected() -> {
            Surface(
                onClick = { export.openSetup() },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(bottom = 6.dp)
            ) {
                Text(
                    "${export.target}-Dienst getrennt · Einschalten",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
        connected && pending.isNotEmpty() -> {
            val hasChanged = pending.any { it.changed }
            Surface(
                onClick = { sheetOpen = true },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(bottom = 6.dp)
            ) {
                Text(
                    "↑ ${export.target}: ${pending.size} offen" + if (hasChanged) " (teils geändert)" else "",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }

    if (sheetOpen) {
        TransferSheet(
            journal = j,
            export = export,
            pending = pending,
            onRefresh = { version++ },
            onOpenSettings = onOpenSettings,
            onDismiss = { sheetOpen = false }
        )
    }
}

/** Rueckwaertskompatible Einbettung falls direkt aufgerufen. */
@Composable
internal fun TransferCard(j: Journal, onOpenSettings: (() -> Unit)? = null) {
    TransferStatusPill(j, onOpenSettings = onOpenSettings)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TransferSheet(
    journal: Journal,
    export: JournalTransfer,
    pending: List<TransferItem>,
    onRefresh: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var checkedKeys by remember(pending) { mutableStateOf(pending.map { it.key }.toSet()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failedItems by remember { mutableStateOf<List<TransferItem>>(emptyList()) }
    val selected = pending.filter { it.key in checkedKeys }
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Nach ${export.target} übertragen",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Einzelne Einträge abwählbar oder als erledigt markierbar.",
                        style = small,
                        color = muted
                    )
                }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        if (onOpenSettings != null) {
                            onDismiss()
                            onOpenSettings()
                        } else {
                            export.openSetup()
                        }
                    }
                ) { Text("Einrichtung") }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()

            if (pending.isEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("Keine offenen Einträge der letzten 36 Stunden.", style = MaterialTheme.typography.bodyMedium, color = muted)
            } else {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !busy, onClick = {
                        checkedKeys = if (checkedKeys.size == pending.size) emptySet() else pending.map { it.key }.toSet()
                    }) {
                        Text(if (checkedKeys.size == pending.size) "Keine auswählen" else "Alle auswählen")
                    }
                    Spacer(Modifier.weight(1f))
                    Text("${selected.size} / ${pending.size} gewählt", style = small, color = muted)
                }

                pending.forEach { item ->
                    val checked = item.key in checkedKeys
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) {
                                checkedKeys = if (checked) checkedKeys - item.key else checkedKeys + item.key
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            enabled = !busy,
                            onCheckedChange = { now ->
                                checkedKeys = if (now) checkedKeys + item.key else checkedKeys - item.key
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(item.label, style = MaterialTheme.typography.bodyMedium)
                            if (item.changed) {
                                Text(
                                    "Geändert – diese ID wurde vorher mit anderem Wert übertragen",
                                    style = small,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }

            if (busy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            status?.let { msg ->
                val isErr = msg.startsWith("Abgebrochen")
                Spacer(Modifier.height(8.dp))
                Text(
                    msg,
                    style = small,
                    color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                if (isErr) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { copy(context, msg + "\n\n" + export.lastReport()) }) {
                            Text("Prüfbericht kopieren")
                        }
                        if (failedItems.isNotEmpty() && !busy) {
                            TextButton(onClick = {
                                val retry = failedItems
                                busy = true
                                status = "Wiederhole ${retry.size} …"
                                scope.launch {
                                    val r = export.run(journal, retry) { status = it }
                                    busy = false
                                    onRefresh()
                                    if (r.reason == null) {
                                        failedItems = emptyList()
                                        status = "${r.done} in ${export.target} eingetragen."
                                    } else {
                                        status = "Abgebrochen bei „${r.failedLabel}“: ${r.reason} Eingetragen: ${r.done}, offen: ${r.open}."
                                    }
                                }
                            }) { Text("Offene wiederholen") }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "Hinweis: Bitte das Handy während des Übertrags nicht bedienen und den Bildschirm anlassen. Jeder Wert wird vor dem Speichern zurückgelesen.",
                style = small,
                color = muted
            )
            Spacer(Modifier.height(12.dp))

            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    enabled = !busy && selected.isNotEmpty(),
                    onClick = {
                        busy = true
                        status = "Starte Übertrag (${selected.size}) …"
                        scope.launch {
                            val itemsToRun = selected
                            val r = export.run(journal, itemsToRun) { status = it }
                            busy = false
                            onRefresh()
                            if (r.reason == null) {
                                failedItems = emptyList()
                                status = "${r.done} in ${export.target} eingetragen."
                            } else {
                                failedItems = itemsToRun.drop(r.done)
                                status = "Abgebrochen bei „${r.failedLabel}“: ${r.reason} Eingetragen: ${r.done}, offen: ${r.open}."
                            }
                        }
                    }
                ) { Text(if (busy) "Übertrage …" else "Übertragen (${selected.size})") }

                OutlinedButton(
                    enabled = !busy && selected.isNotEmpty(),
                    onClick = {
                        export.markDone(selected)
                        status = "${selected.size} als erledigt markiert."
                        onRefresh()
                    }
                ) { Text("Als erledigt markieren") }

                TextButton(enabled = !busy, onClick = onDismiss) { Text("Schließen") }
            }
            Spacer(Modifier.height(20.dp))
        }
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
