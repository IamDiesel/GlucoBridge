package de.glucobridge.app.ui.journal

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.SwitchRow
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.CookingEstimator
import de.glucobridge.domain.DayPart
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodDedupe
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.label
import java.util.Locale
import kotlin.math.roundToInt

/**
 * TAGEBUCH - eigener Bereich der App, erreichbar ueber die untere Leiste und farblich abgesetzt.
 * Aufbau nach Anwendungsfaellen:
 *   Neu          - eintragen: Mahlzeit (Foto, Gericht, Strichcode, Suche), Bolus, Basal, Bewegung, Notiz
 *   Heute        - nachsehen: ein Tag als Verlauf mit Marken oder als Liste; was noch zu uebertragen ist
 *   Lebensmittel - gespeicherte Gerichte, Favoriten und die Datenbank der verwendeten Lebensmittel pflegen
 *   Auswertung   - wie es nach den Mahlzeiten bisher verlief (Erfahrungskurve, Selbstpruefung, einzelne Verlaeufe)
 *   Einstellungen - eigene Faktoren, Zielwerte, Insuline
 * Je Eintragsart gibt es einen Weg zum Bearbeiten: eine Mahlzeit auf der Seite "Neu" (wie beim Eintragen), Bolus
 * und Basal in einem Blatt, ein Gericht in einer eigenen Ansicht.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalScreen(
    vm: JournalViewModel,
    modifier: Modifier = Modifier,
    focusNewTabSeq: Int = 0,
    triggerPhotoSeq: Int = 0,
    triggerScanSeq: Int = 0,
    onPhotoTriggered: () -> Unit = {},
    onScanTriggered: () -> Unit = {}
) {
    val journal by vm.journal.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    var templateEdit by remember { mutableStateOf<Editing.TemplateEdit?>(null) }
    var doseEdit by remember { mutableStateOf<Editing.DoseEdit?>(null) }
    var detailMeal by remember { mutableStateOf<Meal?>(null) }
    val j = journal

    LaunchedEffect(focusNewTabSeq) {
        if (focusNewTabSeq > 0) {
            templateEdit = null
            doseEdit = null
            detailMeal = null
            tab = 0
        }
    }

    fun open(e: Editing) {
        when (e) {
            is Editing.MealEdit -> { vm.openMealEdit(e, tab); tab = 0 }
            is Editing.DoseEdit -> doseEdit = e
            is Editing.TemplateEdit -> templateEdit = e
        }
    }

    Column(modifier.fillMaxSize()) {
        val t = templateEdit
        if (j == null) {
            Text("Tagebuch wird geladen …", Modifier.padding(16.dp))
        } else if (t != null) {
            TemplateEditor(vm, j, t) { templateEdit = null }
        } else {
            // Abgesetzter Kopf: macht sichtbar, dass dies nicht der Glukose-Teil ist.
            val header = journalHeaderColor()
            Surface(color = header, modifier = Modifier.fillMaxWidth()) {
                PrimaryScrollableTabRow(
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
                // Start: eintragen. Nach dem Speichern zeigt "Heute" den Eintrag, und "Neu" ist wieder leer.
                0 -> {
                    val activeEdit = vm.editDraft
                    val external = activeEdit != null
                    val draft = activeEdit ?: vm.freshDraft
                    androidx.compose.runtime.key(draft.edit.meal.id) {
                        NewTab(
                            vm, j, draft,
                            isExternal = external,
                            triggerPhotoSeq = triggerPhotoSeq,
                            triggerScanSeq = triggerScanSeq,
                            onPhotoTriggered = onPhotoTriggered,
                            onScanTriggered = onScanTriggered,
                            onSaved = {
                                if (external) vm.clearMealEdit() else vm.resetFreshDraft()
                                tab = 1
                            },
                            onClose = {
                                if (external) {
                                    vm.clearMealEdit()
                                    tab = vm.returnTab
                                } else {
                                    vm.resetFreshDraft()
                                }
                            },
                            onRepeat = { meal ->
                                vm.repeatMeal(meal, tab)
                                tab = 0
                            }
                        )
                    }
                }
                1 -> TodayTab(
                    vm, j,
                    onRepeat = { meal -> vm.repeatMeal(meal, tab); tab = 0 },
                    onInspectMeal = { detailMeal = it }
                ) { open(it) }
                2 -> FoodsTab(vm, j) { open(it) }
                3 -> AnalysisTab(vm, j, onInspectMeal = { detailMeal = it }) { open(it) }
                else -> TherapyTab(vm, j)
            }
            doseEdit?.let { e -> DoseSheet(vm, j, e) { doseEdit = null } }
            detailMeal?.let { m ->
                MealDetailSheet(
                    vm = vm,
                    journal = j,
                    meal = m,
                    onEdit = { edit ->
                        detailMeal = null
                        open(edit)
                    },
                    onRepeat = { repeated ->
                        detailMeal = null
                        vm.repeatMeal(repeated, tab)
                        tab = 0
                    },
                    onDismiss = { detailMeal = null }
                )
            }
        }
    }
}

/**
 * Meine Lebensmittel: alles Gespeicherte - Gerichte und Lebensmittel - suchen, filtern (Art, Marke, nur Favoriten),
 * bearbeiten, neu anlegen, loeschen. Favoriten stehen oben; der Stern macht etwas zum Favoriten.
 */
@Composable
private fun FoodsTab(vm: JournalViewModel, j: Journal, onEdit: (Editing) -> Unit) {
    var query by remember { mutableStateOf("") }
    var searchTriggerSeq by remember { mutableIntStateOf(0) }
    var foodDialog by remember { mutableStateOf<Pair<Food, Boolean>?>(null) }
    // 0 = alles, 1 = Lebensmittel, 2 = Gerichte, 3 = zuletzt gegessen
    var kind by rememberSaveable { mutableStateOf(0) }
    var sourceFilter by rememberSaveable { mutableStateOf(0) }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var tag by remember { mutableStateOf<MealTag?>(null) }
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val q = query.trim()
    val wanted = tag

    val recent = remember(j.meals, j.templates, q, onlyFavorites, wanted, kind) {
        if (kind != 3) emptyList()
        else Favorites.recent(j, limit = 40)
            .filter { (q.isEmpty() || FoodSearch.matches(it.name, q)) && (!onlyFavorites || it.dish?.favorite == true) && (wanted == null || wanted == it.tag) }
    }
    val dishes = remember(j.templates, q, onlyFavorites, wanted, kind) {
        if (kind != 0 && kind != 2) emptyList()
        else j.templates
            .filter { t ->
                (q.isEmpty() || FoodSearch.matches(t.name, q) || t.items.any { FoodSearch.matches(it.name, q) }) &&
                    (!onlyFavorites || t.favorite) &&
                    (wanted == null || wanted in t.tags)
            }
            .sortedWith(compareByDescending<MealTemplate> { it.favorite }.thenByDescending { it.uses }.thenBy { it.name.lowercase() })
    }
    val foods = remember(j.foods, q, onlyFavorites, wanted, kind, sourceFilter) {
        if (kind != 0 && kind != 1) emptyList()
        else j.foods
            .filter { f ->
                val srcOk = when (sourceFilter) {
                    1 -> f.source == FoodSource.OWN
                    2 -> f.source == FoodSource.BARCODE
                    3 -> f.source == FoodSource.BLS || f.source == FoodSource.SWISS || f.source == FoodSource.USDA || f.source == FoodSource.IMPORT
                    else -> true
                }
                srcOk && (q.isEmpty() || FoodSearch.matches(f.name, q)) && (!onlyFavorites || f.favorite) && (wanted == null || wanted in f.tags)
            }
            .sortedWith(compareByDescending<Food> { it.favorite }.thenByDescending { it.uses }.thenBy { it.name.lowercase() })
    }
    val dupCount = remember(j.foods) { FoodDedupe.duplicateCount(j.foods) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item(key = "header") {
            Text("Meine Lebensmittel", style = MaterialTheme.typography.titleLarge)
            Text("Gespeicherte Gerichte & Lebensmittel. ★ erscheint direkt auf „Neu“; Antippen bearbeitet.", style = small, color = muted)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { searchTriggerSeq++ }),
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Lebensmittel & Gerichte suchen") }
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Alle", "Lebensmittel", "Gerichte", "Zuletzt gegessen").forEachIndexed { i, label ->
                    FilterChip(selected = kind == i, onClick = { kind = i }, label = { Text(label) })
                }
                FilterChip(selected = onlyFavorites, onClick = { onlyFavorites = !onlyFavorites }, label = { Text("★ Favoriten") })
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MealTag.entries.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t.label) }) }
            }
            if (kind == 0 || kind == 1) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Gespeichert:", style = small, color = muted)
                    listOf("Alle", "Eigene", "Gescannt", "Datenbanken").forEachIndexed { i, label ->
                        FilterChip(selected = sourceFilter == i, onClick = { sourceFilter = i }, label = { Text(label) })
                    }
                }
            }
            if (dupCount > 0 && (kind == 0 || kind == 1)) {
                Spacer(Modifier.height(6.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$dupCount doppelte Einträge erkannt", style = small, modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.deduplicateFoods() }) { Text("Zusammenführen") }
                    }
                }
            }
        }

        if (kind == 3) {
            item(key = "rec_head") {
                SectionTitle("Zuletzt gegessen")
                Text("★ merkt als Favorit; Antippen öffnet direkt zum Bearbeiten.", style = small, color = muted)
            }
            if (recent.isEmpty()) {
                item(key = "rec_empty") { Text("Nichts gefunden.", style = MaterialTheme.typography.bodyMedium, color = muted) }
            } else {
                items(recent, key = { "rec_${it.meal.id}" }) { r ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.starRecent(r) }) { Text(if (r.dish?.favorite == true) "★" else "☆") }
                        Column(Modifier.weight(1f)) {
                            ListRow(
                                r.name,
                                "${dayLabel(r.meal.time)} ${clock(r.meal.time)} · ${r.tag.label}" +
                                    (if (r.times > 1) " · ${r.times}×" else "") +
                                    (if (r.dish == null) " · noch kein Gericht" else ""),
                                "${num(r.meal.carbs)} g"
                            ) {
                                onEdit(Editing.TemplateEdit(r.dish ?: Favorites.dishFrom(r, vm.newId()), r.dish == null))
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }

        if (kind == 0 || kind == 2) {
            item(key = "dish_head") { SectionTitle("Gerichte") }
            if (dishes.isEmpty()) {
                item(key = "dish_empty") {
                    Text(
                        if (j.templates.isEmpty()) "Noch keine. Entstehen über „Als Gericht merken“ oder den Stern bei „Zuletzt gegessen“."
                        else "Kein Gericht passt zum Filter.",
                        style = MaterialTheme.typography.bodyMedium, color = muted
                    )
                }
            } else {
                items(dishes, key = { "dish_${it.id}" }) { t ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.saveTemplate(t.copy(favorite = !t.favorite)) }) { Text(if (t.favorite) "★" else "☆") }
                        Column(Modifier.weight(1f)) {
                            val potTag = if (t.isPotRecipe) {
                                "Topf ${num(t.yieldGrams ?: 0.0)} g (${num(t.carbsPer100gYield ?: 0.0)} /100 g)"
                            } else null
                            val dishDetail = listOfNotNull(
                                tagText(t.tags).ifEmpty { "ohne Marke" },
                                potTag,
                                "${t.items.size} Positionen",
                                "${t.uses}× benutzt"
                            ).joinToString(" · ")
                            val dishVal = if (t.isPotRecipe && t.defaultPortionGrams == null) {
                                "${num(t.carbsPer100gYield ?: 0.0)} /100 g"
                            } else {
                                "${num(t.displayCarbs)} g"
                            }
                            ListRow(t.name, dishDetail, dishVal) { onEdit(Editing.TemplateEdit(t, false)) }
                        }
                    }
                    HorizontalDivider()
                }
            }
            item(key = "dish_add") {
                TextButton(onClick = { onEdit(Editing.TemplateEdit(MealTemplate(vm.newId(), "", emptyList()), true)) }) { Text("+ Neues Gericht") }
            }
        }

        if (kind == 0 || kind == 1) {
            item(key = "food_head") {
                SectionTitle("Lebensmittel")
                FoodLookupBar(
                    vm = vm,
                    query = query,
                    autoOnline = true,
                    ownMatchCount = foods.size + dishes.size,
                    searchTriggerSeq = searchTriggerSeq,
                    scanTarget = "foods_tab"
                ) { found ->
                    foodDialog = found to false
                }
            }
            if (foods.isEmpty()) {
                item(key = "food_empty") {
                    Text(if (j.foods.isEmpty()) "Noch keine." else "Kein Lebensmittel passt zum Filter.", style = MaterialTheme.typography.bodyMedium, color = muted)
                }
            } else {
                items(foods, key = { "food_${it.id}" }) { food ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.saveFood(food.copy(favorite = !food.favorite)) }) { Text(if (food.favorite) "★" else "☆") }
                        Column(Modifier.weight(1f)) {
                            val cookedC = food.cookedCarbsPer100g()
                            val pendingRaw = food.pendingRawGrams
                            val detail = listOfNotNull(
                                food.source.label(),
                                tagText(food.tags).takeIf { it.isNotEmpty() },
                                if (cookedC != null) "gekocht ${num(cookedC)} g" else null,
                                if (pendingRaw != null && pendingRaw > 0.0) "⚖ ${num(pendingRaw)} g roh offen" else null,
                                if (food.portionGrams > 0.0) "${food.portionName.ifBlank { "Portion" }} ${num(food.portionGrams)} g" else null,
                                "${food.uses}×"
                            ).joinToString(" · ")
                            ListRow(food.name, detail, "${num(food.carbsPer100g)} /100 g") { foodDialog = food to false }
                        }
                    }
                    HorizontalDivider()
                }
            }
            item(key = "food_add") {
                TextButton(onClick = { foodDialog = Food(vm.newId(), "", 0.0) to true }) { Text("+ Neues Lebensmittel") }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    foodDialog?.let { (food, isNewBlank) ->
        val statsLine = remember(food.id, food.name, j.episodes.size, j.doses.size, unit) {
            if (isNewBlank || food.id.isEmpty()) null else {
                val matches = MealAnalysis.recentMatches(
                    journal = j,
                    name = food.name,
                    items = listOf(MealItem(food.name, 100.0, food.carbsPer100g, food.id)),
                    limit = 20
                )
                if (matches.isEmpty()) null else {
                    val peaks = matches.mapNotNull { Episodes.outcome(it.episode)?.let { o -> o.peak - o.start } }
                    val avgPeak = if (peaks.isEmpty()) null else peaks.average().roundToInt()
                    "Auswertung: Bisher ${matches.size}×" +
                        (avgPeak?.let { " · Ø Gipfel ${formatDelta(it, unit)} ${unitLabel(unit)}" } ?: "")
                }
            }
        }
        FoodDialog(
            food, isNew = isNewBlank, statsLine = statsLine, vm = vm,
            onSave = { saved ->
                val resolved = if (saved.id.isEmpty()) saved.copy(id = vm.newId()) else saved
                vm.saveFood(resolved)
                foodDialog = null
            },
            onDelete = { vm.deleteFood(food.id); foodDialog = null },
            onDismiss = { foodDialog = null }
        )
    }
}

@Composable
private fun FoodDialog(
    food: Food, isNew: Boolean, statsLine: String? = null, vm: JournalViewModel? = null,
    onSave: (Food) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit
) {
    var name by remember(food.id, food.name) { mutableStateOf(food.name) }
    var c100 by remember(food.id, food.name) { mutableStateOf<Double?>(if (isNew) null else food.carbsPer100g) }
    var sugar100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.sugarPer100g) }
    var fiber100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.fiberPer100g) }
    var fat100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.fatPer100g) }
    var prot100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.proteinPer100g) }
    var kcal100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.kcalPer100g) }
    var showExtras by remember(food.id, food.name) {
        mutableStateOf(
            food.sugarPer100g != null || food.fiberPer100g != null ||
                food.fatPer100g != null || food.proteinPer100g != null || food.kcalPer100g != null
        )
    }
    var cookFactor by remember(food.id, food.name) { mutableStateOf(food.cookFactor) }
    var cookRawGrams by remember(food.id, food.name) { mutableStateOf(food.cookRawGrams) }
    var cookPreparedGrams by remember(food.id, food.name) { mutableStateOf(food.cookPreparedGrams) }
    var preparedCarbs by remember(food.id, food.name) { mutableStateOf(food.preparedCarbsPer100g) }
    var cookSource by remember(food.id, food.name) { mutableStateOf(food.cookFactorSource) }
    var defaultCooked by remember(food.id, food.name) { mutableStateOf(food.defaultCooked) }
    var pendingRawGrams by remember(food.id, food.name) { mutableStateOf(food.pendingRawGrams) }
    var weighDialog by remember(food.id, food.name) { mutableStateOf(false) }
    var portionName by remember(food.id, food.name) { mutableStateOf(food.portionName) }
    var portionGrams by remember(food.id, food.name) { mutableStateOf<Double?>(food.portionGrams.takeIf { it > 0.0 }) }
    var tags by remember(food.id, food.name) { mutableStateOf(food.tags) }
    var favorite by remember(food.id, food.name) { mutableStateOf(food.favorite) }
    var confirmDelete by remember(food.id) { mutableStateOf(false) }
    val c = c100
    val canDelete = !isNew && food.id.isNotEmpty()
    val cookedPreview = preparedCarbs?.takeIf { it in 0.0..100.0 }
        ?: cookFactor?.takeIf { it in 0.2..8.0 && c != null }?.let { (c!! / it).coerceIn(0.0, 100.0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew || food.id.isEmpty()) "Neues Lebensmittel" else "Lebensmittel bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
                Spacer(Modifier.height(8.dp))
                NumberField("KH je 100 g", c100, { c100 = it }, Modifier.fillMaxWidth(), "g")
                if (!showExtras) {
                    TextButton(onClick = { showExtras = true }) {
                        Text("+ Weitere Nährwerte (Zucker, Ballaststoffe, Fett, Eiweiß)")
                    }
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text("Weitere Nährwerte (je 100 g, optional)", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    NumberField("davon Zucker", sugar100, { sugar100 = it }, Modifier.fillMaxWidth(), "g")
                    Spacer(Modifier.height(6.dp))
                    NumberField("Ballaststoffe", fiber100, { fiber100 = it }, Modifier.fillMaxWidth(), "g")
                    Spacer(Modifier.height(6.dp))
                    NumberField("Fett", fat100, { fat100 = it }, Modifier.fillMaxWidth(), "g")
                    Spacer(Modifier.height(6.dp))
                    NumberField("Eiweiß", prot100, { prot100 = it }, Modifier.fillMaxWidth(), "g")
                    Spacer(Modifier.height(6.dp))
                    NumberField("Energie", kcal100, { kcal100 = it }, Modifier.fillMaxWidth(), "kcal")
                    TextButton(onClick = { showExtras = false }) { Text("Weitere Nährwerte ausblenden") }
                }
                if (cookedPreview != null) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Zubereitung (roh ↔ gekocht)", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            val weightTxt = if (cookRawGrams != null && cookPreparedGrams != null) {
                                " · ${num(cookRawGrams!!)} g → ${num(cookPreparedGrams!!)} g"
                            } else ""
                            val factorTxt = cookFactor?.let { "${String.format(java.util.Locale.GERMANY, "%.2f", it)}×" } ?: ""
                            Text(
                                "gekocht ${num(cookedPreview)} g KH/100 g" +
                                    (if (factorTxt.isNotEmpty()) " ($factorTxt$weightTxt)" else "") +
                                    (cookSource?.let { " · ${it.label}" } ?: ""),
                                style = MaterialTheme.typography.bodySmall
                            )
                            FilterChip(
                                selected = defaultCooked,
                                onClick = { defaultCooked = !defaultCooked },
                                label = { Text(if (defaultCooked) "✓ Standard beim Eintragen: Gekocht" else "Standard beim Eintragen: Roh") }
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { weighDialog = true }) { Text("Wiegen / Ändern") }
                                TextButton(onClick = {
                                    cookFactor = null
                                    cookRawGrams = null
                                    cookPreparedGrams = null
                                    preparedCarbs = null
                                    cookSource = null
                                    defaultCooked = false
                                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                } else {
                    TextButton(onClick = { weighDialog = true }) {
                        Text("+ Koch-Umrechnung (roh ↔ gekocht)")
                    }
                }
                if (pendingRawGrams != null && pendingRawGrams!! > 0.0) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Gemerktes Rohgewicht: ${num(pendingRawGrams!!)} g",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { pendingRawGrams = null }) { Text("Entfernen") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = portionName, onValueChange = { portionName = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Übliche Portion heißt (z. B. Scheibe)") })
                Spacer(Modifier.height(8.dp))
                NumberField("Übliche Portion wiegt", portionGrams, { portionGrams = it }, Modifier.fillMaxWidth(), "g")
                Spacer(Modifier.height(8.dp))
                Text("Passt zu (mehrere möglich)", style = MaterialTheme.typography.bodySmall)
                TagChips(tags) { tags = tags.toggled(it) }
                FilterChip(selected = favorite, onClick = { favorite = !favorite }, label = { Text(if (favorite) "★ Favorit – steht auf dem Start" else "☆ Kein Favorit") })
                statsLine?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (canDelete) {
                    Text("Ändern wirkt auf künftige Einträge; alte Mahlzeiten behalten ihre Werte.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Lebensmittel löschen", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && c != null && c >= 0.0, onClick = {
                if (c != null) onSave(food.copy(
                    name = name.trim(), carbsPer100g = c, portionName = portionName.trim(), portionGrams = portionGrams ?: 0.0,
                    tags = tags, favorite = favorite,
                    fatPer100g = fat100, proteinPer100g = prot100, kcalPer100g = kcal100,
                    sugarPer100g = sugar100, fiberPer100g = fiber100,
                    cookFactor = cookFactor, cookRawGrams = cookRawGrams, cookPreparedGrams = cookPreparedGrams,
                    preparedCarbsPer100g = preparedCarbs, cookFactorSource = cookSource,
                    defaultCooked = defaultCooked, pendingRawGrams = pendingRawGrams
                ))
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
    if (weighDialog) {
        val rawCarbs = c ?: 0.0
        CookWeighDialog(
            foodName = name.ifBlank { food.name },
            rawCarbsPer100g = rawCarbs,
            currentFactor = cookFactor,
            currentRawGrams = cookRawGrams,
            currentCookedGrams = cookPreparedGrams,
            pendingRawGrams = pendingRawGrams,
            estimate = remember(name, rawCarbs) { CookingEstimator.estimate(name, rawCarbs) },
            hasSavedConversion = cookFactor != null || preparedCarbs != null,
            vm = vm,
            onSaveFactor = { factor, rawGrams, cookedGrams ->
                cookFactor = factor
                cookRawGrams = rawGrams
                cookPreparedGrams = cookedGrams
                preparedCarbs = null
                cookSource = CookFactorSource.USER
                defaultCooked = true
                pendingRawGrams = null
                weighDialog = false
            },
            onSavePendingRaw = { rawGrams ->
                pendingRawGrams = rawGrams
                weighDialog = false
            },
            onDeleteFactor = if (cookFactor != null || preparedCarbs != null) {
                {
                    cookFactor = null
                    cookRawGrams = null
                    cookPreparedGrams = null
                    preparedCarbs = null
                    cookSource = null
                    defaultCooked = false
                    weighDialog = false
                }
            } else null,
            onDismiss = { weighDialog = false }
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Lebensmittel löschen?") },
            text = { Text("„${food.name}“ aus deiner Liste entfernen? Alte Mahlzeiten behalten ihre Werte.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}

private fun hhmm(min: Int): String = "%02d:%02d".format(min / 60, min % 60)

private fun parseHhmm(text: String): Int? {
    val p = text.trim().split(':', '.', ',')
    val h = p.getOrNull(0)?.toIntOrNull() ?: return null
    val m = if (p.size > 1) p[1].toIntOrNull() ?: return null else 0
    return if (h in 0..23 && m in 0..59) h * 60 + m else null
}

/** Einstellungen des Tagebuchs: eigene Faktoren, Zielwerte, Tageszeiten, Insuline. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TherapyTab(vm: JournalViewModel, j: Journal) {
    val t = j.therapy
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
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
        DayPart.entries.forEach { part ->
            val i = part.ordinal
            Text(part.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            NumberField("Mahlzeiten-Faktor", t.carbFactor.getOrNull(i), { v -> vm.updateTherapy { it.copy(carbFactor = it.carbFactor.with(i, v)) } }, Modifier.fillMaxWidth(), "IE je 10 g KH")
            val cf = t.correctionFactor.getOrNull(i)
            NumberField("Korrekturfaktor", cf, { v -> vm.updateTherapy { it.copy(correctionFactor = it.correctionFactor.with(i, v)) } }, Modifier.fillMaxWidth(), "mg/dL je IE")
            if (unit == GlucoseUnit.MMOL_L && cf != null && cf > 0.0) {
                Text("entspricht ${String.format(Locale.GERMANY, "%.2f", cf / 18.0182)} mmol/L je IE", style = small, color = muted)
            }
            val target = t.targetMgDl.getOrNull(i)
            NumberField("Zielwert", target?.toDouble(), { v -> vm.updateTherapy { it.copy(targetMgDl = it.targetMgDl.with(i, v?.toInt())) } }, Modifier.fillMaxWidth(), "mg/dL")
            if (unit == GlucoseUnit.MMOL_L && target != null && target > 0) {
                Text("entspricht ${formatGlucose(target, unit)} mmol/L", style = small, color = muted)
            }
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
        var peakInput by remember { mutableStateOf<Double?>(t.bolusPeakMin.toDouble()) }
        var durationInput by remember { mutableStateOf<Double?>(t.bolusDurationMin.toDouble()) }
        OutlinedTextField(value = bolusName, onValueChange = { bolusName = it; vm.updateTherapy { s -> s.copy(bolusName = it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
        NumberField("Wirkgipfel", peakInput, { v ->
            peakInput = v
            if (v != null && v >= 20) vm.updateTherapy { it.copy(bolusPeakMin = v.toInt()) }
        }, Modifier.fillMaxWidth(), "Minuten")
        if (peakInput == null || peakInput!! < 20.0) {
            Text("Mindestens 20 Minuten (aktuell aktiv: ${t.bolusPeakMin} min).", style = small, color = MaterialTheme.colorScheme.error)
        }
        NumberField("Wirkdauer", durationInput, { v ->
            durationInput = v
            if (v != null && v >= 120) vm.updateTherapy { it.copy(bolusDurationMin = v.toInt()) }
        }, Modifier.fillMaxWidth(), "Minuten")
        if (durationInput == null || durationInput!! < 120.0) {
            Text("Mindestens 120 Minuten (aktuell aktiv: ${t.bolusDurationMin} min).", style = small, color = MaterialTheme.colorScheme.error)
        }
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
        var basalDurInput by remember { mutableStateOf<Double?>(t.basalDurationHours?.toDouble()) }
        OutlinedTextField(value = basalName, onValueChange = { basalName = it; vm.updateTherapy { s -> s.copy(basalName = it) } }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
        NumberField(
            "Wirkdauer (Standard ${t.effectiveBasalDurationHours()} h)",
            basalDurInput,
            { v ->
                basalDurInput = v
                vm.updateTherapy { s ->
                    s.copy(basalDurationHours = v?.toInt()?.takeIf { it in 8..72 })
                }
            },
            Modifier.fillMaxWidth(),
            "Stunden, leer = Standard"
        )
        if (basalDurInput != null && (basalDurInput!! < 8.0 || basalDurInput!! > 72.0)) {
            Text("Gültig zwischen 8 und 72 Stunden (Standard für ${t.basalName.ifBlank { "Basal" }}: ${de.glucobridge.domain.defaultBasalDurationHours(t.basalName)} h).", style = small, color = MaterialTheme.colorScheme.error)
        }
        NumberField("Übliche Dosis morgens", t.basalMorning, { v -> vm.updateTherapy { it.copy(basalMorning = v) } }, Modifier.fillMaxWidth(), "IE, leer = keine")
        NumberField("Übliche Dosis abends", t.basalEvening, { v -> vm.updateTherapy { it.copy(basalEvening = v) } }, Modifier.fillMaxWidth(), "IE, leer = keine")
        Text("Die üblichen Dosen erscheinen beim Eintragen als Schnellwahl.", style = small, color = muted)

        SectionTitle("Auswertung")
        Text(
            "Mindestzahl ruhiger Fälle (ohne Sport, Überlagerung oder Ausnahmen), ab der Erfahrungskurven gezeigt werden:",
            style = small, color = muted
        )
        Spacer(Modifier.height(6.dp))
        var quietText by remember { mutableStateOf(t.minQuietCases.toString()) }
        LaunchedEffect(t.minQuietCases) {
            val parsed = quietText.toIntOrNull()
            if (parsed != t.minQuietCases && quietText.isNotEmpty()) {
                quietText = t.minQuietCases.toString()
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(2, 3, 5, 8).forEach { n ->
                FilterChip(
                    selected = t.minQuietCases == n,
                    onClick = {
                        quietText = n.toString()
                        vm.updateTherapy { it.copy(minQuietCases = n) }
                    },
                    label = { Text(if (n == 3) "3 (Standard)" else "$n") }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        val parsedQuiet = quietText.toIntOrNull()
        val quietInvalid = quietText.isNotEmpty() && (parsedQuiet == null || parsedQuiet !in 1..20)
        OutlinedTextField(
            value = quietText,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(2)
                quietText = digits
                val n = digits.toIntOrNull()
                if (n != null && n in 1..20 && n != t.minQuietCases) {
                    vm.updateTherapy { it.copy(minQuietCases = n) }
                }
            },
            label = { Text("Eigene Mindestanzahl (1–20 Fälle)") },
            singleLine = true,
            isError = quietInvalid,
            supportingText = if (quietInvalid) ({ Text("Bitte einen Wert zwischen 1 und 20 eingeben.") }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Text("Kleinere Werte zeigen Kurven früher an; höhere Werte liefern ruhigere Mittelwerte.", style = small, color = muted)

        DataSection(vm, j)
        Spacer(Modifier.height(24.dp))
    }
}
