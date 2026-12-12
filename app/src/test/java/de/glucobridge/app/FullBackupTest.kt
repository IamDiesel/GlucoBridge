package de.glucobridge.app

import de.glucobridge.app.data.JournalFiles
import de.glucobridge.app.wear.OpenPot
import de.glucobridge.app.wear.PotVessel
import de.glucobridge.core.api.Session
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.GlucoseRepositoryImpl
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.data.repository.SourceSelector
import de.glucobridge.data.rest.FakeRestGlucoseSource
import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.HistoryStore
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.LowDecision
import de.glucobridge.domain.LowVerdict
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.MemoryJournalStore
import de.glucobridge.domain.MemoryLowDecisionStore
import de.glucobridge.domain.PhotoAlias
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PlannedBolusStatus
import de.glucobridge.domain.SessionStore
import de.glucobridge.domain.Settings
import de.glucobridge.domain.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class FullBackupTest {

    @Test
    fun backupZip_roundTrip_and_mergeBackup_preserve_foods_cooking_and_references() = runBlocking {
        val spaghetti = Food(
            id = "f_spag",
            name = "Barilla Spaghetti",
            carbsPer100g = 71.0,
            cookFactor = 2.4,
            cookRawGrams = 250.0,
            cookPreparedGrams = 600.0,
            cookFactorSource = CookFactorSource.USER,
            defaultCooked = true,
            pendingRawGrams = 180.0
        )
        val meal = Meal(
            id = "m_1",
            time = 1_700_000_000_000L,
            items = listOf(MealItem("Barilla Spaghetti", 300.0, 29.6, "f_spag", cooked = true)),
            name = "Pastaabend"
        )
        val dose = InsulinDose("d_1", 1_700_000_000_000L, 7.5, InsulinKind.BOLUS, "m_1")
        val template = MealTemplate("t_1", "Standard Pasta", meal.items)
        val potTemplate = MealTemplate(
            id = "t_pot",
            name = "Topf Bolognese",
            items = meal.items,
            yieldGrams = 1200.0,
            defaultPortionGrams = 350.0,
            potTareGrams = 680.0
        )
        val journal = Journal(
            foods = listOf(spaghetti),
            templates = listOf(template, potTemplate),
            meals = listOf(meal),
            doses = listOf(dose)
        )
        val aliases = listOf(PhotoAlias("nudeln", "f_spag", "Barilla Spaghetti"))
        val bls = listOf(BlsFood("B01001", "Teigwaren Hartweizen, gegart", 28.5, origin = FoodSource.BLS))
        val swiss = listOf(BlsFood("CH001", "Teigwaren, gekocht", 27.0, origin = FoodSource.SWISS))
        val cacheJson = """{"v":1,"entries":{"spaghetti|1":{"at":1700000000000,"foods":[{"n":"Barilla Spaghetti","c":71.0,"s":"BARCODE"}]}}}"""

        val out = ByteArrayOutputStream()
        JournalFiles.writeBackupZip(out, JournalFiles.FullBackupData(journal, aliases, bls, swiss, cacheJson))

        val restored = JournalFiles.readBackupZipStream(ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, restored.journal.foods.size)
        val restoredFood = restored.journal.foods.single()
        assertEquals(2.4, restoredFood.cookFactor!!, 0.001)
        assertTrue(restoredFood.defaultCooked)
        assertEquals(180.0, restoredFood.pendingRawGrams!!, 0.01)
        assertTrue(restored.journal.meals.single().items.single().cooked)
        val restoredPot = restored.journal.templates.first { it.id == "t_pot" }
        assertEquals(1200.0, restoredPot.yieldGrams!!, 0.01)
        assertEquals(350.0, restoredPot.defaultPortionGrams!!, 0.01)
        assertEquals(680.0, restoredPot.potTareGrams!!, 0.01)
        assertEquals(aliases, restored.photoAliases)
        assertEquals(1, restored.bls.size)
        assertEquals(1, restored.swiss.size)
        assertTrue(restored.searchCacheJson!!.contains("Barilla Spaghetti"))

        // Merge in JournalRepository schuetzt vorhandenen selbst gewogenen Garfaktor vor fremdem Schaetzwert
        val existingOwn = spaghetti.copy(id = "local_spag", cookFactor = 2.35, cookFactorSource = CookFactorSource.USER)
        val repo = JournalRepository(MemoryJournalStore(Journal(foods = listOf(existingOwn))))
        val summary = repo.mergeBackup(
            restored.journal.copy(
                foods = listOf(spaghetti.copy(cookFactor = 2.8, cookFactorSource = CookFactorSource.ESTIMATED))
            ),
            includeTherapy = false
        )
        assertEquals(0, summary.foodsAdded)
        assertEquals(1, summary.mealsAdded)
        val mergedFood = repo.journal.value!!.foods.single()
        assertEquals(2.35, mergedFood.cookFactor!!, 0.001)
        assertEquals(CookFactorSource.USER, mergedFood.cookFactorSource)
    }

    @Test
    fun backupZip_v2_roundTrip_preserves_glucose_planned_settings_vessels_and_photos() = runBlocking {
        val tempDir = Files.createTempDirectory("gb_backup_test").toFile()
        try {
            val photoFile = java.io.File(tempDir, "m_1.jpg").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3, 4))
            }
            val scanTemp = java.io.File(tempDir, "tmp_scan.jpg").apply {
                writeBytes(byteArrayOf(9, 9, 9))
            }
            val planned = PlannedBolus(
                id = "pb_1",
                mealId = "m_1",
                mealTitle = "Pasta",
                kind = PlannedBolusKind.SPLIT_BOLUS,
                plannedTime = 1_700_007_200_000L,
                units = 3.0,
                partIndex = 2,
                partTotal = 2,
                createdAt = 1_700_000_000_000L,
                status = PlannedBolusStatus.PENDING
            )
            val journal = Journal(plannedBoluses = listOf(planned))
            val readings = listOf(
                GlucoseReading(118, Trend.STABLE, 1_700_000_000_000L),
                GlucoseReading(134, Trend.RISING, 1_700_000_300_000L)
            )
            val decisions = listOf(LowDecision(1_699_990_000_000L, 1_699_991_000_000L, LowVerdict.REAL))
            val appSettings = listOf("I:poll_interval_min=5", "B:forecast_enabled=true")
            val exportCfg = listOf("rangeHours=168", "healthConnectEnabled=true", "nightscoutUrl=https://ns.example")
            val vessels = listOf(PotVessel("v1", "Grosser Topf", 720.0))
            val openPots = listOf(
                OpenPot("pot1", "Linseneintopf", 11.4, 1500.0, 900.0, System.currentTimeMillis() - 10_000L)
            )
            val watchAct = listOf("state=EXERCISE", "receivedAt=1700000000000", "hr=132")
            val libreSent = "m_1\nd_1\n"

            val data = JournalFiles.FullBackupData(
                journal = journal,
                glucoseReadings = readings,
                lowDecisions = decisions,
                appSettingsLines = appSettings,
                exportSettingsLines = exportCfg,
                vessels = vessels,
                openPots = openPots,
                watchActivityLines = watchAct,
                libreSentText = libreSent,
                photoFiles = listOf(photoFile, scanTemp)
            )

            val out = ByteArrayOutputStream()
            JournalFiles.writeBackupZip(out, data)
            val restored = JournalFiles.readBackupZipStream(ByteArrayInputStream(out.toByteArray()))

            assertEquals(2, restored.formatVersion)
            assertEquals(readings, restored.glucoseReadings)
            assertEquals(decisions, restored.lowDecisions)
            assertEquals(listOf(planned), restored.journal.plannedBoluses)
            assertEquals(appSettings, restored.appSettingsLines)
            assertEquals(exportCfg, restored.exportSettingsLines)
            assertFalse(restored.exportSettingsLines.any { it.contains("secret", ignoreCase = true) })
            assertEquals(vessels, restored.vessels)
            assertEquals(1, restored.openPots.size)
            assertEquals(watchAct, restored.watchActivityLines)
            assertEquals(libreSent, restored.libreSentText)
            // Temporaere *_scan.jpg Dateien werden ignoriert, nur echte Fotos gezaehlt
            assertEquals(1, restored.photoCount)
            assertEquals(7L, restored.photoBytes)

            val repo = JournalRepository(MemoryJournalStore(Journal()))
            val summary = repo.mergeBackup(restored.journal, includeTherapy = false)
            assertEquals(1, summary.plannedAdded)
            assertEquals(listOf(planned), repo.journal.value!!.plannedBoluses)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun restoreHistoryBackup_widens_retention_deduplicates_and_preserves_decisions() = runBlocking {
        val storedReadings = linkedMapOf<Long, GlucoseReading>()
        val historyStore = object : HistoryStore {
            override suspend fun upsertAll(readings: List<GlucoseReading>) {
                for (r in readings) storedReadings[r.timestampEpochMillis] = r
            }
            override suspend fun since(sinceEpochMillis: Long): List<GlucoseReading> =
                storedReadings.values.filter { it.timestampEpochMillis >= sinceEpochMillis }.sortedBy { it.timestampEpochMillis }
            override suspend fun between(fromEpochMillis: Long, toEpochMillis: Long): List<GlucoseReading> =
                storedReadings.values.filter { it.timestampEpochMillis in fromEpochMillis..toEpochMillis }.sortedBy { it.timestampEpochMillis }
            override suspend fun countBetween(fromEpochMillis: Long, toEpochMillis: Long): Int =
                storedReadings.values.count { it.timestampEpochMillis in fromEpochMillis..toEpochMillis }
            override suspend fun oldestTimestamp(): Long? = storedReadings.keys.minOrNull()
            override suspend fun deleteOlderThan(cutoffEpochMillis: Long) {
                storedReadings.keys.removeAll { it < cutoffEpochMillis }
            }
            override suspend fun clear() { storedReadings.clear() }
        }
        val sessionStore = object : SessionStore {
            override suspend fun load(): Session? = null
            override suspend fun save(session: Session) {}
            override suspend fun clear() {}
        }
        var currentSettings = Settings(historyRetentionDays = 30)
        val settingsStore = object : SettingsStore {
            override suspend fun load(): Settings = currentSettings
            override suspend fun save(settings: Settings) { currentSettings = settings }
        }
        val decisionStore = MemoryLowDecisionStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = GlucoseRepositoryImpl(
                selector = SourceSelector(ale = null, rest = FakeRestGlucoseSource()),
                sessionStore = sessionStore,
                historyStore = historyStore,
                settingsStore = settingsStore,
                decisionStore = decisionStore,
                scope = repoScope
            )
            repo.settings.first { it.historyRetentionDays == 30 }

            val now = System.currentTimeMillis()
            val dayMs = 86_400_000L
            val readings = listOf(
                GlucoseReading(112, Trend.STABLE, now - 120L * dayMs),
                GlucoseReading(128, Trend.RISING, now - 60_000L)
            )
            val decisions = listOf(LowDecision(now - 50L * dayMs, now - 50L * dayMs + 600_000L, LowVerdict.REAL))

            val (addedFirst, decAddedFirst) = repo.restoreHistoryBackup(readings, decisions)
            assertEquals(2, addedFirst)
            assertEquals(1, decAddedFirst)
            assertEquals(0, repo.settings.value.historyRetentionDays)
            assertEquals(0, currentSettings.historyRetentionDays)

            val (addedSecond, decAddedSecond) = repo.restoreHistoryBackup(readings, decisions)
            assertEquals(0, addedSecond)
            assertEquals(0, decAddedSecond)

            val (exportedReadings, exportedDecisions) = repo.exportHistoryBackup()
            assertEquals(readings, exportedReadings)
            assertEquals(decisions, exportedDecisions)
        } finally {
            repoScope.cancel()
        }
    }
}
