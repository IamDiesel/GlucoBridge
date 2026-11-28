package de.glucobridge.app.ui.journal

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.SwitchRow
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityTracker
import de.glucobridge.domain.DayPart
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import java.util.Calendar

/**
 * TAGEBUCH - eigener Bereich der App, erreichbar ueber die untere Leiste und farblich abgesetzt.
 * Aufbau nach Anwendungsfaellen:
 *   Heute        - eintragen (Mahlzeit, Bolus, Basal; gespeicherte Mahlzeiten mit einem Tipp) und nachsehen
 *   Lebensmittel - gespeicherte Mahlzeiten, Favoriten und die Datenbank der verwendeten Lebensmittel pflegen
 *   Auswertung   - wie es nach den Mahlzeiten bisher verlief (Erfahrungskurve, Selbstpruefung, einzelne Verlaeufe)
 *   Einstellungen - eigene Faktoren, Zielwerte, Insuline
 */
@Composable
fun JournalScreen(vm: JournalViewModel, modifier: Modifier = Modifier) {
    val journal by vm.journal.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    // Die Mahlzeit, die im Reiter "Neu" gerade entsteht.
    var fresh by remember { mutableStateOf(newMeal(vm)) }
    val j = journal

    Column(modifier.fillMaxSize()) {
        if (j == null) {
            Text("Tagebuch wird geladen …", Modifier.padding(16.dp))
        } else when (val e = editing) {
            is Editing.MealEdit -> MealEditor(vm, j, e) { editing = null }
            is Editing.DoseEdit -> DoseEditor(vm, j, e) { editing = null }
            is Editing.TemplateEdit -> TemplateEditor(vm, j, e) { editing = null }
            null -> {
                // Abgesetzter Kopf: macht sichtbar, dass dies nicht der Glukose-Teil ist.
                val header = journalHeaderColor()
                Surface(color = header, modifier = Modifier.fillMaxWidth()) {
                    ScrollableTabRow(
                        selectedTabIndex = tab, edgePadding = 8.dp, containerColor = header,
                        contentColor = MaterialTheme.colorScheme.onSurface, divider = {}
                    ) {
                        listOf("Neu", "Heute", "Lebensmittel", "Auswertung", "Einstellungen").forEachIndexed { i, title ->
                            Tab(
                                selected = tab == i, onClick = { tab = i }, text = { Text(title) },
                                selectedContentColor = MaterialTheme.colorScheme.onSurface,
                                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                when (tab) {
                    // Start: eine neue Mahlzeit, sofort bereit. Nach dem Speichern leer - und "Heute" zeigt den Eintrag.
                    0 -> androidx.compose.runtime.key(fresh.meal.id) {
                        MealEditor(vm, j, fresh, embedded = true, onSaved = { tab = 1 }) { fresh = newMeal(vm) }
                    }
                    1 -> TodayTab(vm, j) { editing = it }
                    2 -> FoodsTab(vm, j) { editing = it }
                    3 -> AnalysisTab(vm, j) { editing = it }
                    else -> TherapyTab(vm, j)
                }
            }
        }
    }
}

private fun newMeal(vm: JournalViewModel): Editing.MealEdit =
    Editing.MealEdit(Meal(vm.newId(), System.currentTimeMillis(), emptyList()), null, true)

private fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** Beginn des Tages [daysBack] Tage vor dem Tagesbeginn [dayStartMs] - kalendarisch, auch ueber die Zeitumstellung. */
private fun dayStart(dayStartMs: Long, daysBack: Int): Long = Calendar.getInstance().apply {
    timeInMillis = dayStartMs
    add(Calendar.DAY_OF_YEAR, -daysBack)
}.timeInMillis

/** Heute: eintragen und die letzten Tage nachsehen. */
@Composable
private fun TodayTab(vm: JournalViewModel, j: Journal, onEdit: (Editing) -> Unit) {
    val now = System.currentTimeMillis()
    var days by rememberSaveable { mutableStateOf(3) }
    var activityDialog by remember { mutableStateOf<ActivityEvent?>(null) }
    var noteDialog by remember { mutableStateOf<JournalNote?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        // Was noch zu uebertragen ist (nur mit dem privaten Zusatzmodul und eingerichtetem Uebertrag).
        TransferCard(j)
        // --- Eintragen ---
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEdit(Editing.MealEdit(Meal(vm.newId(), now, emptyList()), null, true)) }) { Text("+ Mahlzeit") }
            OutlinedButton(onClick = { onEdit(Editing.DoseEdit(InsulinDose(vm.newId(), now, 0.0, InsulinKind.BOLUS), true)) }) { Text("+ Bolus") }
            OutlinedButton(onClick = { onEdit(Editing.DoseEdit(InsulinDose(vm.newId(), now, 0.0, InsulinKind.BASAL), true)) }) { Text("+ Basal") }
            OutlinedButton(onClick = { activityDialog = ActivityEvent(vm.newId(), now - 30 * 60_000L, now, "") }) { Text("+ Bewegung") }
            OutlinedButton(onClick = { noteDialog = JournalNote(vm.newId(), now, "") }) { Text("+ Notiz") }
        }
        // Gespeicherte Mahlzeiten: ein Tipp oeffnet die Eingabe vorbelegt.
        val templates = j.templates.sortedWith(compareByDescending<MealTemplate> { it.uses }.thenBy { it.name })
        if (templates.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                templates.forEach { t ->
                    FilterChip(selected = false, onClick = {
                        onEdit(Editing.MealEdit(Meal(vm.newId(), System.currentTimeMillis(), t.items, t.name, t.id), null, true))
                    }, label = { Text("${t.name} · ${num(t.carbs)} g") })
                }
            }
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                "Tipp: Eine Mahlzeit beim Speichern als „gespeicherte Mahlzeit“ ablegen – sie erscheint dann hier zum Antippen.",
                style = MaterialTheme.typography.bodySmall, color = muted
            )
        }

        // --- Stand ---
        val active = vm.activeInsulin(now)
        val lastBolus = j.doses.lastOrNull { it.kind == InsulinKind.BOLUS && it.time <= now }
        if (lastBolus != null && now - lastBolus.time < 12 * 60 * 60_000L) {
            Spacer(Modifier.height(12.dp))
            Text(
                "Letzter Bolus: ${num(lastBolus.units)} IE vor ${ago(now - lastBolus.time)}" +
                    (if (active > 0.05) " · noch aktiv etwa ${num(active)} IE" else ""),
                style = MaterialTheme.typography.bodyMedium
            )
        }

        // --- Verlauf der letzten Tage ---
        val today = startOfDay(now)
        for (d in 0 until days) {
            val from = dayStart(today, d)
            val to = dayStart(today, d - 1)
            val meals = j.meals.filter { it.time in from until to }
            val doses = j.doses.filter { it.time in from until to }
            val moves = j.activities.filter { it.start in from until to }
            val notes = j.notes.filter { it.time in from until to }
            if (d > 0 && meals.isEmpty() && doses.isEmpty() && moves.isEmpty() && notes.isEmpty()) continue
            SectionTitle(dayLabel(from + DAY_MS / 2, now))
            val bolus = doses.filter { it.kind == InsulinKind.BOLUS }.sumOf { it.units }
            val basal = doses.filter { it.kind == InsulinKind.BASAL }.sumOf { it.units }
            Text(
                "${num(meals.sumOf { it.carbs })} g KH · Bolus ${num(bolus)} IE · Basal ${num(basal)} IE",
                style = MaterialTheme.typography.bodySmall, color = muted
            )
            if (meals.isEmpty() && doses.isEmpty() && moves.isEmpty() && notes.isEmpty()) Text("Noch nichts eingetragen.", style = MaterialTheme.typography.bodyMedium)
            // Mahlzeit und zugehoeriger Bolus stehen in einer Zeile; uebrige Gaben einzeln.
            val linked = doses.filter { it.mealId.isNotEmpty() }.associateBy { it.mealId }
            val loose = doses.filter { it.mealId.isEmpty() || meals.none { m -> m.id == it.mealId } }
            val rows: List<Pair<Long, Any>> = meals.map { it.time to it } + loose.map { it.time to it } + moves.map { it.start to it } +
                notes.map { it.time to it }
            rows.sortedByDescending { it.first }.forEach { (_, entry) ->
                when (entry) {
                    is Meal -> {
                        val dose = linked[entry.id]
                        ListRow(
                            "${clock(entry.time)}  ${entry.name.ifBlank { "Mahlzeit" }}",
                            entry.items.joinToString(", ") { if (it.isPlainCarbs) "KH" else it.name }.take(60) +
                                (if (dose != null) " · Bolus ${num(dose.units)} IE" else "") +
                                (if (dose == null && entry.carbs >= 20.0 && MealAnalysis.bolusFor(entry, j.doses) <= 0.0) " · kein Bolus eingetragen" else "") +
                                (if (entry.note.isNotBlank()) " · Notiz" else ""),
                            "${num(entry.carbs)} g"
                        ) { onEdit(Editing.MealEdit(entry, dose, false)) }
                    }
                    is InsulinDose -> ListRow(
                        "${clock(entry.time)}  ${if (entry.kind == InsulinKind.BASAL) "Basal" else "Bolus"}",
                        entry.note, "${num(entry.units)} IE"
                    ) { onEdit(Editing.DoseEdit(entry, false)) }
                    is JournalNote -> ListRow("${clock(entry.time)}  Notiz", entry.text.take(120), "") { noteDialog = entry }
                    is ActivityEvent -> ListRow(
                        "${clock(entry.start)}  ${entry.type.ifBlank { "Bewegung" }}",
                        activityDetail(entry),
                        ago(ActivityTracker.endOf(entry, now) - entry.start)
                    ) { activityDialog = entry }
                }
                HorizontalDivider()
            }
        }
        Spacer(Modifier.height(8.dp))
        // Weiter zurueck: bis zum naechsten aelteren Tag mit Eintraegen (uebernommene Daten liegen oft Monate zurueck).
        val shownFrom = dayStart(today, days - 1)
        val nextOlder = (j.meals.map { it.time } + j.doses.map { it.time }).filter { it < shownFrom }.maxOrNull()
        if (nextOlder != null) {
            TextButton(onClick = {
                val back = Math.round((today - startOfDay(nextOlder)).toDouble() / DAY_MS).toInt()
                days = back + 7
            }) { Text("Ältere Tage anzeigen") }
        } else {
            Text("Keine älteren Einträge.", style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
    noteDialog?.let { note ->
        NoteDialog(
            note, isNew = j.notes.none { it.id == note.id },
            onSave = { vm.saveNote(it); noteDialog = null },
            onDelete = { vm.deleteNote(note.id); noteDialog = null },
            onDismiss = { noteDialog = null }
        )
    }
    activityDialog?.let { event ->
        ActivityDialog(
            event, isNew = j.activities.none { it.id == event.id },
            onSave = { vm.saveActivity(it); activityDialog = null },
            onDelete = { vm.deleteActivity(event.id); activityDialog = null },
            onDismiss = { activityDialog = null }
        )
    }
}

/**
 * Meine Lebensmittel: alles Gespeicherte - Gerichte und Lebensmittel - suchen, filtern (Art, Marke, nur Favoriten),
 * bearbeiten, neu anlegen, loeschen. Favoriten stehen oben; der Stern macht etwas zum Favoriten.
 */
@Composable
private fun FoodsTab(vm: JournalViewModel, j: Journal, onEdit: (Editing) -> Unit) {
    var query by remember { mutableStateOf("") }
    var foodDialog by remember { mutableStateOf<Food?>(null) }
    // 0 = alles, 1 = Lebensmittel, 2 = Gerichte, 3 = zuletzt gegessen
    var kind by rememberSaveable { mutableStateOf(0) }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var tag by remember { mutableStateOf<MealTag?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Meine Lebensmittel", style = MaterialTheme.typography.titleLarge)
        Text(
            "Alles Gespeicherte: Gerichte und Lebensmittel. Der Stern macht einen Eintrag zum Favoriten – Favoriten stehen " +
                "auf dem Start von „Neu“, passend zur Marke. Antippen öffnet zum Bearbeiten.",
            style = small, color = muted
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Suchen") })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Alle", "Lebensmittel", "Gerichte", "Zuletzt gegessen").forEachIndexed { i, label ->
                FilterChip(selected = kind == i, onClick = { kind = i }, label = { Text(label) })
            }
            FilterChip(selected = onlyFavorites, onClick = { onlyFavorites = !onlyFavorites }, label = { Text("★ nur Favoriten") })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MealTag.entries.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t.label) }) }
        }
        val q = query.trim()
        val wanted = tag

        if (kind == 3) {
            SectionTitle("Zuletzt gegessen")
            Text("Der Stern merkt eine Mahlzeit als Gericht – mit der Marke aus ihrer Uhrzeit. Antippen öffnet das Gericht zum Bearbeiten.", style = small, color = muted)
            val recent = remember(j.meals, j.templates) { Favorites.recent(j, limit = 40) }
                .filter { (q.isEmpty() || FoodSearch.matches(it.name, q)) && (!onlyFavorites || it.dish?.favorite == true) && (wanted == null || wanted == it.tag) }
            recent.forEach { r ->
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { vm.starRecent(r) }) { Text(if (r.dish?.favorite == true) "★" else "☆") }
                    Column(Modifier.weight(1f)) {
                        ListRow(
                            r.name,
                            "${dayLabel(r.meal.time)} ${clock(r.meal.time)} · ${r.tag.label}" + (if (r.times > 1) " · ${r.times}×" else "") +
                                (if (r.dish == null) " · noch kein Gericht" else ""),
                            "${num(r.meal.carbs)} g"
                        ) { r.dish?.let { onEdit(Editing.TemplateEdit(it, false)) } ?: vm.starRecent(r) }
                    }
                }
                HorizontalDivider()
            }
            if (recent.isEmpty()) Text("Nichts gefunden.", style = MaterialTheme.typography.bodyMedium, color = muted)
        }

        if (kind == 0 || kind == 2) {
            SectionTitle("Gerichte")
            val dishes = j.templates
                .filter { (q.isEmpty() || FoodSearch.matches(it.name, q)) && (!onlyFavorites || it.favorite) && (wanted == null || wanted in it.tags) }
                .sortedWith(compareByDescending<MealTemplate> { it.favorite }.thenBy { it.name.lowercase() })
            dishes.forEach { t ->
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { vm.saveTemplate(t.copy(favorite = !t.favorite)) }) { Text(if (t.favorite) "★" else "☆") }
                    Column(Modifier.weight(1f)) {
                        ListRow(
                            t.name,
                            (tagText(t.tags).ifEmpty { "ohne Marke" }) + " · ${t.items.size} Positionen · ${t.uses}× benutzt",
                            "${num(t.carbs)} g"
                        ) { onEdit(Editing.TemplateEdit(t, false)) }
                    }
                }
                HorizontalDivider()
            }
            if (dishes.isEmpty()) Text(if (j.templates.isEmpty()) "Noch keine. Gerichte entstehen über „Als Gericht speichern“ oder den Stern bei „Zuletzt gegessen“." else "Kein Gericht passt zum Filter.", style = MaterialTheme.typography.bodyMedium, color = muted)
            TextButton(onClick = { onEdit(Editing.TemplateEdit(MealTemplate(vm.newId(), "", emptyList()), true)) }) { Text("+ Neues Gericht") }
        }

        if (kind == 0 || kind == 1) {
            SectionTitle("Lebensmittel")
            // Neues von aussen: der Treffer wird gespeichert und zum Nachbessern (Portion, Name, Marken) geoeffnet.
            FoodLookupBar(vm, query) { foodDialog = it }
            val foods = j.foods
                .filter { (q.isEmpty() || FoodSearch.matches(it.name, q)) && (!onlyFavorites || it.favorite) && (wanted == null || wanted in it.tags) }
                .sortedWith(compareByDescending<Food> { it.favorite }.thenBy { it.name.lowercase() })
            foods.forEach { food ->
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { vm.saveFood(food.copy(favorite = !food.favorite)) }) { Text(if (food.favorite) "★" else "☆") }
                    Column(Modifier.weight(1f)) {
                        ListRow(
                            food.name,
                            (tagText(food.tags).let { if (it.isEmpty()) "" else "$it · " }) +
                                (if (food.portionGrams > 0.0) "${food.portionName.ifBlank { "Portion" }} ${num(food.portionGrams)} g · " else "") + "${food.uses}× benutzt",
                            "${num(food.carbsPer100g)} /100 g"
                        ) { foodDialog = food }
                    }
                }
                HorizontalDivider()
            }
            if (foods.isEmpty()) Text(if (j.foods.isEmpty()) "Noch keine." else "Kein Lebensmittel passt zum Filter.", style = MaterialTheme.typography.bodyMedium, color = muted)
            TextButton(onClick = { foodDialog = Food(vm.newId(), "", 0.0) }) { Text("+ Neues Lebensmittel") }
        }
        Spacer(Modifier.height(24.dp))
    }
    foodDialog?.let { food ->
        FoodDialog(food, isNew = j.foods.none { it.id == food.id }, onSave = { vm.saveFood(it); foodDialog = null },
            onDelete = { vm.deleteFood(food.id); foodDialog = null }, onDismiss = { foodDialog = null })
    }
}

@Composable
private fun FoodDialog(food: Food, isNew: Boolean, onSave: (Food) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(food.name) }
    var c100 by remember { mutableStateOf<Double?>(if (isNew) null else food.carbsPer100g) }
    var portionName by remember { mutableStateOf(food.portionName) }
    var portionGrams by remember { mutableStateOf<Double?>(food.portionGrams.takeIf { it > 0.0 }) }
    var tags by remember { mutableStateOf(food.tags) }
    var favorite by remember { mutableStateOf(food.favorite) }
    val c = c100
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Neues Lebensmittel" else "Lebensmittel bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
                Spacer(Modifier.height(8.dp))
                NumberField("KH je 100 g", c100, { c100 = it }, Modifier.fillMaxWidth(), "g")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = portionName, onValueChange = { portionName = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Übliche Portion heißt (z. B. Scheibe)") })
                Spacer(Modifier.height(8.dp))
                NumberField("Übliche Portion wiegt", portionGrams, { portionGrams = it }, Modifier.fillMaxWidth(), "g")
                Spacer(Modifier.height(8.dp))
                Text("Passt zu (mehrere möglich)", style = MaterialTheme.typography.bodySmall)
                TagChips(tags) { tags = tags.toggled(it) }
                FilterChip(selected = favorite, onClick = { favorite = !favorite }, label = { Text(if (favorite) "★ Favorit – steht auf dem Start" else "☆ Kein Favorit") })
                if (!isNew) {
                    Text("Ändern wirkt auf künftige Einträge; alte Mahlzeiten behalten ihre Werte.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onDelete) { Text("Lebensmittel löschen") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && c != null && c >= 0.0, onClick = {
                if (c != null) onSave(food.copy(
                    name = name.trim(), carbsPer100g = c, portionName = portionName.trim(), portionGrams = portionGrams ?: 0.0,
                    tags = tags, favorite = favorite
                ))
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

private fun hhmm(min: Int): String = "%02d:%02d".format(min / 60, min % 60)

private fun parseHhmm(text: String): Int? {
    val p = text.trim().split(':', '.', ',')
    val h = p.getOrNull(0)?.toIntOrNull() ?: return null
    val m = if (p.size > 1) p[1].toIntOrNull() ?: return null else 0
    return if (h in 0..23 && m in 0..59) h * 60 + m else null
}

/** Einstellungen des Tagebuchs: eigene Faktoren, Zielwerte, Tageszeiten, Insuline. */
@Composable
private fun TherapyTab(vm: JournalViewModel, j: Journal) {
    val t = j.therapy
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    fun <T> List<T?>.with(i: Int, v: T?): List<T?> = (0..2).map { if (it == i) v else getOrNull(it) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Alle Werte hier stammen aus deiner eigenen Therapie. Die App rechnet nur damit, sie schlägt keine " +
                "Faktoren vor.",
            style = small, color = muted
        )
        SectionTitle("Rechnung")
        if (vm.suggester == null) {
            Text(
                "Das Dosis-Modul ist in diesem Stand der App nicht enthalten – es wird nichts berechnet. " +
                    "Eintragen und Auswerten funktionieren unabhängig davon.",
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            SwitchRow(
                title = "Rechnung beim Eintragen zeigen",
                description = "Zeigt, was die eigenen Faktoren für die eingetragenen Kohlenhydrate ergeben – ungerundet, mit " +
                    "Rechenweg. Vorbelegt wird nichts; übernommen wird nur, was du antippst oder eintippst.",
                checked = t.suggestionEnabled,
                onChange = { on -> vm.updateTherapy { it.copy(suggestionEnabled = on) } }
            )
            SwitchRow(
                title = "Korrektur mitrechnen",
                description = "Nur für Einträge, die jetzt gelten, und nur mit frischem, unauffälligem Messwert. Noch aktives " +
                    "Insulin aus eingetragenen Gaben wird von einer positiven Korrektur abgezogen.",
                checked = t.correctionEnabled,
                onChange = { on -> vm.updateTherapy { it.copy(correctionEnabled = on) } }
            )
        }

        SectionTitle("Faktoren je Tageszeit")
        DayPart.values().forEach { part ->
            val i = part.ordinal
            Text(part.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            NumberField("Mahlzeiten-Faktor", t.carbFactor.getOrNull(i), { v -> vm.updateTherapy { it.copy(carbFactor = it.carbFactor.with(i, v)) } }, Modifier.fillMaxWidth(), "IE je 10 g KH")
            NumberField("Korrekturfaktor", t.correctionFactor.getOrNull(i), { v -> vm.updateTherapy { it.copy(correctionFactor = it.correctionFactor.with(i, v)) } }, Modifier.fillMaxWidth(), "mg/dL je IE")
            NumberField("Zielwert", t.targetMgDl.getOrNull(i)?.toDouble(), { v -> vm.updateTherapy { it.copy(targetMgDl = it.targetMgDl.with(i, v?.toInt())) } }, Modifier.fillMaxWidth(), "mg/dL")
            Spacer(Modifier.height(8.dp))
        }

        SectionTitle("Tageszeiten")
        Text("Morgens beginnt um … / mittags um … / abends um … (abends reicht bis zum Morgen).", style = small, color = muted)
        var morning by remember { mutableStateOf(hhmm(t.morningStartMin)) }
        var noon by remember { mutableStateOf(hhmm(t.noonStartMin)) }
        var evening by remember { mutableStateOf(hhmm(t.eveningStartMin)) }
        val m0 = parseHhmm(morning)
        val m1 = parseHhmm(noon)
        val m2 = parseHhmm(evening)
        val ordered = m0 != null && m1 != null && m2 != null && m0 < m1 && m1 < m2
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = morning, onValueChange = { morning = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("morgens") })
            OutlinedTextField(value = noon, onValueChange = { noon = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("mittags") })
            OutlinedTextField(value = evening, onValueChange = { evening = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("abends") })
        }
        if (!ordered) {
            Text("Bitte als Uhrzeit (z. B. 05:00) und in aufsteigender Reihenfolge.", style = small, color = MaterialTheme.colorScheme.error)
        } else if (m0 != t.morningStartMin || m1 != t.noonStartMin || m2 != t.eveningStartMin) {
            TextButton(onClick = {
                vm.updateTherapy { it.copy(morningStartMin = m0 ?: it.morningStartMin, noonStartMin = m1 ?: it.noonStartMin, eveningStartMin = m2 ?: it.eveningStartMin) }
            }) { Text("Tageszeiten übernehmen") }
        }

        SectionTitle("Bolusinsulin")
        var bolusName by remember { mutableStateOf(t.bolusName) }
        OutlinedTextField(value = bolusName, onValueChange = { bolusName = it; vm.updateTherapy { s -> s.copy(bolusName = it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
        NumberField("Wirkgipfel", t.bolusPeakMin.toDouble(), { v -> if (v != null && v >= 20) vm.updateTherapy { it.copy(bolusPeakMin = v.toInt()) } }, Modifier.fillMaxWidth(), "Minuten")
        NumberField("Wirkdauer", t.bolusDurationMin.toDouble(), { v -> if (v != null && v >= 120) vm.updateTherapy { it.copy(bolusDurationMin = v.toInt()) } }, Modifier.fillMaxWidth(), "Minuten")
        Text("Bestimmt, wie lange eine Gabe als „noch aktiv“ zählt. Vorgabe für Fiasp: Gipfel 55, Dauer 360.", style = small, color = muted)
        Spacer(Modifier.height(8.dp))
        Text("Schritt des Pens (für die Nachbarwerte neben dem Ergebnis):", style = small)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.5, 1.0).forEach { step ->
                FilterChip(selected = t.penStep == step, onClick = { vm.updateTherapy { it.copy(penStep = step) } }, label = { Text("${num(step)} IE") })
            }
        }
        NumberField("Hinweis ab einer Gabe von", t.maxDose, { v -> vm.updateTherapy { it.copy(maxDose = v) } }, Modifier.fillMaxWidth(), "IE, leer = aus")

        SectionTitle("Basalinsulin")
        var basalName by remember { mutableStateOf(t.basalName) }
        OutlinedTextField(value = basalName, onValueChange = { basalName = it; vm.updateTherapy { s -> s.copy(basalName = it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
        NumberField("Übliche Dosis morgens", t.basalMorning, { v -> vm.updateTherapy { it.copy(basalMorning = v) } }, Modifier.fillMaxWidth(), "IE, leer = keine")
        NumberField("Übliche Dosis abends", t.basalEvening, { v -> vm.updateTherapy { it.copy(basalEvening = v) } }, Modifier.fillMaxWidth(), "IE, leer = keine")
        Text("Die üblichen Dosen erscheinen beim Eintragen als Schnellwahl.", style = small, color = muted)

        DataSection(vm, j)
        Spacer(Modifier.height(24.dp))
    }
}

private const val DAY_MS = 24L * 60 * 60 * 1000
