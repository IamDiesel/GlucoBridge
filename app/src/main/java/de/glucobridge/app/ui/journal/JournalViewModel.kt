package de.glucobridge.app.ui.journal

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.data.JournalFiles
import de.glucobridge.app.data.MealPhotos
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.BlsStore
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.BlsParse
import de.glucobridge.domain.DoseInput
import de.glucobridge.domain.DoseSuggester
import de.glucobridge.domain.DoseSuggestion
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Food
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
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PhotoRecognizer
import de.glucobridge.domain.PhotoResult
import de.glucobridge.domain.PhotoStatus
import de.glucobridge.domain.RecentMeal
import de.glucobridge.domain.RecognizedFood
import de.glucobridge.domain.Rise
import de.glucobridge.domain.UnexplainedRises
import de.glucobridge.domain.TherapySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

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
    val photoProblem: String? = null
) : ViewModel() {
    val journal = repo.journal

    fun newId(): String = repo.newId()

    /** Mahlzeit speichern, dazu optional den Bolus und eine neue Vorlage aus denselben Positionen. */
    fun saveMeal(meal: Meal, dose: InsulinDose?, removeDoseId: String?, templateName: String?) = viewModelScope.launch {
        repo.saveMeal(meal)
        if (dose != null) repo.saveDose(dose) else if (removeDoseId != null) repo.deleteDose(removeDoseId)
        // Als Gericht gemerkt: die Marke kommt direkt aus der Uhrzeit der Mahlzeit, aendern kann der Nutzer sie jederzeit.
        if (!templateName.isNullOrBlank()) {
            val tags = journal.value?.let { setOf(Favorites.tagAt(meal.time, it.therapy)) } ?: emptySet()
            repo.saveTemplate(MealTemplate(repo.newId(), templateName.trim(), meal.items, tags = tags))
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
        photos.delete(id)
    }

    // --- Foto: Lebensmittel erkennen (auf dem Geraet; null/UNAVAILABLE, wenn es das hier nicht gibt) ---

    suspend fun photoStatus(): PhotoStatus? = recognizer?.status()

    suspend fun preparePhoto(onProgress: (Long) -> Unit) { recognizer?.prepare(onProgress) }

    suspend fun recognizePhoto(mealId: String): PhotoResult {
        val r = recognizer ?: return PhotoResult("", emptyList())
        val jpeg = photos.jpeg(mealId) ?: return PhotoResult("", emptyList())
        return r.recognize(jpeg)
    }

    // --- Zuordnung: zu einem Namen das passende Lebensmittel (eigene, dann BLS im passenden Zustand) ---

    /** Treffer zu [name]; [cooked] = gegart/roh/egal. Rechnet nicht im Oberflaechen-Thread. */
    suspend fun matchFood(name: String, cooked: Boolean?): FoodMatch {
        val own = journal.value?.foods.orEmpty()
        val all = bls.foods()
        return withContext(Dispatchers.Default) { FoodMatcher.match(name, cooked, own, all) }
    }

    /** Positionen fuer die auf einem Foto erkannten Lebensmittel - jede mit ihrem besten Treffer oder als Schaetzung. */
    suspend fun itemsFor(found: List<RecognizedFood>): List<MealItem> {
        val own = journal.value?.foods.orEmpty()
        val all = bls.foods()
        return withContext(Dispatchers.Default) { found.map { FoodMatcher.itemFor(it, own, all) } }
    }

    /** Der BLS-Eintrag im anderen Zustand (roh <-> gegart) zu [name], falls es ihn gibt. */
    suspend fun blsSibling(name: String): Food? {
        val all = bls.foods()
        return withContext(Dispatchers.Default) { FoodMatcher.sibling(name, all)?.toFood() }
    }

    fun saveDose(dose: InsulinDose) = viewModelScope.launch { repo.saveDose(dose) }
    fun deleteDose(id: String) = viewModelScope.launch { repo.deleteDose(id) }
    fun saveFood(food: Food) = viewModelScope.launch { repo.saveFood(food) }
    fun deleteFood(id: String) = viewModelScope.launch { repo.deleteFood(id) }
    fun saveTemplate(template: MealTemplate) = viewModelScope.launch { repo.saveTemplate(template) }
    fun saveActivity(event: ActivityEvent) = viewModelScope.launch { repo.saveActivity(event) }
    fun deleteActivity(id: String) = viewModelScope.launch { repo.deleteActivity(id) }
    fun saveNote(note: JournalNote) = viewModelScope.launch { repo.saveNote(note) }
    fun deleteNote(id: String) = viewModelScope.launch { repo.deleteNote(id) }

    // --- Bundeslebensmittelschluessel: Nachschlagetabelle, die der Nutzer selbst einliest ---

    /**
     * Stand des BLS-Einlesens. Liegt hier und nicht in der Oberflaeche, damit Meldung und Vorschau erhalten
     * bleiben, auch wenn der Bildschirm zwischendurch neu aufgebaut wird. [count] -1 = noch nicht gezaehlt.
     */
    data class BlsUi(
        val count: Int = -1,
        val busy: Boolean = false,
        val status: String? = null,
        val failed: Boolean = false,
        val preview: BlsParse? = null
    )
    private val _blsUi = MutableStateFlow(BlsUi())
    val blsUi: StateFlow<BlsUi> = _blsUi

    fun loadBlsCount() = viewModelScope.launch {
        val n = bls.foods().size
        _blsUi.update { it.copy(count = n) }
    }
    /** Datensatz selbst beim Max Rubner-Institut holen und lesen; gespeichert wird erst nach der Vorschau. */
    fun downloadBls() = runBls("Verbinde mit blsdb.de …", "Herunterladen fehlgeschlagen") { files.downloadBls(it) }
    /** Eine selbst geladene Datei (ZIP oder Excel) lesen. */
    fun readBls(uri: Uri) = runBls("Lese die Datei …", "Die Datei ließ sich nicht lesen") { files.readBls(uri, it) }

    private fun runBls(first: String, problem: String, work: suspend ((String) -> Unit) -> BlsParse) {
        if (_blsUi.value.busy) return
        _blsUi.update { it.copy(busy = true, status = first, failed = false, preview = null) }
        viewModelScope.launch {
            try {
                val parsed = work { text -> _blsUi.update { s -> s.copy(status = text) } }
                if (parsed.foods.isEmpty()) {
                    _blsUi.update { it.copy(busy = false, failed = true, status = "Nichts übernommen. ${parsed.info}") }
                } else {
                    _blsUi.update { it.copy(busy = false, status = "Gelesen – bitte die Vorschau bestätigen.", preview = parsed) }
                }
            } catch (e: CancellationException) {
                _blsUi.update { it.copy(busy = false, status = null) }
                throw e
            } catch (e: Throwable) {
                // Auch Speichermangel soll als Meldung ankommen statt als stiller Abbruch.
                println("[GlucoBridge][BLS] Fehler: ${e.javaClass.name}: ${e.message}")
                val detail = e.message?.takeIf { it.isNotBlank() }?.let { if (e is java.io.IOException) it else "${e.javaClass.simpleName}: $it" } ?: e.javaClass.simpleName
                _blsUi.update { it.copy(busy = false, failed = true, status = "$problem: $detail") }
            }
        }
    }
    fun confirmBls() {
        val parsed = _blsUi.value.preview ?: return
        _blsUi.update { it.copy(preview = null, busy = true, status = "Speichere …") }
        viewModelScope.launch {
            try {
                bls.save(parsed.foods)
                val n = bls.foods().size
                _blsUi.update { it.copy(busy = false, count = n, failed = false, status = "BLS eingelesen: $n Lebensmittel.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _blsUi.update { it.copy(busy = false, failed = true, status = "Speichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }
    fun dismissBls() = _blsUi.update { it.copy(preview = null, status = "Nicht übernommen.") }
    fun removeBls() = viewModelScope.launch {
        bls.clear()
        _blsUi.update { it.copy(count = 0, failed = false, status = "BLS-Daten entfernt.") }
    }
    suspend fun blsCount(): Int = bls.foods().size
    /** Treffer im BLS als noch nicht gespeicherte Lebensmittel. */
    suspend fun searchBls(query: String): List<Food> = bls.search(query).map { it.toFood() }
    fun deleteTemplate(id: String) = viewModelScope.launch { repo.deleteTemplate(id) }
    fun updateTherapy(transform: (TherapySettings) -> TherapySettings) = viewModelScope.launch { repo.updateTherapy(transform) }

    // --- Auswertung der Mahlzeiten ---

    /**
     * Zu den eigenen Mahlzeiten der letzten zwei Wochen den Glukoseverlauf aus dem Verlauf der App festhalten,
     * sobald die vier Stunden danach vollstaendig sind. (Aeltere, uebernommene Mahlzeiten bekommen ihn aus
     * dem LibreView-Export.)
     */
    fun refreshEpisodes() = viewModelScope.launch {
        val j = journal.value ?: return@launch
        val now = System.currentTimeMillis()
        val done = j.episodes.map { it.mealId to it.mealTime }.toHashSet()
        val pending = j.meals.filter { it.time in (now - EPISODE_LOOKBACK_MS)..(now - EPISODE_READY_MS) && (it.id to it.time) !in done }
        if (pending.isEmpty()) return@launch
        val readings = runCatching { glucose.historySince(pending.minOf { it.time } - 45L * 60_000L) }.getOrNull().orEmpty()
            .sortedBy { it.timestampEpochMillis }.distinctBy { it.timestampEpochMillis }
        if (readings.size < 10) return@launch
        repo.fillEpisodes(LongArray(readings.size) { readings[it].timestampEpochMillis }, IntArray(readings.size) { readings[it].valueMgDl })
    }

    /** Deutliche Anstiege der letzten [days] Tage, zu denen keine Mahlzeit eingetragen ist (neueste zuerst). */
    suspend fun unexplainedRises(days: Int = 3): List<Rise> {
        val j = journal.value ?: return emptyList()
        val from = System.currentTimeMillis() - days * 24L * 60 * 60_000L
        val readings = runCatching { glucose.historySince(from - 2L * 60 * 60_000L) }.getOrNull().orEmpty()
            .sortedBy { it.timestampEpochMillis }.distinctBy { it.timestampEpochMillis }
        if (readings.size < 10) return emptyList()
        return UnexplainedRises.find(
            LongArray(readings.size) { readings[it].timestampEpochMillis }, IntArray(readings.size) { readings[it].valueMgDl }, j.meals, from
        ).asReversed()
    }

    /** Aktueller Messwert, wenn [time] jetzt meint und der Wert frisch ist - als Bezug fuer die Erfahrungskurve. */
    fun glucoseFor(time: Long): Int? {
        val now = System.currentTimeMillis()
        val reading = (glucose.state.value as? GlucoseState.Content)?.reading ?: return null
        return if (kotlin.math.abs(time - now) <= NOW_WINDOW_MS && now - reading.timestampEpochMillis <= 2 * FRESH_MS) reading.valueMgDl else null
    }

    // --- Lebensmittel von aussen: Strichcode und Online-Suche (Open Food Facts) ---

    /**
     * Lebensmittel zu einem Strichcode. Steht der Code schon in der eigenen Datenbank, kommt es von dort
     * (keine Abfrage); sonst wird online nachgeschlagen und der Treffer gespeichert. null = nichts gefunden.
     */
    suspend fun foodByBarcode(code: String): Food? {
        val digits = code.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        journal.value?.foods?.firstOrNull { it.barcode == digits }?.let { return it }
        val found = lookup.byBarcode(digits) ?: return null
        return adoptFood(found)
    }

    /** Volltextsuche online; die Treffer sind noch nicht gespeichert. */
    suspend fun searchOnline(query: String): List<Food> = lookup.search(query)

    /** Einen Online-Treffer in die eigene Datenbank uebernehmen - oder den schon vorhandenen Eintrag liefern. */
    suspend fun adoptFood(found: Food): Food {
        if (found.barcode.isNotEmpty()) journal.value?.foods?.firstOrNull { it.barcode == found.barcode }?.let { return it }
        // BLS-Treffer haben keinen Strichcode: derselbe Name aus derselben Quelle ist dasselbe Lebensmittel.
        if (found.source == FoodSource.BLS) {
            journal.value?.foods?.firstOrNull { it.source == FoodSource.BLS && it.name == found.name }?.let { return it }
        }
        val food = found.copy(id = repo.newId())
        repo.saveFood(food)
        return food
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

    /** Noch aktives Bolusinsulin jetzt (IE). */
    fun activeInsulin(now: Long): Double {
        val j = journal.value ?: return 0.0
        return j.therapy.bolusCurve().active(j.doses, now)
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
        const val EPISODE_LOOKBACK_MS = 14L * 24 * 60 * 60_000L
        const val EPISODE_READY_MS = 250L * 60_000L
    }
}
