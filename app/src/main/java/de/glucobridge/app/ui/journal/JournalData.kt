package de.glucobridge.app.ui.journal

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.glucobridge.app.data.JournalFiles
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.SwitchRow
import de.glucobridge.domain.ImportBatch
import de.glucobridge.domain.ImportResult
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalImport
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun dateOnly(ms: Long): String = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(ms))

/**
 * Daten des Tagebuchs (Reiter "Einstellungen"): Anzeige im Glukose-Diagramm, Uebernahme aus Snaq und
 * LibreView, Export. Die Uebernahme zeigt erst, was sie taete - gespeichert wird nach Bestaetigung.
 */
@Composable
internal fun DataSection(vm: JournalViewModel, j: Journal, onBackupRestored: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<ImportBatch, ImportResult>?>(null) }
    var pendingBackup by remember { mutableStateOf<Pair<Uri, JournalFiles.FullBackupData>?>(null) }
    var exportDialogOpen by remember { mutableStateOf(false) }
    var exportOptions by remember { mutableStateOf(JournalViewModel.BackupOptions()) }
    var exportGlucoseCount by remember { mutableStateOf(0) }
    var exportPhotoStats by remember { mutableStateOf(0 to 0L) }
    var backupIncludeGlucose by remember { mutableStateOf(true) }
    var backupIncludePhotos by remember { mutableStateOf(true) }
    var backupIncludeTherapy by remember { mutableStateOf(true) }
    var backupIncludeAppSettings by remember { mutableStateOf(true) }
    var backupIncludeRefs by remember { mutableStateOf(true) }
    var confirmRemove by remember { mutableStateOf(false) }

    val saveBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) scope.launch {
            busy = true
            status = null
            runCatching { vm.saveFullBackupToUri(uri, exportOptions) }
                .onSuccess { ok ->
                    status = if (ok) "Gesamtsicherung (.zip) in Datei gespeichert."
                    else "Sicherung konnte nicht erstellt werden."
                }
                .onFailure { status = "Speichern fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}" }
            busy = false
        }
    }

    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            status = null
            runCatching { vm.readFullBackup(uri) }
                .onSuccess {
                    backupIncludeGlucose = it.glucoseReadings.isNotEmpty() || it.lowDecisions.isNotEmpty()
                    backupIncludePhotos = it.photoCount > 0
                    backupIncludeAppSettings = it.appSettingsLines.isNotEmpty() || it.exportSettingsLines.isNotEmpty()
                    pendingBackup = uri to it
                }
                .onFailure { status = "Backup ließ sich nicht lesen: ${it.message ?: it.javaClass.simpleName}" }
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            status = null
            runCatching {
                val batch = vm.readImport(uri)
                batch to vm.previewImport(batch)
            }.onSuccess { read ->
                if (read.first.meals.isEmpty() && read.first.doses.isEmpty()) {
                    status = "In der Datei wurden keine Mahlzeiten oder Insulingaben gefunden. Erwartet wird ein Snaq-Bericht " +
                        "(.xlsx) oder ein LibreView-Export (.csv)."
                } else pending = read
            }.onFailure {
                status = "Die Datei ließ sich nicht lesen: ${it.message ?: it.javaClass.simpleName}"
            }
            busy = false
        }
    }

    SectionTitle("Aus anderen Apps übernehmen")
    Text(
        "Importiert Mahlzeiten und Insulin aus Snaq (.xlsx) oder LibreView (.csv) inkl. Auswertungsverlauf ohne Dubletten (für den Verlauf zuerst Snaq, dann LibreView einlesen).",
        style = small, color = muted
    )
    Spacer(Modifier.height(8.dp))
    Button(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
        Text(if (busy) "Lese Datei …" else "Datei wählen")
    }
    val imported = JournalImport.importedCount(j)
    if (imported > 0) {
        TextButton(onClick = { confirmRemove = true }) { Text("Übernommene Einträge wieder entfernen ($imported)") }
    }

    FoodDatabasesSection(vm, j)
    TransferSettingsSection()

    SectionTitle("Tagebuch exportieren")
    OutlinedButton(
        onClick = {
            scope.launch {
                runCatching {
                    val intent = vm.shareIntent()
                    if (intent != null) context.startActivity(Intent.createChooser(intent, "Tagebuch teilen"))
                }.onFailure { status = "Export-Fehler: ${it.message}" }
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Als CSV teilen") }
    Text("Eine Zeile je Mahlzeit, Insulingabe, Bewegung und Notiz.", style = small, color = muted)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = {
            scope.launch {
                runCatching {
                    val intent = vm.shareTreatments()
                    if (intent != null) context.startActivity(Intent.createChooser(intent, "Tagebuch teilen"))
                }.onFailure { status = "Export-Fehler: ${it.message}" }
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Als Nightscout-Behandlungen (JSON) teilen") }
    Text("Für Nightscout und Programme, die dessen Format lesen. Hochgeladen wird nichts.", style = small, color = muted)

    SectionTitle("Datenbanken & Gesamtsicherung")
    OutlinedButton(
        onClick = {
            scope.launch {
                runCatching {
                    val intent = vm.shareFoodsCsv()
                    if (intent != null) context.startActivity(Intent.createChooser(intent, "Lebensmittel-Datenbank teilen"))
                }.onFailure { status = "Export-Fehler: ${it.message}" }
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Lebensmittel-Datenbank als CSV teilen") }
    Text("Eigene Lebensmittel (${j.foods.size}) inkl. Garfaktoren (roh ↔ gekocht) und Nährwerten.", style = small, color = muted)
    Spacer(Modifier.height(8.dp))
    Button(
        enabled = !busy,
        onClick = {
            scope.launch {
                exportPhotoStats = vm.photoBackupStats()
                exportGlucoseCount = runCatching { vm.glucoseBackupCount() }.getOrDefault(0)
                exportDialogOpen = true
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Gesamtsicherung erstellen (.zip)") }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        enabled = !busy,
        onClick = { backupPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Gesamtsicherung (.zip) einlesen") }
    Spacer(Modifier.height(8.dp))
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Umfang der Gesamtsicherung (.zip):", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(
                "• Enthalten: Glukoseverlauf & Tief-Bewertungen, Tagebuch (Mahlzeiten, Insulin, Sport/Schlaf inkl. Health Connect, Episoden, Notizen, Bolus-/Basal-Timer), eigene Lebensmittel/Favoriten/Gerichte inkl. Barcodes & Garfaktoren, Topf-Taras & offene Töpfe, BLS-/Schweizer DB & Suchcache, Foto-Zuordnungen, Fotos, Libre-Übertragsstatus sowie App- & Therapie-Einstellungen.",
                style = small, color = muted
            )
            Text(
                "• Nicht enthalten: Zugangsdaten/Secrets (Libre-Login, Nightscout-Secret, USDA-Key) sowie das System-KI-Modell (Gemini Nano / ML Kit OCR liegen in Android AICore bzw. den Play-Diensten – auf einem neuen Gerät einfach oben über „Lokales KI-Modell jetzt laden“ neu laden). Angepinnte Kachel-Slots auf der Pixel Watch bleiben gerätelokal.",
                style = small, color = muted
            )
        }
    }

    status?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = MaterialTheme.typography.bodyMedium)
    }

    pending?.let { (batch, r) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Aus ${batch.source} übernehmen?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val from = r.from
                    val to = r.to
                    Text(
                        "Gelesen: ${batch.meals.size} Mahlzeiten und ${batch.doses.size} Insulingaben" +
                            (if (from != null && to != null) " vom ${dateOnly(from)} bis ${dateOnly(to)}" else "") + "."
                    )
                    Spacer(Modifier.height(8.dp))
                    if (r.changes == 0) {
                        Text("Alles davon steht schon im Tagebuch.", fontWeight = FontWeight.Bold)
                    } else {
                        Text("Neu: ${r.mealsAdded} Mahlzeiten, ${r.dosesAdded} Insulingaben", fontWeight = FontWeight.Bold)
                        if (r.mealsUpdated + r.dosesUpdated > 0) {
                            Text("Ersetzt durch die genauere Angabe: ${r.mealsUpdated} Mahlzeiten, ${r.dosesUpdated} Gaben")
                        }
                        if (r.mealsKnown + r.dosesKnown > 0) {
                            Text("Schon vorhanden: ${r.mealsKnown} Mahlzeiten, ${r.dosesKnown} Gaben")
                        }
                        if (r.notesAdded > 0) Text("Notizen: ${r.notesAdded}")
                        if (r.episodesAdded > 0) {
                            Text("Glukoseverlauf festgehalten zu ${r.episodesAdded} Mahlzeiten (für die Auswertung)")
                        }
                    }
                    val hints = r.conflicts + batch.unclear
                    if (hints.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Bitte prüfen", fontWeight = FontWeight.Bold)
                        hints.take(MAX_HINTS).forEach { Text("• $it", style = small) }
                        if (hints.size > MAX_HINTS) Text("… und ${hints.size - MAX_HINTS} weitere", style = small)
                        Text("Nicht lesbare Notizen bleiben als Notiz an der Mahlzeit stehen.", style = small, color = muted)
                    }
                    if (batch.source == "Snaq") {
                        Spacer(Modifier.height(8.dp))
                        Text("Von Snaq sind je Position nur die Kohlenhydrate bekannt, kein Gewicht.", style = small, color = muted)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = r.changes > 0, onClick = {
                    vm.confirmImport(batch) { done ->
                        status = "Übernommen aus ${batch.source}: ${done.mealsAdded + done.mealsUpdated} Mahlzeiten, " +
                            "${done.dosesAdded + done.dosesUpdated} Insulingaben."
                    }
                    pending = null
                }) { Text("Übernehmen") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(if (r.changes > 0) "Abbrechen" else "Schließen") } }
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Übernommene Einträge entfernen?") },
            text = {
                Text(
                    "Entfernt alle $imported Einträge, die aus Snaq oder LibreView stammen – auch solche, die du danach bearbeitet " +
                        "hast. Von Hand Eingetragenes bleibt. Die Dateien lassen sich jederzeit neu einlesen."
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.removeImported(); confirmRemove = false; status = "Übernommene Einträge entfernt." }) { Text("Entfernen") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Abbrechen") } }
        )
    }

    if (exportDialogOpen) {
        val (photoCnt, photoBytes) = exportPhotoStats
        val photoMb = String.format(Locale.GERMANY, "%.1f MB", photoBytes / (1024.0 * 1024.0))
        AlertDialog(
            onDismissRequest = { exportDialogOpen = false },
            title = { Text("Gesamtsicherung erstellen (.zip)") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exportOptions.includeGlucose,
                            onCheckedChange = { exportOptions = exportOptions.copy(includeGlucose = it) }
                        )
                        Text("Glukoseverlauf & Tief-Urteile ($exportGlucoseCount Werte)", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exportOptions.includeJournalAndHealth,
                            onCheckedChange = { exportOptions = exportOptions.copy(includeJournalAndHealth = it) }
                        )
                        Text("Tagebuch, Insulin, Sport & Schlaf (${j.meals.size} Mahlz., ${j.activities.size} Akt.)", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exportOptions.includeFoodsAndCatalogs,
                            onCheckedChange = { exportOptions = exportOptions.copy(includeFoodsAndCatalogs = it) }
                        )
                        Text("Lebensmittel, Favoriten, Gerichte & Topf-Taras (${j.foods.size} / ${j.templates.size})", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exportOptions.includeReferences,
                            onCheckedChange = { exportOptions = exportOptions.copy(includeReferences = it) }
                        )
                        Text("Referenzdatenbanken (BLS & Schweiz)", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exportOptions.includePhotos,
                            onCheckedChange = { exportOptions = exportOptions.copy(includePhotos = it) }
                        )
                        Text(
                            if (photoCnt > 0) "Mahlzeiten- & Produktfotos ($photoCnt · ~$photoMb)"
                            else "Mahlzeiten- & Produktfotos (keine)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exportOptions.includeSettings,
                            onCheckedChange = { exportOptions = exportOptions.copy(includeSettings = it) }
                        )
                        Text("App- & Therapie-Einstellungen (ohne Passwörter)", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val opts = exportOptions
                        exportDialogOpen = false
                        scope.launch {
                            busy = true
                            runCatching {
                                val intent = vm.shareFullBackup(opts)
                                if (intent != null) context.startActivity(Intent.createChooser(intent, "Gesamtsicherung teilen"))
                            }.onFailure { status = "Backup-Fehler: ${it.message}" }
                            busy = false
                        }
                    }) { Text("Teilen") }
                    TextButton(onClick = {
                        exportDialogOpen = false
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                        saveBackupLauncher.launch("glucobridge_gesamtsicherung_$stamp.zip")
                    }) { Text("In Datei speichern") }
                }
            },
            dismissButton = {
                TextButton(onClick = { exportDialogOpen = false }) { Text("Abbrechen") }
            }
        )
    }

    pendingBackup?.let { (backupUri, backup) ->
        val bj = backup.journal
        val photoMb = String.format(Locale.GERMANY, "%.1f MB", backup.photoBytes / (1024.0 * 1024.0))
        AlertDialog(
            onDismissRequest = { pendingBackup = null },
            title = { Text("Gesamtsicherung einlesen? (v${backup.formatVersion})") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        buildString {
                            append("Enthalten: ")
                            if (backup.glucoseReadings.isNotEmpty()) append("${backup.glucoseReadings.size} Glukosewerte, ")
                            append("${bj.foods.size} Lebensmittel, ${bj.templates.size} Gerichte, ")
                            append("${bj.meals.size} Mahlzeiten, ${bj.doses.size} Gaben")
                            if (bj.activities.isNotEmpty()) append(", ${bj.activities.size} Aktivitäten")
                            if (bj.plannedBoluses.isNotEmpty()) append(", ${bj.plannedBoluses.size} Timer")
                            if (backup.photoAliases.isNotEmpty()) append(", ${backup.photoAliases.size} Foto-Zuordnungen")
                            if (backup.photoCount > 0) append(", ${backup.photoCount} Fotos (~$photoMb)")
                            if (backup.bls.isNotEmpty() || backup.swiss.isNotEmpty()) {
                                append(", BLS ${backup.bls.size} / Schweiz ${backup.swiss.size}")
                            }
                            append(".")
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("Vorhandene Einträge bleiben erhalten (ohne Dubletten); selbst gewogene Garfaktoren werden bevorzugt behalten.", style = small, color = muted)
                    Spacer(Modifier.height(8.dp))
                    if (backup.glucoseReadings.isNotEmpty() || backup.lowDecisions.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = backupIncludeGlucose, onCheckedChange = { backupIncludeGlucose = it })
                            Text("Glukoseverlauf & Tief-Bewertungen übernehmen", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (backup.photoCount > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = backupIncludePhotos, onCheckedChange = { backupIncludePhotos = it })
                            Text("Fotos übernehmen (${backup.photoCount} · ~$photoMb)", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = backupIncludeTherapy, onCheckedChange = { backupIncludeTherapy = it })
                        Text("Therapie-Faktoren übernehmen", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (backup.appSettingsLines.isNotEmpty() || backup.exportSettingsLines.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = backupIncludeAppSettings, onCheckedChange = { backupIncludeAppSettings = it })
                            Text("App-Einstellungen übernehmen (Alarme, Grafik, Uhr)", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (backup.bls.isNotEmpty() || backup.swiss.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = backupIncludeRefs, onCheckedChange = { backupIncludeRefs = it })
                            Text("Referenztabellen (BLS / Schweiz), falls lokal leer", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val uri = backupUri
                    val snap = backup
                    val incGluc = backupIncludeGlucose
                    val incPhotos = backupIncludePhotos
                    val incTherapy = backupIncludeTherapy
                    val incAppCfg = backupIncludeAppSettings
                    val incRefs = backupIncludeRefs
                    pendingBackup = null
                    scope.launch {
                        busy = true
                        runCatching {
                            vm.restoreFullBackup(
                                data = snap,
                                sourceUri = uri,
                                includeGlucose = incGluc,
                                includePhotos = incPhotos,
                                includeTherapy = incTherapy,
                                includeAppSettings = incAppCfg,
                                includeReferences = incRefs
                            )
                        }
                            .onSuccess { status = it; onBackupRestored() }
                            .onFailure { status = "Wiederherstellung fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}" }
                        busy = false
                    }
                }) { Text("Einlesen") }
            },
            dismissButton = { TextButton(onClick = { pendingBackup = null }) { Text("Abbrechen") } }
        )
    }
}

private const val MAX_HINTS = 8
