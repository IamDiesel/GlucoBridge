package de.glucobridge.app.ui.journal

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.Episode
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.Reaction
import de.glucobridge.domain.Rise
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/* AUSWERTUNG der Mahlzeiten: Erfahrungskurve (wie es bisher verlief), Selbstpruefung, einzelne Verlaeufe. */

private fun signed(v: Int): String = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "±0"
private fun shortDate(ms: Long): String = SimpleDateFormat("dd.MM.", Locale.getDefault()).format(Date(ms))

/**
 * Erfahrungskurve als kleines Diagramm: Band (8 von 10 Faellen) und Mitte, als Aenderung gegenueber dem
 * Startwert; die waagerechte gestrichelte Linie ist der Startwert.
 */
@Composable
internal fun ReactionChart(r: Reaction, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
    val textArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    Canvas(modifier.fillMaxWidth().height(120.dp)) {
        val left = 44f
        val right = size.width - 8f
        val top = 8f
        val bottom = size.height - 22f
        val lastMinute = (r.minutes.lastOrNull() ?: 0).coerceAtLeast(1)
        val minV = minOf(r.lo.minOrNull() ?: 0, 0) - 5
        val maxV = maxOf(r.hi.maxOrNull() ?: 0, 0) + 5
        fun x(minute: Int): Float = left + (right - left) * minute / lastMinute.toFloat()
        fun y(v: Int): Float = bottom - (bottom - top) * (v - minV) / (maxV - minV).toFloat()

        val paint = Paint()
        paint.isAntiAlias = true
        paint.color = textArgb
        paint.textSize = 10.sp.toPx()
        // Startwert und Stundenlinien
        drawLine(grid, Offset(left, y(0)), Offset(right, y(0)), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f))
        paint.textAlign = Paint.Align.CENTER
        for (h in 1..lastMinute / 60) {
            drawLine(grid.copy(alpha = 0.12f), Offset(x(h * 60), top), Offset(x(h * 60), bottom), 1f)
            drawContext.canvas.nativeCanvas.drawText("$h h", x(h * 60), size.height - 6f, paint)
        }
        paint.textAlign = Paint.Align.RIGHT
        drawContext.canvas.nativeCanvas.drawText(signed(maxV - 5), left - 6f, y(maxV - 5) + 8f, paint)
        drawContext.canvas.nativeCanvas.drawText("Start", left - 6f, y(0) + 4f, paint)
        if (minV + 5 < -8) drawContext.canvas.nativeCanvas.drawText(signed(minV + 5), left - 6f, y(minV + 5), paint)

        if (r.minutes.size >= 2) {
            val band = Path().apply {
                moveTo(x(r.minutes[0]), y(r.hi[0]))
                for (i in 1 until r.minutes.size) lineTo(x(r.minutes[i]), y(r.hi[i]))
                for (i in r.minutes.indices.reversed()) lineTo(x(r.minutes[i]), y(r.lo[i]))
                close()
            }
            drawPath(band, accent.copy(alpha = 0.22f))
            val mid = Path().apply {
                moveTo(x(r.minutes[0]), y(r.mid[0]))
                for (i in 1 until r.minutes.size) lineTo(x(r.minutes[i]), y(r.mid[i]))
            }
            drawPath(mid, accent, style = Stroke(width = 4f, cap = StrokeCap.Round))
        }
    }
}

/** Die Erfahrungskurve in Zahlen; mit [base] (aktueller Messwert) zusaetzlich als absolute Werte. */
@Composable
internal fun ReactionTable(r: Reaction, base: Int?) {
    val small = MaterialTheme.typography.bodySmall
    for (hour in 1..4) {
        val (lo, mid, hi) = r.at(hour * 60) ?: continue
        Text(
            "nach $hour h: ${signed(mid)} (meist ${signed(lo)} bis ${signed(hi)})" +
                (if (base != null) "  →  ${base + mid} (${base + lo}–${base + hi})" else ""),
            style = small
        )
    }
    Text("Gipfel meist ${signed(r.peakMid)} nach etwa ${r.peakMinuteMid} min.", style = small)
}

/**
 * Block in der Mahlzeit-Eingabe: wie es nach aehnlichen Mahlzeiten mit Bolus bisher verlief. Ausdruecklich
 * keine Vorhersage fuer die eingetragene Dosis.
 */
@Composable
internal fun ReactionBlock(r: Reaction, base: Int?) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    SectionTitle("Erfahrung")
    Text("So verlief es bisher nach: ${r.basis} mit Bolus (${r.n} Fälle).", style = MaterialTheme.typography.bodyMedium)
    ReactionChart(r)
    ReactionTable(r, base)
    Text(
        "Band = 8 von 10 bisherigen Fällen. Das ist Erfahrung, keine Vorhersage für die eingetragene Menge: " +
            "wie sich mehr oder weniger Insulin auswirkt, lässt sich aus den bisherigen Daten nicht ablesen.",
        style = small, color = muted
    )
}

/** Was nach einer vergangenen Mahlzeit tatsaechlich geschah. */
@Composable
internal fun OutcomeLine(e: Episode) {
    val o = Episodes.outcome(e) ?: return
    Text(
        "So verlief es: Start ${o.start}, Gipfel ${o.peak} (${signed(o.peak - o.start)}) nach ${o.peakMinute} min" +
            (o.after3h?.let { ", nach 3 h $it" } ?: "") +
            (if (o.low < o.start - 20) ", tiefster Wert ${o.low} nach ${o.lowMinute} min" else "") + ".",
        style = MaterialTheme.typography.bodyMedium
    )
}

/** Reiter "Auswertung". */
@Composable
internal fun AnalysisTab(vm: JournalViewModel, j: Journal, onEdit: (Editing) -> Unit) {
    // Zu den eigenen Mahlzeiten den Glukoseverlauf festhalten, sobald er vollstaendig ist.
    LaunchedEffect(j.meals.size) { vm.refreshEpisodes() }
    val cases = remember(j.episodes, j.meals, j.doses, j.therapy) { MealAnalysis.cases(j).sortedByDescending { it.meal.time } }
    val byPart = remember(j.episodes, j.meals, j.doses, j.therapy) { MealAnalysis.byDayPart(j) }
    val check = remember(j.episodes, j.meals, j.doses, j.therapy) { MealAnalysis.selfCheck(j) }
    // Deutliche Anstiege ohne Eintrag: Hinweis auf vergessene Mahlzeiten.
    val rises by produceState<List<Rise>>(emptyList(), j.meals.size) { value = vm.unexplainedRises() }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val body = MaterialTheme.typography.bodyMedium

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Was nach deinen Mahlzeiten bisher geschah. Ausgewertet wird jede Mahlzeit mit eingetragenem Bolus, zu der " +
                "der Glukoseverlauf bis 4 Stunden danach vorliegt: ${cases.size} von ${j.meals.size} Mahlzeiten.",
            style = body
        )
        if (cases.size < MealAnalysis.MIN_CASES) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Für eine Erfahrungskurve braucht es mindestens ${MealAnalysis.MIN_CASES} solche Mahlzeiten. Neue Einträge zählen " +
                    "von selbst, sobald 4 Stunden vergangen sind. Für ältere Einträge: unter Einstellungen den " +
                    "LibreView-Export einlesen – daraus wird der Verlauf zu den Mahlzeiten ergänzt.",
                style = body
            )
        }

        if (byPart.isNotEmpty()) SectionTitle("Erfahrungskurve je Tageszeit")
        byPart.forEach { (part, r) ->
            Text("${part.label.replaceFirstChar { it.uppercase() }} · ${r.n} Fälle", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            ReactionChart(r)
            ReactionTable(r, null)
            Spacer(Modifier.height(12.dp))
        }
        if (byPart.isNotEmpty()) {
            Text("Linie = Mitte, Band = 8 von 10 Fällen, jeweils als Änderung gegenüber dem Wert zur Mahlzeit (mg/dL).", style = small, color = muted)
        }

        if (check != null) {
            SectionTitle("Wie gut das trifft")
            Text(
                "Geprüft an ${check.n} Mahlzeiten: jede einmal weggelassen und aus den übrigen geschätzt. " +
                    "${(check.inBand * 100).roundToInt()} % lagen im Band (Soll: 80 %).",
                style = body
            )
            listOf("1 h", "2 h", "3 h").forEachIndexed { i, label ->
                Text(
                    "nach $label: Mitte liegt im Schnitt ${check.error[i]} mg/dL daneben – die Annahme „bleibt wie zu Beginn“ ${check.errorFlat[i]}.",
                    style = small
                )
            }
            Text(
                "Die Kurve ist also vor allem in der ersten Stunde besser als gar keine Annahme; danach streut es stark. " +
                    "Eingetragene KH- und Insulinmengen erklären die Abweichungen bisher nicht – darum gibt es keine " +
                    "Was-wäre-wenn-Rechnung. Mit mehr und genaueren Einträgen wird das neu geprüft.",
                style = small, color = muted
            )
        }

        if (rises.isNotEmpty()) {
            SectionTitle("Anstiege ohne Eintrag (letzte 3 Tage)")
            Text(
                "Hier stieg der Wert deutlich, ohne dass eine Mahlzeit eingetragen ist. Nachtragen macht die Auswertung " +
                    "genauer – Antippen öffnet die Eingabe zur passenden Zeit. War es keine Mahlzeit, einfach stehen lassen.",
                style = small, color = muted
            )
            rises.forEach { rise ->
                ListRow(
                    "${dayLabel(rise.start)}  ${clock(rise.start)}",
                    "von ${rise.startValue} auf ${rise.peakValue} bis ${clock(rise.peak)}",
                    signed(rise.delta)
                ) { onEdit(Editing.MealEdit(Meal(vm.newId(), rise.start, emptyList()), null, true)) }
                HorizontalDivider()
            }
        }

        if (cases.isNotEmpty()) SectionTitle("Einzelne Verläufe")
        cases.take(MAX_ROWS).forEach { c ->
            val o = Episodes.outcome(c.episode) ?: return@forEach
            ListRow(
                "${shortDate(c.meal.time)} ${clock(c.meal.time)}  ${c.meal.name.ifBlank { "Mahlzeit" }}".take(48),
                "${num(c.meal.carbs)} g · ${num(c.units)} IE · Start ${o.start} → Gipfel ${o.peak} nach ${o.peakMinute} min" +
                    (o.after3h?.let { " · nach 3 h $it" } ?: ""),
                signed(o.peak - o.start)
            ) {}
            HorizontalDivider()
        }
        if (cases.size > MAX_ROWS) Text("… und ${cases.size - MAX_ROWS} ältere.", style = small, color = muted)
        Spacer(Modifier.height(24.dp))
    }
}

private const val MAX_ROWS = 40
