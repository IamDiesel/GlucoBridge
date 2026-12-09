package de.glucobridge.app.quick

import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Schnelleinstellungs-Kachel ("GlucoBridge +") fuer schnellen Zugriff aus der Statusleiste. */
class QuickEntryTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = "GlucoBridge +"
            subtitle = resolveConfiguredQuickAction(this@QuickEntryTileService).label
            updateTile()
        }
    }

    override fun onClick() {
        val intent = mainActionIntent(this, resolveConfiguredQuickAction(this))
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this,
                77,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
