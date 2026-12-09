package de.glucobridge.app.quick

import android.app.Activity
import android.os.Bundle

/**
 * Optional aktivierbarer Launcher-Einstieg ("GlucoBridge Schnellstart"), z. B. fuer Pixel Quick Tap
 * (Rueckseite doppelt tippen -> App oeffnen). Loest sofort die konfigurierte Schnellaktion aus.
 */
class QuickEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchMainWithAction(this, resolveConfiguredQuickAction(this))
        finish()
    }
}
