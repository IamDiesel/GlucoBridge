package de.glucobridge.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.glucobridge.app.ui.AppScreen
import de.glucobridge.app.ui.GlucoseViewModel
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.theme.GlucoBridgeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as GlucoBridgeApp).container
        setContent {
            val vm: GlucoseViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { GlucoseViewModel(container.glucoseRepository) }
                }
            )
            val glucoseSettings by vm.settings.collectAsStateWithLifecycle()
            GlucoBridgeTheme(dynamicColor = glucoseSettings.dynamicColor) {
                val journalVm: JournalViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            JournalViewModel(
                                container.journalRepository, container.glucoseRepository, container.doseSuggester, container.journalFiles,
                                container.foodLookup, container.mealPhotos, container.photoRecognizer,
                                container.blsStore, container.photoProblem, container.photoAliasStore, container.exportSettingsStore
                            )
                        }
                    }
                )
                AppScreen(vm, journalVm)
            }
        }
    }
}
