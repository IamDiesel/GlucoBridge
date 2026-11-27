package de.glucobridge.core.api

/**
 * Diagnose: meldet, was die Datenquelle beim Abruf des aktuellen Werts als Trendpfeil geliefert hat -
 * bevor daraus ein Trend wird. So laesst sich klaeren, ob das Pfeil-Feld fehlt oder immer denselben
 * Wert traegt. Uebermittelt wird nur diese eine Zahl, nichts sonst aus der Antwort.
 */
object SensorTrendProbe {
    /** (Feld vorhanden?, Rohwert oder null). Von der App gesetzt; wird im Abruf-Thread aufgerufen. */
    @Volatile var listener: ((present: Boolean, raw: Int?) -> Unit)? = null

    fun report(present: Boolean, raw: Int?) {
        runCatching { listener?.invoke(present, raw) }
    }
}
