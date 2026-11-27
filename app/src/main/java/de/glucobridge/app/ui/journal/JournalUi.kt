package de.glucobridge.app.ui.journal

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.glucobridge.domain.DoseSuggestion
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodMatch
import de.glucobridge.domain.FoodMatcher
import de.glucobridge.domain.Prep
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/* Gemeinsame Bausteine des Tagebuch-Bereichs. */

/**
 * Kopffarbe des Tagebuch-Bereichs: die normale Flaechenfarbe, leicht in den Tertiaer-Ton getoent. So bleibt
 * der Kopf im hellen wie im dunklen Design passend hell bzw. dunkel - Titel, Reiter und die Symbole der
 * Statusleiste bleiben lesbar. (Eine fertige "Container"-Farbe war auf dem Geraet im dunklen Design hell.)
 */
@Composable
internal fun journalHeaderColor(): Color =
    lerp(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.tertiary, 0.22f)

/** Zahl knapp und mit Komma: 9,3 - 12 - 0,5. */
internal fun num(v: Double): String {
    val s = String.format(Locale.GERMANY, "%.1f", v)
    return if (s.endsWith(",0")) s.dropLast(2) else s
}

internal fun parseNum(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

internal fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

internal fun dayLabel(ms: Long, now: Long = System.currentTimeMillis()): String {
    val day = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    if (same(day, today)) return "Heute"
    today.add(Calendar.DAY_OF_YEAR, -1)
    if (same(day, today)) return "Gestern"
    return SimpleDateFormat("EEEE, dd.MM.", Locale.getDefault()).format(Date(ms))
}

/** Zeitspanne knapp: "25 min", "1 h 40". */
internal fun ago(ms: Long): String {
    val m = (ms / 60_000L).coerceAtLeast(0L)
    return if (m < 60) "$m min" else "${m / 60} h ${"%02d".format(m % 60)}"
}

/** Zahlenfeld. Der Text bleibt beim Tippen stehen (auch "1," mittendrin); gemeldet wird die Zahl oder null. */
@Composable
internal fun NumberField(
    label: String, value: Double?, onChange: (Double?) -> Unit, modifier: Modifier = Modifier, suffix: String = ""
) {
    var text by remember { mutableStateOf(value?.let { num(it) } ?: "") }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onChange(parseNum(it)) },
        label = { Text(if (suffix.isEmpty()) label else "$label ($suffix)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
    )
}

/** Zeit eines Eintrags: Datum und Uhrzeit antippbar, dazu Schnellwahl. */
@Composable
internal fun TimeRow(time: Long, onChange: (Long) -> Unit) {
    val context = LocalContext.current
    val cal = Calendar.getInstance().apply { timeInMillis = time }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = false, onClick = {
            DatePickerDialog(context, { _, y, m, d ->
                onChange(Calendar.getInstance().apply { timeInMillis = time; set(y, m, d) }.timeInMillis)
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }, label = { Text(dayLabel(time)) })
        FilterChip(selected = false, onClick = {
            TimePickerDialog(context, { _, h, min ->
                onChange(Calendar.getInstance().apply {
                    timeInMillis = time; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0)
                }.timeInMillis)
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, label = { Text(clock(time)) })
        FilterChip(selected = false, onClick = { onChange(System.currentTimeMillis()) }, label = { Text("jetzt") })
        FilterChip(selected = false, onClick = { onChange(System.currentTimeMillis() - 15 * 60_000L) }, label = { Text("vor 15 min") })
        FilterChip(selected = false, onClick = { onChange(System.currentTimeMillis() - 30 * 60_000L) }, label = { Text("vor 30 min") })
    }
}

/**
 * Sichtbare Rechnung des Dosis-Moduls. Das Ergebnis bleibt ungerundet; darunter die beiden Nachbarwerte im
 * Schritt des Pens zum Uebernehmen - die Entscheidung trifft der Nutzer.
 */
@Composable
internal fun SuggestionBlock(s: DoseSuggestion, penStep: Double, onPick: (Double) -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        Text("Rechnung", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        s.lines.forEach { line ->
            Row(Modifier.fillMaxWidth()) {
                Text("${line.label}: ${line.detail}", style = small, modifier = Modifier.weight(1f))
                val u = line.units
                if (u != null) Text((if (u >= 0) "+" else "−") + num(kotlin.math.abs(u)) + " IE", style = small, fontWeight = FontWeight.Bold)
            }
        }
        val total = s.total
        if (total != null) {
            Spacer(Modifier.height(2.dp))
            Text("Ergebnis: ${num(total)} IE (ungerundet)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            val step = if (penStep > 0.0) penStep else 1.0
            val lower = floor(total / step) * step
            val upper = ceil(total / step) * step
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = false, onClick = { onPick(lower) }, label = { Text("${num(lower)} IE übernehmen") })
                if (upper != lower) FilterChip(selected = false, onClick = { onPick(upper) }, label = { Text("${num(upper)} IE übernehmen") })
            }
        }
        s.notes.forEach { Text(it, style = small, color = MaterialTheme.colorScheme.error) }
        Text("Eigene Faktoren, offene Rechnung – keine Empfehlung.", style = small, color = muted)
    }
}

/** Eine Position bearbeiten: Name, Menge, KH je 100 g - oder beim Schnelleintrag nur die KH. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ItemDialog(
    initial: MealItem, portionName: String, portionGrams: Double,
    vm: JournalViewModel? = null, onDelete: (() -> Unit)? = null,
    onSave: (MealItem) -> Unit, onDismiss: () -> Unit
) {
    val plain = initial.isPlainCarbs
    // Benannte Position, von der nur die KH bekannt sind (aus einem Import): Name und KH, kein Gewicht.
    val named = initial.isNamedCarbs
    var name by remember { mutableStateOf(initial.name) }
    var grams by remember { mutableStateOf<Double?>(initial.grams.takeIf { it > 0.0 }) }
    var c100 by remember { mutableStateOf<Double?>(initial.carbsPer100g) }
    var gramsKey by remember { mutableStateOf(0) }
    var c100Key by remember { mutableStateOf(0) }
    // Kennung des hier gewaehlten Lebensmittels (leer = BLS-Eintrag); null = nichts gewaehlt.
    var pickedId by remember { mutableStateOf<String?>(null) }
    val g = grams
    val c = c100
    val valid = when {
        g == null -> false
        plain -> g > 0.0
        named -> g >= 0.0 && name.isNotBlank()
        else -> g > 0.0 && c != null && c >= 0.0 && name.isNotBlank()
    }
    // Ein Blatt, das von unten einfaehrt - die Liste bleibt dahinter sichtbar.
    ModalBottomSheet(onDismissRequest = onDismiss) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Text(if (plain) "Kohlenhydrate" else if (initial.name.isBlank()) "Neues Lebensmittel" else "Zutat ändern", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                if (plain) {
                    NumberField("Kohlenhydrate", grams, { grams = it }, Modifier.fillMaxWidth(), "g")
                } else if (named) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    NumberField("Kohlenhydrate", grams, { grams = it }, Modifier.fillMaxWidth(), "g")
                    Text(
                        "Übernommener Eintrag: bekannt sind nur die Kohlenhydrate, kein Gewicht.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    // Schluessel: nach "+ Portion" das Feld mit dem neuen Wert neu aufbauen.
                    androidx.compose.runtime.key(gramsKey) {
                        NumberField("Menge", grams, { grams = it }, Modifier.fillMaxWidth(), "g")
                    }
                    if (portionGrams > 0.0) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1, 2, 3).forEach { n ->
                                FilterChip(selected = false, onClick = { grams = portionGrams * n; gramsKey++ }, label = {
                                    Text("$n × ${portionName.ifBlank { "Portion" }}")
                                })
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    // Schluessel: nach einer anderen Zuordnung das Feld mit dem neuen Wert neu aufbauen.
                    androidx.compose.runtime.key(c100Key) {
                        NumberField("KH je 100 g", c100, { c100 = it }, Modifier.fillMaxWidth(), "g")
                    }
                    if (g != null && c != null) {
                        Text("= ${num(g * c / 100.0)} g KH", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    }
                    if (initial.isEstimated && pickedId == null && c == initial.carbsPer100g) {
                        Text(
                            "Geschätzter Wert, nicht aus einer Datenbank – bitte prüfen: Wert ändern oder unten zuordnen.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                        )
                    }
                    if (vm != null) {
                        ItemAssign(vm, name) { food ->
                            name = food.name
                            c100 = food.carbsPer100g
                            pickedId = food.id
                            c100Key++
                        }
                    }
                }
                if (vm != null && !plain && !named) {
                    Spacer(Modifier.height(8.dp))
                    Text("Anders suchen:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FoodLookupBar(vm, name, showScan = true, showBls = false) { food ->
                        name = food.name
                        c100 = food.carbsPer100g
                        pickedId = food.id
                        c100Key++
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onDelete != null) TextButton(onClick = onDelete) { Text("Entfernen", color = MaterialTheme.colorScheme.error) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }

            Button(enabled = valid, onClick = {
                if (g != null) onSave(
                    when {
                        plain -> MealItem.plainCarbs(g)
                        named -> initial.copy(name = name.trim(), grams = g, carbsPer100g = 100.0)
                        else -> initial.copy(
                            name = name.trim(), grams = g, carbsPer100g = c ?: 0.0,
                            // Gewaehlt: dessen Kennung. Schaetzwert von Hand geaendert: gilt als geprueft.
                            foodId = pickedId ?: if (initial.isEstimated && c != initial.carbsPer100g) "" else initial.foodId
                        )
                    }
                )
            }) { Text("Fertig") }

                }
                Spacer(Modifier.height(24.dp))
            }
    }
}

/**
 * Zuordnung einer Position aendern: roh/gegart umschalten (nur wo der Bundeslebensmittelschluessel beide Eintraege
 * hat) und aus den weiteren Treffern waehlen - eigene Lebensmittel und BLS, ohne neuen Suchlauf.
 */
@Composable
private fun ItemAssign(vm: JournalViewModel, name: String, onPick: (Food) -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val match by produceState<FoodMatch?>(null, name) { value = if (name.trim().length >= 3) vm.matchFood(name, null) else null }
    val other by produceState<Food?>(null, name) { value = vm.blsSibling(name) }
    other?.let { sibling ->
        val cooked = FoodMatcher.prepOf(name) == Prep.COOKED
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !cooked, onClick = { if (cooked) onPick(sibling) }, label = { Text("roh") })
            FilterChip(selected = cooked, onClick = { if (!cooked) onPick(sibling) }, label = { Text("gegart") })
        }
        Text("Das Gewicht gilt für den gewählten Zustand.", style = small, color = muted)
    }
    val choices = match?.all.orEmpty().filter { !it.food.name.equals(name.trim(), ignoreCase = true) }.take(5)
    if (choices.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("Andere Zuordnung – antippen:", style = small, color = muted)
        choices.forEach { c ->
            ListRow(c.food.name, if (c.own) "eigenes Lebensmittel" else "Bundeslebensmittelschlüssel", "${num(c.food.carbsPer100g)} /100 g") { onPick(c.food) }
        }
    }
}

/** Marken waehlen: wozu ein Lebensmittel oder Gericht passt (mehrere moeglich). */
@Composable
internal fun TagChips(selected: Set<MealTag>, onToggle: (MealTag) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MealTag.entries.forEach { tag ->
            FilterChip(selected = tag in selected, onClick = { onToggle(tag) }, label = { Text(tag.label) })
        }
    }
}

internal fun Set<MealTag>.toggled(tag: MealTag): Set<MealTag> = if (tag in this) this - tag else this + tag

internal fun tagText(tags: Set<MealTag>): String = MealTag.entries.filter { it in tags }.joinToString(", ") { it.label }

/** Zeile einer Liste: Titel links, Wert rechts, antippbar. */
@Composable
internal fun ListRow(title: String, detail: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
    }
}
