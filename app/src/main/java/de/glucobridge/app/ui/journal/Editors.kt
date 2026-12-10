package de.glucobridge.app.ui.journal

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.domain.BolusSplitSpec
import de.glucobridge.domain.CatalogEntryKind
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PotCalculator
import de.glucobridge.domain.SplitPartSpec
import de.glucobridge.domain.label
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Was gerade bearbeitet wird. Eine Mahlzeit wird im Reiter "Neu" bearbeitet (dieselbe Seite wie beim Eintragen),
 * Bolus und Basal in einem Blatt, ein Gericht in einer eigenen Ansicht.
 */
internal sealed interface Editing {
    /** [dose] = zugehoeriger Bolus (falls vorhanden); [isNew] = noch nicht gespeichert. */
    data class MealEdit(val meal: Meal, val dose: InsulinDose?, val isNew: Boolean) : Editing
    data class DoseEdit(val dose: InsulinDose, val isNew: Boolean) : Editing
    data class TemplateEdit(val template: MealTemplate, val isNew: Boolean) : Editing
}

/** Ein ausgewaehltes Gericht oder Lebensmittel samt zugehoerigem Namen und Vorlagen-ID. */
internal data class PickedEntry(
    val items: List<MealItem>,
    val name: String = "",
    val templateId: String = "",
    val potTemplate: MealTemplate? = null
)

/** Eine Position der Liste: Haekchen (zaehlt mit), Name, Menge und Wert; geschaetzte Werte rot. Antippen = aendern. */
@Composable
internal fun ItemRow(item: MealItem, checked: Boolean, onCheck: () -> Unit, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val red = MaterialTheme.colorScheme.error
    val detail = when {
        item.isPlainCarbs -> ""
        item.isNamedCarbs -> "nur Kohlenhydrate bekannt"
        item.isEstimated -> "${num(item.grams)} g · geschätzt ${num(item.carbsPer100g)} je 100 g – bitte prüfen"
        item.isPotPortion -> "${num(item.grams)} g · ${num(item.carbsPer100g)} g KH je 100 g (Topf-Portion)"
        else -> "${num(item.grams)} g · ${num(item.carbsPer100g)} g KH je 100 g" + (if (item.cooked) " (gekocht)" else "")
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

/**
 * Symbol als Strichzeichnung in der Schriftfarbe: 0 Kamera, 1 Schale, 2 Strichcode, 3 Lupe, 4 Spritze (Bolus),
 * 5 Uhr (Basal), 6 drei Punkte (mehr), 7 Pfeil nach oben, 8 Pfeil nach unten.
 */
@Composable
internal fun EntryIcon(kind: Int, size: Dp = 28.dp) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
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
            4 -> {
                // Spritze, schraeg: Kolben oben rechts, Zylinder, Nadel unten links.
                drawLine(color, Offset(w * 0.3f, h * 0.7f), Offset(w * 0.7f, h * 0.3f), strokeWidth = w * 0.2f)
                drawLine(color, Offset(w * 0.3f, h * 0.7f), Offset(w * 0.1f, h * 0.9f), strokeWidth = line)
                drawLine(color, Offset(w * 0.7f, h * 0.3f), Offset(w * 0.86f, h * 0.14f), strokeWidth = line)
                drawLine(color, Offset(w * 0.76f, h * 0.06f), Offset(w * 0.94f, h * 0.24f), strokeWidth = line)
            }
            5 -> {
                drawCircle(color, radius = w * 0.38f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.26f), strokeWidth = line)
                drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.68f, h * 0.6f), strokeWidth = line)
            }
            6 -> listOf(0.2f, 0.5f, 0.8f).forEach { x -> drawCircle(color, radius = w * 0.09f, center = Offset(w * x, h * 0.5f)) }
            7 -> {
                drawLine(color, Offset(w * 0.2f, h * 0.62f), Offset(w * 0.5f, h * 0.34f), strokeWidth = line * 1.4f)
                drawLine(color, Offset(w * 0.5f, h * 0.34f), Offset(w * 0.8f, h * 0.62f), strokeWidth = line * 1.4f)
            }
            8 -> {
                drawLine(color, Offset(w * 0.2f, h * 0.38f), Offset(w * 0.5f, h * 0.66f), strokeWidth = line * 1.4f)
                drawLine(color, Offset(w * 0.5f, h * 0.66f), Offset(w * 0.8f, h * 0.38f), strokeWidth = line * 1.4f)
            }
            else -> {
                drawCircle(color, radius = w * 0.26f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(color, Offset(w * 0.64f, h * 0.64f), Offset(w * 0.88f, h * 0.88f), strokeWidth = line)
            }
        }
    }
}

/** Grosse Kachel fuer einen Einstieg in eine Mahlzeit; [primary] = hervorgehoben (Foto). */
@Composable
internal fun EntryTile(icon: Int, title: String, hint: String, primary: Boolean, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier.height(84.dp), shape = RoundedCornerShape(16.dp),
        color = if (primary) c.primary else c.surfaceVariant, contentColor = if (primary) c.onPrimary else c.onSurface
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            EntryIcon(icon, 22.dp)
            Spacer(Modifier.height(4.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(hint, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

/** Schmale Kachel fuer Eintraege ohne Mahlzeit (Bolus, Basal, Mehr); [selected] = aufgeklappt. */
@Composable
internal fun SlimTile(icon: Int, title: String, modifier: Modifier, selected: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, modifier = modifier.height(48.dp), shape = RoundedCornerShape(14.dp),
        color = if (selected) c.secondaryContainer else c.surfaceVariant, contentColor = if (selected) c.onSecondaryContainer else c.onSurface
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EntryIcon(icon, 20.dp)
            Text(title, style = MaterialTheme.typography.titleSmall)
        }
    }
}

/**
 * Vollbild-Auswahl ueber Favoriten, Gerichte, Lebensmittel und jemals gegessene Mahlzeiten.
 * Konstant volle Bildschirmhoehe (kein Auf- und Zuspringen je nach Trefferzahl); Herunterwischen schliesst weiter.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoritePicker(
    journal: Journal,
    initialOnlyFavorites: Boolean = false,
    vm: JournalViewModel? = null,
    onPick: (PickedEntry) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf<MealTag?>(null) }
    // 0 = alle, 1 = nur Favoriten, 2 = Gerichte, 3 = Lebensmittel, 4 = Gegessen
    var filterMode by remember { mutableIntStateOf(if (initialOnlyFavorites) 1 else 0) }
    val onlyFavorites = filterMode == 1
    val kindFilter = when (filterMode) {
        2 -> CatalogEntryKind.DISH
        3 -> CatalogEntryKind.FOOD
        4 -> CatalogEntryKind.RECENT
        else -> null
    }
    val hits = remember(journal, query, tag, filterMode) {
        Favorites.searchAll(journal, query, tag = tag, onlyFavorites = onlyFavorites, kindFilter = kindFilter)
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (onlyFavorites) "Favoriten" else "Alle Einträge",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) { Text("Schließen") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(if (onlyFavorites) "In Favoriten suchen" else "Alles durchsuchen")
                },
                trailingIcon = if (query.isNotEmpty()) {
                    { TextButton(onClick = { query = "" }) { Text("✕") } }
                } else null
            )
            Spacer(Modifier.height(4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Alle", "Favoriten ★", "Gerichte", "Lebensmittel", "Gegessen").forEachIndexed { i, label ->
                    FilterChip(selected = filterMode == i, onClick = { filterMode = i }, label = { Text(label) })
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MealTag.entries.forEach { t ->
                    FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t.label) })
                }
            }
            Text(
                "Antippen legt den Eintrag in die Mahlzeit. Bearbeiten: Reiter „Lebensmittel“.",
                style = small,
                color = muted
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(hits, key = { it.key }) { entry ->
                    val valueText = when {
                        entry.potTemplate != null && entry.potTemplate!!.defaultPortionGrams != null ->
                            "${num(entry.potTemplate!!.displayCarbs)} g KH"
                        entry.potTemplate != null ->
                            "${num(entry.potTemplate!!.carbsPer100gYield ?: 0.0)} /100 g"
                        else -> "${num(entry.carbs)} g KH"
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (vm != null) EntityThumbnail(vm, entry.photo, size = 38.dp)
                        Column(Modifier.weight(1f)) {
                            ListRow(entry.name, entry.detail, valueText) {
                                onPick(
                                    PickedEntry(
                                        items = entry.items,
                                        name = if (entry.kind == CatalogEntryKind.FOOD) "" else entry.name,
                                        templateId = entry.templateId,
                                        potTemplate = entry.potTemplate
                                    )
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                }
                if (hits.isEmpty()) {
                    item(key = "empty") {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (onlyFavorites) "Kein Favorit passt. Favoriten entstehen über den Stern unter „Lebensmittel“ oder „Als Gericht merken“."
                            else "Kein Eintrag passt zu deiner Suche.",
                            style = small,
                            color = muted
                        )
                    }
                }
                item(key = "pad") { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

/**
 * Der wischbare Bereich auf "Neu": Seite 1 die Favoriten zur Tageszeit (Marke umschaltbar), Seite 2 die zuletzt
 * gegessenen Mahlzeiten mit Stern. Ein Tippen legt den Eintrag in die Mahlzeit ([add]); "Alle" oeffnet die
 * Favoriten-Auswahl ([onBrowse]).
 */
@Composable
internal fun StartFavorites(vm: JournalViewModel, journal: Journal, time: Long, add: (PickedEntry) -> Unit, onBrowse: () -> Unit) {
    var page by remember { mutableStateOf(0) }
    var tag by remember { mutableStateOf(Favorites.tagAt(time, journal.therapy)) }
    var userPickedTag by remember { mutableStateOf(false) }
    LaunchedEffect(time / 60_000L, journal.therapy) {
        if (!userPickedTag) tag = Favorites.tagAt(time, journal.therapy)
    }
    var drag by remember { mutableStateOf(0f) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { page = 0 }) {
                Text("Favoriten", fontWeight = if (page == 0) FontWeight.Bold else FontWeight.Normal, color = if (page == 0) MaterialTheme.colorScheme.onSurface else muted)
            }
            TextButton(onClick = { page = 1 }) {
                Text("Zuletzt gegessen", fontWeight = if (page == 1) FontWeight.Bold else FontWeight.Normal, color = if (page == 1) MaterialTheme.colorScheme.onSurface else muted)
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onBrowse) { Text("Alle") }
        }
        if (page == 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MealTag.entries.forEach { t ->
                    FilterChip(selected = tag == t, onClick = { tag = t; userPickedTag = true }, label = { Text(t.label) })
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onDragEnd = { if (drag < -60f) page = 1 else if (drag > 60f) page = 0 },
                    onHorizontalDrag = { _, amount -> drag += amount }
                )
            }
        ) {
            if (page == 0) {
                val favs = remember(journal.foods, journal.templates, journal.meals, tag) { Favorites.forTag(journal, tag) }
                favs.forEach { f ->
                    val pot = f.dish?.takeIf { it.isPotRecipe }
                    val detail = when {
                        pot != null -> "Topf-Rezept · ${num(pot.carbsPer100gYield ?: 0.0)} g/100 g"
                        f.dish != null -> "Gericht"
                        else -> "Lebensmittel · ${num(f.items.firstOrNull()?.grams ?: 0.0)} g"
                    }
                    val valueText = when {
                        pot != null && pot.defaultPortionGrams != null -> "${num(pot.displayCarbs)} g KH"
                        pot != null -> "${num(pot.carbsPer100gYield ?: 0.0)} /100 g"
                        else -> "${num(f.carbs)} g KH"
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val favPhoto = f.dish?.photo?.takeIf { it.isNotBlank() } ?: f.food?.photo.orEmpty()
                        EntityThumbnail(vm, favPhoto, size = 38.dp)
                        Column(Modifier.weight(1f)) {
                            ListRow(f.name, detail, valueText) {
                                add(PickedEntry(f.items, f.dish?.name ?: "", f.dish?.id ?: "", potTemplate = pot))
                            }
                        }
                    }
                    HorizontalDivider()
                }
                if (favs.isEmpty()) {
                    Text(
                        "Noch kein Favorit für „${tag.label}“. Favoriten entstehen über den Stern (bei „Zuletzt gegessen“ oder " +
                            "unter „Lebensmittel“) oder über „Als Gericht merken“.",
                        style = small, color = muted
                    )
                }
            } else {
                val recent = remember(journal.meals, journal.templates) { Favorites.recent(journal) }
                recent.forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val recentPhoto = r.dish?.photo?.takeIf { it.isNotBlank() } ?: r.meal.photo.substringBefore(',').trim()
                        EntityThumbnail(vm, recentPhoto, size = 38.dp)
                        Column(Modifier.weight(1f)) {
                            ListRow(
                                r.name,
                                "${dayLabel(r.meal.time)} ${clock(r.meal.time)} · ${r.tag.label}" + if (r.times > 1) " · ${r.times}×" else "",
                                "${num(r.meal.carbs)} g KH"
                            ) { add(PickedEntry(r.meal.items, r.dish?.name ?: r.name, r.dish?.id ?: "")) }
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
}

/**
 * Positionen eines gespeicherten Gerichts bearbeiten: die Liste, dazu Strichcode, Suche, Gericht/Favoriten und
 * "nur KH". Abgewaehlte Zeilen bleiben sichtbar, zaehlen nicht und werden nicht gespeichert.
 */
@Composable
private fun ItemsEditor(vm: JournalViewModel, journal: Journal, items: List<MealItem>, onChange: (List<MealItem>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanUi by vm.scanUi.collectAsStateWithLifecycle()
    var searching by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var parked by remember { mutableStateOf<List<MealItem>>(emptyList()) }
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf<MealItem?>(null) }
    var pendingFood by remember { mutableStateOf<Food?>(null) }
    var isNewFood by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    fun pick(food: Food) {
        val useCooked = food.hasCookConversion() && food.defaultCooked
        pendingFood = food
        isNewFood = false
        draft = MealItem(
            food.name,
            if (food.portionGrams > 0.0) food.portionGrams else 100.0,
            food.effectiveCarbsPer100g(useCooked),
            food.id,
            cooked = useCooked
        )
        editIndex = -1
    }

    LaunchedEffect(scanUi.seq) {
        val tpl = scanUi.template
        if (tpl != null && scanUi.target == "template_editor") {
            vm.consumeScanResult()
            onChange(mergeItems(items, tpl.items))
        } else {
            val food = scanUi.food
            if (food != null && scanUi.target == "template_editor") {
                vm.consumeScanResult()
                pick(food)
            }
        }
    }

    items.forEachIndexed { i, item ->
        ItemRow(
            item, checked = true,
            onCheck = { parked = parked + item; onChange(items.filterIndexed { k, _ -> k != i }) },
            onClick = { pendingFood = null; isNewFood = false; draft = item; editIndex = i }
        )
        HorizontalDivider()
    }
    parked.forEachIndexed { i, item ->
        ItemRow(item, checked = false, onCheck = { parked = parked.filterIndexed { k, _ -> k != i }; onChange(items + item) }, onClick = {})
        HorizontalDivider()
    }
    if (items.isEmpty() && parked.isEmpty()) Text("Noch nichts eingetragen – unten hinzufügen.", style = MaterialTheme.typography.bodyMedium, color = muted)

    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !scanUi.busy, onClick = { scanFood(context, vm, "template_editor") }) { Text("+ Strichcode") }
        OutlinedButton(onClick = { searching = !searching; vm.clearScanMessage() }) { Text(if (searching) "Suche schließen" else "+ Suche") }
        OutlinedButton(onClick = { picking = true }) { Text("+ Favoriten") }
        TextButton(onClick = { pendingFood = null; isNewFood = false; draft = MealItem.plainCarbs(0.0); editIndex = -1 }) { Text("Nur KH") }
    }
    if (scanUi.busy && scanUi.target == "template_editor") {
        Text("Frage Strichcode ab …", style = MaterialTheme.typography.bodySmall, color = muted)
    }
    val scanErr = if (scanUi.target == "template_editor" && !scanUi.busy) scanUi.message else null
    scanErr?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    val scanInfo = if (scanUi.target == "template_editor" && !scanUi.busy) scanUi.info else null
    scanInfo?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }

    if (searching) FoodSearchPanel(vm, journal, onPick = { pick(it) }, onNew = {
        pendingFood = null; isNewFood = true; draft = MealItem(it, 0.0, 0.0); editIndex = -1
    })

    if (picking) FavoritePicker(journal, vm = vm, onPick = { picked -> onChange(mergeItems(items, picked.items)); picking = false }, onDismiss = { picking = false })

    val missedCode = if (scanUi.target == "template_editor" && !scanUi.busy) scanUi.missedBarcode else null
    if (missedCode != null) {
        BarcodeMissSheet(
            vm = vm,
            journal = journal,
            barcode = missedCode,
            contextIsMeal = true,
            onFoodResolved = { resolved ->
                vm.consumeMissedBarcode()
                pick(resolved)
            },
            onFoodResolvedWithGrams = { resolved, grams ->
                vm.consumeMissedBarcode()
                if (grams != null && grams > 0.0) {
                    val useCooked = resolved.hasCookConversion() && resolved.defaultCooked
                    onChange(items + MealItem(resolved.name, grams, resolved.effectiveCarbsPer100g(useCooked), resolved.id, cooked = useCooked))
                } else {
                    pick(resolved)
                }
            },
            onDismiss = { vm.consumeMissedBarcode() }
        )
    }

    val index = editIndex
    val current = draft
    if (index != null && current != null) {
        val food = journal.foods.firstOrNull { it.id == current.foodId } ?: pendingFood
        ItemDialog(
            initial = current, portionName = food?.portionName ?: "", portionGrams = food?.portionGrams ?: 0.0, vm = vm,
            initialFood = food,
            isNewFood = isNewFood,
            onDelete = if (index >= 0) ({ onChange(items.filterIndexed { k, _ -> k != index }); editIndex = null; draft = null; pendingFood = null }) else null,
            onSave = { saved ->
                val ext = pendingFood?.takeIf { it.id.isEmpty() }
                editIndex = null; draft = null; pendingFood = null; isNewFood = false; searching = false
                if (ext != null && saved.foodId.isEmpty() && ext.name.equals(saved.name, ignoreCase = true)) {
                    scope.launch {
                        val adopted = vm.adoptFood(ext.copy(name = saved.name, carbsPer100g = saved.carbsPer100g))
                        val finalItem = saved.copy(foodId = adopted.id)
                        onChange(if (index >= 0) items.mapIndexed { k, old -> if (k == index) finalItem else old } else items + finalItem)
                    }
                } else {
                    onChange(if (index >= 0) items.mapIndexed { k, old -> if (k == index) saved else old } else items + saved)
                }
            },
            onDismiss = { editIndex = null; draft = null; pendingFood = null; isNewFood = false }
        )
    }
}

/** Neue Zeilen an eine Liste haengen - was dem Namen nach schon darin steht, kommt nicht doppelt hinein. */
internal fun mergeItems(now: List<MealItem>, more: List<MealItem>): List<MealItem> {
    val names = now.map { FoodSearch.fold(it.name) }.toHashSet()
    return now + more.filter { it.isPlainCarbs || names.add(FoodSearch.fold(it.name)) }
}

/**
 * Suche nach einem Lebensmittel: erst die eigenen (ohne Suchtext Favoriten und haeufig Benutztes), darunter
 * lokale Referenzdatenbanken (BLS / Schweizer DB), Online-Suche (OFF / USDA) und Google.
 */
@Composable
internal fun FoodSearchPanel(vm: JournalViewModel, journal: Journal, onPick: (Food) -> Unit, onNew: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var searchTriggerSeq by remember { mutableIntStateOf(0) }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { searchTriggerSeq++ }),
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Lebensmittel suchen oder neu eingeben") }
    )
    val q = query.trim()
    val matches = journal.foods
        .filter { if (q.isEmpty()) it.favorite || it.uses > 0 else FoodSearch.matches(it.name, q) }
        .sortedWith(compareByDescending<Food> { it.favorite }.thenByDescending { it.uses }.thenBy { it.name })
        .take(if (q.isEmpty()) 5 else 8)
    matches.forEach { food ->
        val portionText = if (food.portionGrams > 0.0) "${food.portionName.ifBlank { "Portion" }} ${num(food.portionGrams)} g" else ""
        val detail = listOfNotNull(food.source.label(), portionText.takeIf { it.isNotEmpty() }).joinToString(" · ")
        ListRow((if (food.favorite) "★ " else "") + food.name, detail, "${num(food.carbsPer100g)} /100 g") { onPick(food) }
    }
    if (q.isNotEmpty() && matches.none { it.name.equals(q, ignoreCase = true) }) {
        TextButton(onClick = { onNew(q) }) { Text("„$q“ neu anlegen") }
    }
    FoodLookupBar(
        vm = vm,
        query = query,
        showScan = false,
        autoOnline = true,
        ownMatchCount = matches.size,
        searchTriggerSeq = searchTriggerSeq,
        scanTarget = "search_panel"
    ) { food -> onPick(food) }
}

/**
 * Bolus ohne Mahlzeit (Korrektur) oder Basal eintragen bzw. bearbeiten - als Blatt von unten, vom Reiter "Neu" wie
 * aus dem Verlauf heraus. [onDone] meldet, ob gespeichert oder geloescht wurde.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DoseSheet(vm: JournalViewModel, journal: Journal, edit: Editing.DoseEdit, onDone: (changed: Boolean) -> Unit) {
    val basal = edit.dose.kind == InsulinKind.BASAL
    var time by remember(edit.dose.id) { mutableStateOf(edit.dose.time) }
    var units by remember(edit.dose.id) { mutableStateOf<Double?>(edit.dose.units.takeIf { it > 0.0 }) }
    var unitsKey by remember(edit.dose.id) { mutableStateOf(0) }
    var note by remember(edit.dose.id) { mutableStateOf(edit.dose.note) }
    var confirmDelete by remember(edit.dose.id) { mutableStateOf(false) }
    var leadMin by remember(edit.dose.id) { mutableIntStateOf(0) }
    var seaForwardMode by remember(edit.dose.id) { mutableStateOf(true) }
    var seaTimerEnabled by remember(edit.dose.id) { mutableStateOf(true) }
    var splitEnabled by remember(edit.dose.id) { mutableStateOf(false) }
    var splitFollowUps by remember(edit.dose.id) { mutableStateOf<List<SplitDraftPart>>(emptyList()) }
    val t = journal.therapy
    val suggestion = if (!basal && edit.dose.mealId.isEmpty()) vm.suggestion(null, time, edit.dose.id) else null

    ModalBottomSheet(onDismissRequest = { onDone(false) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text(
                (if (basal) "Basal (${t.basalName})" else "Bolus (${t.bolusName})") + if (edit.isNew) "" else " bearbeiten",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(Modifier.height(8.dp))
            TimeRow(time) { time = it }
            Spacer(Modifier.height(12.dp))
            if (basal) {
                // Konfigurierte Basal-Verteilung als Schnellwahl.
                val basalSlots = t.effectiveBasalSchedule().filter { it.units > 0.0 }
                if (basalSlots.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        basalSlots.forEach { slot ->
                            val hhmmTxt = "%02d:%02d".format(slot.minuteOfDay / 60, slot.minuteOfDay % 60)
                            FilterChip(
                                selected = units == slot.units,
                                onClick = {
                                    units = slot.units
                                    unitsKey++
                                    if (note.isBlank()) note = slot.label
                                },
                                label = { Text("${slot.label} ($hhmmTxt) · ${num(slot.units)} IE") }
                            )
                        }
                    }
                }
            } else if (suggestion != null && suggestion.lines.isNotEmpty()) {
                SuggestionBlock(suggestion, t.penStep) { units = it; unitsKey++ }
                Spacer(Modifier.height(8.dp))
            }
            androidx.compose.runtime.key(unitsKey) {
                NumberField(if (splitEnabled) "Teil 1 (jetzt)" else "Gespritzt", units, { units = it }, Modifier.fillMaxWidth(), "IE")
            }
            if (!basal && edit.isNew && edit.dose.mealId.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                SeaTimingSelector(
                    leadMin = leadMin,
                    forwardMode = seaForwardMode,
                    seaTimerEnabled = seaTimerEnabled,
                    mealBaseTimeMs = time,
                    onLeadChange = { m ->
                        leadMin = m
                        if (m <= 0) seaForwardMode = false
                    },
                    onForwardModeChange = { seaForwardMode = it },
                    onSeaTimerChange = { seaTimerEnabled = it }
                )
                Spacer(Modifier.height(6.dp))
                val cal = java.util.Calendar.getInstance().apply { timeInMillis = time }
                val minuteOfDay = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
                SplitBolusEditorSection(
                    splitEnabled = splitEnabled,
                    onSplitEnabledChange = { splitEnabled = it },
                    part1Units = units,
                    onPart1Change = { units = it; unitsKey++ },
                    followUps = splitFollowUps,
                    onFollowUpsChange = { splitFollowUps = it },
                    penStep = t.penStep,
                    mealTimeMs = time + (if (leadMin > 0) leadMin * 60_000L else 0L),
                    fpe = null,
                    carbFactor = t.carbFactorAt(minuteOfDay),
                    newPartId = { vm.newId() }
                )
            }
            if (!basal) {
                val active = t.bolusCurve().active(journal.doses.filter { it.id != edit.dose.id }, time)
                if (active > 0.05) Text("Noch aktiv aus früheren Gaben: ${num(active)} IE", style = MaterialTheme.typography.bodySmall)
                if (edit.dose.mealId.isEmpty()) {
                    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
                    val unit = glucoseSettings.unit
                    val corrSummary by produceState<Pair<Int, Double>?>(null, journal.doses.size, journal.meals.size) {
                        value = vm.recentCorrectionSummary()
                    }
                    corrSummary?.let { (n, cf) ->
                        val cfTxt = if (unit == GlucoseUnit.MMOL_L) {
                            "${String.format(Locale.GERMANY, "%.1f", cf / 18.0182)} mmol/L"
                        } else {
                            "${cf.roundToInt()} mg/dL"
                        }
                        Text(
                            "Auswertung ($n ruhige Korrekturen): Ø −$cfTxt je 1 IE.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = note, onValueChange = { note = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Notiz") })
            Spacer(Modifier.height(16.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val u = units
                Button(enabled = u != null && u > 0.0, onClick = {
                    if (u != null) {
                        val now = System.currentTimeMillis()
                        val validFollowUps = if (!basal && edit.isNew && splitEnabled) {
                            splitFollowUps.filter { (it.units ?: 0.0) > 0.0 }
                        } else emptyList()
                        val effectiveNote = if (validFollowUps.isNotEmpty()) {
                            "Split 1/${1 + validFollowUps.size}" + (if (note.isNotBlank()) " · $note" else "")
                        } else note
                        val primary = edit.dose.copy(time = time, units = u, note = effectiveNote, calculated = suggestion?.total ?: edit.dose.calculated)
                        val planned = ArrayList<PlannedBolus>()
                        if (!basal && edit.isNew && seaForwardMode && leadMin > 0 && seaTimerEnabled) {
                            planned.add(
                                PlannedBolus(
                                    id = vm.newId(),
                                    mealId = "",
                                    mealTitle = note.ifBlank { "Freier Bolus (${num(u)} IE)" },
                                    kind = PlannedBolusKind.SEA_EAT,
                                    plannedTime = time + leadMin * 60_000L,
                                    units = 0.0,
                                    partIndex = 1,
                                    partTotal = 1,
                                    createdAt = now,
                                    penStep = t.penStep
                                )
                            )
                        }
                        val mealBaseMs = time + (if (seaForwardMode && leadMin > 0) leadMin * 60_000L else 0L)
                        validFollowUps.forEachIndexed { idx, part ->
                            val partU = part.units ?: return@forEachIndexed
                            if (part.reminder && partU > 0.0) {
                                planned.add(
                                    PlannedBolus(
                                        id = part.id.ifEmpty { vm.newId() },
                                        mealId = "",
                                        mealTitle = note.ifBlank { "Split-Bolus" },
                                        kind = PlannedBolusKind.SPLIT_BOLUS,
                                        plannedTime = mealBaseMs + part.delayMin * 60_000L,
                                        units = partU,
                                        partIndex = idx + 2,
                                        partTotal = 1 + validFollowUps.size,
                                        createdAt = now,
                                        penStep = t.penStep
                                    )
                                )
                            }
                        }
                        if (planned.isNotEmpty()) vm.saveDoseWithPlan(primary, planned) else vm.saveDose(primary)
                    }
                    onDone(true)
                }) { Text("Speichern") }
                OutlinedButton(onClick = { onDone(false) }) { Text("Abbrechen") }
                if (!edit.isNew) TextButton(onClick = { confirmDelete = true }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Gabe löschen?") },
            text = { Text("${if (basal) "Basal" else "Bolus"} (${num(edit.dose.units)} IE) endgültig entfernen?") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteDose(edit.dose.id); onDone(true) }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}

/** Gespeicherte Mahlzeit (Vorlage) oder Topf-Rezept anlegen oder bearbeiten: Name, Positionen und optionales Fertiggewicht. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TemplateEditor(vm: JournalViewModel, journal: Journal, edit: Editing.TemplateEdit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val effectiveId = remember(edit.template.id) { edit.template.id.ifBlank { vm.newId() } }
    var name by remember(edit.template.id) { mutableStateOf(edit.template.name) }
    var items by remember(edit.template.id) { mutableStateOf(edit.template.items) }
    var tags by remember(edit.template.id) { mutableStateOf(edit.template.tags) }
    var favorite by remember(edit.template.id) { mutableStateOf(edit.template.favorite) }
    var photoFile by remember(edit.template.id) { mutableStateOf(edit.template.photo) }
    val pendingRemovePhotos = remember(edit.template.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    val addedSessionPhotos = remember(edit.template.id) { androidx.compose.runtime.mutableStateListOf<String>() }
    var barcode by remember(edit.template.id) { mutableStateOf(edit.template.barcode) }
    var barcodeConflict by remember(edit.template.id) { mutableStateOf<String?>(null) }
    var zoomPhoto by remember { mutableStateOf<String?>(null) }
    var pendingPhotoFile by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember(edit.template.id) { mutableStateOf(false) }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = pendingPhotoFile
        pendingPhotoFile = null
        if (ok && file != null) {
            val old = photoFile
            if (old.isNotBlank() && old != file && old !in pendingRemovePhotos) pendingRemovePhotos.add(old)
            if (file !in addedSessionPhotos) addedSessionPhotos.add(file)
            photoFile = file
            vm.bumpPhotoVersion()
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val imported = vm.importEntityPhoto(vm.photos.templatePhotoId(effectiveId), uri)
                if (imported != null) {
                    val old = photoFile
                    if (old.isNotBlank() && old != imported && old !in pendingRemovePhotos) pendingRemovePhotos.add(old)
                    if (imported !in addedSessionPhotos) addedSessionPhotos.add(imported)
                    photoFile = imported
                }
            }
        }
    }

    var isPotRecipe by remember(edit.template.id) { mutableStateOf(edit.template.isPotRecipe) }
    var yieldGrams by remember(edit.template.id) { mutableStateOf(edit.template.yieldGrams) }
    var yieldKey by remember(edit.template.id) { mutableIntStateOf(0) }
    var defaultPortionGrams by remember(edit.template.id) { mutableStateOf(edit.template.defaultPortionGrams) }
    var potTareGrams by remember(edit.template.id) { mutableStateOf(edit.template.potTareGrams) }
    var showTare by remember(edit.template.id) { mutableStateOf(edit.template.potTareGrams != null) }
    var defaultSeaMin by remember(edit.template.id) { mutableStateOf(edit.template.defaultSeaMin) }
    var defaultSplitSpec by remember(edit.template.id) { mutableStateOf(edit.template.defaultSplitSpec) }
    var fullGrams by remember(edit.template.id) {
        val y = edit.template.yieldGrams
        val t = edit.template.potTareGrams
        mutableStateOf<Double?>(if (y != null && t != null) y + t else null)
    }
    var confirmDelete by remember(edit.template.id) { mutableStateOf(false) }

    val isDirty = name.trim() != edit.template.name ||
        items != edit.template.items ||
        tags != edit.template.tags ||
        favorite != edit.template.favorite ||
        photoFile != edit.template.photo ||
        barcode.trim() != edit.template.barcode ||
        isPotRecipe != edit.template.isPotRecipe ||
        yieldGrams != edit.template.yieldGrams ||
        defaultPortionGrams != edit.template.defaultPortionGrams ||
        potTareGrams != edit.template.potTareGrams ||
        defaultSeaMin != edit.template.defaultSeaMin ||
        defaultSplitSpec != edit.template.defaultSplitSpec

    fun discardAndClose() {
        addedSessionPhotos.forEach { file ->
            if (file != edit.template.photo) vm.deleteEntityPhoto(file)
        }
        onDone()
    }

    fun requestClose() {
        if (isDirty) confirmDiscard = true else discardAndClose()
    }

    BackHandler { requestClose() }

    val validYield = !isPotRecipe || (yieldGrams ?: 0.0) > 0.0
    val canSave = name.isNotBlank() && items.isNotEmpty() && validYield
    val foodsById = remember(journal.foods) { journal.foods.associateBy { it.id } }
    val potYield = remember(isPotRecipe, items, yieldGrams, foodsById) {
        val y = yieldGrams
        if (isPotRecipe && y != null && y > 0.0) PotCalculator.yieldPer100g(items, y, foodsById) else null
    }
    fun saveAndClose() {
        if (!canSave) return
        pendingRemovePhotos.forEach { file ->
            if (file != photoFile) vm.deleteEntityPhoto(file)
        }
        vm.saveTemplate(
            edit.template.copy(
                id = effectiveId,
                name = name.trim(),
                items = items,
                tags = tags,
                favorite = favorite,
                barcode = barcode.trim(),
                photo = photoFile,
                yieldGrams = if (isPotRecipe) yieldGrams?.takeIf { it > 0.0 } else null,
                defaultPortionGrams = if (isPotRecipe) defaultPortionGrams?.takeIf { it > 0.0 } else null,
                potTareGrams = if (isPotRecipe) potTareGrams?.takeIf { it >= 0.0 } else null,
                defaultSeaMin = defaultSeaMin,
                defaultSplitSpec = defaultSplitSpec
            )
        )
        onDone()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { requestClose() }) { Text("‹ Zurück") }
            Text(
                if (edit.isNew) "Neues Gericht" else "Gericht bearbeiten",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp), maxLines = 1
            )
            Button(enabled = canSave, onClick = { saveAndClose() }) { Text("Speichern") }
        }
        HorizontalDivider()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
            SectionTitle("Passt zu (mehrere möglich)")
            TagChips(tags) { tags = tags.toggled(it) }
            FilterChip(selected = favorite, onClick = { favorite = !favorite }, label = { Text(if (favorite) "★ Favorit – steht auf dem Start" else "☆ Kein Favorit – steht nicht auf dem Start") })
            SectionTitle("Foto & Strichcode")
            if (photoFile.isNotBlank()) {
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    EntityThumbnail(vm = vm, fileName = photoFile, size = 56.dp) { zoomPhoto = photoFile }
                    Text("Antippen zum Vergrößern", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val old = photoFile
                        photoFile = ""
                        if (old.isNotBlank() && old != edit.template.photo) {
                            vm.deleteEntityPhoto(old)
                        } else if (old.isNotBlank() && old !in pendingRemovePhotos) {
                            pendingRemovePhotos.add(old)
                        }
                    }) { Text("Entfernen", color = MaterialTheme.colorScheme.error) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    val (uri, file) = vm.photos.prepareCaptureFile(vm.photos.templatePhotoId(effectiveId), append = false)
                    pendingPhotoFile = file
                    cameraLauncher.launch(uri)
                }) { Text("Foto aufnehmen") }
                OutlinedButton(onClick = {
                    galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("Galerie") }
                OutlinedButton(onClick = {
                    FoodLookup.scan(
                        context,
                        onCode = { scanned ->
                            barcodeConflict = vm.findBarcodeConflict(scanned, excludeTemplateId = effectiveId)
                            barcode = scanned
                        },
                        onError = { barcodeConflict = it }
                    )
                }) { Text("Strichcode scannen") }
            }
            if (barcode.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                FilterChip(
                    selected = true,
                    onClick = { barcode = ""; barcodeConflict = null },
                    label = { Text("$barcode ✕") }
                )
            }
            barcodeConflict?.let { msg ->
                Spacer(Modifier.height(4.dp))
                Text(
                    if (msg.startsWith("Kein") || msg.contains("fehl")) msg else "Hinweis: Strichcode war bisher verknüpft mit: $msg (wird übernommen).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            SectionTitle("Positionen (Standardmengen)")
            ItemsEditor(vm, journal, items) { items = it }
            Spacer(Modifier.height(8.dp))
            Text("Summe: ${num(items.sumOf { it.carbs })} g KH", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            SectionTitle("Topf-Rezept (nach Gewicht portionieren)")
            FilterChip(
                selected = isPotRecipe,
                onClick = {
                    isPotRecipe = !isPotRecipe
                    if (isPotRecipe && yieldGrams == null) {
                        val raw = Favorites.totalWeight(items)
                        if (raw > 0.0) { yieldGrams = raw; yieldKey++ }
                    }
                },
                label = { Text(if (isPotRecipe) "✓ Als Topf-Rezept nach Fertiggewicht" else "Als Topf-Rezept nach Fertiggewicht portionieren") }
            )
            if (isPotRecipe) {
                Spacer(Modifier.height(6.dp))
                androidx.compose.runtime.key(yieldKey) {
                    NumberField("Fertiges Gesamtgewicht", yieldGrams, { v ->
                        yieldGrams = v
                        if (showTare && v != null && potTareGrams != null) fullGrams = v + potTareGrams!!
                    }, Modifier.fillMaxWidth(), "g")
                }
                TextButton(onClick = { showTare = !showTare }) {
                    Text(if (showTare) "Topf-Tara ausblenden" else "Topf-Tara abziehen (voll − leer)")
                }
                if (showTare) {
                    PotTareFields(
                        fullGrams = fullGrams,
                        tareGrams = potTareGrams,
                        onFullChange = { full ->
                            fullGrams = full
                            val t = potTareGrams
                            if (full != null && t != null) PotCalculator.netWeightFromTare(full, t)?.let { yieldGrams = it; yieldKey++ }
                        },
                        onTareChange = { tare ->
                            potTareGrams = tare
                            val f = fullGrams
                            if (f != null && tare != null) PotCalculator.netWeightFromTare(f, tare)?.let { yieldGrams = it; yieldKey++ }
                        }
                    )
                }
                potYield?.let { yn -> PotYieldSummaryCard(yn) }
                Spacer(Modifier.height(6.dp))
                NumberField("Übliche Tellerportion (optional)", defaultPortionGrams, { defaultPortionGrams = it }, Modifier.fillMaxWidth(), "g")
                val dp = defaultPortionGrams
                if (potYield != null && dp != null && dp > 0.0) {
                    Text(
                        "Standardportion (${num(dp)} g) = ${num(potYield.carbsPer100g * dp / 100.0)} g KH",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            SectionTitle("Bevorzugtes Bolus-Timing (optional)")
            Text("Wird beim Eintragen als Vorschlag zum Übernehmen angeboten.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = defaultSeaMin == null, onClick = { defaultSeaMin = null }, label = { Text("Kein SEA") })
                listOf(0, 10, 15, 20, 30).forEach { m ->
                    FilterChip(
                        selected = defaultSeaMin == m,
                        onClick = { defaultSeaMin = m },
                        label = { Text(if (m == 0) "zum Essen" else "$m min SEA") }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            val splitPresets = listOf(
                "" to "Kein Split",
                "60:0,40:120" to "60/40 (+2 h)",
                "70:0,30:120" to "70/30 (+2 h)",
                "50:0,50:120" to "50/50 (+2 h)"
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                splitPresets.forEach { (spec, label) ->
                    FilterChip(
                        selected = defaultSplitSpec == spec,
                        onClick = { defaultSplitSpec = spec },
                        label = { Text(label) }
                    )
                }
            }
            if (!edit.isNew) {
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = { confirmDelete = true }) {
                    Text("Gericht löschen", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Gericht löschen?") },
            text = { Text("„${name.ifBlank { edit.template.name }}“ aus den Vorlagen entfernen? Alte Mahlzeiten bleiben erhalten.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteTemplate(edit.template.id); onDone() }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
    zoomPhoto?.let { fileName ->
        PhotoLightboxDialog(vm, fileName) { zoomPhoto = null }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Änderungen verwerfen?") },
            text = { Text("Ungespeicherte Änderungen am Gericht verwerfen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    discardAndClose()
                }) { Text("Verwerfen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Weiter bearbeiten") } }
        )
    }
}
