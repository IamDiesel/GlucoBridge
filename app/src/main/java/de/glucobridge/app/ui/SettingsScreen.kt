package de.glucobridge.app.ui

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.PermissionController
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.alarm.GlucoseAlerter
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.auto.GlucoAutoRenderer
import de.glucobridge.app.data.ExportSettings
import de.glucobridge.app.export.ExportManager
import de.glucobridge.app.quick.applyQuickTapAliasEnabled
import de.glucobridge.app.quick.isAssistantRoleAvailable
import de.glucobridge.app.quick.isAssistantRoleHeld
import de.glucobridge.app.quick.requestAssistantRoleIntent
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.domain.BasalChartMode
import de.glucobridge.domain.DataSourceMode
import de.glucobridge.domain.PollInterval
import de.glucobridge.domain.QuickLaunchAction
import de.glucobridge.domain.WearHistoryMode
import de.glucobridge.domain.WearMode
import de.glucobridge.domain.WearUrgency
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Column(modifier.fillMaxSize()) {
        // Abruf (Pull) und Uhr (Push) sind bewusst getrennte Reiter.
        val titles = listOf("Allgemein", "Trend", "Abruf", "Uhr", "Alarm", "Export")
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            titles.forEachIndexed { i, title ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
            }
        }
        when (tab) {
            0 -> GeneralTab(vm, Modifier.fillMaxSize())
            1 -> TrendTab(vm, Modifier.fillMaxSize())
            2 -> PullTab(vm, Modifier.fillMaxSize())
            3 -> PushTab(vm, Modifier.fillMaxSize())
            4 -> AlarmTab(vm, Modifier.fillMaxSize())
            else -> ExportSettingsTab(vm, Modifier.fillMaxSize())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun GeneralTab(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()

    // Akku-Optimierung: nur mit Ausnahme darf die App im Doze-Modus zuverlaessig ins Netz.
    val ctx = LocalContext.current
    val powerManager = remember { ctx.getSystemService(PowerManager::class.java) }
    var batteryExempt by remember { mutableStateOf(powerManager.isIgnoringBatteryOptimizations(ctx.packageName)) }
    val batteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { batteryExempt = powerManager.isIgnoringBatteryOptimizations(ctx.packageName) }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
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

        Spacer(Modifier.height(24.dp))

        SectionTitle("Einheit")
        Row {
            FilterChip(
                selected = settings.unit == GlucoseUnit.MG_DL,
                onClick = { vm.updateSettings { it.copy(unit = GlucoseUnit.MG_DL) } },
                label = { Text("mg/dL") }
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = settings.unit == GlucoseUnit.MMOL_L,
                onClick = { vm.updateSettings { it.copy(unit = GlucoseUnit.MMOL_L) } },
                label = { Text("mmol/L") }
            )
        }

        Spacer(Modifier.height(24.dp))

        SectionTitle("Datenquelle")
        Row {
            FilterChip(
                selected = settings.dataSource == DataSourceMode.ALE,
                onClick = { vm.updateSettings { it.copy(dataSource = DataSourceMode.ALE) } },
                label = { Text("ALE (Standard)") }
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = settings.dataSource == DataSourceMode.REST,
                onClick = { vm.updateSettings { it.copy(dataSource = DataSourceMode.REST) } },
                label = { Text("REST") }
            )
        }
        if (!vm.aleAvailable) {
            Spacer(Modifier.height(6.dp))
            Text(
                "ALE-Modul (IP) ist noch nicht eingebunden – aktuell wird immer REST verwendet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(24.dp))

        SectionTitle("Hintergrund")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Aktualisierung + Benachrichtigung", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked = settings.backgroundEnabled, onCheckedChange = { on -> vm.updateSettings { it.copy(backgroundEnabled = on) } })
        }
        Text(
            "Hält den Wert aktuell, auch wenn die App geschlossen ist. Zeigt ihn als Zahl in der " +
                "Statusleiste und auf dem Sperrbildschirm; startet nach einem Neustart automatisch.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (settings.backgroundEnabled && !batteryExempt) {
            Spacer(Modifier.height(12.dp))
            Text(
                "Die Akku-Optimierung ist für GlucoBridge aktiv. Android kann Abrufe dann bei " +
                    "ausgeschaltetem Display verzögern oder auslassen.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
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
        }

        var assistantHeld by remember { mutableStateOf(isAssistantRoleHeld(ctx)) }
        val assistantAvailable = remember { isAssistantRoleAvailable(ctx) }
        val assistantLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { assistantHeld = isAssistantRoleHeld(ctx) }
        LaunchedEffect(settings.quickTapLauncherEnabled, settings.androidAutoMediaWidget) {
            applyQuickTapAliasEnabled(ctx, settings.quickTapLauncherEnabled)
            GlucoAutoRenderer.applyMediaWidgetEnabled(ctx, settings.androidAutoMediaWidget)
        }

        Spacer(Modifier.height(24.dp))
        SectionTitle("Darstellung & Diagramm")
        SwitchRow(
            title = "Schnelleingabe-Button (Glukose-Ansicht)",
            description = "Zeigt rechts neben dem Glukosewert einen +-Button mit Menü für Foto, Strichcode, Suchen, Bolus und Basal.",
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
        Spacer(Modifier.height(8.dp))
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
        Spacer(Modifier.height(8.dp))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SwitchRow(
                title = "Systemfarben (Material You)",
                description = "Standardmäßig nutzt die App ruhiges Petrol, damit Warnfarben klar getrennt bleiben.",
                checked = settings.dynamicColor,
                onChange = { on -> vm.updateSettings { it.copy(dynamicColor = on) } }
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionTitle("Schnellzugriff & Gesten")
        Text(
            "Zielaktion für Power-Taste (Assistent), Pixel Quick Tap und Schnelleinstellungs-Kachel:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QuickLaunchAction.entries.forEach { action ->
                FilterChip(
                    selected = settings.quickTriggerAction == action,
                    onClick = { vm.updateSettings { it.copy(quickTriggerAction = action) } },
                    label = { Text(action.label) }
                )
            }
        }
        Spacer(Modifier.height(12.dp))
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
            Text(
                "Hinweis: Wird GlucoBridge als digitaler Assistent gewählt, startet langes Drücken der Power-Taste diese Aktion anstelle von Gemini/Google Assistant. Alternativ stehen App-Shortcuts (App-Icon gedrückt halten) und die Schnelleinstellungs-Kachel „GlucoBridge +“ immer bereit.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionTitle("Android Auto")
        Text(
            "GlucoBridge stellt für Android Auto eine eigene Übersicht bereit (CarAppService). Hinweis: Die Auto-Statusleiste neben Uhr/Akku ist durch Google für Dritt-Apps gesperrt. Bei manueller APK-Installation in den Android-Auto-Einstellungen Entwicklermodus → „Unbekannte Quellen“ aktivieren.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        SwitchRow(
            title = "Stille Status-Karte im Auto-Benachrichtigungscenter",
            description = "Hält den aktuellen Wert lautlos und ohne Popup-Overlay unter der Auto-Glocke bereit (nur während Android Auto verbunden ist; funktioniert parallel zu Maps & Spotify).",
            checked = settings.androidAutoStatusNotification,
            onChange = { on -> vm.updateSettings { it.copy(androidAutoStatusNotification = on) } }
        )
        SwitchRow(
            title = "Alarm-Banner in Android Auto",
            description = "Zeigt bei Unter-/Überzucker ein kurzes Hinweis-Banner im Auto-Display – funktioniert gleichzeitig neben Google Maps und Spotify.",
            checked = settings.androidAutoAlerts,
            onChange = { on -> vm.updateSettings { it.copy(androidAutoAlerts = on) } }
        )
        SwitchRow(
            title = "Optionale Media-Kachel (Coolwalk Split-Screen)",
            description = "Zeigt den aktuellen Wert samt 3h-Kurve in der Auto-Media-Kachel neben Google Maps. Hinweis: Belegt den Media-Slot (nicht gleichzeitig mit Spotify nutzbar).",
            checked = settings.androidAutoMediaWidget,
            onChange = { on ->
                GlucoAutoRenderer.applyMediaWidgetEnabled(ctx, on)
                vm.updateSettings { it.copy(androidAutoMediaWidget = on) }
            }
        )

        Spacer(Modifier.height(32.dp))

        // Bewusst kein gefuellter, breiter Button: der saehe am Seitenende wie "Uebernehmen" aus.
        // Einstellungen werden sofort gespeichert; Abmelden ist eine eigene, abgesetzte Aktion.
        SectionTitle("Konto")
        Text(
            "Einstellungen werden sofort gespeichert. Abmelden entfernt die Sitzung und den " +
                "gespeicherten Verlauf von diesem Gerät.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        var confirmLogout by remember { mutableStateOf(false) }
        OutlinedButton(
            onClick = { confirmLogout = true },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
        ) { Text("Abmelden") }
        if (confirmLogout) {
            AlertDialog(
                onDismissRequest = { confirmLogout = false },
                title = { Text("Abmelden?") },
                text = { Text("Die Sitzung und der gespeicherte Verlauf werden gelöscht. Es werden keine Werte mehr abgerufen oder an die Uhr gesendet.") },
                confirmButton = {
                    TextButton(onClick = { confirmLogout = false; vm.logout() }) {
                        Text("Abmelden", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Abbrechen") } }
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullTab(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()

    val allowed = PollInterval.allowed

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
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
        Text("Wie oft das Handy den Wert vom Server holt. Unabhängig vom Push auf die Uhr (Reiter „Uhr“).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        SwitchRow(
            title = "Abruf: adaptives Intervall",
            description = "Ruhig und klar im Zielbereich: bis zu 3× länger (max. 15 min). Außerhalb, " +
                "nahe an den Grenzen oder bei schnellem Trend: halbes Intervall (min. 1 min).",
            checked = settings.adaptivePolling,
            onChange = { on -> vm.updateSettings { it.copy(adaptivePolling = on) } }
        )
        SwitchRow(
            title = "Abruf: Verlauf seltener holen",
            description = "Holt den Verlauf nur alle 30 min vom Server statt bei jedem Abruf " +
                "(eine statt drei Anfragen pro Abruf).",
            checked = settings.sparseHistoryFetch,
            onChange = { on -> vm.updateSettings { it.copy(sparseHistoryFetch = on) } }
        )
        SwitchRow(
            title = "Abruf: bei Abfall jede Minute",
            description = "Wenn der berechnete Pfeil fällt und die Tief-Grenze (Alarmgrenze, sonst untere " +
                "Zielgrenze) im Extremfall in 20 Minuten erreichbar ist, wird jede Minute abgerufen – unabhängig " +
                "von Intervall und Nachtmodus. Tief-Alarm, Vorschau und Extremlinie bleiben so dicht am Wert.",
            checked = settings.fastPollOnFall,
            onChange = { on -> vm.updateSettings { it.copy(fastPollOnFall = on) } }
        )
        SwitchRow(
            title = "Abruf: Nachtmodus",
            description = "Im Zeitfenster seltener abrufen, solange der Wert unkritisch ist. Achtung: " +
                "Auch Handy-Anzeige und Unterzucker-Erkennung werden dadurch nachts langsamer.",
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
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PushTab(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
        SectionTitle("Push auf die Uhr")
        Text(
            "Betrifft nur die Übertragung Handy → Uhr. Das Handy selbst bleibt so aktuell wie im Reiter „Abruf“ eingestellt.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row {
            FilterChip(
                selected = settings.wearMode == WearMode.PUSH,
                onClick = { vm.updateSettings { it.copy(wearMode = WearMode.PUSH) } },
                label = { Text("Immer aktuell") }
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = settings.wearMode == WearMode.ON_DEMAND,
                onClick = { vm.updateSettings { it.copy(wearMode = WearMode.ON_DEMAND) } },
                label = { Text("Akkusparen") }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (settings.wearMode == WearMode.PUSH)
                "Jeder neue Wert wird sofort an die Uhr geschickt."
            else
                "Die Uhr holt den Wert nur beim Öffnen der App/Kachel oder beim Antippen der " +
                    "Complication. Unterzucker wird trotzdem sofort gemeldet.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))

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
        Text(
            "Mindestabstand zwischen zwei Pushes. Gepusht wird frühestens, wenn das Handy einen neuen " +
                "Wert abgerufen hat. Kritische Werte gehen immer sofort raus.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        SwitchRow(
            title = "Push: adaptiver Abstand",
            description = "Ruhig und klar im Zielbereich: Abstand bis 3× länger (max. 15 min). Außerhalb, " +
                "nahe an den Grenzen oder bei schnellem Trend: jeder neue Wert sofort.",
            checked = settings.wearAdaptive,
            onChange = { on -> vm.updateSettings { it.copy(wearAdaptive = on) } }
        )
        SwitchRow(
            title = "Push: Nachtmodus",
            description = "Im Zeitfenster seltener an die Uhr senden, solange der Wert unkritisch ist. " +
                "Das Handy ruft unverändert ab; kritische Werte gehen sofort an die Uhr.",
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
            description = "Sendet erst ab 5 mg/dL Unterschied, bei Trend- oder Zonenwechsel, " +
                "spätestens aber alle 10 min. Kritische Werte immer sofort.",
            checked = settings.wearSignificantOnly,
            onChange = { on -> vm.updateSettings { it.copy(wearSignificantOnly = on) } }
        )

        Text("Push: Verlauf an die Uhr", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Row {
            FilterChip(
                selected = settings.wearHistoryMode == WearHistoryMode.FULL,
                onClick = { vm.updateSettings { it.copy(wearHistoryMode = WearHistoryMode.FULL) } },
                label = { Text("Immer komplett") }
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = settings.wearHistoryMode == WearHistoryMode.RECENT,
                onClick = { vm.updateSettings { it.copy(wearHistoryMode = WearHistoryMode.RECENT) } },
                label = { Text("Nur neue Werte") }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (settings.wearHistoryMode == WearHistoryMode.FULL)
                "Jeder Push enthält den ganzen Verlauf (bis zu 240 Punkte)."
            else
                "Kompletter Verlauf nur beim ersten Push und danach stündlich; dazwischen nur die " +
                    "letzten 30 min. Die Uhr ergänzt ihren eigenen Verlauf.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))

        Text("Push: Zustellung", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Row {
            FilterChip(
                selected = settings.wearUrgency == WearUrgency.ALWAYS,
                onClick = { vm.updateSettings { it.copy(wearUrgency = WearUrgency.ALWAYS) } },
                label = { Text("Immer sofort") }
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = settings.wearUrgency == WearUrgency.OUT_OF_RANGE,
                onClick = { vm.updateSettings { it.copy(wearUrgency = WearUrgency.OUT_OF_RANGE) } },
                label = { Text("Sofort nur wenn nötig") }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (settings.wearUrgency == WearUrgency.ALWAYS)
                "Jeder Wert wird als dringend übertragen."
            else
                "Sofort nur außerhalb des Zielbereichs oder bei schnellem Trend. Sonst darf Android " +
                    "bündeln – der Wert kann dann deutlich verspätet auf der Uhr ankommen.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))

        SwitchRow(
            title = "Push: nicht ohne verbundene Uhr",
            description = "Überspringt Pushes, solange keine Uhr verbunden ist. Nach dem Verbinden " +
                "kommt der Wert mit dem nächsten Abruf.",
            checked = settings.wearSkipWhenDisconnected,
            onChange = { on -> vm.updateSettings { it.copy(wearSkipWhenDisconnected = on) } }
        )
        Spacer(Modifier.height(16.dp))

        WatchActivitySection()
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlarmTab(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var showLowEvents by remember { mutableStateOf(false) }
    if (showLowEvents) LowEventsDialog(vm, settings, onDismiss = { showLowEvents = false })
    val ctx = LocalContext.current
    // Alarme sind Benachrichtigungen -> ab Android 13 braucht es die Erlaubnis dafuer.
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

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
        SectionTitle("Alarm")
        Text(
            "Alarm am Handy und/oder auf der Uhr, sobald ein Wert die Alarmgrenze erreicht. " +
                "Unabhängig vom Zielbereich, der nur die Farben bestimmt.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!settings.backgroundEnabled && (settings.alarmLowEnabled || settings.alarmHighEnabled)) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Der Hintergrundbetrieb (Reiter „Allgemein“) ist aus. Alarme kommen dann nur, " +
                    "solange die App geöffnet ist.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(Modifier.height(16.dp))

        SwitchRow(
            title = "Unterzucker-Alarm",
            description = "Am Handy mit der Wecker-Lautstärke, auch wenn der Klingelton stumm ist.",
            checked = settings.alarmLowEnabled,
            onChange = { on ->
                vm.updateSettings { it.copy(alarmLowEnabled = on) }
                if (on && settings.alarmOnPhone) ensureNotificationPermission()
            }
        )
        if (settings.alarmLowEnabled) {
            Text(
                "Auslösen bei ≤ ${formatGlucose(settings.alarmLowMgDl, settings.unit)} ${unitLabel(settings.unit)}",
                style = MaterialTheme.typography.bodyLarge
            )
            Slider(
                value = settings.alarmLowMgDl.toFloat(),
                onValueChange = { v -> vm.updateSettings { it.copy(alarmLowMgDl = (v / 5f).roundToInt() * 5) } },
                valueRange = 40f..120f,
                steps = ((120 - 40) / 5) - 1
            )
            OutlinedButton(onClick = { openChannel(GlucoseAlerter.CHANNEL_LOW) }) { Text("Ton & Vibration am Handy ändern") }
            Spacer(Modifier.height(16.dp))
            SwitchRow(
                title = "Alarm, wenn Werte ausbleiben",
                description = "Kommen seit 5 Minuten keine Werte mehr (Sensorfehler, keine Verbindung), während " +
                    "der Wert fiel und die Alarmgrenze in Reichweite war – oder schon im Tief –, wird wie bei " +
                    "Unterzucker alarmiert. Wiederholt sich wie eingestellt, längstens eine Stunde.",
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
            Spacer(Modifier.height(16.dp))
        }

        Spacer(Modifier.height(8.dp))
        SectionTitle("Verhalten")
        Text("Wiederholen, solange der Wert außerhalb bleibt", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            ALARM_REPEATS.forEach { m ->
                FilterChip(
                    selected = settings.alarmRepeatMin == m,
                    onClick = { vm.updateSettings { it.copy(alarmRepeatMin = m) } },
                    label = { Text(if (m == 0) "Nie" else "$m min") }
                )
                Spacer(Modifier.width(6.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "In der Benachrichtigung lässt sich ein laufender Alarm für 30 min stummschalten. " +
                "Veraltete Werte lösen keinen Alarm aus – außer dem Alarm bei ausbleibenden Werten.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        SectionTitle("Wo alarmieren")
        SwitchRow(
            title = "Am Handy",
            description = "Laute Benachrichtigung am Handy.",
            checked = settings.alarmOnPhone,
            onChange = { on ->
                vm.updateSettings { it.copy(alarmOnPhone = on) }
                if (on) ensureNotificationPermission()
            }
        )
        SwitchRow(
            title = "Auf der Uhr",
            description = "Die Uhr vibriert selbst und zeigt Art, Wert und Grenze an – auch wenn der " +
                "Handy-Alarm aus ist. Braucht eine bestehende Verbindung zwischen Handy und Uhr. Für die " +
                "Anzeige GlucoBridge auf der Uhr einmal öffnen und Benachrichtigungen erlauben.",
            checked = settings.alarmOnWatch,
            onChange = { on -> vm.updateSettings { it.copy(alarmOnWatch = on) } }
        )
        if (!settings.alarmOnPhone && !settings.alarmOnWatch && (settings.alarmLowEnabled || settings.alarmHighEnabled)) {
            Text(
                "Weder Handy noch Uhr sind ausgewählt – es wird nirgends alarmiert.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
        }

        Spacer(Modifier.height(8.dp))
        SectionTitle("Sensorstörungen und Fehlalarme")
        SwitchRow(
            title = "Sensorstörungen bereinigen",
            description = "Live-Werte, denen der Server nachträglich widerspricht, und kurze Einbrüche mit " +
                "sofortiger Erholung (z. B. Druck auf dem Sensor im Liegen) werden für Verlauf, Kennzahlen, " +
                "Pfeil, Vorschau und Lernen ersetzt. Der aktuelle Wert und die Alarme bleiben unberührt: " +
                "alarmiert wird immer, ein möglicher Fehlalarm wird nur gekennzeichnet.",
            checked = settings.sensorCleanup,
            onChange = { on -> vm.updateSettings { it.copy(sensorCleanup = on) } }
        )
        Text(
            "Nach einem Tief, das vermutlich ein Fehlalarm war, fragt die Hauptansicht nach: Fehlalarm oder echt? " +
                "Hier lassen sich alle Tiefs der letzten 14 Tage nachträglich bearbeiten – auch solche, die der " +
                "Server nicht korrigiert hat.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { showLowEvents = true }) { Text("Tief-Ereignisse bearbeiten") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSettingsTab(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val container = remember { (context.applicationContext as GlucoBridgeApp).container }
    val store = remember { container.exportSettingsStore }
    val manager = remember { container.exportManager }
    val scope = rememberCoroutineScope()

    var cfg by remember { mutableStateOf(store.load()) }
    var secret by remember { mutableStateOf(store.nightscoutSecret) }
    var fileStatus by remember { mutableStateOf<String?>(null) }
    var hcStatus by remember { mutableStateOf<String?>(null) }
    var nsStatus by remember { mutableStateOf<String?>(null) }
    var historyStatus by remember { mutableStateOf<String?>(null) }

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

    // Was gespeichert ist / wie viel im gewaehlten Zeitraum liegt. "reload" stoesst ein Neuzaehlen an.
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

    /** Datum waehlen (System-Dialog); liefert den Tagesbeginn in lokaler Zeit. */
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

    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Gespeicherter Verlauf")
        Text(
            stored?.let { st ->
                val oldest = st.oldestEpochMillis
                if (st.count == 0 || oldest == null) "Noch keine Werte gespeichert."
                else "${st.count} Werte seit ${dayLabel(oldest)}."
            } ?: "…",
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            "Jeder abgerufene Wert wird auf dem Handy gespeichert, unabhängig vom 24-h-Diagramm. " +
                "Beim Abmelden wird der Verlauf gelöscht.",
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
                        // Kuerzer als bisher loescht aeltere Werte -> vorher nachfragen.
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
        ) { Text("Verlauf jetzt löschen") }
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
                title = { Text("Verlauf löschen?") },
                text = {
                    Text(
                        "Alle gespeicherten Werte werden endgültig gelöscht. Anmeldung und Einstellungen " +
                            "bleiben. Was der Server noch liefert (etwa die letzten 12 h), kommt beim " +
                            "nächsten Abruf wieder."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmClear = false
                        scope.launch { vm.clearHistory().join(); reload++; historyStatus = "Verlauf gelöscht." }
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Abbrechen") } }
            )
        }

        Spacer(Modifier.height(24.dp))

        SectionTitle("Zeitraum für Export")
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            EXPORT_RANGES_H.forEach { h ->
                FilterChip(
                    selected = cfg.rangeHours == h,
                    onClick = {
                        if (h == ExportSettings.RANGE_CUSTOM && cfg.customFromMs <= 0L) {
                            // Vorbelegung: die letzten 7 Tage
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
            inRange?.let { "$it Werte im gewählten Zeitraum. Gilt für Datei-Export, Health Connect und Nightscout." } ?: "…",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(24.dp))

        SectionTitle("Datei-Export (teilen)")
        Button(onClick = { doExport(ExportManager.Format.CSV) }, modifier = Modifier.fillMaxWidth()) { Text("Als CSV teilen") }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { doExport(ExportManager.Format.FHIR) }, modifier = Modifier.fillMaxWidth()) { Text("Als FHIR (JSON) teilen") }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { doExport(ExportManager.Format.NIGHTSCOUT) }, modifier = Modifier.fillMaxWidth()) { Text("Als Nightscout-JSON teilen") }
        fileStatus?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(Modifier.height(24.dp))

        SectionTitle("Health Connect (Google Health)")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Neue Werte automatisch schreiben", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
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
            "Stellt Glukosewerte anderen Android-Apps bereit. Beim Einschalten fragt Health Connect die Freigabe ab.",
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

        Spacer(Modifier.height(24.dp))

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
            visualTransformation = PasswordVisualTransformation(),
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
        Spacer(Modifier.height(16.dp))
    }
}

private val EXPORT_RANGES_H = listOf(
    6, 12, 24, 72, 168, 720, 2160, ExportSettings.RANGE_ALL, ExportSettings.RANGE_CUSTOM
)
private val RETENTION_DAYS = listOf(30, 90, 365, 0)   // 0 = alles behalten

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
private val ALARM_REPEATS = listOf(0, 5, 10, 15, 30, 60)   // 0 = nicht wiederholen
private val PUSH_INTERVALS = listOf(0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60)   // 0 = jeder neue Wert

/** Zeitfenster (Beginn/Ende, volle Stunden) + Intervall fuer einen Nachtmodus (Abruf oder Push). */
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

/** Schalter mit Titel und erklaerender Zeile darunter. */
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
