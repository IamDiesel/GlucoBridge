package de.glucobridge.app.ui.journal

import android.app.TimePickerDialog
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.SwitchRow
import de.glucobridge.app.ui.displayToMgDl
import de.glucobridge.app.ui.displayToTargetMgDl
import de.glucobridge.app.ui.mgDlToDisplay
import de.glucobridge.app.ui.targetMgDlToDisplay
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.domain.BasalSlot
import de.glucobridge.domain.BolusSplitSpec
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
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.Settings
import de.glucobridge.domain.label
import kotlin.math.roundToInt

/**
 * TAGEBUCH-Reiter in der 4-Tab-Architektur:
 * Kompakte 2er-Umschaltung "Neu | Heute" (Standard = Neu fuer 1-Tap-Erfassung ab Glukose).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TagebuchTab(
    vm: JournalViewModel,
    j: Journal,
    focusNewTabSeq: Int = 0,
    focusTodaySeq: Int = 0,
    jumpToDayEpochMs: Long? = null,
    jumpDaySeq: Int = 0,
    triggerPhotoSeq: Int = 0,
    triggerScanSeq: Int = 0,
    onPhotoTriggered: () -> Unit = {},
    onScanTriggered: () -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onReturnAfterMealEdit: () -> Unit = {},
    onRepeat: (Meal) -> Unit = {},
    onInspectMeal: (Meal) -> Unit = {},
    onOpenPlannedTimer: (PlannedBolus) -> Unit = {},
    onEdit: (Editing) -> Unit = {}
) {
    // 0 = Neu (Standard), 1 = Heute
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var internalJumpSeq by remember { mutableIntStateOf(0) }
    var internalJumpDayMs by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(focusNewTabSeq) {
        if (focusNewTabSeq > 0) subTab = 0
    }
    LaunchedEffect(focusTodaySeq) {
        if (focusTodaySeq > 0) subTab = 1
    }
    LaunchedEffect(jumpDaySeq) {
        if (jumpDaySeq > 0) {
            internalJumpDayMs = jumpToDayEpochMs
            internalJumpSeq++
            subTab = 1
        }
    }

    Column(Modifier.fillMaxSize()) {
        val header = journalHeaderColor()
        Surface(color = header, modifier = Modifier.fillMaxWidth()) {
            SingleChoiceSegmentedButtonRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                listOf("Neu eintragen", "Heute & Verlauf").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = subTab == idx,
                        onClick = { subTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = 2),
                        label = { Text(label) }
                    )
                }
            }
        }
        when (subTab) {
            0 -> {
                val activeEdit = vm.editDraft
                val external = activeEdit != null
                val draft = activeEdit ?: vm.freshDraft
                androidx.compose.runtime.key(draft.edit.meal.id) {
                    NewTab(
                        vm = vm,
                        journal = j,
                        draft = draft,
                        isExternal = external,
                        triggerPhotoSeq = triggerPhotoSeq,
                        triggerScanSeq = triggerScanSeq,
                        onPhotoTriggered = onPhotoTriggered,
                        onScanTriggered = onScanTriggered,
                        onSaved = {
                            if (external) {
                                vm.clearMealEdit()
                                onReturnAfterMealEdit()
                            } else {
                                vm.resetFreshDraft()
                                internalJumpDayMs = null
                                internalJumpSeq++
                                subTab = 1
                            }
                        },
                        onClose = {
                            if (external) {
                                vm.clearMealEdit()
                                onReturnAfterMealEdit()
                            } else {
                                vm.resetFreshDraft()
                            }
                        },
                        onRepeat = { meal ->
                            vm.repeatMeal(meal, subTab)
                            subTab = 0
                        }
                    )
                }
            }
            else -> TodayTab(
                vm = vm,
                j = j,
                jumpToDayEpochMs = internalJumpDayMs,
                jumpDaySeq = internalJumpSeq,
                onRepeat = { meal ->
                    vm.repeatMeal(meal, subTab)
                    subTab = 0
                },
                onInspectMeal = onInspectMeal,
                onOpenSettings = onOpenSettings,
                onOpenPlannedTimer = onOpenPlannedTimer,
                onEdit = onEdit
            )
        }
    }
}

/**
 * KATALOG-Tab: Favoriten, Gerichte, Lebensmittel & Zuletzt gegessen pflegen und per '+' direkt in eine Mahlzeit legen.
 */
@Composable
internal fun CatalogTab(
    vm: JournalViewModel,
    j: Journal,
    onQuickAddToMeal: (PickedEntry) -> Unit = {},
    onEdit: (Editing) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var searchTriggerSeq by remember { mutableIntStateOf(0) }
    var foodDialog by remember { mutableStateOf<Pair<Food, Boolean>?>(null) }
    var confirmDedupe by remember { mutableStateOf(false) }
    // 0 = alles, 1 = Lebensmittel, 2 = Gerichte, 3 = zuletzt gegessen
    var kind by rememberSaveable { mutableStateOf(0) }
    var sourceFilter by rememberSaveable { mutableStateOf(0) }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var tag by remember { mutableStateOf<MealTag?>(null) }
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val scanUi by vm.scanUi.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val q = query.trim()
    val wanted = tag

    LaunchedEffect(scanUi.seq) {
        if (scanUi.target == "foods_tab") {
            val tpl = scanUi.template
            val scannedFood = scanUi.food
            when {
                tpl != null -> {
                    vm.consumeScanResult()
                    onEdit(Editing.TemplateEdit(tpl, false))
                }
                scannedFood != null -> {
                    vm.consumeScanResult()
                    foodDialog = scannedFood to false
                }
            }
        }
    }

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
                    1 -> f.source == FoodSource.OWN || f.source == FoodSource.PHOTO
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
            Text(
                "Antippen bearbeitet; ★ setzt auf „Neu“; + legt direkt in die aktuelle Mahlzeit.",
                style = small,
                color = muted
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { foodDialog = Food(vm.newId(), "", 0.0) to true }) {
                    Text("+ Lebensmittel")
                }
                OutlinedButton(onClick = { onEdit(Editing.TemplateEdit(MealTemplate(vm.newId(), "", emptyList()), true)) }) {
                    Text("+ Gericht")
                }
                OutlinedButton(enabled = !scanUi.busy, onClick = { scanFood(context, vm, "foods_tab") }) {
                    Text("Strichcode")
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { searchTriggerSeq++ }),
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Lebensmittel & Gerichte suchen") },
                trailingIcon = if (query.isNotEmpty()) {
                    { TextButton(onClick = { query = "" }) { Text("✕") } }
                } else null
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
                    listOf("Alle", "Eigene & Foto", "Gescannt", "Datenbanken").forEachIndexed { i, label ->
                        FilterChip(selected = sourceFilter == i, onClick = { sourceFilter = i }, label = { Text(label) })
                    }
                }
            }
            if (dupCount > 0 && (kind == 0 || kind == 1)) {
                Spacer(Modifier.height(6.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$dupCount doppelte Einträge erkannt", style = small, modifier = Modifier.weight(1f))
                        TextButton(onClick = { confirmDedupe = true }) { Text("Zusammenführen") }
                    }
                }
            }
        }

        if (kind == 3) {
            item(key = "rec_head") {
                SectionTitle("Zuletzt gegessen")
                Text("★ merkt als Favorit; Antippen bearbeitet; + legt in die Mahlzeit.", style = small, color = muted)
            }
            if (recent.isEmpty()) {
                item(key = "rec_empty") { Text("Nichts gefunden.", style = MaterialTheme.typography.bodyMedium, color = muted) }
            } else {
                items(recent, key = { "rec_${it.meal.id}" }) { r ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.starRecent(r) }) { Text(if (r.dish?.favorite == true) "★" else "☆") }
                        EntityThumbnail(
                            vm = vm,
                            fileName = r.dish?.photo?.takeIf { it.isNotBlank() } ?: r.meal.photo.substringBefore(',').trim(),
                            size = 40.dp
                        )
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
                        TextButton(onClick = {
                            onQuickAddToMeal(PickedEntry(r.meal.items, r.dish?.name ?: r.name, r.dish?.id ?: ""))
                        }) { Text("+") }
                    }
                    HorizontalDivider()
                }
            }
        }

        if (kind == 0 || kind == 2) {
            item(key = "dish_head") { SectionTitle("Gerichte (${dishes.size})") }
            if (dishes.isEmpty()) {
                item(key = "dish_empty") {
                    Text(
                        if (j.templates.isEmpty()) "Noch keine. Entstehen über „Als Gericht merken“, „+ Gericht“ oder den Stern bei „Zuletzt gegessen“."
                        else "Kein Gericht passt zum Filter.",
                        style = MaterialTheme.typography.bodyMedium, color = muted
                    )
                }
            } else {
                items(dishes, key = { "dish_${it.id}" }) { t ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.saveTemplate(t.copy(favorite = !t.favorite)) }) { Text(if (t.favorite) "★" else "☆") }
                        EntityThumbnail(vm = vm, fileName = t.photo, size = 40.dp)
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
                        TextButton(onClick = {
                            onQuickAddToMeal(PickedEntry(t.items, t.name, t.id, potTemplate = t.takeIf { it.isPotRecipe }))
                        }) { Text("+") }
                    }
                    HorizontalDivider()
                }
            }
        }

        if (kind == 0 || kind == 1) {
            item(key = "food_head") {
                SectionTitle("Lebensmittel (${foods.size})")
                FoodLookupBar(
                    vm = vm,
                    query = query,
                    autoOnline = true,
                    ownMatchCount = foods.size + dishes.size,
                    searchTriggerSeq = searchTriggerSeq,
                    scanTarget = "foods_tab",
                    showScan = false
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
                        EntityThumbnail(vm = vm, fileName = food.photo, size = 40.dp)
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
                        TextButton(onClick = {
                            val useCooked = food.hasCookConversion() && food.defaultCooked
                            val item = MealItem(
                                name = food.name,
                                grams = if (food.portionGrams > 0.0) food.portionGrams else 100.0,
                                carbsPer100g = food.effectiveCarbsPer100g(useCooked),
                                foodId = food.id,
                                cooked = useCooked
                            )
                            onQuickAddToMeal(PickedEntry(listOf(item), name = ""))
                        }) { Text("+") }
                    }
                    HorizontalDivider()
                }
            }
            item(key = "food_end") { Spacer(Modifier.height(24.dp)) }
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
        FoodEditor(
            food = food,
            isNew = isNewBlank,
            statsLine = statsLine,
            vm = vm,
            onSave = { saved ->
                val resolved = if (saved.id.isEmpty()) saved.copy(id = vm.newId()) else saved
                vm.saveFood(resolved)
                foodDialog = null
            },
            onDelete = { vm.deleteFood(food.id); foodDialog = null },
            onDismiss = { foodDialog = null }
        )
    }

    val missedCode = if (scanUi.target == "foods_tab" && !scanUi.busy) scanUi.missedBarcode else null
    if (missedCode != null) {
        BarcodeMissSheet(
            vm = vm,
            journal = j,
            barcode = missedCode,
            contextIsMeal = false,
            onFoodResolved = { vm.consumeMissedBarcode() },
            onDismiss = { vm.consumeMissedBarcode() }
        )
    }

    if (confirmDedupe) {
        AlertDialog(
            onDismissRequest = { confirmDedupe = false },
            title = { Text("Dubletten zusammenführen?") },
            text = { Text("$dupCount doppelt erkannte Lebensmittel werden zusammengelegt. Eigene Werte und Garfaktoren bleiben bevorzugt erhalten.") },
            confirmButton = {
                TextButton(onClick = { confirmDedupe = false; vm.deduplicateFoods() }) { Text("Zusammenführen") }
            },
            dismissButton = { TextButton(onClick = { confirmDedupe = false }) { Text("Abbrechen") } }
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

/** Therapie- & Insulin-Einstellungen (eingebettet im zentralen Einstellungs-Hub), mit mmol/L-Eingabe und Auto-Save. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TherapySettingsContent(
    vm: JournalViewModel,
    j: Journal,
    glucoseSettingsOverride: Settings? = null,
    onUpdateGlucoseSettings: (((Settings) -> Settings) -> Unit)? = null,
    onOpenAlarmSettings: (() -> Unit)? = null
) {
    val t = j.therapy
    val collectedSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val glucoseSettings = glucoseSettingsOverride ?: collectedSettings
    val unit = glucoseSettings.unit
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    fun <T> List<T?>.with(i: Int, v: T?): List<T?> = (0..2).map { if (it == i) v else getOrNull(it) }

    Column(Modifier.fillMaxWidth()) {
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
            val cfMgDl = t.correctionFactor.getOrNull(i)
            val cfDisplay = cfMgDl?.let { mgDlToDisplay(it, unit) }
            NumberField(
                "Korrekturfaktor",
                cfDisplay,
                { v ->
                    val stored = v?.let { displayToMgDl(it, unit) }
                    vm.updateTherapy { it.copy(correctionFactor = it.correctionFactor.with(i, stored)) }
                },
                Modifier.fillMaxWidth(),
                "${unitLabel(unit)} je IE"
            )
            val targetMgDl = t.targetMgDl.getOrNull(i)
            val targetDisplay = targetMgDl?.let { targetMgDlToDisplay(it, unit) }
            NumberField(
                "Zielwert",
                targetDisplay,
                { v ->
                    val stored = v?.let { displayToTargetMgDl(it, unit) }
                    vm.updateTherapy { it.copy(targetMgDl = it.targetMgDl.with(i, stored)) }
                },
                Modifier.fillMaxWidth(),
                unitLabel(unit)
            )
            Spacer(Modifier.height(8.dp))
        }

        SectionTitle("Tageszeiten")
        Text("Morgens beginnt um … / mittags um … / abends um … (abends reicht bis zum Morgen). Speichert automatisch.", style = small, color = muted)
        var morning by remember { mutableStateOf(hhmm(t.morningStartMin)) }
        var noon by remember { mutableStateOf(hhmm(t.noonStartMin)) }
        var evening by remember { mutableStateOf(hhmm(t.eveningStartMin)) }
        LaunchedEffect(t.morningStartMin, t.noonStartMin, t.eveningStartMin) {
            if (parseHhmm(morning) != t.morningStartMin) morning = hhmm(t.morningStartMin)
            if (parseHhmm(noon) != t.noonStartMin) noon = hhmm(t.noonStartMin)
            if (parseHhmm(evening) != t.eveningStartMin) evening = hhmm(t.eveningStartMin)
        }
        val m0 = parseHhmm(morning)
        val m1 = parseHhmm(noon)
        val m2 = parseHhmm(evening)
        val ordered = m0 != null && m1 != null && m2 != null && m0 < m1 && m1 < m2
        LaunchedEffect(m0, m1, m2, ordered) {
            if (ordered && (m0 != t.morningStartMin || m1 != t.noonStartMin || m2 != t.eveningStartMin)) {
                vm.updateTherapy { it.copy(morningStartMin = m0!!, noonStartMin = m1!!, eveningStartMin = m2!!) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = morning, onValueChange = { morning = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("morgens") })
            OutlinedTextField(value = noon, onValueChange = { noon = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("mittags") })
            OutlinedTextField(value = evening, onValueChange = { evening = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("abends") })
        }
        if (!ordered) {
            Text("Bitte als Uhrzeit (z. B. 05:00) und in aufsteigender Reihenfolge.", style = small, color = MaterialTheme.colorScheme.error)
        }

        SectionTitle("Bolusinsulin")
        var bolusName by remember { mutableStateOf(t.bolusName) }
        var peakInput by remember { mutableStateOf<Double?>(t.bolusPeakMin.toDouble()) }
        var durationInput by remember { mutableStateOf<Double?>(t.bolusDurationMin.toDouble()) }
        LaunchedEffect(t.bolusName, t.bolusPeakMin, t.bolusDurationMin) {
            if (bolusName != t.bolusName) bolusName = t.bolusName
            if (peakInput?.roundToInt() != t.bolusPeakMin) peakInput = t.bolusPeakMin.toDouble()
            if (durationInput?.roundToInt() != t.bolusDurationMin) durationInput = t.bolusDurationMin.toDouble()
        }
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
        LaunchedEffect(t.basalName, t.basalDurationHours) {
            if (basalName != t.basalName) basalName = t.basalName
            if (basalDurInput?.roundToInt() != t.basalDurationHours) basalDurInput = t.basalDurationHours?.toDouble()
        }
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

        val ctx = LocalContext.current
        val basalSlots = t.effectiveBasalSchedule()
        fun saveBasalSchedule(next: List<BasalSlot>) {
            val sorted = next.sortedBy { it.minuteOfDay }
            val morningLegacy = sorted.firstOrNull { it.minuteOfDay < 14 * 60 }?.units
            val eveningLegacy = sorted.lastOrNull { it.minuteOfDay >= 14 * 60 }?.units
            vm.updateTherapy {
                it.copy(basalSchedule = sorted, basalMorning = morningLegacy, basalEvening = eveningLegacy)
            }
        }
        fun applyBasalPreset(sharesPct: List<Int>, timesMin: List<Int>, labels: List<String>) {
            val baseTotal = t.totalBasalDaily().takeIf { it > 0.0 } ?: 12.0
            val unitsList = BolusSplitSpec.splitUnits(baseTotal, sharesPct, t.penStep)
            val next = sharesPct.indices.map { idx ->
                val min = timesMin.getOrElse(idx) { 12 * 60 }
                BasalSlot(
                    id = vm.newId(),
                    label = labels.getOrElse(idx) { "Gabe ${idx + 1}" },
                    minuteOfDay = min,
                    units = unitsList.getOrElse(idx) { 0.0 },
                    reminderEnabled = true
                )
            }
            saveBasalSchedule(next)
        }

        Spacer(Modifier.height(8.dp))
        val dailyBasal = t.totalBasalDaily()
        Text(
            if (basalSlots.isEmpty()) "Basal-Verteilung: noch keine festen Gaben eingetragen"
            else "Tagesdosis gesamt: ${num(dailyBasal)} IE (${basalSlots.size} ${if (basalSlots.size == 1) "Gabe" else "Gaben"})",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { applyBasalPreset(listOf(100), listOf(22 * 60), listOf("Abends")) }) {
                Text("1× täglich")
            }
            OutlinedButton(onClick = { applyBasalPreset(listOf(50, 50), listOf(7 * 60, 22 * 60), listOf("Morgens", "Abends")) }) {
                Text("2× (50/50)")
            }
            OutlinedButton(onClick = { applyBasalPreset(listOf(60, 40), listOf(7 * 60, 22 * 60), listOf("Morgens", "Abends")) }) {
                Text("2× (60/40)")
            }
            OutlinedButton(onClick = { applyBasalPreset(listOf(70, 30), listOf(7 * 60, 22 * 60), listOf("Morgens", "Abends")) }) {
                Text("2× (70/30)")
            }
        }
        Spacer(Modifier.height(8.dp))

        basalSlots.forEach { slot ->
            androidx.compose.runtime.key(slot.id) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = slot.label,
                                onValueChange = { lbl ->
                                    saveBasalSchedule(basalSlots.map { if (it.id == slot.id) it.copy(label = lbl) else it })
                                },
                                singleLine = true,
                                label = { Text("Bezeichnung") },
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                TimePickerDialog(
                                    ctx,
                                    { _, h, m ->
                                        saveBasalSchedule(basalSlots.map { if (it.id == slot.id) it.copy(minuteOfDay = h * 60 + m) else it })
                                    },
                                    slot.minuteOfDay / 60,
                                    slot.minuteOfDay % 60,
                                    true
                                ).show()
                            }) { Text(hhmm(slot.minuteOfDay)) }
                            TextButton(onClick = {
                                saveBasalSchedule(basalSlots.filterNot { it.id == slot.id })
                            }) { Text("✕") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberField(
                                label = "Soll-Dosis",
                                value = slot.units.takeIf { it > 0.0 },
                                onChange = { v ->
                                    saveBasalSchedule(basalSlots.map { if (it.id == slot.id) it.copy(units = v ?: 0.0) else it })
                                },
                                modifier = Modifier.weight(1f),
                                suffix = "IE"
                            )
                            FilterChip(
                                selected = slot.reminderEnabled,
                                onClick = {
                                    saveBasalSchedule(basalSlots.map { if (it.id == slot.id) it.copy(reminderEnabled = !it.reminderEnabled) else it })
                                },
                                label = { Text(if (slot.reminderEnabled) "⏱ Erinnerung an" else "Ohne Erinnerung") }
                            )
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = {
                val nextMin = when (basalSlots.size) {
                    0 -> 22 * 60
                    1 -> if (basalSlots.first().minuteOfDay >= 14 * 60) 7 * 60 else 22 * 60
                    else -> 13 * 60
                }
                val nextLbl = when {
                    nextMin < 11 * 60 -> "Morgens"
                    nextMin < 17 * 60 -> "Mittags"
                    else -> "Abends"
                }
                saveBasalSchedule(basalSlots + BasalSlot(vm.newId(), nextLbl, nextMin, 4.0, reminderEnabled = true))
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("+ Weitere Basal-Gabe hinzufügen") }

        Text("Die hinterlegten Gaben erscheinen beim Basal-Eintragen auch direkt als Schnellwahl.", style = small, color = muted)
        if (onUpdateGlucoseSettings != null) {
            Spacer(Modifier.height(6.dp))
            SwitchRow(
                title = "Basisinsulin-Erinnerungen aktiv",
                description = "Erinnert zur geplanten Uhrzeit (überspringt automatisch, wenn du Basal bereits ±2 h eingetragen hast).",
                checked = glucoseSettings.basalReminderEnabled,
                onChange = { on -> onUpdateGlucoseSettings { it.copy(basalReminderEnabled = on) } }
            )
            if (onOpenAlarmSettings != null) {
                TextButton(onClick = onOpenAlarmSettings) {
                    Text("Wecker-, Ton- & Uhr-Einstellungen öffnen ›")
                }
            }
        }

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
    }
}
