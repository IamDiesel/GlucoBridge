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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.R
import de.glucobridge.app.quick.QuickActionSheet
import de.glucobridge.app.service.GlucoseMonitorService
import de.glucobridge.app.ui.journal.AnalysisTab
import de.glucobridge.app.ui.journal.BolusConfirmDialog
import de.glucobridge.app.ui.journal.CatalogTab
import de.glucobridge.app.ui.journal.DoseSheet
import de.glucobridge.app.ui.journal.Editing
import de.glucobridge.app.ui.journal.FavoritePicker
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.journal.MealDetailSheet
import de.glucobridge.app.ui.journal.PickedEntry
import de.glucobridge.app.ui.journal.PotPortionDialog
import de.glucobridge.app.ui.journal.TagebuchTab
import de.glucobridge.app.ui.journal.TemplateEditor
import de.glucobridge.app.ui.journal.journalHeaderColor
import de.glucobridge.domain.BasalChartMode
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.QuickLaunchAction

/**
 * Wurzel-Screen mit flacher 4-Tab-Navigation:
 *   0 = Glukose    (Live-Wert, Trend, Chart, Vorschau, Schnelleingabe)
 *   1 = Tagebuch   (Neu eintragen | Heute & Verlauf + Libre-Status)
 *   2 = Katalog    (Favoriten, Gerichte, Lebensmittel, Zuletzt gegessen)
 *   3 = Auswertung (6 Analyse-Reiter)
 * Das Zahnrad (vereinigter Einstellungs-Hub) ist in allen 4 Bereichen erreichbar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(
    vm: GlucoseViewModel,
    journalVm: JournalViewModel,
    quickEvent: Pair<Int, QuickLaunchAction>? = null,
    onConsumeQuickEvent: (Int) -> Unit = {},
    confirmPlannedEvent: Pair<Int, String>? = null,
    onConsumePlannedEvent: (Int) -> Unit = {}
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val journal by journalVm.journal.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var settingsCategory by rememberSaveable { mutableStateOf<SettingsCategory?>(null) }
    // 0 = Glukose, 1 = Tagebuch, 2 = Katalog, 3 = Auswertung
    var area by rememberSaveable { mutableIntStateOf(0) }
    var returnArea by rememberSaveable { mutableIntStateOf(1) }

    // Schnelleingabe- & Cross-Tab-Navigationszustaende
    var showQuickPickerSheet by remember { mutableStateOf(false) }
    var quickFavoritePicker by remember { mutableStateOf(false) }
    var quickDoseEdit by remember { mutableStateOf<Editing.DoseEdit?>(null) }
    var templateEdit by remember { mutableStateOf<Editing.TemplateEdit?>(null) }
    var detailMeal by remember { mutableStateOf<Meal?>(null) }
    var potPickTemplate by remember { mutableStateOf<MealTemplate?>(null) }
    var confirmPlannedId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(confirmPlannedEvent) {
        val (seq, id) = confirmPlannedEvent ?: return@LaunchedEffect
        confirmPlannedId = id
        onConsumePlannedEvent(seq)
    }

    var focusNewTabSeq by remember { mutableIntStateOf(0) }
    var focusTodaySeq by remember { mutableIntStateOf(0) }
    var jumpToDayEpochMs by remember { mutableStateOf<Long?>(null) }
    var jumpDaySeq by remember { mutableIntStateOf(0) }
    var triggerPhotoSeq by remember { mutableIntStateOf(0) }
    var triggerScanSeq by remember { mutableIntStateOf(0) }

    val stateHolder = rememberSaveableStateHolder()
    val loggedOut = state is GlucoseState.LoggedOut
    BackgroundServiceController(vm)

    LaunchedEffect(loggedOut) {
        if (loggedOut) {
            showSettings = false
            settingsCategory = null
            area = 0
            showQuickPickerSheet = false
            quickFavoritePicker = false
            quickDoseEdit = null
            templateEdit = null
            detailMeal = null
            potPickTemplate = null
        }
    }

    fun openEditing(e: Editing, sourceArea: Int) {
        when (e) {
            is Editing.MealEdit -> {
                returnArea = sourceArea
                journalVm.openMealEdit(e, 0)
                area = 1
                focusNewTabSeq++
            }
            is Editing.DoseEdit -> quickDoseEdit = e
            is Editing.TemplateEdit -> templateEdit = e
        }
    }

    fun applyQuickPickToDraft(picked: PickedEntry) {
        if (picked.potTemplate != null) {
            potPickTemplate = picked.potTemplate
            return
        }
        showSettings = false
        journalVm.clearMealEdit()
        journalVm.freshDraft.applyPicked(picked)
        journalVm.freshDraft.step = 0
        journalVm.freshDraft.sheet = true
        area = 1
        focusNewTabSeq++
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

    BackHandler(enabled = showSettings) {
        if (settingsCategory != null) settingsCategory = null else showSettings = false
    }
    BackHandler(enabled = !showSettings && !loggedOut && templateEdit == null && area != 0) {
        area = 0
    }

    val showAnyChartMark = settings.chartShowMeals || settings.chartShowBolus || settings.chartBasalMode != BasalChartMode.OFF
    val inJournalSection = !showSettings && area in 1..3 && templateEdit == null

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            if (!loggedOut && templateEdit == null) {
                TopAppBar(
                    title = {
                        val title = when {
                            showSettings -> settingsCategory?.title ?: "Einstellungen"
                            area == 1 -> "Tagebuch"
                            area == 2 -> "Katalog"
                            area == 3 -> "Auswertung"
                            else -> "GlucoBridge"
                        }
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = if (inJournalSection) journalHeaderColor() else MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    navigationIcon = {
                        if (showSettings) {
                            IconButton(onClick = {
                                if (settingsCategory != null) settingsCategory = null else showSettings = false
                            }) {
                                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Zurück")
                            }
                        }
                    },
                    actions = {
                        if (!showSettings) {
                            IconButton(onClick = {
                                settingsCategory = null
                                showSettings = true
                            }) {
                                Icon(painterResource(R.drawable.ic_settings), contentDescription = "Einstellungen")
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (!loggedOut && !showSettings && templateEdit == null) {
                NavigationBar {
                    NavigationBarItem(
                        selected = area == 0,
                        onClick = { area = 0 },
                        icon = { Icon(painterResource(R.drawable.ic_nav_glucose), contentDescription = null) },
                        label = { Text("Glukose") }
                    )
                    NavigationBarItem(
                        selected = area == 1,
                        onClick = { area = 1 },
                        icon = { Icon(painterResource(R.drawable.ic_nav_journal), contentDescription = null) },
                        label = { Text("Tagebuch") }
                    )
                    NavigationBarItem(
                        selected = area == 2,
                        onClick = { area = 2 },
                        icon = { Icon(painterResource(R.drawable.ic_nav_catalog), contentDescription = null) },
                        label = { Text("Katalog") }
                    )
                    NavigationBarItem(
                        selected = area == 3,
                        onClick = { area = 3 },
                        icon = { Icon(painterResource(R.drawable.ic_nav_analytics), contentDescription = null) },
                        label = { Text("Auswertung") }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val activeTemplate = templateEdit
            val j = journal
            when {
                showSettings && !loggedOut -> {
                    SettingsScreen(
                        vm = vm,
                        journalVm = journalVm,
                        modifier = Modifier.fillMaxSize(),
                        selectedCategory = settingsCategory,
                        onSelectCategory = { settingsCategory = it }
                    )
                }
                activeTemplate != null && j != null -> {
                    TemplateEditor(journalVm, j, activeTemplate) { templateEdit = null }
                }
                else -> {
                    stateHolder.SaveableStateProvider(key = area) {
                        when (area) {
                            0 -> GlucoseScreen(
                                vm = vm,
                                modifier = Modifier.fillMaxSize(),
                                journal = j?.takeIf { showAnyChartMark },
                                plannedBoluses = j?.plannedBoluses.orEmpty(),
                                onOpenPlannedTimer = { confirmPlannedId = it.id },
                                onQuickAction = if (settings.glucoseQuickFab) ({ executeQuickAction(it) }) else null,
                                onOpenAnalytics = { area = 3 }
                            )
                            1 -> if (j == null) {
                                Text("Tagebuch wird geladen …", Modifier.padding(16.dp))
                            } else {
                                TagebuchTab(
                                    vm = journalVm,
                                    j = j,
                                    focusNewTabSeq = focusNewTabSeq,
                                    focusTodaySeq = focusTodaySeq,
                                    jumpToDayEpochMs = jumpToDayEpochMs,
                                    jumpDaySeq = jumpDaySeq,
                                    triggerPhotoSeq = triggerPhotoSeq,
                                    triggerScanSeq = triggerScanSeq,
                                    onPhotoTriggered = { triggerPhotoSeq = 0 },
                                    onScanTriggered = { triggerScanSeq = 0 },
                                    onOpenSettings = {
                                        settingsCategory = SettingsCategory.DATA_BACKUP
                                        showSettings = true
                                    },
                                    onReturnAfterMealEdit = {
                                        val dest = returnArea
                                        returnArea = 1
                                        area = dest
                                        if (dest == 1) focusTodaySeq++
                                    },
                                    onRepeat = { meal ->
                                        journalVm.repeatMeal(meal, 0)
                                        focusNewTabSeq++
                                    },
                                    onInspectMeal = { detailMeal = it },
                                    onOpenPlannedTimer = { confirmPlannedId = it.id },
                                    onEdit = { openEditing(it, 1) }
                                )
                            }
                            2 -> if (j == null) {
                                Text("Katalog wird geladen …", Modifier.padding(16.dp))
                            } else {
                                CatalogTab(
                                    vm = journalVm,
                                    j = j,
                                    onQuickAddToMeal = { applyQuickPickToDraft(it) },
                                    onEdit = { openEditing(it, 2) }
                                )
                            }
                            else -> if (j == null) {
                                Text("Auswertung wird geladen …", Modifier.padding(16.dp))
                            } else {
                                AnalysisTab(
                                    vm = journalVm,
                                    j = j,
                                    onInspectMeal = { detailMeal = it },
                                    onOpenDay = { dayMs ->
                                        jumpToDayEpochMs = dayMs
                                        jumpDaySeq++
                                        area = 1
                                    },
                                    onEdit = { openEditing(it, 3) }
                                )
                            }
                        }
                    }
                }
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
            vm = journalVm,
            onPick = { picked ->
                quickFavoritePicker = false
                applyQuickPickToDraft(picked)
            },
            onDismiss = { quickFavoritePicker = false }
        )
    }

    potPickTemplate?.let { tpl ->
        if (j != null) {
            PotPortionDialog(
                template = tpl,
                journal = j,
                onPickPortion = { portionItem, portionGrams ->
                    potPickTemplate = null
                    showSettings = false
                    journalVm.clearMealEdit()
                    journalVm.freshDraft.applyPicked(PickedEntry(listOf(portionItem), tpl.name, tpl.id))
                    journalVm.freshDraft.step = 0
                    journalVm.freshDraft.sheet = true
                    if (tpl.defaultPortionGrams == null) journalVm.updateTemplatePortion(tpl.id, portionGrams)
                    area = 1
                    focusNewTabSeq++
                },
                onPickRawItems = {
                    potPickTemplate = null
                    showSettings = false
                    journalVm.clearMealEdit()
                    journalVm.freshDraft.applyPicked(PickedEntry(tpl.items, tpl.name, tpl.id))
                    journalVm.freshDraft.step = 0
                    journalVm.freshDraft.sheet = true
                    area = 1
                    focusNewTabSeq++
                },
                onDismiss = { potPickTemplate = null }
            )
        }
    }

    val doseEdit = quickDoseEdit
    if (doseEdit != null && j != null) {
        DoseSheet(journalVm, j, doseEdit) { quickDoseEdit = null }
    }

    val dm = detailMeal
    if (dm != null && j != null) {
        MealDetailSheet(
            vm = journalVm,
            journal = j,
            meal = dm,
            onEdit = { edit ->
                detailMeal = null
                openEditing(edit, area)
            },
            onRepeat = { repeated ->
                detailMeal = null
                journalVm.repeatMeal(repeated, 0)
                area = 1
                focusNewTabSeq++
            },
            onOpenMeal = { followUp -> detailMeal = followUp },
            onDismiss = { detailMeal = null }
        )
    }

    val confirmTarget = confirmPlannedId?.let { cid -> j?.plannedBoluses?.firstOrNull { it.id == cid } }
    if (confirmTarget != null && j != null) {
        BolusConfirmDialog(
            planned = confirmTarget,
            vm = journalVm,
            journal = j,
            onDismiss = { confirmPlannedId = null }
        )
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
            ctx.stopService(Intent(ctx, GlucoseMonitorService::class.java))
        }
    }
}

private fun startMonitor(ctx: Context) {
    val intent = Intent(ctx, GlucoseMonitorService::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(intent) else ctx.startService(intent)
}
