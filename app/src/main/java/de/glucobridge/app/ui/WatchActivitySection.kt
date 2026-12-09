package de.glucobridge.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.glucobridge.app.data.WatchActivityLog
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reiter "Uhr": Was meldet die Uhr ueber Bewegung und Training, und wie schnell kommt es an?
 * Training, Gehen, Schlaf und hoher Puls fliessen ins Tagebuch, in die Analyse und in die Vorschau ein.
 */
@Composable
internal fun WatchActivitySection() {
    val context = LocalContext.current
    val log = remember { WatchActivityLog(context) }
    var resets by remember { mutableStateOf(0) }
    // Die Pakete kommen unabhaengig von den Glukosewerten: alle paar Sekunden neu lesen.
    val snap by produceState(log.snapshot(), resets) {
        while (true) {
            value = log.snapshot()
            delay(5_000L)
        }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val body = MaterialTheme.typography.bodyMedium

    SectionTitle("Bewegung und Training von der Uhr")
    val c = snap.current
    if (c == null) {
        Text(
            "Noch nichts empfangen. Uhr-App einmal öffnen und die Abfragen zu körperlicher Aktivität und " +
                "Puls erlauben. Danach meldet die Uhr von selbst – auch bei geschlossener App.",
            style = body
        )
    } else {
        val what = stateLabel(c.state) + exerciseLabel(c.exercise)
        Text(
            if (c.state.isBlank()) "Zustand: noch keine Meldung (nur Puls/Schritte)."
            else "Zustand: $what seit ${clock(c.since)}.",
            style = body
        )
        if (c.hr > 0) {
            Text("Puls: ${c.hr} (gemessen ${clock(c.hrAt)}, angekommen ${clock(c.receivedAt)}).", style = body)
        } else {
            Text("Puls: keine Werte – auf der Uhr fehlt vermutlich die Erlaubnis für Puls im Hintergrund.", style = body)
        }
        if (c.steps >= 0) Text("Schritte heute: ${c.steps} (Stand ${clock(c.stepsAt)}).", style = body)
        Text(
            "Seit ${stamp(snap.firstAt)}: ${snap.total} Pakete. Letztes Paket ${clock(c.receivedAt)}.",
            style = small, color = muted
        )
        Spacer(Modifier.height(6.dp))
        Text("Letzte Pakete (neueste zuerst):", style = small, color = muted)
        snap.events.asReversed().take(12).forEach { e ->
            val kind = when (e.reason) {
                "state" -> "Zustand → ${stateLabel(e.state)} (Wechsel ${clock(e.since)}, Verzug ${span(e.receivedAt - e.since)})"
                "hr" -> "Puls hoch: ${e.hr} (Messung ${clock(e.hrAt)}, Verzug ${span(e.receivedAt - e.hrAt)})"
                else -> "Routine: ${stateLabel(e.state)}, Puls ${if (e.hr > 0) e.hr.toString() else "–"}" +
                    (if (e.hrAt > 0L) " (Verzug ${span(e.receivedAt - e.hrAt)})" else "")
            }
            Text(
                "${clock(e.receivedAt)}  $kind · Übertragung ${span(e.receivedAt - e.sentAt)}" +
                    (if (e.urgent) "" else " (nicht eilig)"),
                style = small
            )
        }
    }
    Text(
        "Zustandswechsel und hoher Puls (ab 110) werden sofort gesendet, alles andere höchstens alle 5 Minuten " +
            "und darf vom System gebündelt werden. „Verzug“ = Zeit vom Ereignis auf der Uhr bis zur Ankunft hier. " +
            "Erkannt werden gestartete Trainings, zügiges Gehen, Schlaf sowie anhaltend hoher Puls (ab 110 bpm); " +
            "Ergänzend lassen sich Trainings/Schlaf unter Export → Health Connect importieren.",
        style = small, color = muted
    )
    TextButton(onClick = { log.reset(); resets++ }) { Text("Protokoll leeren") }
}

private fun stateLabel(state: String): String = when (state) {
    "EXERCISE" -> "Training"
    "ASLEEP" -> "schläft"
    "PASSIVE" -> "ruhig"
    "" -> "–"
    else -> "unbekannt"
}

/** Art des Trainings aus dem Rohtext der Uhr (z. B. "ExerciseType(name=WALKING)"). */
private fun exerciseLabel(raw: String): String {
    if (raw.isBlank()) return ""
    val name = Regex("name=([A-Za-z_]+)").find(raw)?.groupValues?.get(1) ?: raw.take(24)
    return " ($name)"
}

private fun clock(ms: Long): String =
    if (ms <= 0L) "–" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

private fun stamp(ms: Long): String =
    if (ms <= 0L) "–" else SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault()).format(Date(ms))

/** Zeitspanne knapp: Sekunden bzw. Minuten; negative Werte (Uhren gehen leicht verschieden) als 0. */
private fun span(ms: Long): String {
    val s = (ms.coerceAtLeast(0L) + 500L) / 1000L
    return if (s < 90) "$s s" else "${(s + 30) / 60} min"
}
