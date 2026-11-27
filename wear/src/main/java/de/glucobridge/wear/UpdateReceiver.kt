package de.glucobridge.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.wear.tiles.TileService
import de.glucobridge.wear.complication.requestComplicationUpdates
import de.glucobridge.wear.tile.GlucoseTileService

/**
 * Nach einem Update der Uhr-App (auch nach jeder Installation aus Android Studio) haelt das System
 * noch den Stand der alten Version; die Kachel kann dann leer/schwarz bleiben, bis sie neu
 * angefordert wird. Deshalb hier Kachel und Complications einmal neu anfordern.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Log.i("GlucoTile", "App aktualisiert -> Kachel und Complications neu anfordern")
        runCatching { TileService.getUpdater(context).requestUpdate(GlucoseTileService::class.java) }
        runCatching { requestComplicationUpdates(context) }
    }
}
