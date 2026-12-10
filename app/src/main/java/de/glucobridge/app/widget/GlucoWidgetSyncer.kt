package de.glucobridge.app.widget

import android.content.Context
import de.glucobridge.domain.GlucoseRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Haelt platzierte Startbildschirm-/Android-Auto-Widgets synchron, sobald sich Zustand oder
 * Einstellungen aendern.
 */
class GlucoWidgetSyncer(
    private val app: Context,
    repo: GlucoseRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch {
            combine(repo.state, repo.settings) { st, se -> st to se }
                .collect { (st, se) ->
                    GlucoAppWidgetProvider.updateAll(app, st, se)
                }
        }
    }
}
