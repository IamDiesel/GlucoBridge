package de.glucobridge.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import de.glucobridge.app.R
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import de.glucobridge.app.service.GlucoseMonitorService
import de.glucobridge.app.ui.journal.JournalScreen
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.journal.journalHeaderColor
import de.glucobridge.domain.GlucoseState

/**
 * Wurzel-Screen. Zwei getrennte Bereiche, umgeschaltet ueber die untere Leiste:
 *  - Glukose: Hauptansicht wie bisher, Einstellungen ueber die TopAppBar.
 *  - Tagebuch: Mahlzeiten, Insulin, Lebensmittel - eigener Bereich mit eigenen Einstellungen,
 *    farblich abgesetzt (siehe ui/journal).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(vm: GlucoseViewModel, journalVm: JournalViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Nur fuer die Marken im Glukose-Diagramm (Mahlzeiten, Insulin) - abschaltbar in den Tagebuch-Einstellungen.
    val journal by journalVm.journal.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    // 0 = Glukose, 1 = Tagebuch
    var area by rememberSaveable { mutableStateOf(0) }

    // Nur ein ECHTER Logout fuehrt zurueck zum Login. Transiente Loading/Error-Zustaende
    // (z. B. waehrend eines Abrufs) lassen die Settings-Seite unberuehrt.
    val loggedOut = state is GlucoseState.LoggedOut
    BackgroundServiceController(vm)
    LaunchedEffect(loggedOut) { if (loggedOut) { showSettings = false; area = 0 } }
    val inJournal = area == 1 && !showSettings && !loggedOut
    BackHandler(enabled = showSettings) { showSettings = false }
    BackHandler(enabled = inJournal) { area = 0 }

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
                        // Das Zahnrad gehoert zum Glukose-Teil; das Tagebuch hat seinen eigenen Reiter "Einstellungen".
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
        if (showSettings && !loggedOut) {
            SettingsScreen(vm, Modifier.padding(padding))
        } else if (inJournal) {
            JournalScreen(journalVm, Modifier.padding(padding))
        } else {
            GlucoseScreen(vm, Modifier.padding(padding), journal?.takeIf { it.therapy.showInChart })
        }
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
