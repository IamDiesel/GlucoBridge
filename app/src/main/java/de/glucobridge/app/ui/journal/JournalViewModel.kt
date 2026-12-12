package de.glucobridge.app.ui.journal

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.glucobridge.app.alarm.BolusTimerManager
import de.glucobridge.app.data.ExportSettingsStore
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.data.JournalFiles
import de.glucobridge.app.data.MealPhotos
import de.glucobridge.app.data.OcrTextReader
import de.glucobridge.app.data.SharedPrefsSettingsStore
import de.glucobridge.app.data.WatchActivityLog
import de.glucobridge.app.wear.SharedDraftItem
import de.glucobridge.app.wear.SharedDraftSnapshot
import de.glucobridge.app.wear.WatchDraftStore
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.BlsStore
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.data.repository.PhotoAliasStore
import de.glucobridge.domain.ActivityAnalytics
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityReport
import de.glucobridge.domain.BasalAnalytics
import de.glucobridge.domain.BasalReport
import de.glucobridge.domain.BlsParse
import de.glucobridge.domain.BolusAnalytics
import de.glucobridge.domain.BolusReport
import de.glucobridge.domain.BolusSafetyEvaluator
import de.glucobridge.domain.BolusSafetyStatus
import de.glucobridge.domain.ContextDetector
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.DefaultPortions
import de.glucobridge.domain.DoseInput
import de.glucobridge.domain.DoseSuggester
import de.glucobridge.domain.DoseSuggestion
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.ExceptionAnalytics
import de.glucobridge.domain.ExceptionReport
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodDedupe
import de.glucobridge.domain.FoodMatch
import de.glucobridge.domain.FoodMatcher
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.ImportBatch
import de.glucobridge.domain.ImportResult
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.MacroAnalytics
import de.glucobridge.domain.MacroImpactReport
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealDetailAnalytics
import de.glucobridge.domain.MealDetailReport
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.NutritionLabelParser
import de.glucobridge.domain.NutritionScanResult
import de.glucobridge.domain.OverviewAnalytics
import de.glucobridge.domain.OverviewReport
import de.glucobridge.domain.PhotoRecognizer
import de.glucobridge.domain.PhotoResult
import de.glucobridge.domain.PhotoStatus
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusStatus
import de.glucobridge.domain.RecentMeal
import de.glucobridge.domain.RecognizedFood
import de.glucobridge.domain.Rise
import de.glucobridge.domain.UnexplainedRises
import de.glucobridge.domain.TherapySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.Locale

internal const val FOOD_FRESHNESS_MAX_AGE_MS = 90L * 24 * 60 * 60_000L

/**
 * Prueft, ob ein gespeichertes Online-/Barcode-Lebensmittel vor mehr als 3 Monaten (90 Tagen) zuletzt
 * online abgeglichen wurde. Handeintraege, Fotos und Offline-Referenzen (BLS/Schweiz) werden nicht geprueft.
 */
internal fun isFoodStaleForOnlineCheck(food: Food, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (food.id.isEmpty()) return false
    // Selbst gepflegte oder vom Etikett fotografierte Eintraege werden nicht durch Open Food Facts ueberschrieben.
    val onlineTracked = food.source == FoodSource.BARCODE || food.source == FoodSource.USDA
    if (!onlineTracked) return false
    val ref = if (food.verifiedAt > 0L) food.verifiedAt else food.lastUsed
    return ref <= 0L || nowMs - ref >= FOOD_FRESHNESS_MAX_AGE_MS
}

/**
 * Tagebuch (Mahlzeiten, Insulin, Lebensmittel, Therapie-Einstellungen). Eigener Bereich der App, getrennt
 * vom Glukose-Teil; vom Glukose-Zustand wird nur der aktuelle Messwert fuer die Korrektur-Rechnung gelesen.
 * [suggester] ist null, wenn das private Dosis-Modul fehlt - dann gibt es keine Rechnung.
 */
class JournalViewModel(
    private val repo: JournalRepository,
    private val glucose: GlucoseRepository,
    val suggester: DoseSuggester?,
    private val files: JournalFiles,
    private val lookup: FoodLookup,
    val photos: MealPhotos,
    private val recognizer: PhotoRecognizer?,
    private val bls: BlsStore,
    /** Warum die Foto-Erkennung fehlt (null, wenn sie da ist). */
    val photoProblem: String? = null,
    private val aliases: PhotoAliasStore? = null,
    private val exportSettings: ExportSettingsStore? = null,
    private val bolusTimerManager: BolusTimerManager? = null,
    private val watchDraftStore: WatchDraftStore? = null,
    private val appSettingsStore: SharedPrefsSettingsStore? = null,
    private val watchActivityLog: WatchActivityLog? = null
) : ViewModel() {
    val journal = repo.journal
    val glucoseSettings = glucose.settings
    val glucoseState = glucose.state
    val sharedDraft: StateFlow<SharedDraftSnapshot?> =
        watchDraftStore?.draft ?: MutableStateFlow(null)

    /** Entwurf einer neuen / bearbeiteten Mahlzeit liegt im ViewModel (ueberlebt Kamera- und Drehwechsel). */
    internal var freshDraft by mutableStateOf(newDraft(this))
    internal var editDraft by mutableStateOf<MealDraft?>(null)
    internal var returnTab by mutableStateOf(1)
    private var pendingCameraTarget: Pair<String, String>? = null
    private val savingMealIds = HashSet<String>()
    private val extensionAttempted = HashSet<Pair<String, Long>>()

    init {
        viewModelScope.launch(Dispatchers.IO) { lookup.warmCache() }
        viewModelScope.launch {
            journal.filterNotNull().first()
            refreshEpisodes()
        }
    }

    fun newId(): String = repo.newId()

    private fun cleanupUnsavedPhotos(mealId: String) {
        if (mealId.isBlank() || mealId in savingMealIds) return
        if (journal.value?.meals?.any { it.id == mealId } == true) return
        deletePhoto(mealId)
    }

    fun resetFreshDraft(discardPhotos: Boolean = false) {
        if (discardPhotos) cleanupUnsavedPhotos(freshDraft.edit.meal.id)
        freshDraft = newDraft(this)
    }

    internal fun openMealEdit(edit: Editing.MealEdit, fromTab: Int) {
        returnTab = fromTab
        editDraft = MealDraft(edit)
    }

    fun clearMealEdit() { editDraft = null }

    fun repeatMeal(meal: Meal, fromTab: Int) {
        returnTab = fromTab
        editDraft = null
        cleanupUnsavedPhotos(freshDraft.edit.meal.id)
        clearPhotoState()
        val copied = Meal(
            id = newId(),
            time = System.currentTimeMillis(),
            items = meal.items,
            name = meal.name,
            templateId = meal.templateId,
            note = meal.note
        )
        freshDraft = MealDraft(Editing.MealEdit(copied, null, true)).apply { sheet = true; step = 0 }
    }

    /** Mahlzeit speichern, dazu optional den Bolus und eine neue oder aktualisierte Vorlage. */
    fun saveMeal(
        meal: Meal,
        dose: InsulinDose?,
        removeDoseId: String?,
        templateName: String?,
        templateTags: Set<MealTag>? = null,
        updateTemplateId: String? = null
    ): Job {
        savingMealIds.add(meal.id)
        return viewModelScope.launch {
            try {
                val needsBlsLookup = meal.items.any {
                    it.foodId.isEmpty() && !it.isPlainCarbs && !it.isNamedCarbs && !it.isEstimated && it.name.isNotBlank()
                }
                val blsFoods = if (needsBlsLookup) bls.foods() else emptyList()
                val adopted = HashMap<String, Food>()
                val linkedItems = if (blsFoods.isEmpty()) meal.items else meal.items.map { item ->
                    if (item.foodId.isNotEmpty() || item.isPlainCarbs || item.isNamedCarbs || item.isEstimated || item.name.isBlank()) {
                        item
                    } else {
                        val itemKey = FoodDedupe.canonicalKey(item.name)
                        val blsMatch = blsFoods.firstOrNull {
                            FoodDedupe.canonicalKey(it.name) == itemKey &&
                                kotlin.math.abs(it.carbsPer100g - item.carbsPer100g) < 0.1
                        }
                        if (blsMatch != null) {
                            val savedFood = adoptFood(blsMatch.toFood())
                            adopted[savedFood.id] = savedFood
                            item.copy(foodId = savedFood.id)
                        } else item
                    }
                }
                val foodsById = journal.value?.foods.orEmpty().associateByTo(HashMap()) { it.id }.apply { putAll(adopted) }
                val templatesById = journal.value?.templates.orEmpty().associateBy { it.id }
                val photoNames = photos.files(meal.id).joinToString(",") { it.name }
                val tempMeal = meal.copy(items = linkedItems, photo = photoNames)
                val nut = ContextDetector.mealNutrition(tempMeal, foodsById, templatesById)
                val baseMeal = tempMeal.copy(
                    fat = nut.fat,
                    protein = nut.protein,
                    kcal = nut.kcal,
                    sugar = nut.sugar,
                    fiber = nut.fiber
                )
                val tName = templateName?.trim().orEmpty()
                val defaultTags = templateTags ?: journal.value?.let { setOf(Favorites.tagAt(baseMeal.time, it.therapy)) } ?: emptySet()
                val finalMeal = if (tName.isNotEmpty()) {
                    val updId = updateTemplateId?.takeIf { it.isNotEmpty() }
                    if (updId != null) {
                        val old = journal.value?.templates?.firstOrNull { it.id == updId }
                        val updated = old?.copy(name = tName, items = baseMeal.items, tags = defaultTags)
                            ?: MealTemplate(updId, tName, baseMeal.items, tags = defaultTags)
                        repo.saveTemplate(updated)
                        baseMeal.copy(templateId = updId, name = baseMeal.name.ifBlank { tName })
                    } else {
                        val tid = repo.newId()
                        repo.saveTemplate(MealTemplate(tid, tName, baseMeal.items, tags = defaultTags))
                        if (baseMeal.templateId.isEmpty()) baseMeal.copy(templateId = tid, name = baseMeal.name.ifBlank { tName }) else baseMeal
                    }
                } else {
                    baseMeal
                }
                repo.saveMeal(finalMeal)
                if (dose != null) repo.saveDose(dose) else if (removeDoseId != null) repo.deleteDose(removeDoseId)
            } finally {
                savingMealIds.remove(meal.id)
            }
        }
    }

    /** Stern an einer frueheren Mahlzeit: als Gericht merken (Marke aus der Uhrzeit) bzw. vom Start nehmen oder wieder zeigen. */
    fun starRecent(recent: RecentMeal) = viewModelScope.launch {
        val dish = recent.dish
        repo.saveTemplate(if (dish == null) Favorites.dishFrom(recent, repo.newId()) else dish.copy(favorite = !dish.favorite))
    }

    fun deleteMeal(id: String, doseId: String?) = viewModelScope.launch {
        repo.deleteMeal(id)
        if (doseId != null) repo.deleteDose(doseId)
        deletePhoto(id)
    }

    // --- Foto: Lebensmittel erkennen (auf dem Geraet; null/UNAVAILABLE, wenn es das hier nicht gibt) ---

    data class PhotoUiState(
        val mealId: String = "",
        val fileName: String? = null,
        val busy: Boolean = false,
        val message: String? = null,
        val canDownload: Boolean = false,
        val result: PhotoResult? = null,
        val resultSeq: Int = 0
    )

    private val _photoUi = MutableStateFlow(PhotoUiState())
    val photoUi: StateFlow<PhotoUiState> = _photoUi
    private val _photoVersion = MutableStateFlow(0)
    val photoVersion: StateFlow<Int> = _photoVersion
    private var photoJob: Job? = null
    private val ocrReader by lazy { OcrTextReader() }

    fun bumpPhotoVersion() { _photoVersion.update { it + 1 } }

    /** Aktualisiert gespeicherte Fotos einer bereits eingetragenen Mahlzeit (nach Kamera/Galerie/Loeschen). */
    fun updateMealPhotos(mealId: String) = viewModelScope.launch {
        _photoVersion.update { it + 1 }
        val existing = journal.value?.meals?.firstOrNull { it.id == mealId } ?: return@launch
        val names = photos.files(mealId).joinToString(",") { it.name }
        if (existing.photo != names) repo.saveMeal(existing.copy(photo = names))
    }

    /** Einmaliges Foto fuer ein Lebensmittel oder Gericht aus der Galerie uebernehmen. */
    suspend fun importEntityPhoto(entityKey: String, uri: Uri, append: Boolean = false): String? {
        val name = photos.importPhoto(entityKey, uri, append = append) ?: return null
        _photoVersion.update { it + 1 }
        return name
    }

    fun deleteEntityPhoto(fileName: String) {
        if (fileName.isBlank()) return
        photos.deleteFile(fileName)
        _photoVersion.update { it + 1 }
    }

    /** Liest Naehrwerte (je 100 g / 100 ml) per On-Device OCR + Gemini Nano aus einem Etikettfoto/Screenshot. */
    suspend fun scanNutritionLabel(jpeg: ByteArray): NutritionScanResult {
        val ocr = runCatching { ocrReader.readText(jpeg) }.getOrDefault("")
        val fallback = NutritionLabelParser.parseFreeText(ocr)
        val ai = runCatching {
            if (photoStatus() == PhotoStatus.READY) recognizer?.recognizeNutritionLabel(jpeg, ocr) else null
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            null
        }
        return NutritionLabelParser.merge(ai, fallback).copy(rawText = ocr)
    }

    /** Erkennt Marken- und Produktname auf einer Vorderseite fuer die Onlinesuche. */
    suspend fun scanProductQuery(jpeg: ByteArray): String {
        val ocr = runCatching { ocrReader.readText(jpeg) }.getOrDefault("")
        val ai = runCatching {
            if (photoStatus() == PhotoStatus.READY) recognizer?.recognizeProductName(jpeg, ocr) else null
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            null
        }
        return ai?.takeIf { it.isNotBlank() } ?: NutritionLabelParser.parseProductQuery("", ocr)
    }

    /** Extrahiert Naehrwerte (je 100 g) aus eingefuegtem Web-/Zwischenablage-Text. */
    suspend fun parseNutritionFromText(rawText: String): NutritionScanResult {
        val fallback = NutritionLabelParser.parseFreeText(rawText)
        val ai = runCatching {
            if (photoStatus() == PhotoStatus.READY) recognizer?.parseNutritionText(rawText) else null
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            null
        }
        return NutritionLabelParser.merge(ai, fallback).copy(rawText = rawText)
    }

    suspend fun photoStatus(): PhotoStatus? = recognizer?.status()

    suspend fun preparePhoto(onProgress: (Long) -> Unit) { recognizer?.prepare(onProgress) }

    suspend fun recognizePhoto(mealId: String, fileName: String? = null): PhotoResult {
        val r = recognizer ?: return PhotoResult("", emptyList())
        val jpeg = if (fileName != null) photos.jpegFile(fileName) else photos.jpeg(mealId)
        return if (jpeg != null) r.recognize(jpeg) else PhotoResult("", emptyList())
    }

    fun warmupPhoto() {
        viewModelScope.launch { runCatching { recognizer?.warmup() } }
    }

    fun prepareCameraCapture(mealId: String, addAnother: Boolean = false): Uri {
        val (uri, fileName) = photos.prepareCaptureFile(mealId, append = addAnother)
        pendingCameraTarget = mealId to fileName
        return uri
    }

    fun onPhotoCaptured(fallbackMealId: String) {
        val targetPair = pendingCameraTarget
        pendingCameraTarget = null
        val target = targetPair?.first ?: fallbackMealId
        val fileName = targetPair?.second
        val active = editDraft ?: freshDraft
        if (active.edit.meal.id != target && photos.exists(target) && editDraft == null) {
            freshDraft = MealDraft(
                Editing.MealEdit(
                    Meal(target, active.pickedTime, active.items, active.mealName, active.templateId, active.note),
                    active.edit.dose, true
                )
            )
        }
        _photoVersion.update { it + 1 }
        recognizePhotoAsync(target, fileName)
    }

    fun importGalleryPhoto(mealId: String, uri: Uri, addAnother: Boolean = false) {
        if (_photoUi.value.busy) return
        photoJob = viewModelScope.launch {
            _photoUi.update { it.copy(mealId = mealId, fileName = null, busy = true, message = "Bereite Foto vor …", canDownload = false, result = null) }
            val savedName = photos.importPhoto(mealId, uri, append = addAnother)
            if (savedName == null) {
                _photoUi.update { it.copy(busy = false, message = "Foto konnte nicht geladen werden.") }
                return@launch
            }
            _photoVersion.update { it + 1 }
            _photoUi.update { it.copy(busy = false, fileName = savedName) }
            recognizePhotoAsync(mealId, savedName)
        }
    }

    fun deletePhoto(mealId: String) {
        photos.delete(mealId)
        _photoVersion.update { it + 1 }
        if (_photoUi.value.mealId == mealId && !_photoUi.value.busy) _photoUi.value = PhotoUiState()
    }

    fun deletePhotoFile(mealId: String, fileName: String) {
        photos.deleteFile(fileName)
        _photoVersion.update { it + 1 }
        if (_photoUi.value.mealId == mealId && !_photoUi.value.busy) {
            if (!photos.exists(mealId)) _photoUi.value = PhotoUiState()
            else if (_photoUi.value.fileName == fileName) _photoUi.update { it.copy(fileName = null) }
        }
    }

    fun recognizePhotoAsync(mealId: String, fileName: String? = null) {
        if (_photoUi.value.busy) return
        val targetFile = fileName ?: _photoUi.value.fileName.takeIf { _photoUi.value.mealId == mealId }
        photoJob = viewModelScope.launch {
            _photoUi.update { it.copy(mealId = mealId, fileName = targetFile, busy = true, message = null, canDownload = false, result = null) }
            try {
                when (photoStatus()) {
                    null -> _photoUi.update {
                        it.copy(
                            busy = false,
                            message = "Foto gespeichert. Die Erkennung ist in diesem Stand der App nicht enthalten" +
                                (photoProblem?.let { p -> " ($p)" } ?: "") + "."
                        )
                    }
                    PhotoStatus.UNAVAILABLE -> _photoUi.update {
                        it.copy(busy = false, message = "Foto gespeichert. Die Erkennung auf dem Gerät steht hier nicht zur Verfügung.")
                    }
                    PhotoStatus.DOWNLOADING -> _photoUi.update {
                        it.copy(busy = false, message = "Das Modell für die Erkennung wird gerade geladen – bitte später „Erneut erkennen“ antippen.")
                    }
                    PhotoStatus.DOWNLOADABLE -> _photoUi.update {
                        it.copy(
                            busy = false, canDownload = true,
                            message = "Für die Erkennung muss einmalig ein Modell auf das Gerät geladen werden (groß, am besten im WLAN)."
                        )
                    }
                    PhotoStatus.READY -> {
                        val result = recognizePhoto(mealId, targetFile)
                        if (result.foods.isEmpty()) {
                            _photoUi.update { it.copy(busy = false, message = "Auf dem Foto wurde nichts erkannt.") }
                        } else {
                            val msg = (if (result.dish.isNotEmpty()) "Erkannt: „${result.dish}“. " else "") +
                                "${result.foods.size} Zutaten eingetragen – Mengen sind geschätzt, rote Werte auch. Bitte prüfen."
                            _photoUi.update { s ->
                                s.copy(busy = false, message = msg, result = result, resultSeq = s.resultSeq + 1)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                _photoUi.update { it.copy(busy = false) }
                throw e
            } catch (e: Throwable) {
                _photoUi.update { it.copy(busy = false, message = "Erkennung fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun preparePhotoAsync(mealId: String) {
        if (_photoUi.value.busy) return
        val targetFile = _photoUi.value.fileName.takeIf { _photoUi.value.mealId == mealId }
        photoJob = viewModelScope.launch {
            _photoUi.update { it.copy(mealId = mealId, fileName = targetFile, busy = true, message = "Lade Modell …") }
            try {
                preparePhoto { bytes -> _photoUi.update { it.copy(message = "Lade Modell … ${bytes / 1_000_000} MB") } }
                _photoUi.update { it.copy(busy = false, canDownload = false, message = "Modell geladen.") }
                recognizePhotoAsync(mealId, targetFile)
            } catch (e: CancellationException) {
                _photoUi.update { it.copy(busy = false) }
                throw e
            } catch (e: Throwable) {
                _photoUi.update { it.copy(busy = false, message = "Download fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun consumePhotoResult() = _photoUi.update { it.copy(result = null) }
    fun clearPhotoState() { if (!_photoUi.value.busy) _photoUi.value = PhotoUiState() }

    // --- Zuordnung: zu einem Namen das passende Lebensmittel (eigene, dann BLS im passenden Zustand) ---

    /** Treffer zu [name]; [cooked] = gegart/roh/egal. Rechnet nicht im Oberflaechen-Thread. */
    suspend fun matchFood(name: String, cooked: Boolean?): FoodMatch {
        val own = journal.value?.foods.orEmpty()
        val idx = bls.index()
        return withContext(Dispatchers.Default) { FoodMatcher.match(name, cooked, own, idx) }
    }

    /** Positionen fuer die auf einem Foto erkannten Lebensmittel - zuerst gelernte Aliase, sonst bester Treffer/Schaetzung. */
    suspend fun itemsFor(found: List<RecognizedFood>): List<MealItem> {
        val own = journal.value?.foods.orEmpty()
        val idx = bls.index()
        val resolved = ArrayList<Food?>(found.size)
        for (r in found) {
            val alias = aliases?.lookup(r.name)
            val hit = alias?.let { a ->
                own.firstOrNull { a.foodId.isNotEmpty() && it.id == a.foodId }
                    ?: own.firstOrNull { it.name.equals(a.name, ignoreCase = true) }
                    ?: idx.entries.firstOrNull { it.food.name.equals(a.name, ignoreCase = true) }?.food?.toFood()
            }
            resolved.add(hit)
        }
        return withContext(Dispatchers.Default) {
            found.mapIndexed { i, r ->
                val hit = resolved[i]
                if (hit != null) {
                    val grams = r.grams
                        ?: hit.portionGrams.takeIf { it > 0.0 }
                        ?: hit.takeIf { it.source == FoodSource.BLS || it.source == FoodSource.SWISS }
                            ?.let { DefaultPortions.gramsFor(it.name) }
                        ?: 100.0
                    val useCooked = hit.hasCookConversion() && (r.cooked == true || (r.cooked == null && hit.defaultCooked))
                    MealItem(hit.name, grams, hit.effectiveCarbsPer100g(useCooked), hit.id, cooked = useCooked)
                } else {
                    FoodMatcher.itemFor(r, own, idx)
                }
            }
        }
    }

    /** Persoenlichen Alias lernen, wenn der Nutzer eine Foto-Position umbenennt/neu zuordnet. */
    fun learnPhotoAlias(recognizedName: String, chosen: Food) {
        if (recognizedName.isBlank() || chosen.name.isBlank()) return
        viewModelScope.launch {
            val saved = if (chosen.id.isEmpty()) adoptFood(chosen) else chosen
            aliases?.remember(recognizedName, saved)
        }
    }

    /** Der BLS-Eintrag im anderen Zustand (roh <-> gegart) zu [name], falls es ihn gibt. */
    suspend fun blsSibling(name: String): Food? {
        val idx = bls.index()
        return withContext(Dispatchers.Default) { FoodMatcher.sibling(name, idx)?.toFood() }
    }

    fun deduplicateFoods(onDone: (Int) -> Unit = {}) = viewModelScope.launch {
        onDone(repo.deduplicateFoods())
    }

    fun saveDose(dose: InsulinDose) = viewModelScope.launch { repo.saveDose(dose) }

    fun saveDoseWithPlan(dose: InsulinDose, plannedFollowUps: List<PlannedBolus>) = viewModelScope.launch {
        repo.saveDose(dose)
        if (plannedFollowUps.isNotEmpty()) repo.savePlannedBoluses(plannedFollowUps)
        bolusTimerManager?.scheduleAllPending()
    }

    fun saveMealWithPlan(
        meal: Meal,
        dose: InsulinDose?,
        plannedFollowUps: List<PlannedBolus>,
        replaceMealPending: Boolean,
        removeDoseId: String?,
        templateName: String?,
        templateTags: Set<MealTag>? = null,
        updateTemplateId: String? = null
    ): Job = viewModelScope.launch {
        saveMeal(meal, dose, removeDoseId, templateName, templateTags, updateTemplateId).join()
        if (replaceMealPending) repo.replacePendingForMeal(meal.id, plannedFollowUps)
        else if (plannedFollowUps.isNotEmpty()) repo.savePlannedBoluses(plannedFollowUps)
        bolusTimerManager?.scheduleAllPending()
    }

    fun bolusSafetyStatus(now: Long = System.currentTimeMillis()): BolusSafetyStatus =
        BolusSafetyEvaluator.evaluate(glucose.state.value as? GlucoseState.Content, glucose.settings.value.target.lowMgDl, now)

    suspend fun refreshGlucoseForConfirm() {
        withTimeoutOrNull(8_000L) { runCatching { glucose.refreshNow() } }
    }

    fun confirmPlannedBolus(id: String, units: Double) = viewModelScope.launch {
        val mgr = bolusTimerManager
        if (mgr != null) mgr.applyAction(id, BolusTimerManager.ACTION_TAKE, units)
        else repo.confirmPlannedBolus(id, units, System.currentTimeMillis())
    }

    fun snoozePlannedBolus(id: String, snoozeMin: Int) = viewModelScope.launch {
        val mgr = bolusTimerManager
        if (mgr != null) mgr.applyAction(id, BolusTimerManager.ACTION_SNOOZE, snoozeMin = snoozeMin)
        else repo.updatePlannedBolus(id) { it.copy(plannedTime = System.currentTimeMillis() + snoozeMin * 60_000L) }
    }

    fun skipPlannedBolus(id: String) = viewModelScope.launch {
        val mgr = bolusTimerManager
        if (mgr != null) mgr.applyAction(id, BolusTimerManager.ACTION_SKIP)
        else repo.updatePlannedBolus(id) { it.copy(status = PlannedBolusStatus.SKIPPED) }
    }

    fun cancelPlannedBolus(id: String) = viewModelScope.launch {
        val mgr = bolusTimerManager
        if (mgr != null) mgr.applyAction(id, BolusTimerManager.ACTION_CANCEL)
        else repo.deletePlannedBolus(id)
    }

    fun markBasalAlreadyTaken(
        id: String,
        units: Double? = null,
        takenAtMs: Long? = null,
        existingDoseId: String? = null,
        logDose: Boolean = true
    ) = viewModelScope.launch {
        val mgr = bolusTimerManager
        if (mgr != null) {
            mgr.applyAction(
                id = id,
                action = BolusTimerManager.ACTION_ALREADY_TAKEN,
                units = units,
                takenAtMs = takenAtMs,
                existingDoseId = existingDoseId,
                logDose = logDose
            )
        } else if (!existingDoseId.isNullOrBlank()) {
            repo.linkExistingDoseToPlannedBolus(id, existingDoseId)
        } else if (!logDose) {
            repo.linkExistingDoseToPlannedBolus(id, null)
        } else {
            repo.confirmPlannedBolus(id, units ?: 0.0, takenAtMs ?: System.currentTimeMillis())
        }
    }

    fun deleteDose(id: String) = viewModelScope.launch { repo.deleteDose(id) }
    fun saveFood(food: Food) = viewModelScope.launch {
        val resolved = if (food.id.isEmpty()) food.copy(id = repo.newId()) else food
        stripConflictingBarcodes(resolved.allBarcodes(), excludeFoodId = resolved.id)
        repo.saveFood(resolved)
    }
    suspend fun saveFoodBlocking(food: Food): Food {
        val resolved = if (food.id.isEmpty()) food.copy(id = repo.newId()) else food
        stripConflictingBarcodes(resolved.allBarcodes(), excludeFoodId = resolved.id)
        repo.saveFood(resolved)
        return resolved
    }
    fun deleteFood(id: String) = viewModelScope.launch {
        journal.value?.foods?.firstOrNull { it.id == id }?.photo?.takeIf { it.isNotBlank() }?.let { photos.deleteFile(it) }
        repo.deleteFood(id)
    }
    fun saveTemplate(template: MealTemplate) = viewModelScope.launch {
        val resolved = if (template.id.isEmpty()) template.copy(id = repo.newId()) else template
        if (resolved.barcode.isNotBlank()) {
            stripConflictingBarcodes(listOf(resolved.barcode), excludeTemplateId = resolved.id)
        }
        repo.saveTemplate(resolved)
    }

    private suspend fun stripConflictingBarcodes(
        codes: List<String>,
        excludeFoodId: String = "",
        excludeTemplateId: String = ""
    ) {
        val normalized = codes.map { it.filter(Char::isDigit) }.filter { it.isNotEmpty() }.distinct()
        if (normalized.isEmpty()) return
        val j = journal.value ?: return
        j.foods.forEach { other ->
            if (other.id != excludeFoodId && normalized.any { other.matchesBarcode(it) }) {
                var updated = other
                normalized.forEach { updated = updated.withoutBarcode(it) }
                if (updated != other) repo.saveFood(updated)
            }
        }
        j.templates.forEach { other ->
            if (other.id != excludeTemplateId && normalized.any { other.matchesBarcode(it) }) {
                repo.saveTemplate(other.copy(barcode = ""))
            }
        }
    }

    fun findBarcodeConflict(code: String, excludeFoodId: String = "", excludeTemplateId: String = ""): String? {
        val digits = code.filter(Char::isDigit)
        if (digits.isEmpty()) return null
        val j = journal.value ?: return null
        j.foods.firstOrNull { it.id != excludeFoodId && it.matchesBarcode(digits) }?.let { return it.name }
        j.templates.firstOrNull { it.id != excludeTemplateId && it.matchesBarcode(digits) }?.let { return "Gericht „${it.name}“" }
        return null
    }

    suspend fun linkBarcodeToFood(food: Food, code: String): Food {
        val base = if (food.id.isEmpty()) adoptFood(food) else (journal.value?.foods?.firstOrNull { it.id == food.id } ?: food)
        stripConflictingBarcodes(listOf(code), excludeFoodId = base.id)
        val updated = base.withAddedBarcode(code)
        if (updated != base) repo.saveFood(updated)
        return updated
    }

    /** Speichert ein Topf-Rezept und gibt es mit fester ID zurueck (fuer direkte Referenz in Positionen). */
    suspend fun savePotTemplate(template: MealTemplate): MealTemplate {
        val resolved = if (template.id.isEmpty()) template.copy(id = repo.newId()) else template
        repo.saveTemplate(resolved)
        return resolved
    }

    /** Merkt die gewaehlte Tellerportion als Standardportion, sofern am Topf-Rezept noch keine gesetzt ist. */
    fun updateTemplatePortion(templateId: String, portionGrams: Double) = viewModelScope.launch {
        if (!portionGrams.isFinite() || portionGrams <= 0.0) return@launch
        val cur = journal.value?.templates?.firstOrNull { it.id == templateId } ?: return@launch
        if (cur.isPotRecipe && cur.defaultPortionGrams == null) {
            repo.saveTemplate(cur.copy(defaultPortionGrams = portionGrams))
        }
    }
    fun saveActivity(event: ActivityEvent) = viewModelScope.launch { repo.saveActivity(event) }
    fun deleteActivity(id: String) = viewModelScope.launch { repo.deleteActivity(id) }
    fun saveNote(note: JournalNote) = viewModelScope.launch { repo.saveNote(note) }
    fun deleteNote(id: String) = viewModelScope.launch { repo.deleteNote(id) }

    // --- Lokale Referenztabellen: BLS 4.0 & Schweizer Naehrwertdatenbank ---

    data class BlsUi(
        val count: Int = -1,
        val busy: Boolean = false,
        val status: String? = null,
        val failed: Boolean = false,
        val preview: BlsParse? = null
    )
    private val _blsUi = MutableStateFlow(BlsUi())
    val blsUi: StateFlow<BlsUi> = _blsUi

    private val _swissUi = MutableStateFlow(BlsUi())
    val swissUi: StateFlow<BlsUi> = _swissUi

    fun loadDbCounts() = viewModelScope.launch {
        val blsN = bls.blsCount()
        val swissN = bls.swissCount()
        _blsUi.update { it.copy(count = blsN) }
        _swissUi.update { it.copy(count = swissN) }
    }

    fun loadBlsCount() = loadDbCounts()

    fun downloadBls() = runTableImport(_blsUi, "BLS", "Verbinde mit blsdb.de …", "Herunterladen fehlgeschlagen") { files.downloadBls(it) }
    fun readBls(uri: Uri) = runTableImport(_blsUi, "BLS", "Lese die Datei …", "Die Datei ließ sich nicht lesen") { files.readBls(uri, it) }

    fun downloadSwiss() = runTableImport(_swissUi, "Schweizer DB", "Verbinde mit naehrwertdaten.ch …", "Herunterladen fehlgeschlagen") { files.downloadSwiss(it) }
    fun readSwiss(uri: Uri) = runTableImport(_swissUi, "Schweizer DB", "Lese die Datei …", "Die Datei ließ sich nicht lesen") { files.readSwiss(uri, it) }

    private fun runTableImport(
        state: MutableStateFlow<BlsUi>,
        tag: String,
        first: String,
        problem: String,
        work: suspend ((String) -> Unit) -> BlsParse
    ) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, status = first, failed = false, preview = null) }
        viewModelScope.launch {
            try {
                val parsed = work { text -> state.update { s -> s.copy(status = text) } }
                if (parsed.foods.isEmpty()) {
                    state.update { it.copy(busy = false, failed = true, status = "Nichts übernommen. ${parsed.info}") }
                } else {
                    state.update { it.copy(busy = false, status = "Gelesen – bitte die Vorschau bestätigen.", preview = parsed) }
                }
            } catch (e: CancellationException) {
                state.update { it.copy(busy = false, status = null) }
                throw e
            } catch (e: Throwable) {
                println("[GlucoBridge][$tag] Fehler: ${e.javaClass.name}: ${e.message}")
                val detail = e.message?.takeIf { it.isNotBlank() }?.let { if (e is java.io.IOException) it else "${e.javaClass.simpleName}: $it" } ?: e.javaClass.simpleName
                state.update { it.copy(busy = false, failed = true, status = "$problem: $detail") }
            }
        }
    }

    fun confirmBls() {
        val parsed = _blsUi.value.preview ?: return
        _blsUi.update { it.copy(preview = null, busy = true, status = "Speichere …") }
        viewModelScope.launch {
            try {
                bls.save(parsed.foods)
                val n = bls.blsCount()
                _blsUi.update { it.copy(busy = false, count = n, failed = false, status = "BLS eingelesen: $n Lebensmittel.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _blsUi.update { it.copy(busy = false, failed = true, status = "Speichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun confirmSwiss() {
        val parsed = _swissUi.value.preview ?: return
        _swissUi.update { it.copy(preview = null, busy = true, status = "Speichere …") }
        viewModelScope.launch {
            try {
                bls.saveSwiss(parsed.foods)
                val n = bls.swissCount()
                _swissUi.update { it.copy(busy = false, count = n, failed = false, status = "Schweizer DB eingelesen: $n Lebensmittel.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _swissUi.update { it.copy(busy = false, failed = true, status = "Speichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun dismissBls() = _blsUi.update { it.copy(preview = null, status = "Nicht übernommen.") }
    fun dismissSwiss() = _swissUi.update { it.copy(preview = null, status = "Nicht übernommen.") }

    fun removeBls() = viewModelScope.launch {
        bls.clear()
        _blsUi.update { it.copy(count = 0, failed = false, status = "BLS-Daten entfernt.") }
    }

    fun removeSwiss() = viewModelScope.launch {
        bls.clearSwiss()
        _swissUi.update { it.copy(count = 0, failed = false, status = "Schweizer DB entfernt.") }
    }

    suspend fun blsCount(): Int = bls.foods().size
    /** Treffer aus BLS und Schweizer DB als noch nicht gespeicherte Lebensmittel. */
    suspend fun searchBls(query: String): List<Food> = bls.search(query).map { it.toFood() }
    fun deleteTemplate(id: String) = viewModelScope.launch {
        journal.value?.templates?.firstOrNull { it.id == id }?.photo?.takeIf { it.isNotBlank() }?.let { photos.deleteFile(it) }
        repo.deleteTemplate(id)
    }
    fun updateTherapy(transform: (TherapySettings) -> TherapySettings) = viewModelScope.launch { repo.updateTherapy(transform) }

    // --- Auswertung der Mahlzeiten & erweiterte Analytics ---

    data class FullAnalytics(
        val days: Int,
        val overview: OverviewReport?,
        val bolus: BolusReport,
        val basal: BasalReport,
        val activity: ActivityReport,
        val exceptions: ExceptionReport,
        val macroImpact: MacroImpactReport
    )

    private suspend fun historyArraysSince(sinceMs: Long): Pair<LongArray, IntArray> {
        val readings = runCatching { glucose.historySince(sinceMs) }.getOrNull().orEmpty()
            .sortedBy { it.timestampEpochMillis }.distinctBy { it.timestampEpochMillis }
        return LongArray(readings.size) { readings[it].timestampEpochMillis } to IntArray(readings.size) { readings[it].valueMgDl }
    }

    /**
     * Zu den eigenen Mahlzeiten der letzten 90 Tage den Glukoseverlauf (-30..+360 min) festhalten bzw.
     * bestehende 4h-Episoden automatisch auf 6 h erweitern, sobald Messwerte vorliegen.
     */
    fun refreshEpisodes() = viewModelScope.launch {
        val j = journal.value ?: return@launch
        val now = System.currentTimeMillis()
        val doneMap = j.episodes.associateBy { it.mealId to it.mealTime }
        val extendKeys = ArrayList<Pair<String, Long>>()
        val pendingTimes = j.meals.mapNotNull { m ->
            val inWindow = m.time in (now - EPISODE_LOOKBACK_MS)..(now - EPISODE_READY_MS)
            if (!inWindow) return@mapNotNull null
            val key = m.id to m.time
            val existing = doneMap[key]
            val needsBuild = existing == null
            val needsExtend = existing != null && key !in extensionAttempted &&
                m.time <= now - EPISODE_EXTEND_READY_MS &&
                (existing.values.size < Episodes.SIZE || (Episodes.LEGACY_SIZE until Episodes.SIZE).all { existing.values[it] == 0 })
            if (needsExtend) extendKeys.add(key)
            if (needsBuild || needsExtend) m.time else null
        }
        if (pendingTimes.isEmpty()) return@launch
        val (ts, vals) = historyArraysSince(pendingTimes.min() - 45L * 60_000L)
        if (ts.size < 10) return@launch
        repo.fillEpisodes(ts, vals)
        extensionAttempted.addAll(extendKeys)
    }

    /** Alle Teilberichte (Ueberblick/AGP, Bolus, Basal, Bewegung, Ausnahmen, Naehrwert-Einfluss) fuer den gewaehlten Zeitraum. */
    suspend fun loadAnalytics(days: Int, iobFilter: Boolean? = null): FullAnalytics = withContext(Dispatchers.Default) {
        val j = journal.value ?: return@withContext FullAnalytics(
            days = days,
            overview = null,
            bolus = BolusReport(emptyList(), emptyList(), null, null, emptyList(), emptyList()),
            basal = BasalReport(emptyList(), emptyList(), emptyList(), emptyList(), null, null, null, null, emptyList()),
            activity = ActivityReport(emptyList(), emptyList()),
            exceptions = ExceptionReport(emptyList(), null, 0, null, null, emptyList()),
            macroImpact = MacroImpactReport(0, 0, 0, null, null, 0, 0, null, null, null, null, 0, 0, null, null)
        )
        val now = System.currentTimeMillis()
        val lookbackDays = maxOf(days, 30)
        val (ts, vals) = historyArraysSince(now - lookbackDays * DAY_MS - 12L * 3_600_000L)
        val (low, high) = targetRange()
        val overview = OverviewAnalytics.compute(ts, vals, days, low, high, now)
        val bolus = BolusAnalytics.compute(j, ts, vals, days, now)
        val basal = BasalAnalytics.compute(j, ts, vals, days, now)
        val activity = ActivityAnalytics.compute(j, ts, vals, days, low, now, iobFilter)
        val exceptions = ExceptionAnalytics.compute(j, basal, ts, vals, days, low, high, now)
        val macroImpact = MacroAnalytics.compute(j, days = null, now = now)
        FullAnalytics(days, overview, bolus, basal, activity, exceptions, macroImpact)
    }

    /** Detaillierte 6h-Auswertung einer einzelnen Mahlzeit inkl. Resorptionstempo, Keywerten, Stoerereignissen & Zutaten. */
    suspend fun loadMealDetail(meal: Meal): MealDetailReport? = withContext(Dispatchers.Default) {
        val j = journal.value ?: return@withContext null
        val now = System.currentTimeMillis()
        val (ts, vals) = readingsBetween(meal.time - 90L * 60_000L, minOf(now, meal.time + 380L * 60_000L))
        val (low, high) = targetRange()
        MealDetailAnalytics.analyze(meal, j, ts, vals, low, high, now)
    }

    /** Kurzer Erfahrungswert fuer das Korrektur-Bolus-Blatt: (Anzahl ruhiger Korrekturen, Ø Abfall je IE). */
    suspend fun recentCorrectionSummary(): Pair<Int, Double>? = withContext(Dispatchers.Default) {
        val j = journal.value ?: return@withContext null
        val now = System.currentTimeMillis()
        val (ts, vals) = historyArraysSince(now - 30L * DAY_MS - 4L * 3_600_000L)
        if (ts.size < 10) return@withContext null
        val report = BolusAnalytics.compute(j, ts, vals, 30, now)
        val cf = report.observedCfOverall ?: return@withContext null
        if (report.quietCorrections.size < j.therapy.minQuietCases.coerceIn(1, 20)) null else report.quietCorrections.size to cf
    }

    /** Deutliche Anstiege der letzten [days] Tage, zu denen keine Mahlzeit eingetragen ist (neueste zuerst). */
    suspend fun unexplainedRises(days: Int = 3): List<Rise> {
        val j = journal.value ?: return emptyList()
        val from = System.currentTimeMillis() - days * DAY_MS
        val (ts, vals) = historyArraysSince(from - 2L * 60 * 60_000L)
        if (ts.size < 10) return emptyList()
        return UnexplainedRises.find(ts, vals, j.meals, from).asReversed()
    }

    /**
     * Glukoseverlauf von [from] bis [to] aus dem Verlauf der App, fuer das Tagesbild im Tagebuch: die geglaetteten
     * Verlaufspunkte, und fuer das juengste Stueck, das der Server noch nicht nachgeliefert hat, die Live-Werte.
     */
    suspend fun readingsBetween(from: Long, to: Long): Pair<LongArray, IntArray> {
        val all = runCatching { glucose.historyBetween(from, (to - 1L).coerceAtLeast(from)) }.getOrNull().orEmpty()
            .filter { it.timestampEpochMillis < to }.sortedBy { it.timestampEpochMillis }
        val smooth = all.filter { it.trend == Trend.UNKNOWN }
        val lastSmooth = smooth.lastOrNull()?.timestampEpochMillis ?: Long.MIN_VALUE
        val list = (smooth + all.filter { it.trend != Trend.UNKNOWN && it.timestampEpochMillis > lastSmooth }).distinctBy { it.timestampEpochMillis }
        return LongArray(list.size) { list[it].timestampEpochMillis } to IntArray(list.size) { list[it].valueMgDl }
    }

    /** Zielbereich der Glukose-Anzeige (mg/dL), fuer das Band im Tagesbild. */
    fun targetRange(): Pair<Int, Int> = glucose.settings.value.target.let { it.lowMgDl to it.highMgDl }

    /** Aktueller Messwert, wenn [time] jetzt meint und der Wert frisch ist - als Bezug fuer die Erfahrungskurve. */
    fun glucoseFor(time: Long): Int? {
        val now = System.currentTimeMillis()
        val reading = (glucose.state.value as? GlucoseState.Content)?.reading ?: return null
        return if (kotlin.math.abs(time - now) <= NOW_WINDOW_MS && now - reading.timestampEpochMillis <= 2 * FRESH_MS) reading.valueMgDl else null
    }

    // --- Lebensmittel von aussen: Strichcode (OFF) & Online-Suche (Open Food Facts + USDA) ---

    data class ScanUiState(
        val busy: Boolean = false,
        val message: String? = null,
        val info: String? = null,
        val food: Food? = null,
        val template: MealTemplate? = null,
        val missedBarcode: String? = null,
        val target: String = "",
        val seq: Int = 0
    )

    private val _scanUi = MutableStateFlow(ScanUiState())
    val scanUi: StateFlow<ScanUiState> = _scanUi

    var usdaApiKey: String
        get() = exportSettings?.usdaApiKey.orEmpty()
        set(v) { exportSettings?.usdaApiKey = v }

    sealed interface FreshnessResult {
        data object Fresh : FreshnessResult
        data class Unchanged(val food: Food) : FreshnessResult
        data class Updated(val old: Food, val updated: Food) : FreshnessResult
        data class Offline(val food: Food) : FreshnessResult
    }

    fun isFoodStale(food: Food, nowMs: Long = System.currentTimeMillis()): Boolean =
        isFoodStaleForOnlineCheck(food, nowMs)

    /**
     * Prueft ein gespeichertes Online-/Barcode-Lebensmittel nach 3 Monaten (90 Tagen) erneut online.
     * Ohne Verbindung oder bei Zeitueberschreitung bleiben die alten Werte unveraendert nutzbar.
     */
    suspend fun refreshFoodIfStale(food: Food): FreshnessResult {
        val now = System.currentTimeMillis()
        if (!isFoodStaleForOnlineCheck(food, now)) return FreshnessResult.Fresh
        val remote = withContext(Dispatchers.IO) {
            withTimeoutOrNull(4_000L) {
                try {
                    if (food.barcode.isNotEmpty()) {
                        lookup.byBarcode(food.barcode, forceRefresh = true)
                    } else {
                        val includeUsda = food.source == FoodSource.USDA || (journal.value?.therapy?.usdaEnabled ?: true)
                        val apiKey = exportSettings?.usdaApiKey.orEmpty()
                        val hits = lookup.search(food.name, includeUsda = includeUsda, usdaApiKey = apiKey, forceRefresh = true)
                        val targetKey = FoodDedupe.canonicalKey(food.name)
                        hits.filter { FoodDedupe.canonicalKey(it.name) == targetKey }
                            .sortedBy { if (it.source == food.source) 0 else 1 }
                            .firstOrNull()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
        } ?: return FreshnessResult.Offline(food)

        val keepUserCook = food.cookFactorSource == CookFactorSource.USER && food.hasCookConversion()
        val updated = food.copy(
            carbsPer100g = remote.carbsPer100g,
            fatPer100g = remote.fatPer100g ?: food.fatPer100g,
            proteinPer100g = remote.proteinPer100g ?: food.proteinPer100g,
            kcalPer100g = remote.kcalPer100g ?: food.kcalPer100g,
            sugarPer100g = remote.sugarPer100g ?: food.sugarPer100g,
            fiberPer100g = remote.fiberPer100g ?: food.fiberPer100g,
            portionName = food.portionName.ifBlank { remote.portionName },
            portionGrams = if (food.portionGrams > 0.0) food.portionGrams else remote.portionGrams,
            verifiedAt = now,
            cookFactor = if (keepUserCook) food.cookFactor else remote.cookFactor ?: food.cookFactor,
            cookRawGrams = if (keepUserCook) food.cookRawGrams else food.cookRawGrams,
            cookPreparedGrams = if (keepUserCook) food.cookPreparedGrams else food.cookPreparedGrams,
            preparedCarbsPer100g = if (keepUserCook) food.preparedCarbsPer100g else remote.preparedCarbsPer100g ?: food.preparedCarbsPer100g,
            cookFactorSource = if (keepUserCook) food.cookFactorSource else remote.cookFactorSource ?: food.cookFactorSource
        )
        repo.saveFood(updated)
        return if (kotlin.math.abs(updated.carbsPer100g - food.carbsPer100g) >= 0.1) {
            FreshnessResult.Updated(food, updated)
        } else {
            FreshnessResult.Unchanged(updated)
        }
    }

    /**
     * Lebensmittel zu einem Strichcode abfragen (lifecycle-sicher im ViewModel). Steht der Code schon in der
     * eigenen Datenbank, wird nach mehr als 3 Monaten kurz online geprueft (offline bleiben alte Werte nutzbar).
     */
    fun lookupBarcodeAsync(code: String, target: String) {
        val digits = code.filter { it.isDigit() }
        if (digits.isEmpty()) return
        viewModelScope.launch {
            _scanUi.update {
                it.copy(busy = true, message = null, info = null, food = null, template = null, missedBarcode = null, target = target)
            }
            var foundTemplate: MealTemplate? = null
            runCatching {
                val localFood = journal.value?.foods?.firstOrNull { it.matchesBarcode(digits) }
                if (localFood != null) {
                    when (val res = refreshFoodIfStale(localFood)) {
                        is FreshnessResult.Updated -> res.updated to
                            "Online aktualisiert (älter als 3 Monate): ${String.format(Locale.GERMANY, "%.1f", res.old.carbsPer100g)} → ${String.format(Locale.GERMANY, "%.1f", res.updated.carbsPer100g)} g KH/100 g."
                        is FreshnessResult.Offline -> res.food to "Offline – gespeicherte Werte verwendet."
                        is FreshnessResult.Unchanged -> res.food to null
                        FreshnessResult.Fresh -> localFood to null
                    }
                } else {
                    val localTpl = journal.value?.templates?.firstOrNull { it.matchesBarcode(digits) }
                    if (localTpl != null) {
                        foundTemplate = localTpl
                        null to null
                    } else {
                        lookup.byBarcode(digits) to null
                    }
                }
            }.onSuccess { (food, info) ->
                if (food != null) {
                    _scanUi.update { s ->
                        s.copy(busy = false, message = null, info = info, food = food, template = null, missedBarcode = null, target = target, seq = s.seq + 1)
                    }
                } else if (foundTemplate != null) {
                    _scanUi.update { s ->
                        s.copy(busy = false, message = null, info = null, food = null, template = foundTemplate, missedBarcode = null, target = target, seq = s.seq + 1)
                    }
                } else {
                    _scanUi.update { s ->
                        s.copy(
                            busy = false,
                            info = "Strichcode $digits nicht gefunden – jetzt anlegen oder verknüpfen.",
                            message = null,
                            food = null,
                            template = null,
                            missedBarcode = digits,
                            target = target,
                            seq = s.seq + 1
                        )
                    }
                }
            }.onFailure { e ->
                _scanUi.update {
                    it.copy(busy = false, info = null, message = "Abfrage fehlgeschlagen: ${e.message ?: "keine Verbindung"}", target = target)
                }
            }
        }
    }

    fun consumeScanResult() = _scanUi.update { it.copy(food = null, template = null) }
    fun consumeMissedBarcode() = _scanUi.update { it.copy(missedBarcode = null, info = null) }
    fun setScanMessage(msg: String, target: String) = _scanUi.update { it.copy(busy = false, message = msg, info = null, food = null, template = null, missedBarcode = null, target = target) }
    fun clearScanMessage() = _scanUi.update { it.copy(message = null, info = null) }

    /**
     * Lebensmittel zu einem Strichcode. Steht der Code schon in der eigenen Datenbank, wird nach > 3 Monaten
     * online geprueft (offline Fallback); sonst wird online nachgeschlagen und gespeichert. null = nichts gefunden.
     */
    suspend fun foodByBarcode(code: String): Food? {
        val digits = code.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        journal.value?.foods?.firstOrNull { it.matchesBarcode(digits) }?.let { local ->
            return when (val res = refreshFoodIfStale(local)) {
                is FreshnessResult.Updated -> res.updated
                is FreshnessResult.Unchanged -> res.food
                is FreshnessResult.Offline -> res.food
                FreshnessResult.Fresh -> local
            }
        }
        val found = lookup.byBarcode(digits) ?: return null
        return adoptFood(found)
    }

    /** Nicht-blockierender Blick in den Online-Suchcache (ohne Netz/Platte). */
    fun cachedOnlineSearch(query: String): List<Food>? {
        val includeUsda = journal.value?.therapy?.usdaEnabled ?: true
        return lookup.cachedSearch(query, includeUsda = includeUsda)
    }

    /** Volltextsuche online (Open Food Facts + optional USDA); Treffer bleiben dauerhaft im Cache. */
    suspend fun searchOnline(query: String, forceRefresh: Boolean = false): List<Food> {
        val includeUsda = journal.value?.therapy?.usdaEnabled ?: true
        val apiKey = exportSettings?.usdaApiKey.orEmpty()
        return lookup.search(query, includeUsda = includeUsda, usdaApiKey = apiKey, forceRefresh = forceRefresh)
    }

    /** Einen Online-/Referenz-Treffer in die eigene Datenbank uebernehmen - oder den schon vorhandenen Eintrag liefern. */
    suspend fun adoptFood(found: Food): Food {
        val nowVerified = when {
            found.verifiedAt > 0L -> found.verifiedAt
            found.source == FoodSource.BARCODE || found.source == FoodSource.USDA || found.barcode.isNotEmpty() ->
                System.currentTimeMillis()
            else -> 0L
        }
        val existing = journal.value?.foods.orEmpty()
        if (found.barcode.isNotEmpty()) {
            existing.firstOrNull { it.matchesBarcode(found.barcode) }?.let { return it }
        }
        if (found.source == FoodSource.BLS || found.source == FoodSource.SWISS) {
            existing.firstOrNull {
                (it.source == FoodSource.BLS || it.source == FoodSource.SWISS) &&
                    it.name.equals(found.name, ignoreCase = true)
            }?.let { return it }
        }
        val key = FoodDedupe.canonicalKey(found.name)
        existing.firstOrNull {
            FoodDedupe.canonicalKey(it.name) == key && kotlin.math.abs(it.carbsPer100g - found.carbsPer100g) < 0.1
        }?.let { old ->
            val betterSource = if (old.source == FoodSource.OWN && found.source != FoodSource.OWN) found.source else old.source
            val newFat = old.fatPer100g ?: found.fatPer100g
            val newProt = old.proteinPer100g ?: found.proteinPer100g
            val newKcal = old.kcalPer100g ?: found.kcalPer100g
            val newSugar = old.sugarPer100g ?: found.sugarPer100g
            val newFiber = old.fiberPer100g ?: found.fiberPer100g
            val newPortionName = old.portionName.ifBlank { found.portionName }
            val newPortionGrams = if (old.portionGrams > 0.0) old.portionGrams else found.portionGrams
            val newBarcode = old.barcode.ifEmpty { found.barcode }
            val newVerifiedAt = maxOf(old.verifiedAt, nowVerified)
            val keepOldCook = old.cookFactorSource == CookFactorSource.USER && old.hasCookConversion()
            val newCookFactor = if (keepOldCook) old.cookFactor else old.cookFactor ?: found.cookFactor
            val newPrepCarbs = if (keepOldCook) old.preparedCarbsPer100g else old.preparedCarbsPer100g ?: found.preparedCarbsPer100g
            val newCookSource = if (keepOldCook) old.cookFactorSource else old.cookFactorSource ?: found.cookFactorSource
            val newDefaultCooked = (old.defaultCooked || found.defaultCooked) && (newCookFactor != null || newPrepCarbs != null)
            if (betterSource != old.source || newFat != old.fatPer100g || newProt != old.proteinPer100g ||
                newKcal != old.kcalPer100g || newSugar != old.sugarPer100g || newFiber != old.fiberPer100g ||
                newPortionGrams != old.portionGrams || newBarcode != old.barcode || newVerifiedAt != old.verifiedAt ||
                newCookFactor != old.cookFactor || newPrepCarbs != old.preparedCarbsPer100g ||
                newCookSource != old.cookFactorSource || newDefaultCooked != old.defaultCooked
            ) {
                val upgraded = old.copy(
                    source = betterSource,
                    fatPer100g = newFat,
                    proteinPer100g = newProt,
                    kcalPer100g = newKcal,
                    sugarPer100g = newSugar,
                    fiberPer100g = newFiber,
                    portionName = newPortionName,
                    portionGrams = newPortionGrams,
                    barcode = newBarcode,
                    verifiedAt = newVerifiedAt,
                    cookFactor = newCookFactor,
                    preparedCarbsPer100g = newPrepCarbs,
                    cookFactorSource = newCookSource,
                    defaultCooked = newDefaultCooked
                )
                repo.saveFood(upgraded)
                return upgraded
            }
            return old
        }
        val food = found.copy(id = repo.newId(), verifiedAt = nowVerified)
        repo.saveFood(food)
        return food
    }

    // --- Garfaktoren (roh <-> gekocht) & Rohgewicht zwischenspeichern ---

    /** Speichert einen selbst gewogenen oder uebernommenen Garfaktor am Lebensmittel. */
    suspend fun saveFoodCookFactor(
        food: Food,
        factor: Double,
        rawGrams: Double? = null,
        cookedGrams: Double? = null,
        source: CookFactorSource = CookFactorSource.USER,
        setDefaultCooked: Boolean = true
    ): Food {
        val base = if (food.id.isEmpty()) adoptFood(food) else (journal.value?.foods?.firstOrNull { it.id == food.id } ?: food)
        val cleanFactor = factor.coerceIn(0.2, 8.0)
        val updated = base.copy(
            cookFactor = cleanFactor,
            cookRawGrams = rawGrams?.takeIf { it > 0.0 },
            cookPreparedGrams = cookedGrams?.takeIf { it > 0.0 },
            preparedCarbsPer100g = null,
            cookFactorSource = source,
            defaultCooked = setDefaultCooked,
            pendingRawGrams = null
        )
        repo.saveFood(updated)
        return updated
    }

    /** Entfernt die gespeicherte Koch-Umrechnung an diesem Lebensmittel. */
    suspend fun clearFoodCookFactor(food: Food): Food {
        val current = if (food.id.isNotEmpty()) journal.value?.foods?.firstOrNull { it.id == food.id } ?: food else food
        val cleared = current.copy(
            cookFactor = null,
            cookRawGrams = null,
            cookPreparedGrams = null,
            preparedCarbsPer100g = null,
            cookFactorSource = null,
            defaultCooked = false
        )
        if (cleared.id.isNotEmpty()) repo.saveFood(cleared)
        return cleared
    }

    /** Merkt das Rohgewicht eines Lebensmittels fuer spaeter ("Nach dem Kochen fertigwiegen"). */
    suspend fun savePendingRawWeight(food: Food, rawGrams: Double): Food {
        val base = if (food.id.isEmpty()) adoptFood(food) else (journal.value?.foods?.firstOrNull { it.id == food.id } ?: food)
        val updated = base.copy(pendingRawGrams = rawGrams.takeIf { it > 0.0 })
        repo.saveFood(updated)
        return updated
    }

    fun clearPendingRawWeight(foodId: String) = viewModelScope.launch {
        val cur = journal.value?.foods?.firstOrNull { it.id == foodId } ?: return@launch
        if (cur.pendingRawGrams != null) repo.saveFood(cur.copy(pendingRawGrams = null))
    }

    fun setFoodDefaultCooked(foodId: String, cooked: Boolean) = viewModelScope.launch {
        val cur = journal.value?.foods?.firstOrNull { it.id == foodId } ?: return@launch
        if (cur.defaultCooked != cooked) repo.saveFood(cur.copy(defaultCooked = cooked))
    }

    suspend fun estimateCookFactorWithAi(foodName: String, rawCarbsPer100g: Double): Double? {
        val rec = recognizer ?: return null
        return runCatching {
            if (rec.status() != PhotoStatus.READY) null else rec.estimateCookFactor(foodName, rawCarbsPer100g)
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            null
        }
    }

    // --- Uebernahme aus anderen Apps und Export ---

    /** Fremddatei lesen (Snaq-Bericht oder LibreView-Export); gespeichert wird dabei nichts. */
    suspend fun readImport(uri: Uri): ImportBatch = files.read(uri)

    /** Was die Uebernahme ergaebe - fuer die Vorschau. */
    fun previewImport(batch: ImportBatch): ImportResult = repo.previewImport(batch)

    fun confirmImport(batch: ImportBatch, onDone: (ImportResult) -> Unit) = viewModelScope.launch { onDone(repo.importBatch(batch)) }

    fun removeImported() = viewModelScope.launch { repo.removeImported() }

    /** Tagebuch als CSV zum Teilen; null, solange der Bestand nicht geladen ist. */
    suspend fun shareIntent(): Intent? = journal.value?.let { files.shareIntent(it) }

    /** Tagebuch als Nightscout-Behandlungen (JSON) zum Teilen. */
    suspend fun shareTreatments(): Intent? = journal.value?.let { files.shareTreatments(it) }

    /** Eigene Lebensmittel-Datenbank (inkl. Garfaktoren) als CSV zum Teilen. */
    suspend fun shareFoodsCsv(): Intent? = journal.value?.let { files.shareFoodsCsv(it) }

    data class BackupOptions(
        val includeGlucose: Boolean = true,
        val includeJournalAndHealth: Boolean = true,
        val includeFoodsAndCatalogs: Boolean = true,
        val includeReferences: Boolean = true,
        val includePhotos: Boolean = true,
        val includeSettings: Boolean = true
    )

    fun photoBackupStats(): Pair<Int, Long> =
        photos.allPhotoFiles().size to photos.totalPhotoBytes()

    suspend fun glucoseBackupCount(): Int =
        glucose.exportHistoryBackup().first.size

    /** Baut die vollstaendige Gesamtsicherung (v2) gemaess Auswahl zusammen. */
    suspend fun buildFullBackup(options: BackupOptions = BackupOptions()): JournalFiles.FullBackupData? {
        val j = journal.value ?: return null
        val filteredJournal = de.glucobridge.domain.Journal(
            foods = if (options.includeFoodsAndCatalogs) j.foods else emptyList(),
            templates = if (options.includeFoodsAndCatalogs) j.templates else emptyList(),
            meals = if (options.includeJournalAndHealth) j.meals else emptyList(),
            doses = if (options.includeJournalAndHealth) j.doses else emptyList(),
            activities = if (options.includeJournalAndHealth) j.activities else emptyList(),
            therapy = j.therapy,
            episodes = if (options.includeJournalAndHealth) j.episodes else emptyList(),
            notes = if (options.includeJournalAndHealth) j.notes else emptyList(),
            plannedBoluses = if (options.includeJournalAndHealth) j.plannedBoluses else emptyList()
        )
        val (readings, lowDecs) = if (options.includeGlucose) {
            glucose.exportHistoryBackup()
        } else {
            emptyList<de.glucobridge.core.model.GlucoseReading>() to emptyList()
        }
        return JournalFiles.FullBackupData(
            journal = filteredJournal,
            photoAliases = if (options.includeFoodsAndCatalogs) aliases?.all().orEmpty() else emptyList(),
            bls = if (options.includeReferences) bls.blsFoods() else emptyList(),
            swiss = if (options.includeReferences) bls.swissFoods() else emptyList(),
            searchCacheJson = if (options.includeFoodsAndCatalogs) lookup.exportCacheJson() else null,
            glucoseReadings = readings,
            lowDecisions = lowDecs,
            appSettingsLines = if (options.includeSettings) appSettingsStore?.exportLines().orEmpty() else emptyList(),
            exportSettingsLines = if (options.includeSettings) exportSettings?.exportNonSensitiveLines().orEmpty() else emptyList(),
            vessels = if (options.includeFoodsAndCatalogs) watchDraftStore?.vessels?.value.orEmpty() else emptyList(),
            openPots = if (options.includeFoodsAndCatalogs) watchDraftStore?.openPots?.value.orEmpty() else emptyList(),
            watchActivityLines = if (options.includeJournalAndHealth) watchActivityLog?.exportLines().orEmpty() else emptyList(),
            libreSentText = if (options.includeJournalAndHealth) files.readLibreSentText() else null,
            photoFiles = if (options.includePhotos) photos.allPhotoFiles() else emptyList()
        )
    }

    /** Gesamtsicherung als .zip zum Teilen. */
    suspend fun shareFullBackup(options: BackupOptions = BackupOptions()): Intent? =
        buildFullBackup(options)?.let { files.shareFullBackupZip(it) }

    /** Gesamtsicherung direkt in eine gewaehlte Zieldatei schreiben. */
    suspend fun saveFullBackupToUri(uri: Uri, options: BackupOptions = BackupOptions()): Boolean {
        val data = buildFullBackup(options) ?: return false
        files.writeFullBackupToUri(uri, data)
        return true
    }

    suspend fun readFullBackup(uri: Uri): JournalFiles.FullBackupData = files.readFullBackupZip(uri)

    suspend fun restoreFullBackup(
        data: JournalFiles.FullBackupData,
        sourceUri: Uri? = null,
        includeGlucose: Boolean = true,
        includePhotos: Boolean = true,
        includeTherapy: Boolean = false,
        includeAppSettings: Boolean = false,
        includeReferences: Boolean = true
    ): String {
        var appSettingsRestored = false
        if (includeAppSettings && data.appSettingsLines.isNotEmpty() && appSettingsStore != null) {
            var restoredSettings = appSettingsStore.importLines(data.appSettingsLines)
            if (includeGlucose && data.glucoseReadings.isNotEmpty() && restoredSettings.historyRetentionDays > 0) {
                val oldest = data.glucoseReadings.minOf { it.timestampEpochMillis }
                val cutoff = System.currentTimeMillis() - restoredSettings.historyRetentionDays * 86_400_000L
                if (oldest < cutoff) {
                    restoredSettings = restoredSettings.copy(historyRetentionDays = 0)
                    appSettingsStore.save(restoredSettings)
                }
            }
            glucose.updateSettings { restoredSettings }
            appSettingsRestored = true
        }
        val exportCfgRestored = if (includeAppSettings && data.exportSettingsLines.isNotEmpty()) {
            exportSettings?.importNonSensitiveLines(data.exportSettingsLines) == true
        } else false

        val summary = repo.mergeBackup(data.journal, includeTherapy = includeTherapy)
        if (summary.plannedAdded > 0) {
            bolusTimerManager?.scheduleAllPending()
        }
        val (glucoseAdded, lowAdded) = if (includeGlucose) {
            glucose.restoreHistoryBackup(data.glucoseReadings, data.lowDecisions)
        } else 0 to 0

        val aliasAdded = aliases?.mergeAll(data.photoAliases) ?: 0
        val cacheAdded = data.searchCacheJson?.let { lookup.importCacheJson(it) } ?: 0
        val vesselsAdded = watchDraftStore?.mergeVessels(data.vessels) ?: 0
        val potsAdded = watchDraftStore?.mergeOpenPots(data.openPots) ?: 0
        val watchLogAdded = if (watchActivityLog?.importLines(data.watchActivityLines) == true) 1 else 0
        val libreSentAdded = files.mergeLibreSentText(data.libreSentText)
        val photosAdded = if (includePhotos && sourceUri != null && data.photoCount > 0) {
            files.restorePhotosFromBackupZip(sourceUri, photos)
        } else 0

        var blsSaved = 0
        var swissSaved = 0
        if (includeReferences) {
            if (data.bls.isNotEmpty() && bls.blsCount() == 0) {
                bls.save(data.bls)
                blsSaved = data.bls.size
            }
            if (data.swiss.isNotEmpty() && bls.swissCount() == 0) {
                bls.saveSwiss(data.swiss)
                swissSaved = data.swiss.size
            }
            if (blsSaved > 0 || swissSaved > 0) loadDbCounts()
        }
        val parts = buildList {
            if (glucoseAdded > 0) add("$glucoseAdded Glukosewerte")
            if (lowAdded > 0) add("$lowAdded Tief-Bewertungen")
            if (summary.foodsAdded > 0) add("${summary.foodsAdded} Lebensmittel neu")
            if (summary.foodsUpdated > 0) add("${summary.foodsUpdated} Lebensmittel ergänzt")
            if (summary.templatesAdded > 0) add("${summary.templatesAdded} Gerichte")
            if (summary.mealsAdded > 0) add("${summary.mealsAdded} Mahlzeiten")
            if (summary.dosesAdded > 0) add("${summary.dosesAdded} Gaben")
            if (summary.activitiesAdded > 0) add("${summary.activitiesAdded} Aktivitäten")
            if (summary.episodesAdded > 0) add("${summary.episodesAdded} Verläufe")
            if (summary.notesAdded > 0) add("${summary.notesAdded} Notizen")
            if (summary.plannedAdded > 0) add("${summary.plannedAdded} Timer")
            if (vesselsAdded > 0) add("$vesselsAdded Topf-Taras")
            if (potsAdded > 0) add("$potsAdded offene Töpfe")
            if (aliasAdded > 0) add("$aliasAdded Foto-Zuordnungen")
            if (photosAdded > 0) add("$photosAdded Fotos")
            if (cacheAdded > 0) add("$cacheAdded Suchcache-Einträge")
            if (blsSaved > 0) add("BLS ($blsSaved)")
            if (swissSaved > 0) add("Schweizer DB ($swissSaved)")
            if (watchLogAdded > 0) add("Uhr-Bewegungsprotokoll")
            if (libreSentAdded > 0) add("Libre-Übertragsstatus ($libreSentAdded)")
            if (summary.therapyRestored) add("Therapie-Faktoren")
            if (appSettingsRestored || exportCfgRestored) add("App-Einstellungen")
        }
        return if (parts.isEmpty()) "Alle Daten aus dem Backup waren bereits vorhanden." else "Übernommen: ${parts.joinToString(", ")}."
    }

    /** Noch aktives Bolusinsulin jetzt (IE). */
    fun activeInsulin(now: Long): Double {
        val j = journal.value ?: return 0.0
        return j.therapy.bolusCurve().active(j.doses, now)
    }

    internal fun publishPhoneDraft(draft: MealDraft) {
        val store = watchDraftStore ?: return
        if (!draft.edit.isNew) return
        val scaledItems = draft.scaled
        if (scaledItems.isEmpty()) return

        val foodsById = journal.value?.foods?.associateBy { it.id }.orEmpty()
        val sharedItems = scaledItems.mapIndexed { idx, mi ->
            val food = foodsById[mi.foodId]
            val altC = if (food != null && food.hasCookConversion()) {
                if (mi.cooked) food.carbsPer100g else food.effectiveCarbsPer100g(cooked = true)
            } else 0.0
            SharedDraftItem(
                id = "ph_${idx + 1}",
                name = mi.name,
                grams = mi.grams,
                carbsPer100g = mi.carbsPer100g,
                foodId = mi.foodId,
                source = if (draft.potSourceItems != null) "WEIGHED" else "SPOKEN_MATCH",
                cooked = mi.cooked,
                altCarbsPer100g = altC
            )
        }
        val title = draft.mealName.ifBlank { draft.templateName }.ifBlank { draft.dishName }
        val cur = store.draft.value
        val sameItems = cur != null &&
            cur.items.size == sharedItems.size &&
            cur.title == title &&
            cur.templateId == draft.templateId &&
            cur.items.zip(sharedItems).all { (a, b) ->
                a.name == b.name &&
                    kotlin.math.abs(a.grams - b.grams) < 0.1 &&
                    kotlin.math.abs(a.carbsPer100g - b.carbsPer100g) < 0.05 &&
                    a.foodId == b.foodId
            }
        if (sameItems) return

        val draftId = draft.syncedDraftId.ifBlank { newId() }
        val nextRev = maxOf(draft.syncedRev, cur?.takeIf { it.draftId == draftId }?.rev ?: 0) + 1
        draft.syncedDraftId = draftId
        draft.syncedRev = nextRev
        store.updateDraft(
            SharedDraftSnapshot(
                draftId = draftId,
                rev = nextRev,
                updatedAt = System.currentTimeMillis(),
                origin = "PHONE",
                mode = cur?.takeIf { it.draftId == draftId }?.mode ?: "PLATE",
                title = title,
                templateId = draft.templateId,
                saveAsFavorite = draft.templateName.isNotBlank(),
                defaultSeaMin = draft.lead.takeIf { it > 0 },
                defaultSplitSpec = "",
                items = sharedItems
            )
        )
    }

    fun clearSharedDraft() {
        watchDraftStore?.clearDraft(origin = "PHONE")
    }

    fun recordFinishedPot(
        name: String,
        carbsPer100g: Double,
        netGrams: Double,
        scoopedGrams: Double,
        templateId: String = ""
    ) {
        watchDraftStore?.recordOpenPot(name, carbsPer100g, netGrams, scoopedGrams, templateId)
    }

    /**
     * Rechnung fuer [carbs] zum Zeitpunkt [time]; null, wenn sie abgeschaltet ist oder das Modul fehlt.
     * Der Korrektur-Anteil nutzt den aktuellen Messwert nur, wenn die Eingabe fuer jetzt gilt und der
     * Wert frisch und unauffaellig ist. [excludeDoseId]: die gerade bearbeitete Gabe zaehlt nicht als aktiv.
     */
    fun suggestion(carbs: Double?, time: Long, excludeDoseId: String?): DoseSuggestion? {
        val s = suggester ?: return null
        val j = journal.value ?: return null
        if (!j.therapy.suggestionEnabled) return null
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply { timeInMillis = time }
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val content = glucose.state.value as? GlucoseState.Content
        val reading = content?.reading
        val issue = when {
            kotlin.math.abs(time - now) > NOW_WINDOW_MS -> "Eintrag gilt nicht für jetzt"
            reading == null -> "kein Messwert"
            now - reading.timestampEpochMillis > FRESH_MS || content.sensor.gap != null -> "Messwert ist nicht aktuell"
            content.sensor.suddenDrop != null -> "sehr schneller Abfall, Messwert unsicher"
            content.sensor.bridgedDip != null -> "gerade ein Einbruch im Sensorwert"
            else -> ""
        }
        val from = time - RECENT_DOSES_MS
        return s.suggest(
            DoseInput(
                carbs = carbs, time = time, minuteOfDay = minuteOfDay,
                glucose = reading?.valueMgDl, glucoseUsable = issue.isEmpty(), glucoseIssue = issue,
                falling = reading?.trend == Trend.FALLING || reading?.trend == Trend.FALLING_QUICK,
                doses = j.doses.filter { it.kind == InsulinKind.BOLUS && it.time in from..time && it.id != excludeDoseId }
            ),
            j.therapy
        )
    }

    private companion object {
        const val NOW_WINDOW_MS = 10L * 60_000L
        const val FRESH_MS = 5L * 60_000L
        const val RECENT_DOSES_MS = 8L * 60 * 60_000L
        const val DAY_MS = 24L * 60 * 60_000L
        const val EPISODE_LOOKBACK_MS = 90L * DAY_MS
        const val EPISODE_READY_MS = 250L * 60_000L
        const val EPISODE_EXTEND_READY_MS = 370L * 60_000L
    }
}
