package de.glucobridge.data.repository

import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityTracker
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.ImportBatch
import de.glucobridge.domain.ImportResult
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalCodec
import de.glucobridge.domain.JournalImport
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.JournalPart
import de.glucobridge.domain.JournalStore
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.TherapySettings
import de.glucobridge.domain.WatchPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Tagebuch-Bestand als Dateien in einem Ordner (eine Datei je Art, eine Zeile je Datensatz, siehe
 * [JournalCodec]). Geschrieben wird erst in eine Nebendatei und dann umbenannt - ein Abbruch mitten im
 * Schreiben laesst die alte Datei unversehrt.
 */
class FileJournalStore(private val dir: File) : JournalStore {
    private fun file(name: String) = File(dir, name)

    private fun lines(name: String): List<String> =
        runCatching { file(name).takeIf { it.exists() }?.readLines(Charsets.UTF_8) }.getOrNull().orEmpty().filter { it.isNotBlank() }

    private fun write(name: String, lines: List<String>) {
        dir.mkdirs()
        val tmp = file("$name.tmp")
        tmp.writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"), Charsets.UTF_8)
        val target = file(name)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("Tagebuch: $name nicht schreibbar")
        }
    }

    override suspend fun load(): Journal = withContext(Dispatchers.IO) {
        Journal(
            foods = lines(FOODS).mapNotNull { JournalCodec.parseFood(it) },
            templates = lines(TEMPLATES).mapNotNull { JournalCodec.parseTemplate(it) },
            meals = lines(MEALS).mapNotNull { JournalCodec.parseMeal(it) },
            doses = lines(DOSES).mapNotNull { JournalCodec.parseDose(it) },
            activities = lines(ACTIVITIES).mapNotNull { JournalCodec.parseActivity(it) },
            therapy = JournalCodec.parseTherapy(lines(THERAPY)),
            episodes = lines(EPISODES).mapNotNull { JournalCodec.parseEpisode(it) },
            notes = lines(NOTES).mapNotNull { JournalCodec.parseNote(it) }
        )
    }

    override suspend fun save(journal: Journal, parts: Set<JournalPart>) = withContext(Dispatchers.IO) {
        for (p in parts) when (p) {
            JournalPart.FOODS -> write(FOODS, journal.foods.map { JournalCodec.foodLine(it) })
            JournalPart.TEMPLATES -> write(TEMPLATES, journal.templates.map { JournalCodec.templateLine(it) })
            JournalPart.MEALS -> write(MEALS, journal.meals.map { JournalCodec.mealLine(it) })
            JournalPart.DOSES -> write(DOSES, journal.doses.map { JournalCodec.doseLine(it) })
            JournalPart.ACTIVITIES -> write(ACTIVITIES, journal.activities.map { JournalCodec.activityLine(it) })
            JournalPart.THERAPY -> write(THERAPY, JournalCodec.therapyLines(journal.therapy))
            JournalPart.EPISODES -> write(EPISODES, journal.episodes.map { JournalCodec.episodeLine(it) })
            JournalPart.NOTES -> write(NOTES, journal.notes.map { JournalCodec.noteLine(it) })
        }
    }

    private companion object {
        const val FOODS = "foods.tsv"
        const val TEMPLATES = "templates.tsv"
        const val MEALS = "meals.tsv"
        const val DOSES = "doses.tsv"
        const val ACTIVITIES = "activities.tsv"
        const val THERAPY = "therapy.txt"
        const val EPISODES = "episodes.tsv"
        const val NOTES = "notes.tsv"
    }
}

/**
 * Tagebuch: haelt den Bestand im Speicher, veroeffentlicht ihn als Zustand und schreibt jede Aenderung
 * sofort weg. [journal] ist null, bis der Bestand geladen ist.
 */
class JournalRepository(
    private val store: JournalStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val _journal = MutableStateFlow<Journal?>(null)
    val journal: StateFlow<Journal?> = _journal.asStateFlow()
    private val mutex = Mutex()

    init {
        scope.launch { mutex.withLock { _journal.value = runCatching { store.load() }.getOrDefault(Journal()) } }
    }

    fun newId(): String = UUID.randomUUID().toString()

    private suspend fun change(vararg parts: JournalPart, transform: (Journal) -> Journal) = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val next = transform(current)
        _journal.value = next
        runCatching { store.save(next, parts.toSet()) }
        Unit
    }

    /**
     * Mahlzeit speichern (neu oder geaendert). Benannte Positionen ohne Lebensmittel werden als eigenes
     * Lebensmittel angelegt - so entsteht die Datenbank aller verwendeten Lebensmittel von selbst. Bei
     * einer neuen Mahlzeit zaehlen Vorlage und Lebensmittel als "benutzt".
     */
    suspend fun saveMeal(meal: Meal) = change(JournalPart.MEALS, JournalPart.FOODS, JournalPart.TEMPLATES) { j ->
        val isNew = j.meals.none { it.id == meal.id }
        var foods = j.foods
        val items = meal.items.map { item ->
            if (item.foodId.isNotEmpty() || item.isPlainCarbs || item.name.isBlank()) return@map item
            val known = foods.firstOrNull { it.name.equals(item.name.trim(), ignoreCase = true) && it.carbsPer100g == item.carbsPer100g }
            if (known != null) item.copy(foodId = known.id)
            else {
                val food = Food(newId(), item.name.trim(), item.carbsPer100g, source = FoodSource.OWN)
                foods = foods + food
                item.copy(foodId = food.id)
            }
        }
        if (isNew) {
            val used = items.map { it.foodId }.filter { it.isNotEmpty() }.toSet()
            foods = foods.map { if (it.id in used) it.copy(uses = it.uses + 1, lastUsed = meal.time) else it }
        }
        val templates = if (isNew && meal.templateId.isNotEmpty()) {
            j.templates.map { if (it.id == meal.templateId) it.copy(uses = it.uses + 1, lastUsed = meal.time) else it }
        } else j.templates
        val saved = meal.copy(items = items)
        j.copy(meals = (j.meals.filter { it.id != meal.id } + saved).sortedBy { it.time }, foods = foods, templates = templates)
    }

    /** Mahlzeit loeschen; zugehoerige Insulin-Eintraege bleiben, verlieren aber den Bezug. */
    suspend fun deleteMeal(id: String) = change(JournalPart.MEALS, JournalPart.DOSES) { j ->
        j.copy(meals = j.meals.filter { it.id != id }, doses = j.doses.map { if (it.mealId == id) it.copy(mealId = "") else it })
    }

    suspend fun saveDose(dose: InsulinDose) = change(JournalPart.DOSES) { j ->
        j.copy(doses = (j.doses.filter { it.id != dose.id } + dose).sortedBy { it.time })
    }

    suspend fun deleteDose(id: String) = change(JournalPart.DOSES) { j -> j.copy(doses = j.doses.filter { it.id != id }) }

    suspend fun saveFood(food: Food) = change(JournalPart.FOODS) { j ->
        j.copy(foods = j.foods.filter { it.id != food.id } + food)
    }

    suspend fun deleteFood(id: String) = change(JournalPart.FOODS) { j -> j.copy(foods = j.foods.filter { it.id != id }) }

    suspend fun saveTemplate(template: MealTemplate) = change(JournalPart.TEMPLATES) { j ->
        j.copy(templates = j.templates.filter { it.id != template.id } + template)
    }

    suspend fun deleteTemplate(id: String) = change(JournalPart.TEMPLATES) { j -> j.copy(templates = j.templates.filter { it.id != id }) }

    suspend fun saveActivity(event: ActivityEvent) = change(JournalPart.ACTIVITIES) { j ->
        j.copy(activities = (j.activities.filter { it.id != event.id } + event).sortedBy { it.start })
    }

    suspend fun deleteActivity(id: String) = change(JournalPart.ACTIVITIES) { j -> j.copy(activities = j.activities.filter { it.id != id }) }

    /** Ein Paket der Uhr einarbeiten (siehe [ActivityTracker]); gespeichert wird nur, wenn sich etwas aendert. */
    suspend fun onWatchPacket(packet: WatchPacket) = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val next = ActivityTracker.apply(current.activities, packet)
        if (next !== current.activities) {
            val journal = current.copy(activities = next)
            _journal.value = journal
            runCatching { store.save(journal, setOf(JournalPart.ACTIVITIES)) }
        }
        Unit
    }

    /** Was das Einarbeiten von [batch] ergaebe - ohne etwas zu speichern (fuer die Vorschau). */
    fun previewImport(batch: ImportBatch): ImportResult = JournalImport.merge(_journal.value ?: Journal(), batch)

    /** [batch] in den Bestand einarbeiten und speichern (Regeln siehe [JournalImport.merge]). */
    suspend fun importBatch(batch: ImportBatch): ImportResult = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val result = JournalImport.merge(current, batch)
        _journal.value = result.journal
        runCatching { store.save(result.journal, setOf(JournalPart.MEALS, JournalPart.DOSES, JournalPart.EPISODES, JournalPart.NOTES)) }
        result
    }

    /**
     * Zu Mahlzeiten ohne Episode den Glukoseverlauf aus einer Messreihe (zeitlich sortiert) festhalten;
     * veraltete Episoden entfallen. Liefert die Zahl der neuen Episoden.
     */
    suspend fun fillEpisodes(times: LongArray, values: IntArray): Int = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val (episodes, added) = Episodes.fill(current.meals, current.episodes, times, values)
        if (episodes !== current.episodes) {
            val journal = current.copy(episodes = episodes)
            _journal.value = journal
            runCatching { store.save(journal, setOf(JournalPart.EPISODES)) }
        }
        added
    }

    /** Alle uebernommenen Eintraege wieder entfernen. */
    suspend fun removeImported() =
        change(JournalPart.MEALS, JournalPart.DOSES, JournalPart.EPISODES, JournalPart.NOTES) { j -> JournalImport.removeImported(j) }

    suspend fun saveNote(note: JournalNote) = change(JournalPart.NOTES) { j ->
        j.copy(notes = (j.notes.filter { it.id != note.id } + note).sortedBy { it.time })
    }

    suspend fun deleteNote(id: String) = change(JournalPart.NOTES) { j -> j.copy(notes = j.notes.filter { it.id != id }) }

    suspend fun updateTherapy(transform: (TherapySettings) -> TherapySettings) = change(JournalPart.THERAPY) { j ->
        j.copy(therapy = transform(j.therapy))
    }
}
