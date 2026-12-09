package de.glucobridge.app.quick

import android.app.Activity
import android.os.Bundle

/**
 * Empfaengt `android.intent.action.ASSIST` (z. B. langer Druck auf die Power-Taste, wenn GlucoBridge als
 * Standard-Assistent gewaehlt ist) und startet sofort die in den Einstellungen gewaehlte Schnellaktion.
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchMainWithAction(this, resolveConfiguredQuickAction(this))
        finish()
    }
}
