package de.glucobridge.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.data.SensorTrendLog
import de.glucobridge.domain.GlucoseState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Diagnose im Reiter "Trend": Welchen Pfeil liefert die Datenquelle tatsaechlich? */
@Composable
internal fun SensorTrendSection(vm: GlucoseViewModel) {
    val context = LocalContext.current
    val log = remember { SensorTrendLog(context) }
    val state by vm.state.collectAsStateWithLifecycle()
    // Nach jedem neuen Messwert und nach dem Zuruecksetzen neu lesen.
    val readingTs = (state as? GlucoseState.Content)?.reading?.timestampEpochMillis ?: 0L
    var resets by remember { mutableStateOf(0) }
    val snap = remember(readingTs, resets) { log.snapshot() }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall

    SectionTitle("Diagnose: Sensor-Pfeil")
    if (snap.total == 0) {
        Text("Noch kein Abruf seit dem Einbau der Diagnose.", style = MaterialTheme.typography.bodyMedium)
    } else {
        val values = if (snap.counts.isEmpty()) "keine" else snap.counts.entries.joinToString(", ") { (v, c) ->
            "$v ${arrowOfRaw(v)} ${c}-mal".replace("  ", " ")
        }
        Text(
            "Seit ${stamp(snap.since)}: ${snap.total} Abrufe. Pfeil-Feld fehlte ${snap.missing}-mal. " +
                "Gelieferte Werte: $values.",
            style = MaterialTheme.typography.bodyMedium
        )
        val last = snap.lastValue
        Text(
            when {
                snap.lastMissing -> "Letzter Abruf (${stamp(snap.lastAt)}): Feld fehlt."
                last != null -> "Letzter Abruf (${stamp(snap.lastAt)}): Wert $last ${arrowOfRaw(last)}".trim() + "."
                else -> "Letzter Abruf: unbekannt."
            },
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            when {
                snap.missing == snap.total -> "Bisher kam nie ein Pfeil-Feld: Der Server liefert auf diesem Weg keinen Pfeil."
                snap.missing == 0 && snap.counts.size == 1 && snap.counts.containsKey(3) ->
                    "Bisher kam immer 3 (waagrecht). Aussagekräftig wird das nach einigen Tagen mit deutlichen Anstiegen und Abfällen."
                snap.counts.size > 1 -> "Der Server liefert wechselnde Pfeile."
                else -> "Noch kein klares Bild."
            },
            style = small, color = muted
        )
    }
    Text(
        "Gezählt wird bei jedem Abruf nur, ob das Pfeil-Feld vorhanden war und welche Zahl darin stand " +
            "(1 = ↓, 2 = ↘, 3 = →, 4 = ↗, 5 = ↑).",
        style = small, color = muted
    )
    TextButton(onClick = { log.reset(); resets++ }) { Text("Zähler zurücksetzen") }
}

private fun arrowOfRaw(v: Int): String = when (v) {
    1 -> "(↓)"
    2 -> "(↘)"
    3 -> "(→)"
    4 -> "(↗)"
    5 -> "(↑)"
    else -> ""
}

private fun stamp(ms: Long): String =
    if (ms <= 0L) "–" else SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault()).format(Date(ms))
