package de.glucobridge.app.ui.journal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.BolusSplitSpec
import de.glucobridge.domain.BolusTimingAdvisor
import de.glucobridge.domain.ContextDetector
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealNutrition
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PlannedBolusStatus
import de.glucobridge.domain.PotYieldNutrition
import de.glucobridge.domain.RecognizedFood
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * REITER "NEU" - der eine Einstieg fuer alles, was eingetragen wird.
 *   Mahlzeit:      vier Kacheln (Foto, Gericht, Strichcode, Suchen) und die Favoriten zur Uhrzeit.
 *   Ohne Mahlzeit: Bolus, Basal und unter "Mehr" Bewegung und Notiz.
 * Was zur Mahlzeit hinzugefuegt wird, sammelt sich in einem Entwurf ([MealDraft]). Solange er etwas enthaelt, steht
 * unten die Mahlzeit-Leiste; sie oeffnet das Mahlzeit-Blatt (Liste -> Abschluss mit Bolus -> Speichern). Das Blatt
 * laesst sich zuklappen, um weiter zu suchen - der Entwurf bleibt erhalten.
 * Eine vorhandene Mahlzeit wird auf demselben Weg bearbeitet: ihr Entwurf ersetzt voruebergehend den neuen.
 */

/** Die Mahlzeit, die gerade entsteht oder bearbeitet wird - geteilt von Startseite, Leiste und Blatt. */
internal class MealDraft(val edit: Editing.MealEdit) {
    var pickedTime by mutableStateOf(edit.meal.time)
    /** Neue Mahlzeit: "jetzt", bis der Nutzer eine Zeit waehlt - die Seite kann lange offen stehen. */
    var timeIsNow by mutableStateOf(edit.isNew && kotlin.math.abs(System.currentTimeMillis() - edit.meal.time) < 120_000L)
    var items by mutableStateOf(edit.meal.items)
    /** Abgewaehlte Zeilen: bleiben sichtbar, zaehlen nicht, werden nicht gespeichert. */
    var parked by mutableStateOf<List<MealItem>>(emptyList())
    var scale by mutableStateOf(1f)
    var units by mutableStateOf(edit.dose?.units)
    var unitsKey by mutableStateOf(0)
    /** Abstand Spritzen -> Essen in Minuten (0 = zum Essen, negativ = erst danach gespritzt). */
    var lead by mutableStateOf(edit.dose?.let { ((edit.meal.time - it.time) / 60_000L).toInt().coerceIn(-180, 240) } ?: 0)
    /** true = jetzt spritzen und in [lead] min essen (optional mit Ess-Timer). */
    var seaForwardMode by mutableStateOf(false)
    var seaTimerEnabled by mutableStateOf(true)
    var splitEnabled by mutableStateOf(false)
    var splitFollowUps by mutableStateOf<List<SplitDraftPart>>(emptyList())
    var mealName by mutableStateOf(edit.meal.name)
    var templateId by mutableStateOf(edit.meal.templateId)
    var templateName by mutableStateOf("")
    var templateTags by mutableStateOf<Set<MealTag>?>(null)
    var updateTemplateId by mutableStateOf<String?>(null)
    /** Name des Gerichts, wie ihn die Foto-Erkennung nennt ("" = keiner). */
    var dishName by mutableStateOf("")
    var note by mutableStateOf(edit.meal.note)
    var notSimilar by mutableStateOf("")
    /** Vom Foto zuletzt eingetragene Positionen je Fotodatei (fuer sauberes Ersetzen je Foto) + erkannte Ursprungsnamen. */
    var photoItemsByFile by mutableStateOf<Map<String, List<MealItem>>>(emptyMap())
    var photoItemKeys by mutableStateOf<Set<String>>(emptySet())
    var recognizedOrigins by mutableStateOf<Map<String, String>>(emptyMap())
    /** Original-Zutaten vor dem Teilen eines Topfes (fuer direktes Nachjustieren im selben Entwurf). */
    var potSourceItems by mutableStateOf<List<MealItem>?>(null)
    /** Naehrwertdichten einmalig geteilter Töpfe (ohne gespeichertes Rezept), geschluesselt per FoodSearch.fold(name). */
    var potYields by mutableStateOf<Map<String, PotYieldNutrition>>(emptyMap())
    var syncedDraftId by mutableStateOf("")
    var syncedRev by mutableStateOf(0)
    /** Ist das Mahlzeit-Blatt aufgeklappt? Und welcher Schritt: 0 = Liste, 1 = Abschluss. */
    var sheet by mutableStateOf(!edit.isNew)
    var step by mutableStateOf(0)

    val time: Long get() = if (timeIsNow) System.currentTimeMillis() else pickedTime
    val scaled: List<MealItem> get() = if (scale == 1f) items else items.map { it.copy(grams = it.grams * scale) }
    val isEmpty: Boolean get() = items.isEmpty() && parked.isEmpty()
    val title: String get() = mealName.ifBlank { templateName }.ifBlank { dishName }.ifBlank { "Mahlzeit" }

    fun resolveNutrition(
        currentItems: List<MealItem>,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate>,
        savedMeal: Meal? = null
    ): MealNutrition {
        if (savedMeal != null && currentItems == savedMeal.items) {
            return ContextDetector.mealNutrition(savedMeal, foodsById, templatesById)
        }
        val base = ContextDetector.itemsNutrition(currentItems, foodsById, templatesById)
        if (potYields.isEmpty() || currentItems.none { it.foodId == MealItem.POT_UNSAVED }) return base
        var sugar = base.sugar ?: 0.0
        var fiber = base.fiber ?: 0.0
        var fat = base.fat ?: 0.0
        var prot = base.protein ?: 0.0
        var kcal = base.kcal ?: 0.0
        var hasSugar = base.sugar != null
        var hasFiber = base.fiber != null
        var hasFat = base.fat != null
        var hasProt = base.protein != null
        var hasKcal = base.kcal != null
        for (item in currentItems) {
            if (item.foodId != MealItem.POT_UNSAVED || item.grams <= 0.0) continue
            val yn = potYields[FoodSearch.fold(item.name)] ?: continue
            val part = de.glucobridge.domain.PotCalculator.nutritionForPortion(yn, item.grams)
            part.sugar?.let { sugar += it; hasSugar = true }
            part.fiber?.let { fiber += it; hasFiber = true }
            part.fat?.let { fat += it; hasFat = true }
            part.protein?.let { prot += it; hasProt = true }
            part.kcal?.let { kcal += it; hasKcal = true }
        }
        return MealNutrition(
            carbs = base.carbs,
            sugar = if (hasSugar) sugar else null,
            fiber = if (hasFiber) fiber else null,
            fat = if (hasFat) fat else null,
            protein = if (hasProt) prot else null,
            kcal = if (hasKcal) kcal else null
        )
    }

    fun add(more: List<MealItem>) { items = mergeItems(items, more) }

    fun applyPicked(picked: PickedEntry) {
        if (items.isEmpty() && picked.name.isNotBlank()) {
            if (mealName.isBlank()) mealName = picked.name
            if (templateId.isEmpty() && picked.templateId.isNotEmpty()) templateId = picked.templateId
        }
        add(picked.items)
    }

    fun applyPhoto(newItems: List<MealItem>, found: List<RecognizedFood>, fileName: String? = null) {
        val slotKey = fileName ?: "__default__"
        val prevForSlot = photoItemsByFile[slotKey].orEmpty()
        val prevKeysForSlot = prevForSlot.mapTo(HashSet()) { FoodSearch.fold(it.name) }
        val otherKeys = photoItemsByFile.filterKeys { it != slotKey }.values.flatten()
            .mapTo(HashSet()) { FoodSearch.fold(it.name) }
        val kept = items.filter { item ->
            item !in prevForSlot && (FoodSearch.fold(item.name) !in prevKeysForSlot || FoodSearch.fold(item.name) in otherKeys)
        }
        items = mergeItems(kept, newItems)
        val updatedMap = photoItemsByFile + (slotKey to newItems)
        photoItemsByFile = updatedMap
        val nextOrigins = recognizedOrigins.toMutableMap()
        for (i in newItems.indices) {
            val k = FoodSearch.fold(newItems[i].name)
            found.getOrNull(i)?.let { nextOrigins[k] = it.name }
        }
        photoItemKeys = updatedMap.values.flatten().mapTo(HashSet()) { FoodSearch.fold(it.name) }
        recognizedOrigins = nextOrigins
    }
}

/** Neuer, leerer Entwurf fuer jetzt. */
internal fun newDraft(vm: JournalViewModel): MealDraft =
    MealDraft(Editing.MealEdit(de.glucobridge.domain.Meal(vm.newId(), System.currentTimeMillis(), emptyList()), null, true))

/**
 * Die Seite "Neu". [onSaved] = etwas wurde gespeichert (der Verlauf zeigt es); [onClose] = der Entwurf ist erledigt
 * oder verworfen und soll durch einen frischen ersetzt (bzw. bei externer Bearbeitung/Nachtrag beendet) werden.
 */
@Composable
internal fun NewTab(
    vm: JournalViewModel,
    journal: Journal,
    draft: MealDraft,
    isExternal: Boolean = false,
    triggerPhotoSeq: Int = 0,
    triggerScanSeq: Int = 0,
    onPhotoTriggered: () -> Unit = {},
    onScanTriggered: () -> Unit = {},
    onSaved: () -> Unit,
    onClose: () -> Unit,
    onRepeat: (Meal) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val editing = !draft.edit.isNew
    val scanUi by vm.scanUi.collectAsStateWithLifecycle()
    var showTime by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    /** null = geschlossen, true = Favoriten-Vorfilter, false = "Alle" (gesamte Suche). */
    var pickerMode by remember { mutableStateOf<Boolean?>(null) }
    var more by remember { mutableStateOf(false) }
    // Zutat, deren Menge gerade abgefragt wird, bevor sie in die Mahlzeit kommt.
    var pending by remember { mutableStateOf<MealItem?>(null) }
    var pendingFood by remember { mutableStateOf<Food?>(null) }
    var pendingIsNew by remember { mutableStateOf(false) }
    var finishWeighFood by remember { mutableStateOf<Food?>(null) }
    var potPickTemplate by remember { mutableStateOf<MealTemplate?>(null) }
    var doseEdit by remember { mutableStateOf<Editing.DoseEdit?>(null) }
    var activityDialog by remember { mutableStateOf<ActivityEvent?>(null) }
    var noteDialog by remember { mutableStateOf<JournalNote?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val nowTick by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(30_000L) }
    }
    val time = if (draft.timeIsNow) nowTick else draft.pickedTime
    val sharedDraft by vm.sharedDraft.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.warmupPhoto() }

    // Live-Uebernahme von Watch-Entwuerfen (z. B. beim schrittweisen Einsprechen/Wiegen in der Kueche)
    LaunchedEffect(sharedDraft, editing) {
        if (editing) return@LaunchedEffect
        val sd = sharedDraft
        if (sd == null) {
            if (draft.syncedDraftId.isNotBlank()) {
                draft.items = emptyList()
                draft.syncedDraftId = ""
                draft.syncedRev = 0
                draft.sheet = false
                onClose()
            }
            return@LaunchedEffect
        }
        if (sd.origin == "PHONE") return@LaunchedEffect
        if (sd.draftId != draft.syncedDraftId || sd.rev > draft.syncedRev) {
            draft.syncedDraftId = sd.draftId
            draft.syncedRev = sd.rev
            draft.items = sd.items.map {
                MealItem(it.name, it.grams, it.carbsPer100g, it.foodId, cooked = it.cooked)
            }
            draft.scale = 1f
            if (sd.title.isNotBlank()) draft.mealName = sd.title
            if (sd.templateId.isNotBlank()) draft.templateId = sd.templateId
        }
    }

    LaunchedEffect(draft.items, draft.scale, draft.mealName, draft.templateId, editing) {
        if (!editing && draft.edit.isNew && draft.items.isNotEmpty()) {
            vm.publishPhoneDraft(draft)
        }
    }

    fun pick(food: Food) {
        val useCooked = food.hasCookConversion() && food.defaultCooked
        pendingFood = food
        pendingIsNew = false
        pending = MealItem(
            food.name,
            if (food.portionGrams > 0.0) food.portionGrams else 100.0,
            food.effectiveCarbsPer100g(useCooked),
            food.id,
            cooked = useCooked
        )
    }

    fun handlePicked(picked: PickedEntry) {
        if (picked.potTemplate != null) {
            potPickTemplate = picked.potTemplate
            return
        }
        val first = draft.isEmpty
        draft.applyPicked(picked)
        if (first) { draft.step = 0; draft.sheet = true }
    }

    LaunchedEffect(scanUi.seq) {
        val tpl = scanUi.template
        if (tpl != null && scanUi.target == "new") {
            vm.consumeScanResult()
            handlePicked(
                PickedEntry(
                    items = tpl.items,
                    name = tpl.name,
                    templateId = tpl.id,
                    potTemplate = tpl.takeIf { it.isPotRecipe }
                )
            )
        } else {
            val food = scanUi.food
            if (food != null && scanUi.target == "new") {
                vm.consumeScanResult()
                pick(food)
            }
        }
    }

    LaunchedEffect(triggerScanSeq) {
        if (triggerScanSeq > 0) {
            onScanTriggered()
            scanFood(context, vm, "new")
        }
    }

    fun commitPending(saved: MealItem, openSheet: Boolean, nextStep: Int, keepSearch: Boolean = false) {
        val ext = pendingFood?.takeIf { it.id.isEmpty() }
        pending = null
        pendingFood = null
        pendingIsNew = false
        if (!keepSearch) searching = false
        if (ext != null && saved.foodId.isEmpty() && ext.name.equals(saved.name, ignoreCase = true)) {
            scope.launch {
                val adopted = vm.adoptFood(
                    ext.copy(
                        name = saved.name,
                        carbsPer100g = if (saved.cooked && ext.hasCookConversion()) ext.carbsPer100g else saved.carbsPer100g,
                        defaultCooked = if (ext.hasCookConversion()) saved.cooked else ext.defaultCooked
                    )
                )
                draft.add(listOf(saved.copy(foodId = adopted.id)))
                if (openSheet) { draft.step = nextStep; draft.sheet = true }
            }
        } else {
            draft.add(listOf(saved))
            if (openSheet) { draft.step = nextStep; draft.sheet = true }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        editing -> "Mahlzeit bearbeiten"
                        isExternal -> "Mahlzeit nachtragen"
                        else -> "Eintragen"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { showTime = !showTime }) {
                    Text(
                        if (showTime) "Fertig ▴"
                        else "${if (draft.timeIsNow) "Jetzt" else dayLabel(time)}, ${clock(time)} ▾"
                    )
                }
            }
            if (showTime) {
                Spacer(Modifier.height(6.dp))
                TimeRow(
                    time = time,
                    isNow = draft.timeIsNow,
                    onSelectNow = { draft.pickedTime = System.currentTimeMillis(); draft.timeIsNow = true },
                    onChange = { draft.pickedTime = it; draft.timeIsNow = false }
                )
                Spacer(Modifier.height(6.dp))
            }

            // --- Mahlzeit ---
            if (!editing && draft.syncedDraftId.isNotBlank() && draft.items.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                draft.title,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "${draft.items.size} Zutaten · ${num(draft.scaled.sumOf { it.carbs })} g KH (mit Uhr synchron)",
                                style = MaterialTheme.typography.bodySmall,
                                color = muted
                            )
                        }
                        TextButton(onClick = { draft.step = 0; draft.sheet = true }) { Text("Öffnen") }
                        TextButton(onClick = { vm.clearSharedDraft(); onClose() }) { Text("Verwerfen") }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mahlzeit", style = MaterialTheme.typography.titleSmall, color = muted, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    pendingFood = null; pendingIsNew = false; pending = MealItem.plainCarbs(0.0)
                }) { Text("nur Kohlenhydrate") }
            }
            // Erkanntes landet direkt in der Mahlzeit - jede Zutat mit ihrem besten Treffer, Schaetzungen rot - und
            // das Blatt klappt auf, damit die Schaetzungen gleich geprueft werden.
            PhotoBar(vm, draft.edit.meal.id, triggerCameraSeq = triggerPhotoSeq, onCameraTriggered = onPhotoTriggered, onFound = { found, fileName ->
                if (found.dish.isNotEmpty() && draft.dishName.isBlank()) draft.dishName = found.dish
                scope.launch {
                    draft.applyPhoto(vm.itemsFor(found.foods), found.foods, fileName)
                    draft.step = 0
                    draft.sheet = true
                }
            }) { photoLabel, busy, takePhoto ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EntryTile(0, photoLabel, "Teller oder Zutat", true, Modifier.weight(1f), enabled = !busy, onClick = takePhoto)
                    EntryTile(1, "Favoriten", "Gerichte, Gegessenes", false, Modifier.weight(1f)) { pickerMode = true }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EntryTile(2, "Strichcode", "verpacktes Produkt", false, Modifier.weight(1f), enabled = !scanUi.busy) {
                        scanFood(context, vm, "new")
                    }
                    EntryTile(3, if (searching) "Suche schließen" else "Suchen", "eigene, BLS, online", false, Modifier.weight(1f)) {
                        searching = !searching; vm.clearScanMessage()
                    }
                }
            }
            if (scanUi.busy && scanUi.target == "new") {
                Text("Frage Strichcode ab …", style = MaterialTheme.typography.bodySmall, color = muted)
            }
            val scanErr = if (scanUi.target == "new" && !scanUi.busy) scanUi.message else null
            scanErr?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val scanInfo = if (scanUi.target == "new" && !scanUi.busy) scanUi.info else null
            scanInfo?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            if (searching) FoodSearchPanel(vm, journal, onPick = { pick(it) }, onNew = {
                pendingFood = null; pendingIsNew = true; pending = MealItem(it, 0.0, 0.0)
            })

            // --- Ohne Mahlzeit: Bolus, Basal, und unter "Mehr" Bewegung und Notiz ---
            if (!editing && !searching) {
                Spacer(Modifier.height(14.dp))
                Text("Ohne Mahlzeit", style = MaterialTheme.typography.titleSmall, color = muted)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SlimTile(4, "Bolus", Modifier.weight(1f)) {
                        doseEdit = Editing.DoseEdit(InsulinDose(vm.newId(), draft.time, 0.0, InsulinKind.BOLUS), true)
                    }
                    SlimTile(5, "Basal", Modifier.weight(1f)) {
                        doseEdit = Editing.DoseEdit(InsulinDose(vm.newId(), draft.time, 0.0, InsulinKind.BASAL), true)
                    }
                    SlimTile(6, "Mehr", Modifier.weight(1f), selected = more) { more = !more }
                }
                if (more) {
                    Spacer(Modifier.height(8.dp))
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 14.dp)) {
                            ListRow("Bewegung", "von Hand – die Uhr trägt selbst ein", "") {
                                val at = draft.time
                                activityDialog = ActivityEvent(vm.newId(), at - 30 * 60_000L, at, "")
                            }
                            HorizontalDivider()
                            ListRow("Notiz", "freier Text oder Ausnahme (Alkohol, Krankheit …)", "") { noteDialog = JournalNote(vm.newId(), draft.time, "") }
                        }
                    }
                }
            }

            // --- Offene Rohgewichte (noch auf dem Herd -> nach dem Kochen fertigwiegen) ---
            val pendingRawFoods = remember(journal.foods) {
                journal.foods.filter { (it.pendingRawGrams ?: 0.0) > 0.0 }
            }
            if (!editing && !searching && pendingRawFoods.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "Rohgewicht gemerkt (${pendingRawFoods.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Nach dem Kochen fertigwiegen – Faktor wird gespeichert und die Position direkt auf „Gekocht“ geöffnet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = muted
                        )
                        Spacer(Modifier.height(6.dp))
                        pendingRawFoods.forEachIndexed { idx, f ->
                            if (idx > 0) HorizontalDivider()
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        "${num(f.pendingRawGrams ?: 0.0)} g roh · ${num(f.carbsPer100g)} g KH/100 g",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = muted
                                    )
                                }
                                OutlinedButton(
                                    onClick = { finishWeighFood = f },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) { Text("Fertigwiegen") }
                                TextButton(
                                    onClick = { vm.clearPendingRawWeight(f.id) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) { Text("✕") }
                            }
                        }
                    }
                }
            }

            // --- Favoriten zur Uhrzeit und zuletzt Gegessenes ---
            if (!searching) {
                Spacer(Modifier.height(12.dp))
                StartFavorites(vm, journal, time, add = { picked -> handlePicked(picked) }, onBrowse = { pickerMode = false })
            }
            if (editing || isExternal) {
                TextButton(onClick = onClose) { Text(if (editing) "Bearbeiten abbrechen" else "Nachtragen abbrechen") }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Die Mahlzeit-Leiste: das zugeklappte Blatt. Nur da, wenn die Mahlzeit etwas enthaelt.
        if (!draft.isEmpty) MealBar(draft) { draft.sheet = true }
    }

    pickerMode?.let { favOnly ->
        FavoritePicker(journal, initialOnlyFavorites = favOnly, vm = vm, onPick = { picked ->
            pickerMode = null
            handlePicked(picked)
        }, onDismiss = { pickerMode = null })
    }

    val missedCode = if (scanUi.target == "new" && !scanUi.busy) scanUi.missedBarcode else null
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
                    val item = MealItem(
                        resolved.name,
                        grams,
                        resolved.effectiveCarbsPer100g(useCooked),
                        resolved.id,
                        cooked = useCooked
                    )
                    draft.add(listOf(item))
                    draft.step = 0
                    draft.sheet = true
                } else {
                    pick(resolved)
                }
            },
            onDismiss = { vm.consumeMissedBarcode() }
        )
    }

    potPickTemplate?.let { tpl ->
        PotPortionDialog(
            template = tpl,
            journal = journal,
            onPickPortion = { portionItem, portionGrams ->
                val first = draft.isEmpty
                draft.applyPicked(PickedEntry(listOf(portionItem), tpl.name, tpl.id))
                potPickTemplate = null
                if (tpl.defaultPortionGrams == null) vm.updateTemplatePortion(tpl.id, portionGrams)
                if (first) { draft.step = 0; draft.sheet = true }
            },
            onPickRawItems = {
                val first = draft.isEmpty
                draft.applyPicked(PickedEntry(tpl.items, tpl.name, tpl.id))
                potPickTemplate = null
                if (first) { draft.step = 0; draft.sheet = true }
            },
            onDismiss = { potPickTemplate = null }
        )
    }

    // Menge einer neu gewaehlten Zutat abfragen; direkt weiter zur Mahlzeit/Bolus oder weitere Zutat suchen.
    pending?.let { item ->
        val food = journal.foods.firstOrNull { it.id == item.foodId } ?: pendingFood
        ItemDialog(
            initial = item, portionName = food?.portionName ?: "", portionGrams = food?.portionGrams ?: 0.0, vm = vm,
            initialFood = food,
            isNewFood = pendingIsNew,
            quickSaveLabel = if (item.isPlainCarbs) "Zur Mahlzeit / Bolus" else "Zur Mahlzeit",
            onQuickSave = { saved -> commitPending(saved, openSheet = true, nextStep = if (saved.isPlainCarbs) 1 else 0) },
            onSave = { saved -> commitPending(saved, openSheet = false, nextStep = 0, keepSearch = !saved.isPlainCarbs) },
            onDismiss = {
                if (pendingFood?.pendingRawGrams != null || (pendingFood?.id?.isNotEmpty() == true && journal.foods.any { (it.pendingRawGrams ?: 0.0) > 0.0 })) {
                    searching = false
                }
                pending = null; pendingFood = null; pendingIsNew = false
            }
        )
    }

    finishWeighFood?.let { f ->
        CookWeighDialog(
            foodName = f.name,
            rawCarbsPer100g = f.carbsPer100g,
            currentFactor = f.cookFactor,
            currentRawGrams = f.cookRawGrams,
            currentCookedGrams = f.cookPreparedGrams,
            pendingRawGrams = f.pendingRawGrams,
            estimate = remember(f.name, f.carbsPer100g) {
                de.glucobridge.domain.CookingEstimator.estimate(f.name, f.carbsPer100g)
            },
            hasSavedConversion = f.hasCookConversion(),
            vm = vm,
            onSaveFactor = { factor, rawGrams, cookedGrams ->
                scope.launch {
                    val updated = vm.saveFoodCookFactor(
                        food = f,
                        factor = factor,
                        rawGrams = rawGrams,
                        cookedGrams = cookedGrams,
                        setDefaultCooked = true
                    )
                    finishWeighFood = null
                    pick(updated)
                }
            },
            onSavePendingRaw = { rawGrams ->
                scope.launch {
                    vm.savePendingRawWeight(f, rawGrams)
                    finishWeighFood = null
                }
            },
            onDismiss = { finishWeighFood = null }
        )
    }

    if (draft.sheet) MealSheet(
        vm = vm,
        journal = journal,
        draft = draft,
        onSaved = {
            if (!editing) vm.clearSharedDraft()
            onSaved()
        },
        onDiscard = {
            if (!editing) vm.clearSharedDraft()
            onClose()
        },
        onRepeat = onRepeat
    )

    doseEdit?.let { e -> DoseSheet(vm, journal, e) { changed -> doseEdit = null; if (changed) onSaved() } }
    noteDialog?.let { note ->
        NoteDialog(note, isNew = true, onSave = { vm.saveNote(it); noteDialog = null; onSaved() }, onDelete = { noteDialog = null }, onDismiss = { noteDialog = null })
    }
    activityDialog?.let { event ->
        ActivityDialog(event, isNew = true, onSave = { vm.saveActivity(it); activityDialog = null; onSaved() }, onDelete = { activityDialog = null }, onDismiss = { activityDialog = null })
    }
}

/** Die Mahlzeit-Leiste am unteren Rand: Zahl der Zutaten, Summe, und der Griff zum Aufklappen. */
@Composable
private fun MealBar(draft: MealDraft, onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val carbs = draft.scaled.sumOf { it.carbs }
    val n = draft.items.size
    Surface(
        onClick = onOpen, color = c.primary, contentColor = c.onPrimary, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${draft.title} · $n ${if (n == 1) "Zutat" else "Zutaten"}", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                Text("${num(carbs)} g KH", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Text("Ansehen", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.width(6.dp))
            EntryIcon(7, 22.dp)
        }
    }
}

@Composable
internal fun rememberSheetScrollBlocker(): NestedScrollConnection = remember {
    object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            Offset(0f, available.y)

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
            Velocity(0f, available.y)
    }
}

/**
 * Das Mahlzeit-Blatt: Schritt 0 die Zutaten, Schritt 1 der Abschluss mit Bolus. Ziehen am Griff/Kopf oder "Minimieren"
 * klappt es zu - der Inhalt scrollt ruckelfrei ohne mit dem Schliessen zu kollidieren.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MealSheet(vm: JournalViewModel, journal: Journal, draft: MealDraft, onSaved: () -> Unit, onDiscard: () -> Unit, onRepeat: (Meal) -> Unit) {
    ModalBottomSheet(
        onDismissRequest = { draft.sheet = false; draft.step = 0 },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        if (draft.step == 0) MealList(vm, journal, draft, onDiscard, onRepeat) else MealFinish(vm, journal, draft, onSaved)
    }
}

/** Schritt 0: die Zutaten - abwaehlen, aendern, Portion, als Gericht merken; dann "Weiter". */
@Composable
private fun MealList(vm: JournalViewModel, journal: Journal, draft: MealDraft, onDiscard: () -> Unit, onRepeat: (Meal) -> Unit) {
    val edit = draft.edit
    val scope = rememberCoroutineScope()
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var nameDialog by remember { mutableStateOf(false) }
    var weightDialog by remember { mutableStateOf(false) }
    var potDialog by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val sheetCameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) vm.onPhotoCaptured(edit.meal.id)
    }
    var showName by remember { mutableStateOf(draft.mealName.isNotBlank()) }
    var showNote by remember { mutableStateOf(draft.note.isNotBlank()) }
    var showTime by remember { mutableStateOf(false) }
    var staleUpdates by remember(draft.edit.meal.id) { mutableStateOf<List<JournalViewModel.FreshnessResult.Updated>>(emptyList()) }
    var staleOffline by remember(draft.edit.meal.id) { mutableStateOf(false) }
    var checkedFoodIds by remember(draft.edit.meal.id) { mutableStateOf<Set<String>>(emptySet()) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val items = draft.items
    val scaled = draft.scaled
    val carbs = scaled.sumOf { it.carbs }
    val estimated = scaled.filter { it.isEstimated }.sumOf { it.carbs }
    val itemFoodIds = remember(items) { items.map { it.foodId }.filter { it.isNotEmpty() }.distinct().sorted() }
    val scrollBlocker = rememberSheetScrollBlocker()

    if (edit.isNew) {
        LaunchedEffect(edit.meal.id, itemFoodIds) {
            val foodsById = journal.foods.associateBy { it.id }
            val toCheck = itemFoodIds.filter { it !in checkedFoodIds }
                .mapNotNull { foodsById[it] }
                .filter { vm.isFoodStale(it) }
            if (toCheck.isEmpty()) return@LaunchedEffect
            checkedFoodIds = checkedFoodIds + toCheck.map { it.id }
            val updates = ArrayList<JournalViewModel.FreshnessResult.Updated>()
            var sawOffline = false
            for (f in toCheck) {
                when (val res = vm.refreshFoodIfStale(f)) {
                    is JournalViewModel.FreshnessResult.Updated -> updates.add(res)
                    is JournalViewModel.FreshnessResult.Offline -> sawOffline = true
                    is JournalViewModel.FreshnessResult.Unchanged, JournalViewModel.FreshnessResult.Fresh -> Unit
                }
            }
            if (updates.isNotEmpty()) staleUpdates = (staleUpdates + updates).distinctBy { it.updated.id }
            if (sawOffline) staleOffline = true
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    draft.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    modifier = Modifier.clickable { showName = !showName }
                )
                Spacer(Modifier.height(2.dp))
                Surface(
                    onClick = { showTime = !showTime },
                    shape = RoundedCornerShape(8.dp),
                    color = if (showTime) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                ) {
                    Text(
                        if (showTime) "Zeit fertig ▴"
                        else "${if (draft.timeIsNow) "Jetzt" else dayLabel(draft.time)}, ${clock(draft.time)} ▾",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (showTime) MaterialTheme.colorScheme.onSecondaryContainer else muted,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            TextButton(onClick = { draft.sheet = false }) { Text("Minimieren") }
        }
        if (showTime) {
            Spacer(Modifier.height(6.dp))
            TimeRow(
                time = draft.time,
                isNow = draft.timeIsNow,
                onSelectNow = { draft.pickedTime = System.currentTimeMillis(); draft.timeIsNow = true },
                onChange = { draft.pickedTime = it; draft.timeIsNow = false }
            )
            Spacer(Modifier.height(6.dp))
        }
        Column(Modifier.weight(1f, fill = false).nestedScroll(scrollBlocker).verticalScroll(rememberScrollState())) {
            MealPhotoPreview(
                vm = vm,
                mealId = edit.meal.id,
                onAddCamera = {
                    runCatching { sheetCameraLauncher.launch(vm.prepareCameraCapture(edit.meal.id, addAnother = true)) }
                }
            )
            if (showName) {
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = draft.mealName,
                    onValueChange = { draft.mealName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Name der Mahlzeit (optional)") }
                )
            }
            scaled.forEachIndexed { i, item ->
                ItemRow(
                    item, checked = true,
                    onCheck = {
                        val rawItem = items.getOrNull(i) ?: item
                        draft.parked = draft.parked + rawItem
                        draft.items = items.filterIndexed { k, _ -> k != i }
                    },
                    onClick = {
                        if (draft.scale != 1f) {
                            draft.items = draft.scaled
                            draft.scale = 1f
                        }
                        editIndex = i
                    }
                )
                HorizontalDivider()
            }
            draft.parked.forEachIndexed { i, item ->
                ItemRow(item, checked = false, onCheck = { draft.parked = draft.parked.filterIndexed { k, _ -> k != i }; draft.items = items + item }, onClick = {})
                HorizontalDivider()
            }
            if (items.isEmpty()) Text("Keine Zutat zählt mit – eine anhaken oder eine hinzufügen.", style = MaterialTheme.typography.bodyMedium, color = muted)

            // Aehnelt die Liste einem gespeicherten Gericht? Dann anbieten: ganz ersetzen oder nur das Fehlende ergaenzen.
            if (items.isNotEmpty()) {
                val similar = remember(items, journal.templates, draft.dishName) { Favorites.similar(items, journal.templates, draft.dishName) }
                similar?.takeIf { it.dish.id != draft.notSimilar }?.let { s ->
                    Spacer(Modifier.height(8.dp))
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Ähnlich wie dein Gericht „${s.dish.name}“ (${s.common} von ${s.of} gleich, ${num(s.dish.carbs)} g KH)", style = MaterialTheme.typography.bodyMedium)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    draft.notSimilar = s.dish.id
                                    draft.items = s.dish.items
                                    draft.mealName = s.dish.name
                                    draft.templateId = s.dish.id
                                }) { Text("Ersetzen") }
                                if (s.missing.isNotEmpty()) OutlinedButton(onClick = { draft.notSimilar = s.dish.id; draft.add(s.missing) }) { Text("Fehlendes ergänzen") }
                                TextButton(onClick = { draft.notSimilar = s.dish.id }) { Text("Nein") }
                            }
                        }
                    }
                }
            }

            if (items.isNotEmpty()) {
                if (staleUpdates.isNotEmpty()) {
                    val byId = staleUpdates.associateBy { it.updated.id }
                    Spacer(Modifier.height(8.dp))
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Aktualisierte Nährwerte (über 3 Monate alt):", style = small, fontWeight = FontWeight.Bold)
                            staleUpdates.forEach { u ->
                                Text("• ${u.updated.name}: ${num(u.old.carbsPer100g)} → ${num(u.updated.carbsPer100g)} g KH/100 g", style = small)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    draft.items = draft.items.map { item ->
                                        val upd = byId[item.foodId]?.updated
                                        if (upd != null) item.copy(carbsPer100g = upd.carbsPer100g) else item
                                    }
                                    staleUpdates = emptyList()
                                }) { Text("Werte übernehmen") }
                                TextButton(onClick = { staleUpdates = emptyList() }) { Text("Alte behalten") }
                            }
                        }
                    }
                } else if (staleOffline) {
                    Spacer(Modifier.height(6.dp))
                    Text("Offline – gespeicherte Nährwerte werden verwendet.", style = small, color = muted)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Portion", style = small, color = muted)
                    listOf(0.5f to "½", 0.75f to "¾", 1f to "1", 1.5f to "1½", 2f to "2").forEach { (f, label) ->
                        FilterChip(selected = draft.scale == f, onClick = { draft.scale = f }, label = { Text(label) })
                    }
                    val weight = Favorites.totalWeight(scaled)
                    if (weight > 0.0) OutlinedButton(onClick = { weightDialog = true }) { Text("Gesamt ${num(weight)} g ändern") }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Zuklappen und weitersuchen - die Mahlzeit bleibt in der Leiste.
                OutlinedButton(onClick = { draft.sheet = false }, modifier = Modifier.weight(1f)) { Text("+ Zutat") }
                val hasPotOnly = items.isNotEmpty() && items.all { it.isPotPortion }
                val canSharePot = items.isNotEmpty() && (items.any { !it.carbsOnly } || draft.potSourceItems != null)
                if (canSharePot) {
                    OutlinedButton(onClick = { potDialog = true }, modifier = Modifier.weight(1f)) {
                        Text(if (draft.potSourceItems != null) "Topf anpassen" else "Topf teilen", maxLines = 1)
                    }
                }
                if (!hasPotOnly && items.isNotEmpty() && (draft.templateId.isEmpty() || draft.scale != 1f || items != edit.meal.items)) {
                    OutlinedButton(onClick = { nameDialog = true }, modifier = Modifier.weight(1f)) {
                        Text(if (draft.templateName.isBlank()) "Als Gericht" else draft.templateName, maxLines = 1)
                    }
                }
            }

            if (showNote) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = draft.note, onValueChange = { draft.note = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Notiz") })
            }
            // Naehrwerte (Zucker, Ballaststoffe, Fett, Eiweiss, FPE, kcal) live aus Zutaten oder gespeicherter Mahlzeit.
            val foodsById = remember(journal.foods) { journal.foods.associateBy { it.id } }
            val templatesById = remember(journal.templates) { journal.templates.associateBy { it.id } }
            val nut = remember(scaled, foodsById, templatesById, draft.potYields, edit.meal) {
                draft.resolveNutrition(scaled, foodsById, templatesById, edit.meal)
            }
            val extras = listOfNotNull(
                nut.sugar?.let { s -> "davon Zucker ${num(s)} g" + (nut.sugarSharePct?.let { " ($it %)" } ?: "") },
                nut.fiber?.let { "Ballaststoffe ${num(it)} g" },
                nut.fat?.let { "Fett ${num(it)} g" },
                nut.protein?.let { "Eiweiß ${num(it)} g" },
                nut.fpe?.takeIf { it >= 0.1 }?.let { "${num(it)} FPE" },
                nut.kcal?.let { "${num(it)} kcal" }
            )
            if (extras.isNotEmpty()) Text(extras.joinToString(" · "), style = small, color = muted)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!showName) TextButton(onClick = { showName = true }) { Text("+ Name") }
                if (!showNote) TextButton(onClick = { showNote = true }) { Text("+ Notiz") }
                if (!edit.isNew) {
                    TextButton(onClick = { draft.sheet = false; onRepeat(edit.meal) }) { Text("Nochmal (jetzt)") }
                    TextButton(onClick = { confirmDelete = true }) { Text("Mahlzeit löschen", color = MaterialTheme.colorScheme.error) }
                }
            }
        }

        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text("Summe", style = small, color = muted)
                Text("${num(carbs)} g KH", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if (estimated > 0.0) Text("davon ${num(estimated)} g geschätzt", style = small, color = MaterialTheme.colorScheme.error)
            }
            OutlinedButton(onClick = {
                if (draft.items.isNotEmpty() || edit.meal.photo.isNotBlank() || draft.photoItemsByFile.isNotEmpty()) {
                    confirmDiscard = true
                } else {
                    if (edit.isNew) vm.deletePhoto(edit.meal.id)
                    draft.sheet = false
                    onDiscard()
                }
            }) { Text("Verwerfen") }
            Button(enabled = scaled.isNotEmpty(), onClick = { draft.step = 1 }) { Text("Weiter") }
        }
        Spacer(Modifier.height(16.dp))
    }

    editIndex?.let { index ->
        items.getOrNull(index)?.let { current ->
            val food = journal.foods.firstOrNull { it.id == current.foodId }
            ItemDialog(
                initial = current, portionName = food?.portionName ?: "", portionGrams = food?.portionGrams ?: 0.0, vm = vm,
                initialFood = food,
                onDelete = { draft.items = items.filterIndexed { k, _ -> k != index }; editIndex = null },
                onReassign = { picked ->
                    val origin = draft.recognizedOrigins[FoodSearch.fold(current.name)]
                    if (origin != null) vm.learnPhotoAlias(origin, picked)
                    else if (picked.id.isEmpty()) scope.launch { vm.adoptFood(picked) }
                },
                onSave = { saved ->
                    val oldKey = FoodSearch.fold(current.name)
                    val newKey = FoodSearch.fold(saved.name)
                    if (oldKey in draft.photoItemKeys) draft.photoItemKeys = draft.photoItemKeys + newKey
                    draft.recognizedOrigins[oldKey]?.let { origin ->
                        draft.recognizedOrigins = draft.recognizedOrigins + (newKey to origin)
                    }
                    draft.items = items.mapIndexed { k, old -> if (k == index) saved else old }
                    editIndex = null
                },
                onDismiss = { editIndex = null }
            )
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Entwurf verwerfen?") },
            text = { Text("Aktuelle Zutaten und Fotos dieser noch nicht gespeicherten Eingabe verwerfen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    if (edit.isNew) vm.deletePhoto(edit.meal.id)
                    draft.sheet = false
                    onDiscard()
                }) { Text("Verwerfen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Zurück") } }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Mahlzeit löschen?") },
            text = { Text("„${draft.title}“ (${num(carbs)} g KH) und verknüpften Bolus endgültig entfernen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.deleteMeal(edit.meal.id, edit.dose?.id)
                    draft.sheet = false
                    onDiscard()
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }

    if (nameDialog) {
        var name by remember { mutableStateOf(draft.templateName.ifBlank { draft.title.takeIf { it != "Mahlzeit" } ?: Favorites.autoName(items) }) }
        var tags by remember { mutableStateOf(draft.templateTags ?: setOf(Favorites.tagAt(draft.time, journal.therapy))) }
        val matchingDish = remember(name, draft.templateId, journal.templates) {
            journal.templates.firstOrNull { it.id == draft.templateId }
                ?: journal.templates.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        }
        AlertDialog(
            onDismissRequest = { nameDialog = false },
            title = { Text("Als Gericht merken") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name des Gerichts") })
                    Spacer(Modifier.height(8.dp))
                    Text("Passt zu (für die Favoriten auf „Neu“)", style = small, color = muted)
                    TagChips(tags) { tags = tags.toggled(it) }
                    if (matchingDish != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "„${matchingDish.name}“ existiert bereits – bestehendes Gericht aktualisieren oder neu anlegen?",
                            style = small, color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirmButton = {
                if (matchingDish != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            draft.templateName = name.trim()
                            draft.templateTags = tags
                            draft.updateTemplateId = null
                            nameDialog = false
                        }) { Text("Als neu") }
                        TextButton(onClick = {
                            draft.templateName = name.trim()
                            draft.templateTags = tags
                            draft.updateTemplateId = matchingDish.id
                            nameDialog = false
                        }) { Text("Aktualisieren") }
                    }
                } else {
                    TextButton(onClick = {
                        draft.templateName = name.trim()
                        draft.templateTags = tags
                        draft.updateTemplateId = null
                        nameDialog = false
                    }) { Text("Übernehmen") }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    draft.templateName = ""
                    draft.templateTags = null
                    draft.updateTemplateId = null
                    nameDialog = false
                }) { Text("Nicht merken") }
            }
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
                    Text("Alle Mengen werden im gleichen Verhältnis angepasst – etwa wenn der Teller gewogen wurde.", style = small, color = muted)
                }
            },
            confirmButton = {
                TextButton(enabled = (total ?: 0.0) > 0.0, onClick = {
                    draft.items = Favorites.scaleTo(scaled, total ?: 0.0)
                    draft.scale = 1f
                    weightDialog = false
                }) { Text("Übernehmen") }
            },
            dismissButton = { TextButton(onClick = { weightDialog = false }) { Text("Abbrechen") } }
        )
    }
    if (potDialog) {
        val currentTpl = journal.templates.firstOrNull { it.id == draft.templateId }
            ?: items.firstNotNullOfOrNull { it.potTemplateId?.let { tid -> journal.templates.firstOrNull { t -> t.id == tid } } }
        val sourceItems = draft.potSourceItems
            ?: currentTpl?.takeIf { items.all { item -> item.isPotPortion } }?.items
            ?: scaled
        PotDividerDialog(
            items = sourceItems,
            journal = journal,
            initialName = draft.mealName.ifBlank { draft.templateName.ifBlank { draft.dishName } },
            initialTemplate = currentTpl,
            defaultTag = Favorites.tagAt(draft.time, journal.therapy),
            onApply = { portionItem, yieldNut, saveTemplate ->
                scope.launch {
                    val finalItem = if (saveTemplate != null) {
                        val savedTpl = vm.savePotTemplate(saveTemplate)
                        draft.templateId = savedTpl.id
                        draft.templateName = ""
                        draft.templateTags = null
                        draft.updateTemplateId = null
                        vm.recordFinishedPot(
                            name = portionItem.name.ifBlank { savedTpl.name },
                            carbsPer100g = yieldNut.carbsPer100g,
                            netGrams = yieldNut.yieldGrams,
                            scoopedGrams = portionItem.grams,
                            templateId = savedTpl.id
                        )
                        portionItem.copy(foodId = MealItem.potRef(savedTpl.id))
                    } else {
                        draft.potYields = draft.potYields + (FoodSearch.fold(portionItem.name) to yieldNut)
                        vm.recordFinishedPot(
                            name = portionItem.name.ifBlank { "Topf" },
                            carbsPer100g = yieldNut.carbsPer100g,
                            netGrams = yieldNut.yieldGrams,
                            scoopedGrams = portionItem.grams
                        )
                        portionItem
                    }
                    draft.potSourceItems = sourceItems
                    draft.items = listOf(finalItem)
                    draft.parked = emptyList()
                    draft.scale = 1f
                    if (finalItem.name.isNotBlank()) draft.mealName = finalItem.name
                    potDialog = false
                }
            },
            onDismiss = { potDialog = false }
        )
    }
}

/**
 * Schritt 1: Abschluss. Die Summe, die Rechnung nach den eigenen Vorgaben (nur mit dem privaten Dosis-Modul) und die
 * Frage nach dem Bolus. Das Feld ist nicht vorbelegt: uebernommen wird nur, was der Nutzer antippt oder eintippt -
 * so steht keine Dosis im Tagebuch, die nicht gespritzt wurde.
 */
@Composable
private fun MealFinish(vm: JournalViewModel, journal: Journal, draft: MealDraft, onSaved: () -> Unit) {
    val edit = draft.edit
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val glucoseState by vm.glucoseState.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val time = draft.time
    val scaled = draft.scaled
    val carbs = scaled.sumOf { it.carbs }
    val doseId = remember { edit.dose?.id ?: vm.newId() }
    val suggestion = if (carbs > 0.0) vm.suggestion(carbs, time, doseId) else null
    val units = draft.units
    val followUpSum = if (draft.splitEnabled) draft.splitFollowUps.sumOf { it.units ?: 0.0 } else 0.0
    val totalPlannedUnits = (units ?: 0.0) + followUpSum
    val hasDose = (units != null && units > 0.0) || followUpSum > 0.0
    val resolvedName = draft.mealName.trim().ifBlank { draft.templateName.trim() }.ifBlank { draft.dishName }
    val foodsById = remember(journal.foods) { journal.foods.associateBy { it.id } }
    val templatesById = remember(journal.templates) { journal.templates.associateBy { it.id } }
    val nut = remember(scaled, foodsById, templatesById, draft.potYields, edit.meal) {
        draft.resolveNutrition(scaled, foodsById, templatesById, edit.meal)
    }

    LaunchedEffect(edit.meal.id) {
        if (!edit.isNew && draft.splitFollowUps.isEmpty()) {
            val existingPending = journal.plannedBoluses
                .filter { it.mealId == edit.meal.id && it.status == PlannedBolusStatus.PENDING && it.kind == PlannedBolusKind.SPLIT_BOLUS }
                .sortedBy { it.plannedTime }
            if (existingPending.isNotEmpty()) {
                draft.splitEnabled = true
                draft.splitFollowUps = existingPending.map { p ->
                    SplitDraftPart(
                        id = p.id,
                        units = p.units.takeIf { it > 0.0 },
                        delayMin = ((p.plannedTime - edit.meal.time) / 60_000L).toInt().coerceIn(15, 480),
                        reminder = true
                    )
                }
            }
        }
    }

    var showTime by remember { mutableStateOf(false) }
    val scrollBlocker = rememberSheetScrollBlocker()

    fun save(withDose: Boolean) {
        val now = System.currentTimeMillis()
        val validFollowUps = if (withDose && draft.splitEnabled) {
            draft.splitFollowUps.filter { (it.units ?: 0.0) > 0.0 }
        } else emptyList()
        val seaMinutes = draft.lead
        val mealTime = if (withDose && draft.seaForwardMode && seaMinutes > 0) {
            now + seaMinutes * 60_000L
        } else {
            draft.time
        }
        val firstDoseTime = if (withDose && draft.seaForwardMode && seaMinutes > 0) {
            now
        } else {
            mealTime - seaMinutes * 60_000L
        }
        val same = scaled == edit.meal.items
        val photoNames = vm.photos.files(edit.meal.id).joinToString(",") { it.name }.ifBlank { if (same) edit.meal.photo else "" }
        val meal = edit.meal.copy(
            time = mealTime, items = scaled, note = draft.note.trim(), name = resolvedName,
            templateId = draft.templateId,
            photo = photoNames,
            fat = nut.fat, protein = nut.protein, kcal = nut.kcal, sugar = nut.sugar, fiber = nut.fiber
        )
        val u = draft.units
        val dose = if (withDose && u != null && u > 0.0) {
            val baseNote = edit.dose?.note.orEmpty()
            val noteTxt = if (validFollowUps.isNotEmpty()) {
                val clean = if (baseNote.startsWith("Split ")) "" else baseNote
                "Split 1/${1 + validFollowUps.size}" + (if (clean.isNotBlank()) " · $clean" else "")
            } else {
                baseNote
            }
            InsulinDose(
                doseId, firstDoseTime, u, InsulinKind.BOLUS, meal.id, suggestion?.total, noteTxt
            )
        } else null

        val planned = ArrayList<PlannedBolus>()
        if (withDose && draft.seaForwardMode && seaMinutes > 0 && draft.seaTimerEnabled) {
            planned.add(
                PlannedBolus(
                    id = vm.newId(),
                    mealId = meal.id,
                    mealTitle = resolvedName.ifBlank { "Mahlzeit" },
                    kind = PlannedBolusKind.SEA_EAT,
                    plannedTime = mealTime,
                    units = 0.0,
                    partIndex = 1,
                    partTotal = 1,
                    createdAt = now,
                    penStep = journal.therapy.penStep
                )
            )
        }
        val totalParts = (if (dose != null) 1 else 0) + validFollowUps.size
        validFollowUps.forEachIndexed { idx, part ->
            val partUnits = part.units ?: return@forEachIndexed
            if (part.reminder && partUnits > 0.0) {
                planned.add(
                    PlannedBolus(
                        id = part.id.ifEmpty { vm.newId() },
                        mealId = meal.id,
                        mealTitle = resolvedName.ifBlank { "Mahlzeit" },
                        kind = PlannedBolusKind.SPLIT_BOLUS,
                        plannedTime = mealTime + part.delayMin * 60_000L,
                        units = partUnits,
                        partIndex = (if (dose != null) 2 else 1) + idx,
                        partTotal = totalParts.coerceAtLeast(1),
                        createdAt = now,
                        penStep = journal.therapy.penStep
                    )
                )
            }
        }
        vm.saveMealWithPlan(
            meal = meal,
            dose = dose,
            plannedFollowUps = planned,
            replaceMealPending = !edit.isNew,
            removeDoseId = edit.dose?.id,
            templateName = draft.templateName,
            templateTags = draft.templateTags,
            updateTemplateId = draft.updateTemplateId
        )
        draft.sheet = false
        onSaved()
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { draft.step = 0 }) { Text("‹ Zutaten") }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text(draft.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(
                    "${scaled.size} ${if (scaled.size == 1) "Zutat" else "Zutaten"}",
                    style = small, color = muted
                )
            }
            Surface(
                onClick = { showTime = !showTime },
                shape = RoundedCornerShape(8.dp),
                color = if (showTime) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
            ) {
                Text(
                    if (showTime) "Fertig ▴"
                    else "${if (draft.timeIsNow) "Jetzt" else dayLabel(time)}, ${clock(time)} ▾",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (showTime) MaterialTheme.colorScheme.onSecondaryContainer else muted,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        if (showTime) {
            Spacer(Modifier.height(6.dp))
            TimeRow(
                time = time,
                isNow = draft.timeIsNow,
                onSelectNow = { draft.pickedTime = System.currentTimeMillis(); draft.timeIsNow = true },
                onChange = { draft.pickedTime = it; draft.timeIsNow = false }
            )
            Spacer(Modifier.height(6.dp))
        }
        Column(Modifier.weight(1f, fill = false).nestedScroll(scrollBlocker).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(num(carbs), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Text("g Kohlenhydrate", style = MaterialTheme.typography.titleMedium, color = muted, modifier = Modifier.padding(bottom = 6.dp))
            }
            val macroLine = listOfNotNull(
                nut.sugar?.let { s -> "davon Zucker ${num(s)} g" + (nut.sugarSharePct?.let { " ($it %)" } ?: "") },
                nut.fiber?.let { "Ballaststoffe ${num(it)} g" },
                nut.fat?.let { "Fett ${num(it)} g" },
                nut.protein?.let { "Eiweiß ${num(it)} g" },
                nut.fpe?.takeIf { it >= 0.1 }?.let { "${num(it)} FPE" }
            )
            if (macroLine.isNotEmpty()) {
                Text(macroLine.joinToString(" · "), style = small, color = muted)
            }
            val fpeVal = nut.fpe
            if (fpeVal != null && fpeVal >= 1.5) {
                Text(
                    "Fett-/eiweißreich (${num(fpeVal)} FPE) – möglicher Spätanstieg nach 3–6 h.",
                    style = small, color = MaterialTheme.colorScheme.primary
                )
            }

            if (suggestion != null) {
                Spacer(Modifier.height(8.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        SuggestionBlock(suggestion, journal.therapy.penStep) { draft.units = it; draft.unitsKey++ }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            val safetyNow = remember(glucoseState, glucoseSettings.target.lowMgDl, time / 60_000L) {
                vm.bolusSafetyStatus()
            }
            val timingRec = remember(
                journal.episodes, journal.doses, journal.templates,
                draft.templateId, resolvedName, scaled, nut, time / 600_000L, safetyNow,
                glucoseSettings.target
            ) {
                if (edit.isNew && carbs > 0.0) {
                    BolusTimingAdvisor.recommend(
                        journal = journal,
                        templateId = draft.templateId,
                        name = resolvedName,
                        items = scaled,
                        nutrition = nut,
                        lowTarget = glucoseSettings.target.lowMgDl,
                        highTarget = glucoseSettings.target.highMgDl,
                        safety = safetyNow,
                        now = time
                    )
                } else null
            }
            if (timingRec != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(timingRec.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(timingRec.detail, style = small, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        timingRec.guardrailWarning?.let { w ->
                            Text("⚠️ $w", style = small, color = MaterialTheme.colorScheme.error)
                        }
                        if (timingRec.recommendedSeaMin != null || timingRec.recommendedSplit != null) {
                            OutlinedButton(onClick = {
                                timingRec.recommendedSeaMin?.let { sea ->
                                    draft.lead = sea
                                    draft.seaForwardMode = sea > 0 && draft.timeIsNow
                                }
                                timingRec.recommendedSplit?.takeIf { it.size >= 2 }?.let { specs ->
                                    val step = journal.therapy.penStep.takeIf { it > 0.0 } ?: 1.0
                                    val baseTotal = totalPlannedUnits.takeIf { it > 0.0 }
                                        ?: suggestion?.total?.let { ((it / step).roundToInt() * step).coerceAtLeast(step) }
                                    if (baseTotal != null && baseTotal > 0.0) {
                                        val splitAmounts = BolusSplitSpec.splitUnits(baseTotal, specs.map { it.sharePct }, step)
                                        draft.units = splitAmounts.firstOrNull()
                                        draft.unitsKey++
                                        draft.splitFollowUps = specs.drop(1).mapIndexed { idx, spec ->
                                            SplitDraftPart(
                                                id = vm.newId(),
                                                units = splitAmounts.getOrNull(idx + 1)?.takeIf { it > 0.0 } ?: step,
                                                delayMin = spec.delayMin,
                                                reminder = true
                                            )
                                        }
                                        draft.splitEnabled = true
                                    } else {
                                        draft.splitFollowUps = specs.drop(1).map { spec ->
                                            SplitDraftPart(id = vm.newId(), units = null, delayMin = spec.delayMin, reminder = true)
                                        }
                                        draft.splitEnabled = true
                                    }
                                }
                            }) { Text("Empfehlung übernehmen") }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            Text("Bolus dazu eintragen?", style = MaterialTheme.typography.titleSmall)
            androidx.compose.runtime.key(draft.unitsKey) {
                NumberField(
                    if (draft.splitEnabled) "Teil 1 (jetzt)" else "Gespritzt",
                    draft.units,
                    { draft.units = it },
                    Modifier.fillMaxWidth(),
                    "IE"
                )
            }
            if (hasDose || draft.splitEnabled) {
                Spacer(Modifier.height(6.dp))
                SeaTimingSelector(
                    leadMin = draft.lead,
                    forwardMode = draft.seaForwardMode,
                    seaTimerEnabled = draft.seaTimerEnabled,
                    mealBaseTimeMs = time,
                    onLeadChange = { m ->
                        draft.lead = m
                        if (m > 0 && edit.isNew && draft.timeIsNow) draft.seaForwardMode = true
                        if (m <= 0) draft.seaForwardMode = false
                    },
                    onForwardModeChange = { draft.seaForwardMode = it },
                    onSeaTimerChange = { draft.seaTimerEnabled = it }
                )
                Spacer(Modifier.height(6.dp))
                val cal = java.util.Calendar.getInstance().apply { timeInMillis = time }
                val minuteOfDay = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
                SplitBolusEditorSection(
                    splitEnabled = draft.splitEnabled,
                    onSplitEnabledChange = { draft.splitEnabled = it },
                    part1Units = draft.units,
                    onPart1Change = { draft.units = it; draft.unitsKey++ },
                    followUps = draft.splitFollowUps,
                    onFollowUpsChange = { draft.splitFollowUps = it },
                    penStep = journal.therapy.penStep,
                    mealTimeMs = if (draft.seaForwardMode && draft.lead > 0) System.currentTimeMillis() + draft.lead * 60_000L else time,
                    fpe = nut.fpe,
                    carbFactor = journal.therapy.carbFactorAt(minuteOfDay),
                    newPartId = { vm.newId() }
                )
                val seaHint = remember(journal.episodes, journal.doses, journal.therapy.minQuietCases, time / 3_600_000L) {
                    val cases = MealAnalysis.cases(journal).filter { it.quiet && it.leadMin != null }
                    val atMeal = cases.filter { it.leadMin in -2..4 }.mapNotNull { Episodes.outcome(it.episode)?.let { o -> o.peak - o.start } }
                    val before = cases.filter { (it.leadMin ?: 0) in 10..25 }.mapNotNull { Episodes.outcome(it.episode)?.let { o -> o.peak - o.start } }
                    val minN = journal.therapy.minQuietCases.coerceIn(1, 20)
                    if (atMeal.size >= minN && before.size >= minN) {
                        val avgAt = MealAnalysis.quantile(atMeal.sorted(), 0.5)
                        val avgBefore = MealAnalysis.quantile(before.sorted(), 0.5)
                        "Dein SEA-Vergleich: 10–25 min davor Ø Gipfel ${formatDelta(avgBefore, unit)} vs. zum Essen ${formatDelta(avgAt, unit)}."
                    } else null
                }
                seaHint?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = small, color = muted)
                }
            }

            // Vergangene Mahlzeit: was tatsaechlich geschah. Sonst: Erfahrungskurve bereits vor der Bolus-Wahl.
            val past = journal.episodes.firstOrNull { it.mealId == edit.meal.id && it.mealTime == edit.meal.time }
            if (past != null) {
                Spacer(Modifier.height(12.dp))
                OutcomeLine(past, unit)
            } else if (carbs > 0.0) {
                val previewMeal = Meal(edit.meal.id, time, scaled, resolvedName, draft.templateId, draft.note)
                if (ContextDetector.containsAlcohol(previewMeal, templatesById)) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Alkohol erkannt – wird in der Auswertung getrennt von ruhigen Mahlzeiten betrachtet.",
                        style = small, color = muted
                    )
                }
                val reaction = remember(
                    journal.episodes, journal.doses, journal.activities, journal.notes,
                    journal.therapy.minQuietCases, draft.templateId, resolvedName, scaled, time / 600_000L
                ) {
                    MealAnalysis.expected(journal, time, draft.templateId, resolvedName, edit.meal.id, items = scaled)
                }
                if (reaction != null) {
                    Spacer(Modifier.height(12.dp))
                    ReactionBlock(reaction, vm.glucoseFor(time), unit)
                } else {
                    val matches = remember(journal.episodes, journal.doses, draft.templateId, resolvedName, scaled) {
                        MealAnalysis.recentMatches(journal, draft.templateId, resolvedName, scaled, edit.meal.id, limit = 3)
                    }
                    if (matches.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        SectionTitle("Bisherige Verläufe (${matches.size}×)")
                        matches.forEach { c ->
                            val o = Episodes.outcome(c.episode) ?: return@forEach
                            Text(
                                "${dayLabel(c.meal.time)} · ${num(c.meal.carbs)} g KH · ${num(c.units)} IE: " +
                                    "Gipfel ${formatDelta(o.peak - o.start, unit)} nach ${o.peakMinute} min" +
                                    (o.after3h?.let { " · 3 h ${formatDelta(it - o.start, unit)}" } ?: ""),
                                style = small, color = muted
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        val activeSaveText = when {
            !hasDose -> "Mit Bolus speichern – erst Menge wählen"
            draft.splitEnabled && draft.splitFollowUps.any { (it.units ?: 0.0) > 0.0 } ->
                "Mit ${num(units ?: 0.0)} + ${num(followUpSum)} IE speichern"
            else -> "Mit ${num(units ?: 0.0)} IE speichern"
        }
        Button(enabled = hasDose && (units ?: 0.0) > 0.0, onClick = { save(true) }, modifier = Modifier.fillMaxWidth()) {
            Text(activeSaveText)
        }
        OutlinedButton(onClick = { save(false) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (edit.dose != null) "Bolus entfernen und speichern" else "Ohne Bolus speichern")
        }
        Spacer(Modifier.height(16.dp))
    }
}
