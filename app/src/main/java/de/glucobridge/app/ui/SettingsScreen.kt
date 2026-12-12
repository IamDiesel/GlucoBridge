package de.glucobridge.app.ui

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.alarm.BolusTimerManager
import de.glucobridge.app.alarm.GlucoseAlerter
import de.glucobridge.app.auto.GlucoAutoRenderer
import de.glucobridge.app.data.ExportSettings
import de.glucobridge.app.export.ExportManager
import de.glucobridge.app.quick.applyQuickTapAliasEnabled
import de.glucobridge.app.quick.isAssistantRoleAvailable
import de.glucobridge.app.quick.isAssistantRoleHeld
import de.glucobridge.app.quick.requestAssistantRoleIntent
import de.glucobridge.app.ui.journal.DataSection
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.journal.TherapySettingsContent
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.domain.BasalChartMode
import de.glucobridge.domain.DataSourceMode
import de.glucobridge.domain.Journal
import de.glucobridge.domain.PhotoStatus
import de.glucobridge.domain.PollInterval
import de.glucobridge.domain.QuickLaunchAction
import de.glucobridge.domain.Settings
import de.glucobridge.domain.WearHistoryMode
import de.glucobridge.domain.WearMode
import de.glucobridge.domain.WearUrgency
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.roundToInt

enum class SettingsCategory(val title: String) {
    ACCOUNT_DISPLAY("Konto, Glukose & Anzeige"),
    TREND_FORECAST("Vorhersage & Trend"),
    THERAPY("Therapie & Insuline"),
    ALARMS_POLL("Alarme, Abruf & Hintergrund"),
    WATCH_AUTO("Uhr & Android Auto"),
    QUICK_ACCESS("Schnellzugriff & Gesten"),
    DATA_BACKUP("Daten, KI, Sync & Backup")
}

/**
 * Zentraler Einstellungs-Hub fuer App-, Therapie-, Uhr-, Schnellzugriff- und Daten-Einstellungen.
 * Die Navigation zwischen Uebersicht und Kategorie steuert [AppScreen] ueber [selectedCategory] / [onSelectCategory].
 */
@Composable
fun SettingsScreen(
    vm: GlucoseViewModel,
    journalVm: JournalViewModel,
    modifier: Modifier = Modifier,
    selectedCategory: SettingsCategory? = null,
    onSelectCategory: (SettingsCategory?) -> Unit = {}
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val journal by journalVm.journal.collectAsStateWithLifecycle()

    when (selectedCategory) {
        null -> SettingsHubList(settings, journal, vm, onSelectCategory, modifier)
        SettingsCategory.ACCOUNT_DISPLAY -> AccountDisplaySettings(vm, onSelectCategory, modifier)
        SettingsCategory.TREND_FORECAST -> TrendTab(vm, modifier)
        SettingsCategory.THERAPY -> TherapySettingsCategory(vm, journalVm, journal, onSelectCategory, modifier)
        SettingsCategory.ALARMS_POLL -> AlarmsAndPollSettings(vm, journal, onSelectCategory, modifier)
        SettingsCategory.WATCH_AUTO -> WatchAndAutoSettings(vm, modifier)
        SettingsCategory.QUICK_ACCESS -> QuickAccessSettings(vm, modifier)
        SettingsCategory.DATA_BACKUP -> DataAndBackupSettings(vm, journalVm, journal, modifier)
    }
}

@Composable
private fun SettingsHubList(
    settings: Settings,
    journal: Journal?,
    vm: GlucoseViewModel,
    onSelectCategory: (SettingsCategory?) -> Unit,
    modifier: Modifier
) {
    val ctx = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall

    LaunchedEffect(settings.quickTapLauncherEnabled, settings.androidAutoMediaWidget) {
        applyQuickTapAliasEnabled(ctx, settings.quickTapLauncherEnabled)
        GlucoAutoRenderer.applyMediaWidgetEnabled(ctx, settings.androidAutoMediaWidget)
    }

    val entries = listOf(
        Triple(
            SettingsCategory.ACCOUNT_DISPLAY,
            "Einheit ${unitLabel(settings.unit)} · Ziel ${formatGlucose(settings.target.lowMgDl, settings.unit)}–${formatGlucose(settings.target.highMgDl, settings.unit)}",
            if (vm.aleAvailable) settings.dataSource.name else "REST · Diagramm-Overlays & Konto"
        ),
        Triple(
            SettingsCategory.TREND_FORECAST,
            if (settings.forecastEnabled) "Vorschau ${settings.forecastHorizonMinutes} min aktiv" else "Vorschau aus",
            "Trendpfeil, Vorhersage-Modell & Extremlinie"
        ),
        Triple(
            SettingsCategory.THERAPY,
            journal?.let {
                val basalSum = it.therapy.totalBasalDaily()
                val basalTxt = if (basalSum > 0.0) " (${if (basalSum % 1.0 == 0.0) basalSum.toInt() else String.format("%.1f", basalSum)} IE)" else ""
                "${it.therapy.bolusName} / ${it.therapy.basalName}$basalTxt"
            } ?: "Wird geladen …",
            "Faktoren, Tageszeiten, Basal-Verteilung & Wirkdauern"
        ),
        Triple(
            SettingsCategory.ALARMS_POLL,
            (if (settings.backgroundEnabled) "Hintergrund aktiv (${settings.pollIntervalMin} min)" else "Hintergrund aus") +
                (if (settings.alarmLowEnabled || settings.alarmLowHintEnabled || settings.alarmHighEnabled) " · BZ-Alarme ein" else "") +
                (if (settings.basalReminderEnabled) " · Basal-Wecker ein" else ""),
            "Abrufintervall, BZ-Alarme sowie Wecker & Erinnerungen für Basal/SEA/Split"
        ),
        Triple(
            SettingsCategory.WATCH_AUTO,
            "Uhr: ${if (settings.wearMode == WearMode.PUSH) "Immer aktuell" else "Akkusparen"}" +
                (if (settings.androidAutoAlerts || settings.androidAutoStatusNotification) " · Android Auto aktiv" else ""),
            "Wear OS Push, Kachel/Vorschau, Uhr-Protokoll & Auto-Widget"
        ),
        Triple(
            SettingsCategory.QUICK_ACCESS,
            "Standardaktion: ${settings.quickTriggerAction.label}",
            "Power-Taste (Assistent), Pixel Quick Tap, Kachel & Shortcuts"
        ),
        Triple(
            SettingsCategory.DATA_BACKUP,
            journal?.let { "${it.foods.size} Lebensmittel · ${it.meals.size} Mahlzeiten" } ?: "Datenbanken & Exporte",
            "Lokale KI (Gemini Nano), BLS/Schweiz, Libre-Übertrag, Health Connect, Nightscout & ZIP-Backup"
        )
    )

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "Alle Änderungen werden sofort gespeichert.",
            style = small,
            color = muted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        entries.forEach { (cat, summary, detail) ->
            Surface(
                onClick = { onSelectCategory(cat) },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(cat.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Text(detail, style = small, color = muted)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("›", style = MaterialTheme.typography.headlineSmall, color = muted)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AccountDisplaySettings(
    vm: GlucoseViewModel,
    onSelectCategory: (SettingsCategory?) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val exportManager = remember { (ctx.applicationContext as GlucoBridgeApp).container.exportManager }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Zielbereich")
        Text(
            "${formatGlucose(settings.target.lowMgDl, settings.unit)} – " +
                "${formatGlucose(settings.target.highMgDl, settings.unit)} ${unitLabel(settings.unit)}",
            style = MaterialTheme.typography.bodyLarge
        )
        RangeSlider(
            value = settings.target.lowMgDl.toFloat()..settings.target.highMgDl.toFloat(),
            onValueChange = { r ->
                val low = r.start.roundToInt()
                val high = r.endInclusive.roundToInt().coerceAtLeast(low + 1)
                vm.updateSettings { it.copy(target = TargetRange(low, high)) }
            },
            valueRange = 40f..300f,
            steps = ((300 - 40) / 5) - 1
        )

        Spacer(Modifier.height(20.dp))
        SectionTitle("Einheit")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.unit == GlucoseUnit.MG_DL,
                onClick = { vm.updateSettings { it.copy(unit = GlucoseUnit.MG_DL) } },
                label = { Text("mg/dL") }
            )
            FilterChip(
                selected = settings.unit == GlucoseUnit.MMOL_L,
                onClick = { vm.updateSettings { it.copy(unit = GlucoseUnit.MMOL_L) } },
                label = { Text("mmol/L") }
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Datenquelle")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.dataSource == DataSourceMode.ALE,
                enabled = vm.aleAvailable,
                onClick = { vm.updateSettings { it.copy(dataSource = DataSourceMode.ALE) } },
                label = { Text("ALE (Standard)") }
            )
            FilterChip(
                selected = settings.dataSource == DataSourceMode.REST,
                onClick = { vm.updateSettings { it.copy(dataSource = DataSourceMode.REST) } },
                label = { Text("REST") }
            )
        }
        if (!vm.aleAvailable) {
            Spacer(Modifier.height(4.dp))
            Text(
                "ALE-Modul ist in diesem Stand nicht enthalten – es wird REST verwendet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Darstellung & Glukose-Diagramm")
        SwitchRow(
            title = "Schnelleingabe-Button (Glukose-Ansicht)",
            description = "Zeigt rechts neben dem Glukosewert einen +-Button mit Menü für Foto, Strichcode, Suchen/Favoriten, Mahlzeit, Bolus und Basal.",
            checked = settings.glucoseQuickFab,
            onChange = { on -> vm.updateSettings { it.copy(glucoseQuickFab = on) } }
        )
        SwitchRow(
            title = "Mahlzeiten im Glukose-Diagramm",
            description = "Zeigt gegessene Kohlenhydrate als Punkte am unteren Rand des Verlaufs.",
            checked = settings.chartShowMeals,
            onChange = { on -> vm.updateSettings { it.copy(chartShowMeals = on) } }
        )
        SwitchRow(
            title = "Bolus-Abbaukurve im Diagramm",
            description = "Zeigt wirksames Bolusinsulin (IOB) kompakt unterhalb der Kurve mit Maximalwerten an.",
            checked = settings.chartShowBolus,
            onChange = { on -> vm.updateSettings { it.copy(chartShowBolus = on) } }
        )
        Text("Basal im Glukose-Diagramm", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasalChartMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.chartBasalMode == mode,
                    onClick = {
                        vm.updateSettings {
                            it.copy(chartBasalMode = mode, chartShowBasal = mode != BasalChartMode.OFF)
                        }
                    },
                    label = { Text(mode.label) }
                )
            }
        }
        Text(
            when (settings.chartBasalMode) {
                BasalChartMode.OFF -> "Basal wird im Glukose-Diagramm ausgeblendet."
                BasalChartMode.ACTIVITY_RATE -> "Empfohlen: zeigt die geschätzte Basal-Wirkrate (IE/h) im Steady State samt Spritzmarkern."
                BasalChartMode.MARKER_ONLY -> "Minimalistisch: zeigt nur den Spritzzeitpunkt am unteren Rand; Wirkrate in IE/h erscheint im Cursor."
                BasalChartMode.REMAINING_DEPOT -> "Zeigt die rechnerisch noch im Depot verbleibende Menge (IE) als Abbaukurve."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                title = "Systemfarben (Material You)",
                description = "Standardmäßig nutzt die App ruhiges Petrol, damit Warnfarben klar getrennt bleiben.",
                checked = settings.dynamicColor,
                onChange = { on -> vm.updateSettings { it.copy(dynamicColor = on) } }
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionTitle("Konto")
        var storedCount by remember { mutableStateOf<Int?>(null) }
        var confirmLogout by remember { mutableStateOf(false) }
        LaunchedEffect(confirmLogout) {
            storedCount = runCatching { exportManager.stored().count }.getOrNull()
        }
        Text(
            "Einstellungen werden sofort gespeichert. Abmelden löscht Libre-Sitzung, Glukoseverlauf und Tief-Bewertungen von diesem Gerät. Tagebuch, Lebensmittel, Favoriten, Fotos und App-Einstellungen bleiben erhalten.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { confirmLogout = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text("Abmelden") }
            OutlinedButton(onClick = { onSelectCategory(SettingsCategory.DATA_BACKUP) }) {
                Text("Zur Gesamtsicherung")
            }
        }
        if (confirmLogout) {
            AlertDialog(
                onDismissRequest = { confirmLogout = false },
                title = { Text("Wirklich abmelden?") },
                text = {
                    val countTxt = storedCount?.let { "$it gespeicherte Glukosewerte" } ?: "der gespeicherte Glukoseverlauf"
                    Text(
                        "Die Sitzung, $countTxt und Tief-Bewertungen werden gelöscht (LibreLinkUp liefert beim erneuten Login nur ca. 12 h Verlauf zurück). Tagebuch, Lebensmittel, Fotos & Einstellungen bleiben erhalten."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { confirmLogout = false; vm.logout() }) {
                        Text("Abmelden", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            confirmLogout = false
                            onSelectCategory(SettingsCategory.DATA_BACKUP)
                        }) { Text("Vorher sichern") }
                        TextButton(onClick = { confirmLogout = false }) { Text("Abbrechen") }
                    }
                }
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TherapySettingsCategory(
    vm: GlucoseViewModel,
    journalVm: JournalViewModel,
    journal: Journal?,
    onSelectCategory: (SettingsCategory?) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        if (journal == null) {
            Text("Therapiedaten werden geladen …", style = MaterialTheme.typography.bodyMedium)
        } else {
            TherapySettingsContent(
                vm = journalVm,
                j = journal,
                glucoseSettingsOverride = settings,
                onUpdateGlucoseSettings = { transform -> vm.updateSettings(transform) },
                onOpenAlarmSettings = { onSelectCategory(SettingsCategory.ALARMS_POLL) }
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmsAndPollSettings(
    vm: GlucoseViewModel,
    journal: Journal?,
    onSelectCategory: (SettingsCategory?) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val powerManager = remember { ctx.getSystemService(PowerManager::class.java) }
    var batteryExempt by remember { mutableStateOf(powerManager.isIgnoringBatteryOptimizations(ctx.packageName)) }
    val batteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { batteryExempt = powerManager.isIgnoringBatteryOptimizations(ctx.packageName) }

    var showLowEvents by remember { mutableStateOf(false) }
    if (showLowEvents) LowEventsDialog(vm, settings, onDismiss = { showLowEvents = false })

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    fun openChannel(channelId: String) {
        runCatching {
            ctx.startActivity(
                Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, channelId)
            )
        }
    }

    val allowed = PollInterval.allowed

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Hintergrund-Abruf")
        SwitchRow(
            title = "Aktualisierung + Benachrichtigung",
            description = "Hält den Wert aktuell, auch wenn die App geschlossen ist. Zeigt ihn in der Statusleiste und startet nach einem Neustart automatisch.",
            checked = settings.backgroundEnabled,
            onChange = { on -> vm.updateSettings { it.copy(backgroundEnabled = on) } }
        )
        if (settings.backgroundEnabled && !batteryExempt) {
            Text(
                "Akku-Optimierung ist für GlucoBridge aktiv – Android kann Abrufe bei ausgeschaltetem Display verzögern.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = {
                    runCatching {
                        batteryLauncher.launch(
                            Intent(
                                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${ctx.packageName}")
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Akku-Optimierung ausschalten") }
            Spacer(Modifier.height(16.dp))
        }

        SectionTitle("Abruf vom Server (Handy)")
        Text("Abrufintervall: alle ${settings.pollIntervalMin} min", style = MaterialTheme.typography.bodyLarge)
        val idx = allowed.indexOf(settings.pollIntervalMin).coerceAtLeast(0)
        Slider(
            value = idx.toFloat(),
            onValueChange = { v ->
                val i = v.roundToInt().coerceIn(0, allowed.size - 1)
                vm.updateSettings { it.copy(pollIntervalMin = allowed[i]) }
            },
            valueRange = 0f..(allowed.size - 1).toFloat(),
            steps = (allowed.size - 2).coerceAtLeast(0)
        )
        SwitchRow(
            title = "Adaptives Abruf-Intervall",
            description = "Ruhig im Zielbereich: bis zu 3× länger (max. 15 min). Außerhalb, nahe Grenzen oder bei schnellem Trend: halbes Intervall (min. 1 min).",
            checked = settings.adaptivePolling,
            onChange = { on -> vm.updateSettings { it.copy(adaptivePolling = on) } }
        )
        SwitchRow(
            title = "Verlauf seltener holen",
            description = "Holt den kompletten Server-Verlauf nur alle 30 min statt bei jedem Abruf.",
            checked = settings.sparseHistoryFetch,
            onChange = { on -> vm.updateSettings { it.copy(sparseHistoryFetch = on) } }
        )
        SwitchRow(
            title = "Bei Abfall jede Minute abrufen",
            description = "Wenn der berechnete Pfeil fällt und die Tief-Grenze im Extremfall in 20 min erreichbar ist, wird unabhängig von Intervall & Nachtmodus jede Minute abgerufen.",
            checked = settings.fastPollOnFall,
            onChange = { on -> vm.updateSettings { it.copy(fastPollOnFall = on) } }
        )
        SwitchRow(
            title = "Nachtmodus für Abruf",
            description = "Im Zeitfenster seltener abrufen, solange der Wert unkritisch ist.",
            checked = settings.nightMode,
            onChange = { on -> vm.updateSettings { it.copy(nightMode = on) } }
        )
        if (settings.nightMode) {
            NightWindow(
                startHour = settings.nightStartHour,
                endHour = settings.nightEndHour,
                intervalMin = settings.nightIntervalMin,
                onStart = { h -> vm.updateSettings { it.copy(nightStartHour = h) } },
                onEnd = { h -> vm.updateSettings { it.copy(nightEndHour = h) } },
                onInterval = { m -> vm.updateSettings { it.copy(nightIntervalMin = m) } }
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SectionTitle("Alarme")
        Text(
            "Alarm am Handy und/oder auf der Uhr, sobald ein Wert die Alarmgrenze erreicht (unabhängig vom Zielbereich).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!settings.backgroundEnabled && (settings.alarmLowEnabled || settings.alarmLowHintEnabled || settings.alarmHighEnabled)) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Der Hintergrund-Abruf ist aus – Alarme kommen dann nur bei geöffneter App.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            TextButton(onClick = { vm.updateSettings { it.copy(backgroundEnabled = true) } }) {
                Text("Hintergrund-Abruf jetzt aktivieren")
            }
        }
        Spacer(Modifier.height(8.dp))

        SwitchRow(
            title = "Unterzucker-Hinweis (Vorwarnung)",
            description = "Sanfter Hinweis mit normalem Benachrichtigungston, bevor die kritische Schwelle erreicht wird.",
            checked = settings.alarmLowHintEnabled,
            onChange = { on ->
                vm.updateSettings { cur ->
                    val adjustedHint = if (on && cur.alarmLowEnabled && cur.alarmLowHintMgDl <= cur.alarmLowMgDl) {
                        (cur.alarmLowMgDl + 10).coerceAtMost(140)
                    } else cur.alarmLowHintMgDl
                    cur.copy(alarmLowHintEnabled = on, alarmLowHintMgDl = adjustedHint)
                }
                if (on && settings.alarmOnPhone) ensureNotificationPermission()
            }
        )
        if (settings.alarmLowHintEnabled) {
            Text(
                "Hinweis bei ≤ ${formatGlucose(settings.alarmLowHintMgDl, settings.unit)} ${unitLabel(settings.unit)}",
                style = MaterialTheme.typography.bodyLarge
            )
            Slider(
                value = settings.alarmLowHintMgDl.toFloat(),
                onValueChange = { v ->
                    val stepped = (v / 5f).roundToInt() * 5
                    vm.updateSettings { cur ->
                        val minHint = if (cur.alarmLowEnabled) (cur.alarmLowMgDl + 5).coerceAtMost(140) else 50
                        cur.copy(alarmLowHintMgDl = stepped.coerceIn(minHint, 140))
                    }
                },
                valueRange = 50f..140f,
                steps = ((140 - 50) / 5) - 1
            )
            OutlinedButton(onClick = { openChannel(GlucoseAlerter.CHANNEL_LOW_HINT) }) { Text("Ton & Vibration für Hinweis ändern") }
            Spacer(Modifier.height(12.dp))
        }

        SwitchRow(
            title = "Unterzucker-Warnung (kritisch)",
            description = "Laut mit Wecker-Lautstärke, auch wenn der Klingelton stumm ist.",
            checked = settings.alarmLowEnabled,
            onChange = { on ->
                vm.updateSettings { cur ->
                    val adjustedHint = if (on && cur.alarmLowHintEnabled && cur.alarmLowHintMgDl <= cur.alarmLowMgDl) {
                        (cur.alarmLowMgDl + 10).coerceAtMost(140)
                    } else cur.alarmLowHintMgDl
                    cur.copy(alarmLowEnabled = on, alarmLowHintMgDl = adjustedHint)
                }
                if (on && settings.alarmOnPhone) ensureNotificationPermission()
            }
        )
        if (settings.alarmLowEnabled) {
            Text(
                "Warnung bei ≤ ${formatGlucose(settings.alarmLowMgDl, settings.unit)} ${unitLabel(settings.unit)}",
                style = MaterialTheme.typography.bodyLarge
            )
            Slider(
                value = settings.alarmLowMgDl.toFloat(),
                onValueChange = { v ->
                    val stepped = ((v / 5f).roundToInt() * 5).coerceIn(40, 120)
                    vm.updateSettings { cur ->
                        val nextHint = if (cur.alarmLowHintEnabled && cur.alarmLowHintMgDl <= stepped) {
                            (stepped + 10).coerceAtMost(140)
                        } else cur.alarmLowHintMgDl
                        cur.copy(alarmLowMgDl = stepped, alarmLowHintMgDl = nextHint)
                    }
                },
                valueRange = 40f..120f,
                steps = ((120 - 40) / 5) - 1
            )
            OutlinedButton(onClick = { openChannel(GlucoseAlerter.CHANNEL_LOW) }) { Text("Ton & Vibration für Warnung ändern") }
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                title = "Alarm, wenn Werte ausbleiben",
                description = "Kommen seit 5 Minuten keine Werte mehr, während der Wert fiel und Tief in Reichweite war, wird wie bei Unterzucker-Warnung alarmiert.",
                checked = settings.gapAlarmEnabled,
                onChange = { on -> vm.updateSettings { it.copy(gapAlarmEnabled = on) } }
            )
        }

        SwitchRow(
            title = "Überzucker-Alarm",
            description = "Am Handy mit normalem Benachrichtigungston und Vibration.",
            checked = settings.alarmHighEnabled,
            onChange = { on ->
                vm.updateSettings { it.copy(alarmHighEnabled = on) }
                if (on && settings.alarmOnPhone) ensureNotificationPermission()
            }
        )
        if (settings.alarmHighEnabled) {
            Text(
                "Auslösen bei ≥ ${formatGlucose(settings.alarmHighMgDl, settings.unit)} ${unitLabel(settings.unit)}",
                style = MaterialTheme.typography.bodyLarge
            )
            Slider(
                value = settings.alarmHighMgDl.toFloat(),
                onValueChange = { v -> vm.updateSettings { it.copy(alarmHighMgDl = (v / 10f).roundToInt() * 10) } },
                valueRange = 140f..400f,
                steps = ((400 - 140) / 10) - 1
            )
            OutlinedButton(onClick = { openChannel(GlucoseAlerter.CHANNEL_HIGH) }) { Text("Ton & Vibration am Handy ändern") }
            Spacer(Modifier.height(12.dp))
        }

        Text("Wiederholen, solange der Wert außerhalb bleibt", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ALARM_REPEATS.forEach { m ->
                FilterChip(
                    selected = settings.alarmRepeatMin == m,
                    onClick = { vm.updateSettings { it.copy(alarmRepeatMin = m) } },
                    label = { Text(if (m == 0) "Nie" else "$m min") }
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        SectionTitle("Wo alarmieren")
        SwitchRow(
            title = "Am Handy",
            description = "Laute Benachrichtigung am Handy (in der Meldung für 30 min stummschaltbar).",
            checked = settings.alarmOnPhone,
            onChange = { on ->
                vm.updateSettings { it.copy(alarmOnPhone = on) }
                if (on) ensureNotificationPermission()
            }
        )
        SwitchRow(
            title = "Auf der Uhr",
            description = "Die Uhr vibriert selbst und zeigt Art, Wert und Grenze an – braucht aktive Uhr-Verbindung.",
            checked = settings.alarmOnWatch,
            onChange = { on -> vm.updateSettings { it.copy(alarmOnWatch = on) } }
        )
        if (!settings.alarmOnPhone && !settings.alarmOnWatch && (settings.alarmLowEnabled || settings.alarmHighEnabled)) {
            Text(
                "Weder Handy noch Uhr sind ausgewählt – es wird nirgends alarmiert.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SectionTitle("Wecker & Erinnerungen (Basal, SEA & Split)")
        SwitchRow(
            title = "Basisinsulin-Erinnerungen",
            description = "Erinnert täglich zu den geplanten Basal-Zeiten. Wurde Basal bereits eingetragen (bis ±6 h bei 1× täglich bzw. automatisch angepasst bei mehreren Gaben), bleibt der Alarm stumm.",
            checked = settings.basalReminderEnabled,
            onChange = { on ->
                vm.updateSettings { it.copy(basalReminderEnabled = on) }
                if (on && settings.reminderOnPhone) ensureNotificationPermission()
            }
        )
        val activeBasalSlots = journal?.therapy?.effectiveBasalSchedule()?.filter { it.reminderEnabled && it.units > 0.0 }.orEmpty()
        val basalSlotSummary = if (activeBasalSlots.isEmpty()) {
            "Noch keine Basal-Gaben mit aktiver Erinnerung hinterlegt."
        } else {
            "Geplante Zeiten: " + activeBasalSlots.joinToString(", ") { s ->
                val hhmm = "%02d:%02d".format(s.minuteOfDay / 60, s.minuteOfDay % 60)
                val uStr = if (s.units % 1.0 == 0.0) s.units.toInt().toString() else String.format("%.1f", s.units)
                "${s.label.ifBlank { "Basal" }} $hhmm ($uStr IE)"
            }
        }
        Text(basalSlotSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { onSelectCategory(SettingsCategory.THERAPY) }) {
            Text("Basal-Verteilung & Uhrzeiten bearbeiten ›")
        }
        SwitchRow(
            title = "Wecker-Modus (Alarm-Lautstärke)",
            description = "Klingelt bei Basal-, SEA- und Split-Erinnerungen auch bei stummem Klingelton laut (mit stärkerer Watch-Vibration).",
            checked = settings.reminderUseAlarmSound,
            onChange = { on -> vm.updateSettings { it.copy(reminderUseAlarmSound = on) } }
        )
        OutlinedButton(
            onClick = {
                openChannel(if (settings.reminderUseAlarmSound) BolusTimerManager.CHANNEL_ALARM_ID else BolusTimerManager.CHANNEL_ID)
            }
        ) { Text("Ton & Vibration für Erinnerungen ändern") }
        Spacer(Modifier.height(8.dp))
        SwitchRow(
            title = "Erinnerungen am Handy",
            description = "Zeigt Basal-, SEA- und Split-Benachrichtigungen auf dem Smartphone.",
            checked = settings.reminderOnPhone,
            onChange = { on ->
                vm.updateSettings { it.copy(reminderOnPhone = on) }
                if (on) ensureNotificationPermission()
            }
        )
        SwitchRow(
            title = "Erinnerungen auf der Uhr",
            description = "Vibriert auf der Pixel Watch mit direkter ✓ Gespritzt-Bestätigung.",
            checked = settings.reminderOnWatch,
            onChange = { on -> vm.updateSettings { it.copy(reminderOnWatch = on) } }
        )
        if (!settings.reminderOnPhone && !settings.reminderOnWatch) {
            Text(
                "Hinweis: Beide Ziele sind aus – Erinnerungen bleiben lautlos.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(Modifier.height(6.dp))
        Text("Schlummerzeit für Basisinsulin", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(5, 10, 15, 30).forEach { m ->
                FilterChip(
                    selected = settings.basalReminderSnoozeMin == m,
                    onClick = { vm.updateSettings { it.copy(basalReminderSnoozeMin = m) } },
                    label = { Text("$m min") }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Nach-Erinnern bei offenem Basal (max. 3×)", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(0, 15, 30, 60).forEach { m ->
                FilterChip(
                    selected = settings.basalReminderRepeatMin == m,
                    onClick = { vm.updateSettings { it.copy(basalReminderRepeatMin = m) } },
                    label = { Text(if (m == 0) "Nie" else "alle $m min") }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Schlummerzeit für Split-Bolus", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(5, 10, 15, 30).forEach { m ->
                FilterChip(
                    selected = settings.bolusTimerSnoozeMin == m,
                    onClick = { vm.updateSettings { it.copy(bolusTimerSnoozeMin = m) } },
                    label = { Text("$m min") }
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        SectionTitle("Sensorstörungen und Fehlalarme")
        SwitchRow(
            title = "Sensorstörungen bereinigen",
            description = "Widersprüchliche Live-Werte und kurze Druckeinbrüche werden für Verlauf, Kennzahlen, Pfeil und Vorschau bereinigt (Alarme bleiben unberührt).",
            checked = settings.sensorCleanup,
            onChange = { on -> vm.updateSettings { it.copy(sensorCleanup = on) } }
        )
        OutlinedButton(onClick = { showLowEvents = true }) { Text("Tief-Ereignisse bearbeiten (14 Tage)") }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchAndAutoSettings(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var showWatchLog by rememberSaveable { mutableStateOf(false) }
    val sigThreshold = if (settings.unit == GlucoseUnit.MMOL_L) "0,3 mmol/L" else "5 mg/dL"

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Wear OS Uhr (Push & Anzeige)")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = settings.wearMode == WearMode.PUSH,
                onClick = { vm.updateSettings { it.copy(wearMode = WearMode.PUSH) } },
                label = { Text("Immer aktuell") }
            )
            FilterChip(
                selected = settings.wearMode == WearMode.ON_DEMAND,
                onClick = { vm.updateSettings { it.copy(wearMode = WearMode.ON_DEMAND) } },
                label = { Text("Akkusparen (auf Abruf)") }
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (settings.wearMode == WearMode.PUSH)
                "Jeder neue Wert wird direkt an die Uhr gesendet."
            else
                "Die Uhr holt den Wert erst beim Öffnen von App/Kachel oder Antippen der Complication (Unterzucker wird immer sofort gemeldet).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (settings.wearMode == WearMode.PUSH && !settings.backgroundEnabled) {
            Spacer(Modifier.height(6.dp))
            Text("Hinweis: Ohne Hintergrund-Abruf wird nur bei geöffneter App gepusht.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { vm.updateSettings { it.copy(backgroundEnabled = true) } }) {
                Text("Hintergrund-Abruf jetzt aktivieren")
            }
        }
        Spacer(Modifier.height(12.dp))

        SwitchRow(
            title = "Vorschau auch auf der Uhr",
            description = "Uhr-App und Kachel zeigen den Fächer zum zuletzt übertragenen Wert.",
            checked = settings.forecastOnWatch,
            onChange = { on -> vm.updateSettings { it.copy(forecastOnWatch = on) } }
        )
        SwitchRow(
            title = "Alarme auf der Uhr",
            description = "Die Uhr vibriert selbst bei Unter-/Überzucker – auch wenn das Handy stumm ist.",
            checked = settings.alarmOnWatch,
            onChange = { on -> vm.updateSettings { it.copy(alarmOnWatch = on) } }
        )

        val pushActive = settings.wearMode == WearMode.PUSH
        if (!pushActive) {
            Text(
                "Die folgenden Push-Feineinstellungen greifen nur im Modus „Immer aktuell“:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
        }
        Column(Modifier.alpha(if (pushActive) 1f else 0.5f)) {
            val pushSteps = PUSH_INTERVALS
            val pushIdx = pushSteps.indexOf(settings.wearPushIntervalMin).coerceAtLeast(0)
            Text(
                if (settings.wearPushIntervalMin == 0) "Push-Intervall: jeder neue Wert"
                else "Push-Intervall: höchstens alle ${settings.wearPushIntervalMin} min",
                style = MaterialTheme.typography.bodyLarge
            )
            Slider(
                value = pushIdx.toFloat(),
                onValueChange = { v ->
                    val i = v.roundToInt().coerceIn(0, pushSteps.size - 1)
                    vm.updateSettings { it.copy(wearPushIntervalMin = pushSteps[i]) }
                },
                valueRange = 0f..(pushSteps.size - 1).toFloat(),
                steps = pushSteps.size - 2
            )
            SwitchRow(
                title = "Push: adaptiver Abstand",
                description = "Ruhig im Zielbereich: bis 3× länger (max. 15 min). Kritische Werte gehen immer sofort raus.",
                checked = settings.wearAdaptive,
                onChange = { on -> vm.updateSettings { it.copy(wearAdaptive = on) } }
            )
            SwitchRow(
                title = "Push: Nachtmodus",
                description = "Im Zeitfenster seltener an die Uhr senden, solange unkritisch.",
                checked = settings.wearNightMode,
                onChange = { on -> vm.updateSettings { it.copy(wearNightMode = on) } }
            )
            if (settings.wearNightMode) {
                NightWindow(
                    startHour = settings.wearNightStartHour,
                    endHour = settings.wearNightEndHour,
                    intervalMin = settings.wearNightIntervalMin,
                    onStart = { h -> vm.updateSettings { it.copy(wearNightStartHour = h) } },
                    onEnd = { h -> vm.updateSettings { it.copy(wearNightEndHour = h) } },
                    onInterval = { m -> vm.updateSettings { it.copy(wearNightIntervalMin = m) } }
                )
            }
            SwitchRow(
                title = "Push: nur relevante Änderungen",
                description = "Sendet erst ab $sigThreshold Unterschied, bei Trend- oder Zonenwechsel (spätestens alle 10 min). Kritische Werte immer sofort.",
                checked = settings.wearSignificantOnly,
                onChange = { on -> vm.updateSettings { it.copy(wearSignificantOnly = on) } }
            )
            Text("Push: Verlauf an die Uhr", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = settings.wearHistoryMode == WearHistoryMode.FULL,
                    onClick = { vm.updateSettings { it.copy(wearHistoryMode = WearHistoryMode.FULL) } },
                    label = { Text("Immer komplett") }
                )
                FilterChip(
                    selected = settings.wearHistoryMode == WearHistoryMode.RECENT,
                    onClick = { vm.updateSettings { it.copy(wearHistoryMode = WearHistoryMode.RECENT) } },
                    label = { Text("Nur neue Werte") }
                )
            }
            Spacer(Modifier.height(10.dp))
            Text("Push: Zustellung", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = settings.wearUrgency == WearUrgency.ALWAYS,
                    onClick = { vm.updateSettings { it.copy(wearUrgency = WearUrgency.ALWAYS) } },
                    label = { Text("Immer sofort") }
                )
                FilterChip(
                    selected = settings.wearUrgency == WearUrgency.OUT_OF_RANGE,
                    onClick = { vm.updateSettings { it.copy(wearUrgency = WearUrgency.OUT_OF_RANGE) } },
                    label = { Text("Sofort nur wenn nötig") }
                )
            }
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                title = "Push: nicht ohne verbundene Uhr",
                description = "Überspringt Pushes, solange keine Uhr verbunden ist.",
                checked = settings.wearSkipWhenDisconnected,
                onChange = { on -> vm.updateSettings { it.copy(wearSkipWhenDisconnected = on) } }
            )
        }

        TextButton(onClick = { showWatchLog = !showWatchLog }) {
            Text(if (showWatchLog) "Erweitert: Uhr-Bewegungsprotokoll ausblenden ▴" else "Erweitert: Uhr-Bewegungsprotokoll anzeigen ▾")
        }
        if (showWatchLog) {
            WatchActivitySection()
            Spacer(Modifier.height(12.dp))
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SectionTitle("Android Auto & Widget")
        Text(
            "GlucoBridge stellt ein eigenes Startbildschirm-Widget („GlucoBridge Glukose“) sowie eine Android-Auto-Übersicht bereit. Das Widget lässt sich am Handy platzieren und – sobald in deinen Android-Auto-Einstellungen „Car Widgets“ verfügbar ist – direkt neben Maps und Spotify einbinden. Hinweis: Die Auto-Statusleiste neben Uhr/Akku ist für Dritt-Apps gesperrt; bei manueller APK-Installation im Auto-Entwicklermodus „Unbekannte Quellen“ aktivieren.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        SwitchRow(
            title = "Stille Status-Karte im Auto-Benachrichtigungscenter",
            description = "Zeigt den aktuellen Wert samt Trendpfeil direkt im Benachrichtigungstitel unter der Auto-Glocke (still, ohne Popup-Overlay, parallel zu Maps & Spotify).",
            checked = settings.androidAutoStatusNotification,
            onChange = { on -> vm.updateSettings { it.copy(androidAutoStatusNotification = on) } }
        )
        SwitchRow(
            title = "Alarm-Banner in Android Auto",
            description = "Zeigt bei Unter-/Überzucker ein kurzes Hinweis-Banner im Auto-Display neben Maps/Spotify – nur solange Android Auto aktiv verbunden ist (keine doppelte Handy-Benachrichtigung).",
            checked = settings.androidAutoAlerts,
            onChange = { on -> vm.updateSettings { it.copy(androidAutoAlerts = on) } }
        )
        SwitchRow(
            title = "Optionale Media-Kachel (Coolwalk Split-Screen)",
            description = "Zeigt den aktuellen Wert samt 3h-Kurve in der Auto-Media-Kachel (belegt den Media-Slot, nicht gleichzeitig mit Spotify nutzbar).",
            checked = settings.androidAutoMediaWidget,
            onChange = { on ->
                GlucoAutoRenderer.applyMediaWidgetEnabled(ctx, on)
                vm.updateSettings { it.copy(androidAutoMediaWidget = on) }
            }
        )
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickAccessSettings(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var assistantHeld by remember { mutableStateOf(isAssistantRoleHeld(ctx)) }
    val assistantAvailable = remember { isAssistantRoleAvailable(ctx) }
    val assistantLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { assistantHeld = isAssistantRoleHeld(ctx) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Standardaktion für Schnellzugriff")
        Text(
            "Gilt beim langen Drücken der Power-Taste (Assistent), für Pixel Quick Tap und die Schnelleinstellungs-Kachel „GlucoBridge +“:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QuickLaunchAction.entries.forEach { action ->
                FilterChip(
                    selected = settings.quickTriggerAction == action,
                    onClick = { vm.updateSettings { it.copy(quickTriggerAction = action) } },
                    label = { Text(action.label) }
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        SwitchRow(
            title = "Schnellstart-Symbol (z. B. Pixel Quick Tap)",
            description = "Aktiviert ein eigenes Startsymbol „GlucoBridge Schnellstart“ – ideal für System → Gesten → Quick Tap (Doppeltippen auf Rückseite → App öffnen), ohne Gemini auf der Power-Taste zu ersetzen.",
            checked = settings.quickTapLauncherEnabled,
            onChange = { on ->
                applyQuickTapAliasEnabled(ctx, on)
                vm.updateSettings { it.copy(quickTapLauncherEnabled = on) }
            }
        )
        if (assistantAvailable) {
            OutlinedButton(
                onClick = {
                    requestAssistantRoleIntent(ctx)?.let { runCatching { assistantLauncher.launch(it) } }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (assistantHeld) "✓ GlucoBridge ist Standard-Assistent (Power-Taste)"
                    else "Power-Taste gedrückt halten einrichten (Assistent)"
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        Text(
            "Alternativ stehen immer die App-Shortcuts (App-Icon lange drücken: Foto, Strichcode, Mahlzeit, Bolus) sowie die Android-Schnelleinstellungs-Kachel „GlucoBridge +“ zur Verfügung.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DataAndBackupSettings(
    vm: GlucoseViewModel,
    journalVm: JournalViewModel,
    journal: Journal?,
    modifier: Modifier = Modifier
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val container = remember { (context.applicationContext as GlucoBridgeApp).container }
    val store = remember { container.exportSettingsStore }
    val manager = remember { container.exportManager }
    val scope = rememberCoroutineScope()

    var cfg by remember { mutableStateOf(store.load()) }
    var secret by remember { mutableStateOf(store.nightscoutSecret) }
    var showSecret by remember { mutableStateOf(false) }
    var fileStatus by remember { mutableStateOf<String?>(null) }
    var hcStatus by remember { mutableStateOf<String?>(null) }
    var nsStatus by remember { mutableStateOf<String?>(null) }
    var historyStatus by remember { mutableStateOf<String?>(null) }

    var aiDownloadBusy by remember { mutableStateOf(false) }
    var aiProgressText by remember { mutableStateOf<String?>(null) }
    var aiStatusTick by remember { mutableIntStateOf(0) }
    val aiStatus by produceState<PhotoStatus?>(null, aiStatusTick) {
        value = journalVm.photoStatus()
    }

    val hc = remember { container.healthConnectExporter }
    val uploader = remember { container.nightscoutUploader }
    val hcLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        val ok = granted.containsAll(hc.permissions)
        store.save(store.load().copy(healthConnectEnabled = ok))
        cfg = store.load()
        hcStatus = if (ok) "Health Connect freigegeben." else "Freigabe abgelehnt."
    }
    val hcReadLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) {
        scope.launch {
            val ok = hc.hasReadActivityPermission()
            val updated = store.load().copy(healthConnectImportActivities = ok)
            store.save(updated)
            cfg = updated
            if (ok) {
                val now = System.currentTimeMillis()
                val ev = runCatching { hc.readActivities(now - 30L * 86_400_000L, now) }.getOrDefault(emptyList())
                val n = container.journalRepository.mergeExternalActivities(ev)
                hcStatus = if (n > 0) "Training & Schlaf freigegeben · $n Einträge übernommen."
                else "Training & Schlaf freigegeben (keine neuen Einträge in 30 Tagen)."
            } else {
                hcStatus = "Lese-Freigabe für Training & Schlaf abgelehnt."
            }
        }
    }

    fun persist(next: ExportSettings) { cfg = next; store.save(next) }

    var reload by remember { mutableStateOf(0) }
    var stored by remember { mutableStateOf<ExportManager.Stored?>(null) }
    var inRange by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(cfg.rangeHours, cfg.customFromMs, cfg.customToMs, settings.historyRetentionDays, reload) {
        stored = runCatching { manager.stored() }.getOrNull()
        inRange = runCatching { manager.count(cfg) }.getOrNull()
    }
    var confirmClear by remember { mutableStateOf(false) }
    var pendingRetention by remember { mutableStateOf<Int?>(null) }

    fun doExport(fmt: ExportManager.Format) {
        scope.launch {
            runCatching {
                val rd = manager.readings(cfg)
                if (rd.isEmpty()) { fileStatus = "Kein Verlauf im gewählten Zeitraum."; return@launch }
                val intent = manager.shareIntent(fmt, rd)
                context.startActivity(Intent.createChooser(intent, "Export teilen"))
                fileStatus = "${rd.size} Werte als ${fmt.name} exportiert."
            }.onFailure { fileStatus = "Export-Fehler: ${it.message}" }
        }
    }

    fun pickDate(initialMs: Long, onPicked: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = if (initialMs > 0L) initialMs else System.currentTimeMillis() }
        runCatching {
            DatePickerDialog(
                context,
                { _, y, m, d ->
                    val c = Calendar.getInstance()
                    c.clear()
                    c.set(y, m, d)
                    onPicked(c.timeInMillis)
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Lokale KI & Texterkennung")
        Text("ML Kit Texterkennung (Etiketten): Bereit (offline auf dem Gerät).", style = MaterialTheme.typography.bodyMedium)
        val aiText = when (aiStatus) {
            PhotoStatus.READY -> "Gemini Nano (Teller- & Etikett-KI): Bereit."
            PhotoStatus.DOWNLOADABLE -> "Gemini Nano: Noch nicht geladen (WLAN empfohlen)."
            PhotoStatus.DOWNLOADING -> "Gemini Nano: Modell wird heruntergeladen …"
            PhotoStatus.UNAVAILABLE -> "Gemini Nano: Auf diesem Gerät nicht unterstützt (Etikett-OCR läuft trotzdem)."
            null -> journalVm.photoProblem ?: "Gemini Nano: Wird geprüft / im Build nicht aktiv."
        }
        Text(aiText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (aiDownloadBusy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        aiProgressText?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        if (aiStatus == PhotoStatus.DOWNLOADABLE && !aiDownloadBusy) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = {
                aiDownloadBusy = true
                aiProgressText = "Lade Gemini-Nano-Modell …"
                scope.launch {
                    runCatching {
                        journalVm.preparePhoto { bytes ->
                            val mb = bytes / (1024 * 1024)
                            aiProgressText = "Heruntergeladen: $mb MB …"
                        }
                    }
                    aiDownloadBusy = false
                    aiProgressText = "Modell-Prüfung abgeschlossen."
                    aiStatusTick++
                }
            }) { Text("Lokales KI-Modell jetzt laden") }
        }

        if (journal != null) {
            Spacer(Modifier.height(16.dp))
            DataSection(
                vm = journalVm,
                j = journal,
                onBackupRestored = {
                    reload++
                    cfg = store.load()
                }
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        SectionTitle("Gespeicherter Glukoseverlauf")
        Text(
            stored?.let { st ->
                val oldest = st.oldestEpochMillis
                if (st.count == 0 || oldest == null) "Noch keine Werte gespeichert."
                else "${st.count} Werte seit ${dayLabel(oldest)}."
            } ?: "…",
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            "Jeder abgerufene Glukosewert wird lokal gespeichert. Beim Abmelden wird der Verlauf gelöscht — mit der Gesamtsicherung (.zip) oben kannst du ihn zuvor sichern und später wiederherstellen.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Text("Aufbewahren", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            RETENTION_DAYS.forEach { days ->
                FilterChip(
                    selected = settings.historyRetentionDays == days,
                    onClick = {
                        val current = settings.historyRetentionDays
                        val shorter = days > 0 && (current == 0 || days < current)
                        if (shorter) pendingRetention = days
                        else vm.updateSettings { it.copy(historyRetentionDays = days) }
                    },
                    label = { Text(retentionLabel(days)) }
                )
                Spacer(Modifier.width(6.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { confirmClear = true },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
        ) { Text("Glukoseverlauf jetzt löschen") }
        historyStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        pendingRetention?.let { days ->
            AlertDialog(
                onDismissRequest = { pendingRetention = null },
                title = { Text("Aufbewahrung verkürzen?") },
                text = { Text("Alle Werte, die älter als ${retentionLabel(days)} sind, werden sofort und endgültig gelöscht.") },
                confirmButton = {
                    TextButton(onClick = {
                        pendingRetention = null
                        vm.updateSettings { it.copy(historyRetentionDays = days) }
                        scope.launch { delay(800); reload++ }
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { pendingRetention = null }) { Text("Abbrechen") } }
            )
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Glukoseverlauf löschen?") },
                text = {
                    Text("Alle gespeicherten Glukosewerte werden endgültig gelöscht. Tagebuch, Lebensmittel, Anmeldung und Einstellungen bleiben erhalten.")
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmClear = false
                        scope.launch { vm.clearHistory().join(); reload++; historyStatus = "Glukoseverlauf gelöscht." }
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Abbrechen") } }
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Zeitraum für Glukose-Export & Sync")
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            EXPORT_RANGES_H.forEach { h ->
                FilterChip(
                    selected = cfg.rangeHours == h,
                    onClick = {
                        if (h == ExportSettings.RANGE_CUSTOM && cfg.customFromMs <= 0L) {
                            val today = startOfToday()
                            persist(cfg.copy(rangeHours = h, customFromMs = today - 6 * 86_400_000L, customToMs = today))
                        } else persist(cfg.copy(rangeHours = h))
                    },
                    label = { Text(rangeLabel(h)) }
                )
                Spacer(Modifier.width(6.dp))
            }
        }
        if (cfg.rangeHours == ExportSettings.RANGE_CUSTOM) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickDate(cfg.customFromMs) { persist(cfg.copy(customFromMs = it)) } }) {
                    Text("Von ${dayLabel(cfg.customFromMs)}")
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { pickDate(cfg.customToMs) { persist(cfg.copy(customToMs = it)) } }) {
                    Text("Bis ${dayLabel(cfg.customToMs)}")
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            inRange?.let { "$it Werte im gewählten Zeitraum (für Glukose-Export, Health Connect & Nightscout)." } ?: "…",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))
        SectionTitle("Glukoseverlauf teilen")
        Button(onClick = { doExport(ExportManager.Format.CSV) }, modifier = Modifier.fillMaxWidth()) { Text("Glukose als CSV teilen") }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { doExport(ExportManager.Format.FHIR) }, modifier = Modifier.fillMaxWidth()) { Text("Glukose als FHIR (JSON) teilen") }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { doExport(ExportManager.Format.NIGHTSCOUT) }, modifier = Modifier.fillMaxWidth()) { Text("Glukose als Nightscout-JSON teilen") }
        fileStatus?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Health Connect (Google Health)")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Glukosewerte automatisch schreiben", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = cfg.healthConnectEnabled,
                onCheckedChange = { on ->
                    if (on) {
                        if (hc.available()) hcLauncher.launch(hc.permissions)
                        else hcStatus = "Health Connect ist auf diesem Gerät nicht verfügbar."
                    } else persist(cfg.copy(healthConnectEnabled = false))
                }
            )
        }
        Text(
            "Stellt Glukosewerte anderen Android-Apps bereit.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                scope.launch {
                    if (!hc.available()) { hcStatus = "Health Connect nicht verfügbar."; return@launch }
                    if (!hc.hasPermission()) { hcStatus = "Bitte zuerst oben freigeben."; return@launch }
                    val rd = manager.readings(cfg)
                    if (rd.isEmpty()) { hcStatus = "Kein Verlauf im gewählten Zeitraum."; return@launch }
                    runCatching { hc.write(rd) }
                        .onSuccess { hcStatus = "$it Werte nach Health Connect geschrieben." }
                        .onFailure { hcStatus = "HC-Fehler: ${it.message}" }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Zeitraum nach Health Connect schreiben") }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Training & Schlaf automatisch einlesen", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = cfg.healthConnectImportActivities,
                onCheckedChange = { on ->
                    if (on) {
                        if (!hc.available()) {
                            hcStatus = "Health Connect ist auf diesem Gerät nicht verfügbar."
                        } else {
                            scope.launch {
                                if (hc.hasReadActivityPermission()) {
                                    persist(cfg.copy(healthConnectImportActivities = true))
                                    val now = System.currentTimeMillis()
                                    val ev = runCatching { hc.readActivities(now - 30L * 86_400_000L, now) }.getOrDefault(emptyList())
                                    val n = container.journalRepository.mergeExternalActivities(ev)
                                    hcStatus = if (n > 0) "$n Aktivitäten aus Health Connect übernommen." else "Keine neuen Aktivitäten gefunden."
                                } else {
                                    hcReadLauncher.launch(hc.readActivityPermissions)
                                }
                            }
                        }
                    } else {
                        persist(cfg.copy(healthConnectImportActivities = false))
                    }
                }
            )
        }
        Text(
            "Übernimmt Workouts (inkl. Fitbit/Pixel Watch), Schlafzeiten und Puls für Analyse & Vorhersage (ohne Duplikate).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                scope.launch {
                    if (!hc.available()) { hcStatus = "Health Connect nicht verfügbar."; return@launch }
                    if (!hc.hasReadActivityPermission()) {
                        hcReadLauncher.launch(hc.readActivityPermissions)
                        return@launch
                    }
                    runCatching {
                        val now = System.currentTimeMillis()
                        val ev = hc.readActivities(now - 30L * 86_400_000L, now)
                        container.journalRepository.mergeExternalActivities(ev)
                    }.onSuccess { n ->
                        hcStatus = if (n > 0) "$n Aktivitäten übernommen oder aktualisiert." else "Keine neuen Aktivitäten in den letzten 30 Tagen."
                    }.onFailure { hcStatus = "HC-Import-Fehler: ${it.message}" }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Training & Schlaf jetzt importieren (30 Tage)") }
        hcStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Nightscout-Upload")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Automatischer Upload", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked = cfg.nightscoutEnabled, onCheckedChange = { persist(cfg.copy(nightscoutEnabled = it)) })
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = cfg.nightscoutUrl,
            onValueChange = { persist(cfg.copy(nightscoutUrl = it)) },
            label = { Text("Nightscout-URL (https://…)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = secret,
            onValueChange = { secret = it; store.nightscoutSecret = it },
            label = { Text("API-Secret") },
            singleLine = true,
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showSecret = !showSecret }) {
                    Text(if (showSecret) "Verbergen" else "Zeigen")
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                scope.launch {
                    if (cfg.nightscoutUrl.isBlank()) { nsStatus = "Bitte Nightscout-URL angeben."; return@launch }
                    val rd = manager.readings(cfg)
                    if (rd.isEmpty()) { nsStatus = "Kein Verlauf im gewählten Zeitraum."; return@launch }
                    uploader.upload(cfg.nightscoutUrl, secret, rd)
                        .onSuccess { nsStatus = "$it Werte zu Nightscout hochgeladen." }
                        .onFailure { nsStatus = "Upload-Fehler: ${it.message}" }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Zeitraum jetzt hochladen") }
        nsStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "URL/Secret werden verschlüsselt gespeichert. Bei aktivem Schalter werden neue Werte automatisch hochgeladen.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
    }
}

private val EXPORT_RANGES_H = listOf(
    6, 12, 24, 72, 168, 720, 2160, ExportSettings.RANGE_ALL, ExportSettings.RANGE_CUSTOM
)
private val RETENTION_DAYS = listOf(30, 90, 365, 0)

private fun retentionLabel(days: Int): String = when (days) {
    0 -> "Alles"
    365 -> "1 Jahr"
    else -> "$days Tage"
}

private fun dayLabel(ms: Long): String =
    if (ms <= 0L) "–" else java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()).format(java.util.Date(ms))

private fun startOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun rangeLabel(h: Int): String = when {
    h == ExportSettings.RANGE_ALL -> "Alles"
    h == ExportSettings.RANGE_CUSTOM -> "Eigener"
    h < 24 -> "${h}h"
    h == 24 -> "24h"
    else -> "${h / 24} T"
}

private val NIGHT_INTERVALS = listOf(5, 10, 15, 20, 30, 45, 60)
private val ALARM_REPEATS = listOf(0, 5, 10, 15, 30, 60)
private val PUSH_INTERVALS = listOf(0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60)

@Composable
private fun NightWindow(
    startHour: Int, endHour: Int, intervalMin: Int,
    onStart: (Int) -> Unit, onEnd: (Int) -> Unit, onInterval: (Int) -> Unit
) {
    Text("Beginn: $startHour:00 Uhr", style = MaterialTheme.typography.bodyLarge)
    Slider(
        value = startHour.toFloat(),
        onValueChange = { v -> onStart(v.roundToInt().coerceIn(0, 23)) },
        valueRange = 0f..23f,
        steps = 22
    )
    Text("Ende: $endHour:00 Uhr", style = MaterialTheme.typography.bodyLarge)
    Slider(
        value = endHour.toFloat(),
        onValueChange = { v -> onEnd(v.roundToInt().coerceIn(0, 23)) },
        valueRange = 0f..23f,
        steps = 22
    )
    val steps = NIGHT_INTERVALS
    val idx = steps.indexOf(intervalMin).coerceAtLeast(0)
    Text("Nachts: alle $intervalMin min", style = MaterialTheme.typography.bodyLarge)
    Slider(
        value = idx.toFloat(),
        onValueChange = { v -> onInterval(steps[v.roundToInt().coerceIn(0, steps.size - 1)]) },
        valueRange = 0f..(steps.size - 1).toFloat(),
        steps = steps.size - 2
    )
    Spacer(Modifier.height(16.dp))
}

@Composable
internal fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
}
