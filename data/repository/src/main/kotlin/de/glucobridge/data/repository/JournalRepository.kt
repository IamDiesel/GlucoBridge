package de.glucobridge.data.repository

import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityTracker
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.Episode
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodDedupe
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.ImportBatch
import de.glucobridge.domain.ImportResult
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalCodec
import de.glucobridge.domain.JournalImport
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.JournalPart
import de.glucobridge.domain.JournalStore
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PlannedBolusStatus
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
            notes = lines(NOTES).mapNotNull { JournalCodec.parseNote(it) },
            plannedBoluses = lines(PLANNED).mapNotNull { JournalCodec.parsePlanned(it) }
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
            JournalPart.PLANNED -> write(PLANNED, journal.plannedBoluses.map { JournalCodec.plannedLine(it) })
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
        const val PLANNED = "planned.tsv"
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
        scope.launch {
            mutex.withLock {
                if (_journal.value == null) _journal.value = runCatching { store.load() }.getOrDefault(Journal())
            }
        }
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
            val key = FoodDedupe.canonicalKey(item.name)
            val known = foods.firstOrNull {
                FoodDedupe.canonicalKey(it.name) == key && kotlin.math.abs(it.carbsPer100g - item.carbsPer100g) < 0.1
            }
            if (known != null) item.copy(foodId = known.id)
            else {
                val food = Food(newId(), item.name.trim(), item.carbsPer100g, source = FoodSource.OWN)
                foods = foods + food
                item.copy(foodId = food.id)
            }
        }
        if (isNew) {
            val used = items.map { it.foodId }.filter { it.isNotEmpty() }.toSet()
            foods = foods.map { if (it.id in used) it.copy(uses = it.uses + 1, lastUsed = maxOf(it.lastUsed, meal.time)) else it }
        }
        val templates = if (isNew && meal.templateId.isNotEmpty()) {
            j.templates.map { if (it.id == meal.templateId) it.copy(uses = it.uses + 1, lastUsed = maxOf(it.lastUsed, meal.time)) else it }
        } else j.templates
        val saved = meal.copy(items = items)
        j.copy(meals = (j.meals.filter { it.id != meal.id } + saved).sortedBy { it.time }, foods = foods, templates = templates)
    }

    /** Fuehrt doppelte eigene Lebensmittel zusammen und aktualisiert Verweise in Mahlzeiten und Gerichten. */
    suspend fun deduplicateFoods(): Int = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val res = FoodDedupe.mergeOwnFoods(current.foods)
        if (res.removed == 0) return@withLock 0
        fun remap(items: List<MealItem>): List<MealItem> = items.map { item ->
            val nextId = res.idMap[item.foodId]
            if (nextId != null) item.copy(foodId = nextId) else item
        }
        val next = current.copy(
            foods = res.foods,
            meals = current.meals.map { m -> m.copy(items = remap(m.items)) },
            templates = current.templates.map { t -> t.copy(items = remap(t.items)) }
        )
        _journal.value = next
        runCatching { store.save(next, setOf(JournalPart.FOODS, JournalPart.MEALS, JournalPart.TEMPLATES)) }
        res.removed
    }

    /** Mahlzeit loeschen; zugehoerige Insulin-Eintraege bleiben, verlieren aber den Bezug; offene Timer dazu entfallen. */
    suspend fun deleteMeal(id: String) = change(JournalPart.MEALS, JournalPart.DOSES, JournalPart.PLANNED) { j ->
        j.copy(
            meals = j.meals.filter { it.id != id },
            doses = j.doses.map { if (it.mealId == id) it.copy(mealId = "") else it },
            plannedBoluses = j.plannedBoluses.filterNot { it.mealId == id && it.status == PlannedBolusStatus.PENDING }
        )
    }

    suspend fun savePlannedBoluses(list: List<PlannedBolus>) = change(JournalPart.PLANNED) { j ->
        val incomingIds = list.mapTo(HashSet()) { it.id }
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60_000L
        val merged = (j.plannedBoluses.filter { it.id !in incomingIds } + list)
            .filter { it.status == PlannedBolusStatus.PENDING || it.plannedTime >= cutoff }
            .sortedBy { it.plannedTime }
        j.copy(plannedBoluses = merged)
    }

    suspend fun replacePendingForMeal(mealId: String, nextList: List<PlannedBolus>) = change(JournalPart.PLANNED) { j ->
        val incomingIds = nextList.mapTo(HashSet()) { it.id }
        val kept = j.plannedBoluses.filterNot {
            it.id in incomingIds || (mealId.isNotEmpty() && it.mealId == mealId && it.status == PlannedBolusStatus.PENDING)
        }
        j.copy(plannedBoluses = (kept + nextList).sortedBy { it.plannedTime })
    }

    suspend fun updatePlannedBolus(id: String, transform: (PlannedBolus) -> PlannedBolus): PlannedBolus? {
        var result: PlannedBolus? = null
        change(JournalPart.PLANNED) { j ->
            val updated = j.plannedBoluses.map { p ->
                if (p.id == id) transform(p).also { result = it } else p
            }.sortedBy { it.plannedTime }
            j.copy(plannedBoluses = updated)
        }
        return result
    }

    suspend fun deletePlannedBolus(id: String) = change(JournalPart.PLANNED) { j ->
        j.copy(plannedBoluses = j.plannedBoluses.filter { it.id != id })
    }

    /**
     * Atomar & idempotent: bestaetigt einen offenen [PlannedBolus] einmalig und legt bei [PlannedBolusKind.SPLIT_BOLUS]
     * eine echte [InsulinDose] (mit Bezug zu [mealId]) an. Liefert null, wenn er nicht mehr PENDING war.
     */
    suspend fun confirmPlannedBolus(id: String, actualUnits: Double, atTime: Long): InsulinDose? = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val item = current.plannedBoluses.firstOrNull { it.id == id } ?: return@withLock null
        if (item.status != PlannedBolusStatus.PENDING) return@withLock null

        val dose = when {
            item.kind == PlannedBolusKind.SPLIT_BOLUS && actualUnits > 0.0 -> {
                val partNote = "Split ${item.partIndex}/${item.partTotal}" +
                    (item.mealTitle.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
                InsulinDose(
                    id = newId(),
                    time = atTime,
                    units = actualUnits,
                    kind = InsulinKind.BOLUS,
                    mealId = item.mealId,
                    calculated = null,
                    note = partNote
                )
            }
            item.kind == PlannedBolusKind.BASAL && actualUnits > 0.0 -> {
                InsulinDose(
                    id = newId(),
                    time = atTime,
                    units = actualUnits,
                    kind = InsulinKind.BASAL,
                    mealId = "",
                    calculated = null,
                    note = item.mealTitle
                )
            }
            else -> null
        }

        val nextPlanned = current.plannedBoluses.map {
            if (it.id == id) it.copy(
                status = PlannedBolusStatus.TAKEN,
                takenDoseId = dose?.id.orEmpty(),
                units = if (dose != null) actualUnits else it.units
            ) else it
        }
        val nextDoses = if (dose != null) (current.doses + dose).sortedBy { it.time } else current.doses
        val next = current.copy(plannedBoluses = nextPlanned, doses = nextDoses)
        val parts = if (dose != null) setOf(JournalPart.PLANNED, JournalPart.DOSES) else setOf(JournalPart.PLANNED)
        _journal.value = next
        runCatching { store.save(next, parts) }
        dose
    }

    /**
     * Atomar: markiert einen offenen [PlannedBolus] als erledigt (TAKEN) und verknuepft ihn optional
     * mit einer bereits vorhandenen [InsulinDose] – ohne einen doppelten Eintrag anzulegen.
     */
    suspend fun linkExistingDoseToPlannedBolus(
        id: String,
        existingDoseId: String?,
        actualUnits: Double? = null
    ): Boolean = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val item = current.plannedBoluses.firstOrNull { it.id == id } ?: return@withLock false
        if (item.status != PlannedBolusStatus.PENDING) return@withLock false

        val nextPlanned = current.plannedBoluses.map {
            if (it.id == id) it.copy(
                status = PlannedBolusStatus.TAKEN,
                takenDoseId = existingDoseId.orEmpty(),
                units = actualUnits ?: it.units
            ) else it
        }
        val next = current.copy(plannedBoluses = nextPlanned)
        _journal.value = next
        runCatching { store.save(next, setOf(JournalPart.PLANNED)) }
        true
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

    /** Externe Aktivitaeten (z. B. aus Health Connect) einmischen und bei Bedarf speichern. */
    suspend fun mergeExternalActivities(incoming: List<ActivityEvent>): Int = mutex.withLock {
        if (incoming.isEmpty()) return@withLock 0
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val (next, count) = ActivityTracker.mergeExternal(current.activities, incoming)
        if (next !== current.activities) {
            val journal = current.copy(activities = next)
            _journal.value = journal
            runCatching { store.save(journal, setOf(JournalPart.ACTIVITIES)) }
        }
        count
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

    data class BackupMergeSummary(
        val foodsAdded: Int,
        val foodsUpdated: Int,
        val templatesAdded: Int,
        val mealsAdded: Int,
        val dosesAdded: Int,
        val activitiesAdded: Int,
        val episodesAdded: Int,
        val notesAdded: Int,
        val therapyRestored: Boolean,
        val plannedAdded: Int = 0
    )

    /**
     * Fuehrt ein vollstaendiges Backup ohne Dubletten in den aktuellen Bestand ein. Vorhandene
     * selbst gewogene Garfaktoren des Nutzers bleiben dabei vor fremden Schaetz-/Packungswerten geschuetzt.
     */
    suspend fun mergeBackup(incoming: Journal, includeTherapy: Boolean = false): BackupMergeSummary = mutex.withLock {
        val current = _journal.value ?: runCatching { store.load() }.getOrDefault(Journal())
        val changedParts = LinkedHashSet<JournalPart>()

        // 1. Lebensmittel abgleichen & IDs fuer Vorlagen/Mahlzeiten abbilden
        val foods = current.foods.toMutableList()
        val idMap = HashMap<String, String>()
        var foodsAdded = 0
        var foodsUpdated = 0

        for (rawInc in incoming.foods) {
            val inc = rawInc.copy(id = rawInc.id.ifEmpty { newId() })
            val key = FoodDedupe.canonicalKey(inc.name)
            val matchIdx = foods.indexOfFirst { old ->
                old.id == inc.id ||
                    (inc.barcode.isNotEmpty() && FoodDedupe.sameBarcode(old.barcode, inc.barcode)) ||
                    (FoodDedupe.canonicalKey(old.name) == key && kotlin.math.abs(old.carbsPer100g - inc.carbsPer100g) < 0.1)
            }
            if (matchIdx < 0) {
                val uniqueId = if (foods.any { it.id == inc.id }) newId() else inc.id
                foods.add(inc.copy(id = uniqueId))
                if (rawInc.id.isNotEmpty()) idMap[rawInc.id] = uniqueId
                foodsAdded++
            } else {
                val old = foods[matchIdx]
                if (rawInc.id.isNotEmpty()) idMap[rawInc.id] = old.id
                val keepOldCook = old.cookFactorSource == CookFactorSource.USER && old.hasCookConversion()
                val cookDonor = when {
                    keepOldCook -> old
                    inc.hasCookConversion() -> inc
                    old.hasCookConversion() -> old
                    else -> null
                }
                val mergedHasCook = cookDonor?.hasCookConversion() == true
                val updated = old.copy(
                    portionName = old.portionName.ifBlank { inc.portionName },
                    portionGrams = if (old.portionGrams > 0.0) old.portionGrams else inc.portionGrams,
                    favorite = old.favorite || inc.favorite,
                    barcode = old.barcode.ifEmpty { inc.barcode },
                    uses = maxOf(old.uses, inc.uses),
                    lastUsed = maxOf(old.lastUsed, inc.lastUsed),
                    fatPer100g = old.fatPer100g ?: inc.fatPer100g,
                    proteinPer100g = old.proteinPer100g ?: inc.proteinPer100g,
                    kcalPer100g = old.kcalPer100g ?: inc.kcalPer100g,
                    tags = old.tags + inc.tags,
                    verifiedAt = maxOf(old.verifiedAt, inc.verifiedAt),
                    sugarPer100g = old.sugarPer100g ?: inc.sugarPer100g,
                    fiberPer100g = old.fiberPer100g ?: inc.fiberPer100g,
                    cookFactor = cookDonor?.cookFactor,
                    cookRawGrams = cookDonor?.cookRawGrams,
                    cookPreparedGrams = cookDonor?.cookPreparedGrams,
                    preparedCarbsPer100g = cookDonor?.preparedCarbsPer100g,
                    cookFactorSource = cookDonor?.cookFactorSource,
                    defaultCooked = mergedHasCook && (old.defaultCooked || inc.defaultCooked),
                    pendingRawGrams = old.pendingRawGrams ?: inc.pendingRawGrams
                )
                if (updated != old) {
                    foods[matchIdx] = updated
                    foodsUpdated++
                }
            }
        }
        if (foodsAdded > 0 || foodsUpdated > 0) changedParts.add(JournalPart.FOODS)

        fun remap(items: List<MealItem>): List<MealItem> = items.map { item ->
            val targetId = idMap[item.foodId]
            if (targetId != null && targetId != item.foodId) item.copy(foodId = targetId) else item
        }

        val tplIds = current.templates.mapTo(HashSet()) { it.id }
        val addedTemplates = incoming.templates.filter { it.id.isNotEmpty() && it.id !in tplIds }
            .map { it.copy(items = remap(it.items)) }
        if (addedTemplates.isNotEmpty()) changedParts.add(JournalPart.TEMPLATES)

        val mealIds = current.meals.mapTo(HashSet()) { it.id }
        val addedMeals = incoming.meals.filter { it.id.isNotEmpty() && it.id !in mealIds }
            .map { it.copy(items = remap(it.items)) }
        if (addedMeals.isNotEmpty()) changedParts.add(JournalPart.MEALS)

        val doseIds = current.doses.mapTo(HashSet()) { it.id }
        val addedDoses = incoming.doses.filter { it.id.isNotEmpty() && it.id !in doseIds }
        if (addedDoses.isNotEmpty()) changedParts.add(JournalPart.DOSES)

        val actIds = current.activities.mapTo(HashSet()) { it.id }
        val addedActivities = incoming.activities.filter { it.id.isNotEmpty() && it.id !in actIds }
        if (addedActivities.isNotEmpty()) changedParts.add(JournalPart.ACTIVITIES)

        val epKeys = current.episodes.mapTo(HashSet()) { it.mealId to it.mealTime }
        val addedEpisodes = incoming.episodes.filter { (it.mealId to it.mealTime) !in epKeys }
        if (addedEpisodes.isNotEmpty()) changedParts.add(JournalPart.EPISODES)

        val noteIds = current.notes.mapTo(HashSet()) { it.id }
        val addedNotes = incoming.notes.filter { it.id.isNotEmpty() && it.id !in noteIds }
        if (addedNotes.isNotEmpty()) changedParts.add(JournalPart.NOTES)

        val plannedIds = current.plannedBoluses.mapTo(HashSet()) { it.id }
        val addedPlanned = incoming.plannedBoluses.filter { it.id.isNotEmpty() && it.id !in plannedIds }
        if (addedPlanned.isNotEmpty()) changedParts.add(JournalPart.PLANNED)

        val nextTherapy = if (includeTherapy) {
            changedParts.add(JournalPart.THERAPY)
            incoming.therapy
        } else current.therapy

        val next = current.copy(
            foods = foods.toList(),
            templates = current.templates + addedTemplates,
            meals = (current.meals + addedMeals).sortedBy { it.time },
            doses = (current.doses + addedDoses).sortedBy { it.time },
            activities = (current.activities + addedActivities).sortedBy { it.start },
            therapy = nextTherapy,
            episodes = current.episodes + addedEpisodes,
            notes = (current.notes + addedNotes).sortedBy { it.time },
            plannedBoluses = (current.plannedBoluses + addedPlanned).sortedBy { it.plannedTime }
        )
        if (changedParts.isNotEmpty()) {
            _journal.value = next
            runCatching { store.save(next, changedParts) }
        }
        BackupMergeSummary(
            foodsAdded = foodsAdded,
            foodsUpdated = foodsUpdated,
            templatesAdded = addedTemplates.size,
            mealsAdded = addedMeals.size,
            dosesAdded = addedDoses.size,
            activitiesAdded = addedActivities.size,
            episodesAdded = addedEpisodes.size,
            notesAdded = addedNotes.size,
            therapyRestored = includeTherapy,
            plannedAdded = addedPlanned.size
        )
    }
}
