package de.glucobridge.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.R
import de.glucobridge.app.quick.QuickActionSheet
import de.glucobridge.app.service.GlucoseMonitorService
import de.glucobridge.app.ui.journal.DoseSheet
import de.glucobridge.app.ui.journal.Editing
import de.glucobridge.app.ui.journal.FavoritePicker
import de.glucobridge.app.ui.journal.JournalScreen
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.journal.journalHeaderColor
import de.glucobridge.domain.BasalChartMode
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.QuickLaunchAction

/**
 * Wurzel-Screen. Zwei getrennte Bereiche, umgeschaltet ueber die untere Leiste:
 *  - Glukose: Hauptansicht mit optionalem Schnelleingabe-Menue neben dem Wert, Einstellungen ueber TopAppBar.
 *  - Tagebuch: Mahlzeiten, Insulin, Lebensmittel - eigener Bereich (siehe ui/journal).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(
    vm: GlucoseViewModel,
    journalVm: JournalViewModel,
    quickEvent: Pair<Int, QuickLaunchAction>? = null,
    onConsumeQuickEvent: (Int) -> Unit = {}
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val journal by journalVm.journal.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    // 0 = Glukose, 1 = Tagebuch
    var area by rememberSaveable { mutableStateOf(0) }

    // Schnelleingabe-Zustaende fuer Schnellzugriff-Button & System-Gesten (Power-Taste / Quick Tap / Shortcuts / Tile)
    var showQuickPickerSheet by remember { mutableStateOf(false) }
    var quickFavoritePicker by remember { mutableStateOf(false) }
    var quickDoseEdit by remember { mutableStateOf<Editing.DoseEdit?>(null) }
    var focusNewTabSeq by remember { mutableIntStateOf(0) }
    var triggerPhotoSeq by remember { mutableIntStateOf(0) }
    var triggerScanSeq by remember { mutableIntStateOf(0) }

    val loggedOut = state is GlucoseState.LoggedOut
    BackgroundServiceController(vm)
    LaunchedEffect(loggedOut) {
        if (loggedOut) {
            showSettings = false
            area = 0
            showQuickPickerSheet = false
            quickFavoritePicker = false
            quickDoseEdit = null
        }
    }

    fun executeQuickAction(action: QuickLaunchAction) {
        showQuickPickerSheet = false
        if (loggedOut) return
        when (action) {
            QuickLaunchAction.PICKER -> showQuickPickerSheet = true
            QuickLaunchAction.PHOTO -> {
                showSettings = false
                journalVm.clearMealEdit()
                journalVm.resetFreshDraft(discardPhotos = false)
                area = 1
                focusNewTabSeq++
                triggerPhotoSeq++
            }
            QuickLaunchAction.BARCODE -> {
                showSettings = false
                journalVm.clearMealEdit()
                journalVm.resetFreshDraft(discardPhotos = false)
                area = 1
                focusNewTabSeq++
                triggerScanSeq++
            }
            QuickLaunchAction.MEAL -> {
                showSettings = false
                journalVm.clearMealEdit()
                area = 1
                focusNewTabSeq++
            }
            QuickLaunchAction.FAVORITE -> {
                quickFavoritePicker = true
            }
            QuickLaunchAction.BOLUS -> {
                quickDoseEdit = Editing.DoseEdit(
                    InsulinDose(journalVm.newId(), System.currentTimeMillis(), 0.0, InsulinKind.BOLUS),
                    isNew = true
                )
            }
            QuickLaunchAction.BASAL -> {
                quickDoseEdit = Editing.DoseEdit(
                    InsulinDose(journalVm.newId(), System.currentTimeMillis(), 0.0, InsulinKind.BASAL),
                    isNew = true
                )
            }
        }
    }

    LaunchedEffect(quickEvent, loggedOut) {
        val ev = quickEvent ?: return@LaunchedEffect
        if (!loggedOut) {
            onConsumeQuickEvent(ev.first)
            executeQuickAction(ev.second)
        }
    }

    val inJournal = area == 1 && !showSettings && !loggedOut
    BackHandler(enabled = showSettings) { showSettings = false }
    BackHandler(enabled = inJournal) { area = 0 }

    val showAnyChartMark = settings.chartShowMeals || settings.chartShowBolus || settings.chartBasalMode != BasalChartMode.OFF

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            if (!loggedOut) {
                TopAppBar(
                    title = { Text(if (showSettings) "Einstellungen" else if (inJournal) "Tagebuch" else "GlucoBridge") },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = if (inJournal) journalHeaderColor() else MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    navigationIcon = {
                        if (showSettings) IconButton(onClick = { showSettings = false }) {
                            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Zurück")
                        }
                    },
                    actions = {
                        if (!showSettings && !inJournal) IconButton(onClick = { showSettings = true }) {
                            Icon(painterResource(R.drawable.ic_settings), contentDescription = "Einstellungen")
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (!loggedOut && !showSettings) {
                NavigationBar {
                    NavigationBarItem(
                        selected = area == 0, onClick = { area = 0 },
                        icon = { Icon(painterResource(R.drawable.ic_nav_glucose), contentDescription = null) },
                        label = { Text("Glukose") }
                    )
                    NavigationBarItem(
                        selected = area == 1, onClick = { area = 1 },
                        icon = { Icon(painterResource(R.drawable.ic_nav_journal), contentDescription = null) },
                        label = { Text("Tagebuch") }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (showSettings && !loggedOut) {
                SettingsScreen(vm, Modifier.fillMaxSize())
            } else if (inJournal) {
                JournalScreen(
                    vm = journalVm,
                    modifier = Modifier.fillMaxSize(),
                    focusNewTabSeq = focusNewTabSeq,
                    triggerPhotoSeq = triggerPhotoSeq,
                    triggerScanSeq = triggerScanSeq,
                    onPhotoTriggered = { triggerPhotoSeq = 0 },
                    onScanTriggered = { triggerScanSeq = 0 }
                )
            } else {
                GlucoseScreen(
                    vm = vm,
                    modifier = Modifier.fillMaxSize(),
                    journal = journal?.takeIf { showAnyChartMark },
                    onQuickAction = if (settings.glucoseQuickFab) ({ executeQuickAction(it) }) else null
                )
            }
        }
    }

    if (showQuickPickerSheet) {
        QuickActionSheet(
            onSelect = { executeQuickAction(it) },
            onDismiss = { showQuickPickerSheet = false }
        )
    }

    val j = journal
    if (quickFavoritePicker && j != null) {
        FavoritePicker(
            journal = j,
            initialOnlyFavorites = false,
            onPick = { picked ->
                quickFavoritePicker = false
                showSettings = false
                journalVm.clearMealEdit()
                journalVm.freshDraft.applyPicked(picked)
                journalVm.freshDraft.step = 0
                journalVm.freshDraft.sheet = true
                area = 1
                focusNewTabSeq++
            },
            onDismiss = { quickFavoritePicker = false }
        )
    }

    val doseEdit = quickDoseEdit
    if (doseEdit != null && j != null) {
        DoseSheet(journalVm, j, doseEdit) { quickDoseEdit = null }
    }
}

@Composable
private fun BackgroundServiceController(vm: GlucoseViewModel) {
    val ctx = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val wanted = settings.backgroundEnabled && state !is GlucoseState.LoggedOut

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) startMonitor(ctx) }

    LaunchedEffect(wanted) {
        if (wanted) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startMonitor(ctx)
            }
        } else {
            stopMonitor(ctx)
        }
    }
}

private fun startMonitor(ctx: Context) {
    GlucoseMonitorService.start(ctx)
}

private fun stopMonitor(ctx: Context) {
    ctx.stopService(Intent(ctx, GlucoseMonitorService::class.java))
}
