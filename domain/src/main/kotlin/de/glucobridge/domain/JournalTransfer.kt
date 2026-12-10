package de.glucobridge.domain

/*
 * ANSCHLUSS FUER EIN PRIVATES ZUSATZMODUL, das Eintraege des Tagebuchs in eine andere App uebertraegt.
 * Der oeffentliche Stand enthaelt nur diese Schnittstelle und eine neutrale Karte im Tagebuch. Ohne das Modul
 * (git-ignoriert, wie das Dosis-Modul) gibt es die Funktion nicht - die App baut und laeuft unveraendert.
 */

/** Ein Eintrag, der noch zu uebertragen ist: [key] kennzeichnet ihn, [label] ist die Zeile fuer den Nutzer, [changed] = dieselbe ID wurde zuvor mit anderer Menge uebertragen. */
class TransferItem(val key: String, val label: String, val changed: Boolean = false)

/** Ergebnis eines Laufs: wie viele eingetragen wurden, wie viele offen blieben und woran es ggf. scheiterte. */
class TransferResult(val done: Int, val open: Int, val failedLabel: String?, val reason: String?)

interface JournalTransfer {
    /** Ueberschrift in den Einstellungen. */
    val title: String
    /** Erklaerung in den Einstellungen: was der Uebertrag tut und worauf zu achten ist. */
    val description: String
    /** Kurzname des Ziels, fuer "Noch nicht in ...". */
    val target: String
    /** Beschriftung des Knopfs, der zur Einrichtung fuehrt. */
    val setupLabel: String
    /** Ist der Uebertrag eingerichtet und bereit? */
    fun connected(): Boolean
    /** War der Dienst frueher bereits verbunden (um versehentliches Abschalten durch Android sichtbar zu machen)? */
    fun wasEverConnected(): Boolean = connected()
    fun openSetup()
    fun pending(journal: Journal, now: Long): List<TransferItem>
    /** Markiert ausgewaehlte Eintraege ohne App-Wechsel als bereits erledigt / uebersprungen. */
    fun markDone(items: List<TransferItem>) {}
    /** Traegt [items] ein - nur nach Bestaetigung durch den Nutzer aufzurufen. */
    suspend fun run(journal: Journal, items: List<TransferItem>, onStep: (String) -> Unit): TransferResult
    /** Pruefbericht fuer die Fehlersuche (ohne Inhalte des Ziels). */
    suspend fun diagnose(): String
    fun lastReport(): String
}

/** Das geladene Zusatzmodul, falls vorhanden; gesetzt beim Start der App. */
object JournalTransfers {
    @Volatile var current: JournalTransfer? = null
}
