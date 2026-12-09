package de.glucobridge.app.auto

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import de.glucobridge.app.GlucoBridgeApp
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.GlucoseState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android-Auto-App (Template-Ansicht & Coolwalk-Dashboard-Kachel).
 * Zeigt den aktuellen Glukosewert, Trend, Zielbereich, Vorschau und die 3h-Kurve auf dem Auto-Display.
 */
class GlucoCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = GlucoCarScreen(carContext)
    }
}

private class GlucoCarScreen(carContext: CarContext) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repo get() = (carContext.applicationContext as GlucoBridgeApp).container.glucoseRepository

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                scope.launch {
                    combine(repo.state, repo.settings) { st, se -> st to se }.collect {
                        invalidate()
                    }
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st = repo.state.value
        val se = repo.settings.value
        val snap = GlucoAutoRenderer.snapshot(st, se)
        val pane = Pane.Builder()

        val primaryColor = when {
            snap.stale || snap.reading == null -> CarColor.DEFAULT
            se.target.zoneFor(snap.reading.valueMgDl) == Zone.LOW -> CarColor.RED
            se.target.zoneFor(snap.reading.valueMgDl) == Zone.HIGH -> CarColor.YELLOW
            else -> CarColor.GREEN
        }

        pane.addRow(
            Row.Builder()
                .setTitle(snap.headline)
                .addText(snap.subtitle)
                .build()
        )

        val forecastText = (st as? GlucoseState.Content)?.trend?.forecast?.let { fc ->
            val targetMin = fc.stepMinutes.lastOrNull() ?: 15
            val midEnd = fc.stepMid.lastOrNull() ?: fc.mid[2]
            val loEnd = fc.stepLo.lastOrNull() ?: fc.lo[2]
            val hiEnd = fc.stepHi.lastOrNull() ?: fc.hi[2]
            "In $targetMin min: ${formatGlucose(midEnd, se.unit)} (${formatGlucose(loEnd, se.unit)}–${formatGlucose(hiEnd, se.unit)}) ${unitLabel(se.unit)}"
        } ?: "Zielbereich: ${formatGlucose(se.target.lowMgDl, se.unit)}–${formatGlucose(se.target.highMgDl, se.unit)} ${unitLabel(se.unit)}"

        pane.addRow(
            Row.Builder()
                .setTitle(forecastText)
                .addText("Zielbereich ${formatGlucose(se.target.lowMgDl, se.unit)}–${formatGlucose(se.target.highMgDl, se.unit)}")
                .build()
        )

        val bmp = GlucoAutoRenderer.renderCardBitmap(snap)
        pane.setImage(CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build())

        pane.addAction(
            Action.Builder()
                .setTitle("Aktualisieren")
                .setBackgroundColor(primaryColor)
                .setOnClickListener {
                    scope.launch { runCatching { repo.refreshNow() } }
                }
                .build()
        )

        return PaneTemplate.Builder(pane.build())
            .setHeader(
                Header.Builder()
                    .setTitle("GlucoBridge")
                    .setStartHeaderAction(Action.APP_ICON)
                    .build()
            )
            .build()
    }
}
