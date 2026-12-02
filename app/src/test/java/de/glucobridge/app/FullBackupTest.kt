package de.glucobridge.app

import de.glucobridge.app.data.JournalFiles
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.domain.BlsFood
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.MemoryJournalStore
import de.glucobridge.domain.PhotoAlias
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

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
}
