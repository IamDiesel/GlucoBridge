package de.glucobridge.app.ui.journal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import kotlinx.coroutines.launch

/** Was gerade bearbeitet wird. Der Editor ersetzt die Tagebuch-Ansicht, bis gespeichert oder abgebrochen ist. */
internal sealed interface Editing {
    /** [dose] = zugehoeriger Bolus (falls vorhanden); [isNew] = noch nicht gespeichert. */
    data class MealEdit(val meal: Meal, val dose: InsulinDose?, val isNew: Boolean) : Editing
    data class DoseEdit(val dose: InsulinDose, val isNew: Boolean) : Editing
    data class TemplateEdit(val template: MealTemplate, val isNew: Boolean) : Editing
}

/** Eine Position der Liste: Haekchen (zaehlt mit), Name, Menge und Wert; geschaetzte Werte rot. Antippen = aendern. */
@Composable
private fun ItemRow(item: MealItem, checked: Boolean, onCheck: () -> Unit, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val red = MaterialTheme.colorScheme.error
    val detail = when {
        item.isPlainCarbs -> ""
        item.isNamedCarbs -> "nur Kohlenhydrate bekannt"
        item.isEstimated -> "${num(item.grams)} g · geschätzt ${num(item.carbsPer100g)} je 100 g – bitte prüfen"
        else -> "${num(item.grams)} g · ${num(item.carbsPer100g)} g KH je 100 g"
    }
    Row(Modifier.fillMaxWidth().alpha(if (checked) 1f else 0.5f), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = { onCheck() })
        Row(Modifier.weight(1f).clickable(enabled = checked, onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (item.isPlainCarbs) "Kohlenhydrate (ohne Lebensmittel)" else item.name, style = MaterialTheme.typography.bodyLarge)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = if (item.isEstimated) red else muted)
            }
            Text(
                "${num(item.carbs)} g KH", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold,
                color = if (item.isEstimated) red else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

/** Symbol einer Kachel, als Strichzeichnung in der Schriftfarbe: 0 Kamera, 1 Schale, 2 Strichcode, sonst Lupe. */
@Composable
private fun EntryIcon(kind: Int) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(28.dp)) {
        val w = size.width
        val h = size.height
        val line = w * 0.08f
        val stroke = Stroke(width = line)
        when (kind) {
            0 -> {
                drawRoundRect(color, topLeft = Offset(w * 0.08f, h * 0.28f), size = Size(w * 0.84f, h * 0.56f), cornerRadius = CornerRadius(w * 0.1f, w * 0.1f), style = stroke)
                drawCircle(color, radius = w * 0.15f, center = Offset(w * 0.5f, h * 0.56f), style = stroke)
                drawLine(color, Offset(w * 0.36f, h * 0.28f), Offset(w * 0.44f, h * 0.16f), strokeWidth = line)
                drawLine(color, Offset(w * 0.44f, h * 0.16f), Offset(w * 0.6f, h * 0.16f), strokeWidth = line)
                drawLine(color, Offset(w * 0.6f, h * 0.16f), Offset(w * 0.68f, h * 0.28f), strokeWidth = line)
            }
            1 -> {
                drawArc(color, startAngle = 0f, sweepAngle = 180f, useCenter = false, topLeft = Offset(w * 0.12f, h * 0.1f), size = Size(w * 0.76f, h * 0.76f), style = stroke)
                drawLine(color, Offset(w * 0.06f, h * 0.48f), Offset(w * 0.94f, h * 0.48f), strokeWidth = line)
                drawLine(color, Offset(w * 0.36f, h * 0.92f), Offset(w * 0.64f, h * 0.92f), strokeWidth = line)
            }
            2 -> listOf(0.14f to 0.08f, 0.3f to 0.04f, 0.42f to 0.08f, 0.58f to 0.04f, 0.7f to 0.1f, 0.86f to 0.04f).forEach { (x, t) ->
                drawLine(color, Offset(w * x, h * 0.2f), Offset(w * x, h * 0.8f), strokeWidth = w * t)
            }
            else -> {
                drawCircle(color, radius = w * 0.26f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(color, Offset(w * 0.64f, h * 0.64f), Offset(w * 0.88f, h * 0.88f), strokeWidth = line)
            }
        }
    }
}

/** Grosse Kachel fuer einen Einstieg auf dem leeren Start; [primary] = hervorgehoben (Foto). */
@Composable
private fun EntryTile(icon: Int, title: String, hint: String, primary: Boolean, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier.height(112.dp), shape = RoundedCornerShape(16.dp),
        color = if (primary) c.primary else c.surfaceVariant, contentColor = if (primary) c.onPrimary else c.onSurface
    ) {
        Column(Modifier.padding(12.dp)) {
            EntryIcon(icon)
            Spacer(Modifier.height(4.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Favoriten durchsuchen und etwas davon in die Liste legen: Gerichte und Lebensmittel mit Stern, nach Namen und
 * Marke gefiltert; ohne Suchtext darunter die zuletzt gegessenen Mahlzeiten.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoritePicker(journal: Journal, onPick: (List<MealItem>) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf<MealTag?>(null) }
    // 0 = alles, 1 = Lebensmittel, 2 = Gerichte
    var kind by remember { mutableStateOf(0) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    // Ein eigenes Blatt ueber die ganze Hoehe - die Mahlzeit bleibt dahinter erhalten.
    ModalBottomSheet(onDismissRequest = onDismiss) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Favoriten", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Schließen") }
                }
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("In Favoriten suchen") })
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Alle", "Lebensmittel", "Gerichte").forEachIndexed { i, label ->
                        FilterChip(selected = kind == i, onClick = { kind = i }, label = { Text(label) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MealTag.entries.forEach { t ->
                        FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t.label) })
                    }
                }
                Text("Antippen legt den Eintrag in die Mahlzeit. Bearbeiten: Reiter „Lebensmittel“.", style = small, color = muted)
                val hits = Favorites.search(journal, query.trim(), tag).filter { kind == 0 || (kind == 1) == (it.food != null) }
                hits.forEach { f ->
                    ListRow(f.name, (if (f.dish != null) "Gericht" else "Lebensmittel") + tagText(f.tags).let { if (it.isEmpty()) "" else " · $it" }, "${num(f.carbs)} g KH") { onPick(f.items) }
                    HorizontalDivider()
                }
                if (hits.isEmpty()) Text("Kein Favorit passt. Favoriten entstehen über den Stern unter „Lebensmittel“ oder „Als Gericht speichern“.", style = small, color = muted)
                if (query.isBlank() && tag == null && kind != 1) {
                    val recent = Favorites.recent(journal)
                    if (recent.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Zuletzt gegessen", style = MaterialTheme.typography.titleSmall)
                        recent.forEach { r ->
                            ListRow(r.name, "${dayLabel(r.meal.time)} ${clock(r.meal.time)}", "${num(r.meal.carbs)} g KH") { onPick(r.meal.items) }
                            HorizontalDivider()
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
    }
}

/**
 * Der wischbare Bereich auf dem leeren Start: Seite 1 die Favoriten zur Tageszeit (Marke umschaltbar), Seite 2 die
 * zuletzt gegessenen Mahlzeiten mit Stern. Ein Tippen legt den Eintrag in die Liste ([add]).
 */
@Composable
private fun StartFavorites(vm: JournalViewModel, journal: Journal, time: Long, add: (List<MealItem>) -> Unit, onBrowse: () -> Unit) {
    var page by remember { mutableStateOf(0) }
    var tag by remember { mutableStateOf(Favorites.tagAt(time, journal.therapy)) }
    var drag by remember { mutableStateOf(0f) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Column(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = { if (drag < -60f) page = 1 else if (drag > 60f) page = 0 },
                onHorizontalDrag = { _, amount -> drag += amount }
            )
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { page = 0 }) {
                Text("Favoriten", fontWeight = if (page == 0) FontWeight.Bold else FontWeight.Normal, color = if (page == 0) MaterialTheme.colorScheme.onSurface else muted)
            }
            TextButton(onClick = { page = 1 }) {
                Text("Zuletzt gegessen", fontWeight = if (page == 1) FontWeight.Bold else FontWeight.Normal, color = if (page == 1) MaterialTheme.colorScheme.onSurface else muted)
            }
            Spacer(Modifier.weight(1f))
            Text(if (page == 0) "wischen ›" else "‹ wischen", style = small, color = muted)
        }
        if (page == 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MealTag.entries.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = t }, label = { Text(t.label) }) }
            }
            val favs = remember(journal.foods, journal.templates, journal.meals, tag) { Favorites.forTag(journal, tag) }
            favs.forEach { f ->
                val detail = f.dish?.let { "Gericht" } ?: "Lebensmittel · ${num(f.items.firstOrNull()?.grams ?: 0.0)} g"
                ListRow(f.name, detail, "${num(f.carbs)} g KH") { add(f.items) }
                HorizontalDivider()
            }
            if (favs.isEmpty()) {
                Text(
                    "Noch kein Favorit für „${tag.label}“. Favoriten entstehen über den Stern (bei „Zuletzt gegessen“ oder " +
                        "unter „Lebensmittel“) oder über „Als Gericht speichern“.",
                    style = small, color = muted
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth()) { Text("Alle Favoriten durchsuchen") }
        } else {
            val recent = remember(journal.meals, journal.templates) { Favorites.recent(journal) }
            recent.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        ListRow(
                            r.name,
                            "${dayLabel(r.meal.time)} ${clock(r.meal.time)} · ${r.tag.label}" + if (r.times > 1) " · ${r.times}×" else "",
                            "${num(r.meal.carbs)} g KH"
                        ) { add(r.meal.items) }
                    }
                    // Stern: als Gericht merken - die Marke kommt aus der Uhrzeit.
                    TextButton(onClick = { vm.starRecent(r) }) { Text(if (r.dish?.favorite == true) "★" else "☆") }
                }
                HorizontalDivider()
            }
            if (recent.isEmpty()) Text("Noch keine Mahlzeit im Tagebuch.", style = small, color = muted)
        }
    }
}

/**
 * Positionen bearbeiten - gemeinsam fuer Mahlzeit und gespeichertes Gericht. Eine Liste, dazu die Einstiege:
 * Foto (nur mit [photoKey]), Gericht/Favoriten, Strichcode, Suchen, nur KH. Alle fuegen Zeilen in dieselbe Liste ein.
 * Abgewaehlte Zeilen bleiben sichtbar, zaehlen nicht und werden nicht gespeichert.
 * [startTime] gesetzt = Mahlzeit: solange die Liste leer ist, stehen die Einstiege als grosse Kacheln da und
 * darunter die Favoriten zur Uhrzeit; zu einer Liste, die einem gespeicherten Gericht aehnelt, kommt ein Hinweis.
 */
@Composable
private fun ItemsEditor(
    vm: JournalViewModel, journal: Journal, items: List<MealItem>, photoKey: String? = null, startTime: Long? = null,
    dishName: String = "", onDish: (String) -> Unit = {},
    onChange: (List<MealItem>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var parked by remember { mutableStateOf<List<MealItem>>(emptyList()) }
    var notSimilar by remember { mutableStateOf("") }
    // Index der Position im Dialog; -1 = neue Position (dann steht sie in [draft]).
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf<MealItem?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Die Erkennung laeuft eine Weile: beim Eintragen zaehlt der Stand der Liste von dann, nicht der vom Antippen.
    val latestItems by rememberUpdatedState(items)
    val latestOnChange by rememberUpdatedState(onChange)
    val empty = items.isEmpty() && parked.isEmpty()
    val big = empty && startTime != null

    fun foodOf(item: MealItem): Food? = journal.foods.firstOrNull { it.id == item.foodId }
    // Neue Zeilen anhaengen - was dem Namen nach schon in der Liste steht, kommt nicht doppelt hinein.
    fun add(more: List<MealItem>) {
        val now = latestItems
        val names = now.map { FoodSearch.fold(it.name) }.toHashSet()
        latestOnChange(now + more.filter { it.isPlainCarbs || names.add(FoodSearch.fold(it.name)) })
    }
    fun pick(food: Food) {
        draft = MealItem(food.name, if (food.portionGrams > 0.0) food.portionGrams else 100.0, food.carbsPer100g, food.id)
        editIndex = -1
    }
    fun scan() {
        message = null
        scanFood(context, scope, vm, onFood = { pick(it) }, onMessage = { message = it })
    }

    items.forEachIndexed { i, item ->
        ItemRow(
            item, checked = true,
            onCheck = { parked = parked + item; onChange(items.filterIndexed { k, _ -> k != i }) },
            onClick = { draft = item; editIndex = i }
        )
        HorizontalDivider()
    }
    parked.forEachIndexed { i, item ->
        ItemRow(item, checked = false, onCheck = { parked = parked.filterIndexed { k, _ -> k != i }; onChange(items + item) }, onClick = {})
        HorizontalDivider()
    }
    if (empty && !big) Text("Noch nichts eingetragen – unten hinzufügen.", style = MaterialTheme.typography.bodyMedium, color = muted)

    // Aehnelt die Liste einem gespeicherten Gericht? Dann anbieten: ganz ersetzen oder nur das Fehlende ergaenzen.
    if (startTime != null && items.isNotEmpty()) {
        val similar = remember(items, journal.templates, dishName) { Favorites.similar(items, journal.templates, dishName) }
        similar?.takeIf { it.dish.id != notSimilar }?.let { s ->
            Spacer(Modifier.height(8.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Ähnlich wie dein Gericht „${s.dish.name}“ (${s.common} von ${s.of} gleich, ${num(s.dish.carbs)} g KH)", style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { notSimilar = s.dish.id; onChange(s.dish.items) }) { Text("Ersetzen") }
                        if (s.missing.isNotEmpty()) OutlinedButton(onClick = { notSimilar = s.dish.id; add(s.missing) }) { Text("Fehlendes ergänzen") }
                        TextButton(onClick = { notSimilar = s.dish.id }) { Text("Nein") }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    // Die Einstiege: auf dem leeren Start als Kacheln, sonst als eine Knopfzeile. [takePhoto] null = ohne Foto.
    val entryArea: @Composable (String, Boolean, (() -> Unit)?) -> Unit = { photoLabel, busy, takePhoto ->
        if (big) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (takePhoto != null) EntryTile(0, "Foto", "ganzer Teller oder eine Zutat", true, Modifier.weight(1f), enabled = !busy, onClick = takePhoto)
                EntryTile(1, "Gericht", "Favoriten und schon Gegessenes", false, Modifier.weight(1f)) { picking = true }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                EntryTile(2, "Strichcode", "verpacktes Produkt", false, Modifier.weight(1f)) { scan() }
                EntryTile(3, if (searching) "Suche schließen" else "Suchen", "eigene, BLS, online", false, Modifier.weight(1f)) { searching = !searching; message = null }
            }
            TextButton(onClick = { draft = MealItem.plainCarbs(0.0); editIndex = -1 }) { Text("Nur Kohlenhydrate eintragen") }
        } else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (takePhoto != null) OutlinedButton(enabled = !busy, onClick = takePhoto) { Text("+ $photoLabel") }
                OutlinedButton(onClick = { scan() }) { Text("+ Strichcode") }
                OutlinedButton(onClick = { searching = !searching; message = null }) { Text(if (searching) "Suche schließen" else "+ Suche") }
                OutlinedButton(onClick = { picking = true }) { Text("+ Gericht") }
                TextButton(onClick = { draft = MealItem.plainCarbs(0.0); editIndex = -1 }) { Text("Nur KH") }
            }
        }
    }
    if (photoKey != null) {
        // Erkanntes landet direkt als Zeile in der Liste - jede mit ihrem besten Treffer, Schaetzungen rot.
        PhotoBar(vm, photoKey, onFound = { found ->
            if (found.dish.isNotEmpty()) onDish(found.dish)
            scope.launch { add(vm.itemsFor(found.foods)) }
        }) { label, busy, take -> entryArea(label, busy, take) }
    } else {
        entryArea("", false, null)
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

    if (searching) {
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text("Lebensmittel suchen oder neu eingeben") }
        )
        val q = query.trim()
        // Ohne Suchtext: Favoriten und haeufig Benutztes. Mit Suchtext: Treffer im Namen.
        val matches = journal.foods
            .filter { if (q.isEmpty()) it.favorite || it.uses > 0 else FoodSearch.matches(it.name, q) }
            .sortedWith(compareByDescending<Food> { it.favorite }.thenByDescending { it.uses }.thenBy { it.name })
            .take(if (q.isEmpty()) 5 else 8)
        matches.forEach { food ->
            ListRow(
                (if (food.favorite) "★ " else "") + food.name,
                if (food.portionGrams > 0.0) "${food.portionName.ifBlank { "Portion" }} ${num(food.portionGrams)} g" else "",
                "${num(food.carbsPer100g)} /100 g"
            ) { pick(food) }
        }
        if (q.isNotEmpty() && matches.none { it.name.equals(q, ignoreCase = true) }) {
            TextButton(onClick = { draft = MealItem(q, 0.0, 0.0); editIndex = -1 }) { Text("„$q“ neu anlegen") }
        }
        // Nicht in der eigenen Datenbank: Bundeslebensmittelschluessel, verpackte Produkte online, Google.
        FoodLookupBar(vm, query, showScan = false) { food -> pick(food) }
    }

    if (big && startTime != null && !searching) {
        Spacer(Modifier.height(8.dp))
        StartFavorites(vm, journal, startTime, add = { add(it) }, onBrowse = { picking = true })
    }

    if (picking) FavoritePicker(journal, onPick = { add(it); picking = false }, onDismiss = { picking = false })

    val index = editIndex
    val current = draft
    if (index != null && current != null) {
        val food = foodOf(current)
        ItemDialog(
            initial = current, portionName = food?.portionName ?: "", portionGrams = food?.portionGrams ?: 0.0, vm = vm,
            onDelete = if (index >= 0) ({ onChange(items.filterIndexed { k, _ -> k != index }); editIndex = null; draft = null }) else null,
            onSave = { saved ->
                onChange(if (index >= 0) items.mapIndexed { k, old -> if (k == index) saved else old } else items + saved)
                editIndex = null; draft = null; query = ""; searching = false
            },
            onDismiss = { editIndex = null; draft = null }
        )
    }
}

/**
 * Mahlzeit eintragen oder bearbeiten. Leer ist dies der Start: Einstiege als Kacheln, Favoriten zur Uhrzeit,
 * zuletzt Gegessenes. Mit Positionen: die Liste, Portion und Gesamtgewicht. Unten fest: Summe (mit dem
 * geschaetzten Anteil), Bolus, Speichern. [embedded] = steht als Reiter da (kein "Zurueck", nach dem Speichern leer).
 */
@Composable
internal fun MealEditor(
    vm: JournalViewModel, journal: Journal, edit: Editing.MealEdit, embedded: Boolean = false, onSaved: () -> Unit = {}, onDone: () -> Unit
) {
    BackHandler(enabled = !embedded, onBack = onDone)
    var pickedTime by remember { mutableStateOf(edit.meal.time) }
    // Neue Mahlzeit: "jetzt", bis der Nutzer eine Zeit waehlt - der Start kann lange offen stehen.
    var timeIsNow by remember { mutableStateOf(edit.isNew) }
    var showTime by remember { mutableStateOf(false) }
    val time = if (timeIsNow) System.currentTimeMillis() else pickedTime
    var items by remember { mutableStateOf(edit.meal.items) }
    var scale by remember { mutableStateOf(1f) }
    var units by remember { mutableStateOf(edit.dose?.units) }
    var unitsKey by remember { mutableStateOf(0) }
    // Abstand Spritzen -> Essen in Minuten (0 = zum Essen, negativ = erst nach dem Essen gespritzt).
    var lead by remember { mutableStateOf(edit.dose?.let { ((edit.meal.time - it.time) / 60_000L).toInt().coerceIn(-180, 240) } ?: 0) }
    var templateName by remember { mutableStateOf("") }
    // Name des Gerichts, wie ihn die Foto-Erkennung nennt ("" = keiner).
    var dishName by remember { mutableStateOf("") }
    var nameDialog by remember { mutableStateOf(false) }
    var weightDialog by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf(edit.meal.note) }
    var showNote by remember { mutableStateOf(edit.meal.note.isNotBlank()) }
    val scaled = if (scale == 1f) items else items.map { it.copy(grams = it.grams * scale) }
    val carbs = scaled.sumOf { it.carbs }
    val estimated = scaled.filter { it.isEstimated }.sumOf { it.carbs }
    val doseId = remember { edit.dose?.id ?: vm.newId() }
    val suggestion = if (carbs > 0.0) vm.suggestion(carbs, time, doseId) else null
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    fun save() {
        val at = if (timeIsNow) System.currentTimeMillis() else pickedTime
        val same = scaled == edit.meal.items
        val meal = edit.meal.copy(
            time = at, items = scaled, note = note.trim(), name = edit.meal.name.ifBlank { dishName },
            photo = if (vm.photos.exists(edit.meal.id)) edit.meal.id + ".jpg" else "",
            fat = if (same) edit.meal.fat else null, protein = if (same) edit.meal.protein else null,
            kcal = if (same) edit.meal.kcal else null
        )
        val u = units
        val dose = if (u != null && u > 0.0) InsulinDose(
            doseId, at - lead * 60_000L, u, InsulinKind.BOLUS, meal.id, suggestion?.total, edit.dose?.note ?: ""
        ) else null
        vm.saveMeal(meal, dose, edit.dose?.id, templateName)
        onSaved()
        onDone()
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (edit.isNew) (edit.meal.name.ifBlank { "Neue Mahlzeit" }) else "Mahlzeit bearbeiten",
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { showTime = !showTime }) { Text(if (timeIsNow) "Jetzt, ${clock(time)}" else "${dayLabel(time)}, ${clock(time)}") }
            }
            if (showTime) TimeRow(time) { pickedTime = it; timeIsNow = false }
            Spacer(Modifier.height(8.dp))
            ItemsEditor(vm, journal, items, edit.meal.id, startTime = time, dishName = dishName, onDish = { dishName = it }) { items = it }

            if (items.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Portion", style = MaterialTheme.typography.bodySmall, color = muted)
                    listOf(0.5f to "½", 0.75f to "¾", 1f to "1", 1.5f to "1½", 2f to "2").forEach { (f, label) ->
                        FilterChip(selected = scale == f, onClick = { scale = f }, label = { Text(label) })
                    }
                    val weight = Favorites.totalWeight(scaled)
                    if (weight > 0.0) OutlinedButton(onClick = { weightDialog = true }) { Text("Gesamt ${num(weight)} g ändern") }
                }
            }

            if (suggestion != null) {
                Spacer(Modifier.height(12.dp))
                SuggestionBlock(suggestion, journal.therapy.penStep) { units = it; unitsKey++ }
            }

            // Vergangene Mahlzeit: was tatsaechlich geschah. Sonst (mit Bolus): wie es nach aehnlichen bisher verlief.
            val past = journal.episodes.firstOrNull { it.mealId == edit.meal.id && it.mealTime == edit.meal.time }
            if (past != null) {
                Spacer(Modifier.height(12.dp))
                OutcomeLine(past)
            } else if ((units ?: 0.0) > 0.0) {
                val reaction = remember(journal.episodes, journal.doses, time / 600_000L) {
                    MealAnalysis.expected(journal, time, edit.meal.templateId, edit.meal.name, edit.meal.id)
                }
                if (reaction != null) ReactionBlock(reaction, vm.glucoseFor(time))
            }

            if (showNote) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = note, onValueChange = { note = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Notiz") })
            }
            // Fett, Eiweiss, Brennwert: nur bei uebernommenen Mahlzeiten bekannt und nur, solange die Positionen unveraendert sind.
            val extras = listOfNotNull(
                edit.meal.fat?.let { "Fett ${num(it)} g" }, edit.meal.protein?.let { "Eiweiß ${num(it)} g" }, edit.meal.kcal?.let { "${num(it)} kcal" }
            )
            if (extras.isNotEmpty() && scaled == edit.meal.items) {
                Text(extras.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
            }
            if (items.isNotEmpty() || !embedded) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!showNote) TextButton(onClick = { showNote = true }) { Text("+ Notiz") }
                    // Abbrechen einer neuen Mahlzeit: ein schon aufgenommenes Foto wird nicht gebraucht.
                    TextButton(onClick = { if (edit.isNew) vm.photos.delete(edit.meal.id); onDone() }) { Text(if (embedded) "Verwerfen" else "Abbrechen") }
                    if (!edit.isNew) TextButton(onClick = { vm.deleteMeal(edit.meal.id, edit.dose?.id); onDone() }) { Text("Mahlzeit löschen") }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Fester Fuss: Summe, Bolus, Speichern - immer sichtbar.
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Summe", style = MaterialTheme.typography.bodySmall, color = muted)
                    Text("${num(carbs)} g KH", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (estimated > 0.0) {
                        Text("davon ${num(estimated)} g geschätzt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                androidx.compose.runtime.key(unitsKey) {
                    NumberField("Bolus IE", units, { units = it }, Modifier.width(116.dp))
                }
                Button(enabled = scaled.isNotEmpty(), onClick = { save() }) { Text("Speichern") }
            }
            if (items.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (edit.meal.templateId.isEmpty() || scale != 1f || items != edit.meal.items) {
                        TextButton(onClick = { nameDialog = true }) { Text(if (templateName.isBlank()) "Als Gericht speichern" else "Gericht: $templateName") }
                    }
                    // Wann gespritzt wurde - erst gefragt, wenn ein Bolus eingetragen ist.
                    if ((units ?: 0.0) > 0.0) {
                        (listOf(0, 10, 15, 20, 30) + lead).distinct().sorted().forEach { m ->
                            FilterChip(selected = lead == m, onClick = { lead = m }, label = {
                                Text(if (m == 0) "zum Essen" else if (m > 0) "$m min davor" else "${-m} min danach")
                            })
                        }
                    }
                }
            }
        }
    }

    if (nameDialog) {
        var name by remember { mutableStateOf(templateName.ifBlank { dishName.ifBlank { Favorites.autoName(items) } }) }
        AlertDialog(
            onDismissRequest = { nameDialog = false },
            title = { Text("Als Gericht speichern") },
            text = {
                Column {
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name des Gerichts") })
                    Text(
                        "Wird beim Speichern der Mahlzeit angelegt, mit der Marke „${Favorites.tagAt(time, journal.therapy).label}“ aus der Uhrzeit. " +
                            "Ändern lässt sich das unter „Lebensmittel“.",
                        style = MaterialTheme.typography.bodySmall, color = muted
                    )
                }
            },
            confirmButton = { TextButton(onClick = { templateName = name.trim(); nameDialog = false }) { Text("Übernehmen") } },
            dismissButton = { TextButton(onClick = { templateName = ""; nameDialog = false }) { Text("Nicht speichern") } }
        )
    }
    if (weightDialog) {
        var total by remember { mutableStateOf<Double?>(Favorites.totalWeight(scaled)) }
        AlertDialog(
            onDismissRequest = { weightDialog = false },
            title = { Text("Gesamtgewicht") },
            text = {
                Column {
                    NumberField("Alles zusammen wiegt", total, { total = it }, Modifier.fillMaxWidth(), "g")
                    Text("Alle Mengen werden im gleichen Verhältnis angepasst – etwa wenn der Teller gewogen wurde.", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            },
            confirmButton = {
                TextButton(enabled = (total ?: 0.0) > 0.0, onClick = {
                    items = Favorites.scaleTo(scaled, total ?: 0.0)
                    scale = 1f
                    weightDialog = false
                }) { Text("Übernehmen") }
            },
            dismissButton = { TextButton(onClick = { weightDialog = false }) { Text("Abbrechen") } }
        )
    }
}

/** Bolus ohne Mahlzeit (Korrektur) oder Basal eintragen bzw. bearbeiten. */
@Composable
internal fun DoseEditor(vm: JournalViewModel, journal: Journal, edit: Editing.DoseEdit, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    val basal = edit.dose.kind == InsulinKind.BASAL
    var time by remember { mutableStateOf(edit.dose.time) }
    var units by remember { mutableStateOf<Double?>(edit.dose.units.takeIf { it > 0.0 }) }
    var unitsKey by remember { mutableStateOf(0) }
    var note by remember { mutableStateOf(edit.dose.note) }
    val t = journal.therapy
    val suggestion = if (!basal && edit.dose.mealId.isEmpty()) vm.suggestion(null, time, edit.dose.id) else null

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            (if (basal) "Basal (${t.basalName})" else "Bolus (${t.bolusName})") + if (edit.isNew) "" else " bearbeiten",
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(Modifier.height(8.dp))
        TimeRow(time) { time = it }
        Spacer(Modifier.height(12.dp))
        if (basal) {
            // Uebliche Dosen als Schnellwahl.
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                t.basalMorning?.let { d -> FilterChip(selected = units == d, onClick = { units = d; unitsKey++ }, label = { Text("morgens ${num(d)} IE") }) }
                t.basalEvening?.let { d -> FilterChip(selected = units == d, onClick = { units = d; unitsKey++ }, label = { Text("abends ${num(d)} IE") }) }
            }
        } else if (suggestion != null && suggestion.lines.isNotEmpty()) {
            SuggestionBlock(suggestion, t.penStep) { units = it; unitsKey++ }
            Spacer(Modifier.height(8.dp))
        }
        androidx.compose.runtime.key(unitsKey) {
            NumberField("Gespritzt", units, { units = it }, Modifier.fillMaxWidth(), "IE")
        }
        if (!basal) {
            val active = t.bolusCurve().active(journal.doses.filter { it.id != edit.dose.id }, time)
            if (active > 0.05) Text("Noch aktiv aus früheren Gaben: ${num(active)} IE", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = note, onValueChange = { note = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Notiz") })
        Spacer(Modifier.height(16.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val u = units
            Button(enabled = u != null && u > 0.0, onClick = {
                if (u != null) vm.saveDose(edit.dose.copy(time = time, units = u, note = note, calculated = suggestion?.total ?: edit.dose.calculated))
                onDone()
            }) { Text("Speichern") }
            OutlinedButton(onClick = onDone) { Text("Abbrechen") }
            if (!edit.isNew) TextButton(onClick = { vm.deleteDose(edit.dose.id); onDone() }) { Text("Löschen") }
        }
    }
}

/** Gespeicherte Mahlzeit (Vorlage) anlegen oder bearbeiten: Name und Positionen mit Standardmengen. */
@Composable
internal fun TemplateEditor(vm: JournalViewModel, journal: Journal, edit: Editing.TemplateEdit, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    var name by remember { mutableStateOf(edit.template.name) }
    var items by remember { mutableStateOf(edit.template.items) }
    var tags by remember { mutableStateOf(edit.template.tags) }
    var favorite by remember { mutableStateOf(edit.template.favorite) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(if (edit.isNew) "Neues Gericht" else "Gericht bearbeiten", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
        SectionTitle("Passt zu (mehrere möglich)")
        TagChips(tags) { tags = tags.toggled(it) }
        FilterChip(selected = favorite, onClick = { favorite = !favorite }, label = { Text(if (favorite) "★ Favorit – steht auf dem Start" else "☆ Kein Favorit – steht nicht auf dem Start") })
        SectionTitle("Positionen (Standardmengen)")
        ItemsEditor(vm, journal, items) { items = it }
        Spacer(Modifier.height(8.dp))
        Text("Summe: ${num(items.sumOf { it.carbs })} g KH", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = name.isNotBlank() && items.isNotEmpty(), onClick = {
                vm.saveTemplate(edit.template.copy(name = name.trim(), items = items, tags = tags, favorite = favorite))
                onDone()
            }) { Text("Speichern") }
            OutlinedButton(onClick = onDone) { Text("Abbrechen") }
            if (!edit.isNew) TextButton(onClick = { vm.deleteTemplate(edit.template.id); onDone() }) { Text("Löschen") }
        }
    }
}
