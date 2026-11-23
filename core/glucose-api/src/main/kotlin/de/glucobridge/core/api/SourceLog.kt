package de.glucobridge.core.api

/**
 * Diagnose-Ausgaben der Datenquellen. Standardmaessig AUS, damit keine Serverantworten
 * (Glukosewerte, Kontodaten) im Geraete-Log landen; die App schaltet es nur in Debug-Builds ein.
 */
object SourceLog {
    @Volatile var enabled: Boolean = false
    fun d(message: String) { if (enabled) println(message) }
}
