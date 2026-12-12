package de.glucobridge.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.glucobridge.app.alarm.BolusTimerManager
import de.glucobridge.app.quick.parseQuickAction
import de.glucobridge.app.ui.AppScreen
import de.glucobridge.app.ui.GlucoseViewModel
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.theme.GlucoBridgeTheme
import de.glucobridge.domain.QuickLaunchAction
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val quickEvents = MutableStateFlow<Pair<Int, QuickLaunchAction>?>(null)
    private var quickSeq = 0
    private val plannedConfirmEvents = MutableStateFlow<Pair<Int, String>?>(null)
    private var plannedSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) dispatchQuickIntent(intent)
        val container = (application as GlucoBridgeApp).container
        setContent {
            val vm: GlucoseViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { GlucoseViewModel(container.glucoseRepository) }
                }
            )
            val glucoseSettings by vm.settings.collectAsStateWithLifecycle()
            val pendingQuick by quickEvents.collectAsStateWithLifecycle()
            val pendingPlanned by plannedConfirmEvents.collectAsStateWithLifecycle()
            GlucoBridgeTheme(dynamicColor = glucoseSettings.dynamicColor) {
                val journalVm: JournalViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            JournalViewModel(
                                container.journalRepository, container.glucoseRepository, container.doseSuggester, container.journalFiles,
                                container.foodLookup, container.mealPhotos, container.photoRecognizer,
                                container.blsStore, container.photoProblem, container.photoAliasStore, container.exportSettingsStore,
                                container.bolusTimerManager, container.watchDraftStore,
                                container.settingsStore, container.watchActivityLog
                            )
                        }
                    }
                )
                AppScreen(
                    vm = vm,
                    journalVm = journalVm,
                    quickEvent = pendingQuick,
                    onConsumeQuickEvent = { consumedSeq ->
                        if (quickEvents.value?.first == consumedSeq) quickEvents.value = null
                    },
                    confirmPlannedEvent = pendingPlanned,
                    onConsumePlannedEvent = { consumedSeq ->
                        if (plannedConfirmEvents.value?.first == consumedSeq) plannedConfirmEvents.value = null
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchQuickIntent(intent)
    }

    private fun dispatchQuickIntent(intent: Intent?) {
        val plannedId = intent?.getStringExtra(BolusTimerManager.EXTRA_CONFIRM_PLANNED_ID)
        if (!plannedId.isNullOrBlank()) {
            plannedConfirmEvents.value = ++plannedSeq to plannedId
        }
        val action = parseQuickAction(intent) ?: return
        quickEvents.value = ++quickSeq to action
    }
}
