package de.glucobridge.app

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.data.JournalFiles
import de.glucobridge.app.data.MealPhotos
import de.glucobridge.app.ui.journal.JournalScreen
import de.glucobridge.app.ui.journal.JournalViewModel
import de.glucobridge.app.ui.theme.GlucoBridgeTheme
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.Trend
import de.glucobridge.data.repository.BlsStore
import de.glucobridge.data.repository.FileJournalStore
import de.glucobridge.data.repository.JournalRepository
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ContextTag
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.Settings
import de.glucobridge.domain.TherapySettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class JournalUatTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var tempDir: File
    private lateinit var uatDir: File
    private lateinit var mealPhotos: MealPhotos
    private lateinit var fakeGlucose: FakeGlucoseRepository
    private lateinit var vm: JournalViewModel
    private val darkThemeState = mutableStateOf(false)
    private val pizzaTodayId = "uat_pizza_today"

    @Before
    fun setUp() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        tempDir = File(appContext.cacheDir, "uat_journal_${System.currentTimeMillis()}").apply { mkdirs() }
        uatDir = File(appContext.filesDir, "uat").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            appContext.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf("uat_%.png")
            )
        }
        mealPhotos = MealPhotos(appContext)
        mealPhotos.delete(pizzaTodayId)

        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val todayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()

        fun atDayHour(daysBack: Int, hour: Int, minute: Int = 0): Long =
            today.minusDays(daysBack.toLong()).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

        // Heutige Hauptmahlzeit sicher heute UND mindestens 4h zurueck (falls Tageszeit frueh, min. 30 min nach Tagesstart)
        val pizzaTodayTime = maxOf(todayStart + 30 * 60_000L, minOf(nowMs - 4 * 3_600_000L - 30 * 60_000L, atDayHour(0, 12, 0)))

        val fPizza = Food(
            id = "f_pizza", name = "Pizza Salami", carbsPer100g = 28.0,
            portionName = "Stück", portionGrams = 125.0, favorite = true, uses = 6,
            source = FoodSource.BARCODE, barcode = "4001234567890",
            fatPer100g = 11.0, proteinPer100g = 12.0, kcalPer100g = 265.0,
            sugarPer100g = 3.5, fiberPer100g = 2.2, verifiedAt = nowMs - 86_400_000L
        )
        val fJuice = Food(
            id = "f_juice", name = "Apfelsaft", carbsPer100g = 11.0,
            portionName = "Glas", portionGrams = 250.0, uses = 4,
            source = FoodSource.BLS, fatPer100g = 0.0, proteinPer100g = 0.1,
            kcalPer100g = 45.0, sugarPer100g = 10.0, fiberPer100g = 0.2, verifiedAt = nowMs
        )
        val fBrezel = Food(
            id = "f_brezel", name = "Laugenbrezel", carbsPer100g = 48.0,
            portionName = "Stück", portionGrams = 80.0, uses = 4,
            source = FoodSource.BLS, fatPer100g = 3.0, proteinPer100g = 8.0,
            kcalPer100g = 260.0, sugarPer100g = 2.0, fiberPer100g = 2.5, verifiedAt = nowMs
        )
        val fLentils = Food(
            id = "f_lentils", name = "Linseneintopf", carbsPer100g = 16.0,
            portionName = "Teller", portionGrams = 300.0, favorite = true, uses = 4,
            source = FoodSource.OWN, fatPer100g = 2.5, proteinPer100g = 6.5,
            kcalPer100g = 125.0, sugarPer100g = 1.5, fiberPer100g = 7.0, verifiedAt = nowMs
        )
        val fBeer = Food(
            id = "f_beer", name = "Biergarten Helles", carbsPer100g = 3.2,
            portionName = "Halbe", portionGrams = 500.0, uses = 3,
            source = FoodSource.BARCODE, barcode = "4001000200300",
            kcalPer100g = 43.0, sugarPer100g = 0.2, fiberPer100g = 0.0, verifiedAt = nowMs
        )
        val fSpaghetti = Food(
            id = "f_spaghetti", name = "Barilla Spaghetti", carbsPer100g = 71.0,
            source = FoodSource.BARCODE, barcode = "8076800195057", verifiedAt = nowMs,
            pendingRawGrams = 250.0
        )
        val fRice = Food(
            id = "f_rice", name = "Basmatireis", carbsPer100g = 78.0,
            source = FoodSource.OWN, verifiedAt = nowMs,
            pendingRawGrams = 150.0
        )

        val meals = ArrayList<Meal>()
        val doses = ArrayList<InsulinDose>()
        val activities = ArrayList<ActivityEvent>()
        val notes = ArrayList<JournalNote>()

        // 2 synthetische JPEG-Fotos fuer heute Pizza Salami anlegen
        val photosDir = mealPhotos.file(pizzaTodayId).parentFile!!.apply { mkdirs() }
        writeSyntheticFoodPhoto(File(photosDir, "${pizzaTodayId}.jpg"), Color.rgb(216, 67, 21), Color.rgb(255, 213, 79))
        writeSyntheticFoodPhoto(File(photosDir, "${pizzaTodayId}_2.jpg"), Color.rgb(46, 125, 50), Color.rgb(239, 108, 0))

        meals += Meal(
            id = pizzaTodayId,
            time = pizzaTodayTime,
            items = listOf(MealItem("Pizza Salami", 250.0, 28.0, fPizza.id)),
            name = "Pizza Salami",
            note = "Kross gebacken, Käse extra",
            fat = 27.5, protein = 30.0, kcal = 662.5, sugar = 8.75, fiber = 5.5,
            photo = "${pizzaTodayId}.jpg,${pizzaTodayId}_2.jpg"
        )
        doses += InsulinDose("d_pizza_today", pizzaTodayTime - 15 * 60_000L, 8.5, InsulinKind.BOLUS, pizzaTodayId, calculated = 8.0)

        // Folge-Mahlzeit + weiterer Bolus nach +242 min (sichtbar im Detail-Graph + interaktiven Tooltip)
        val butterTime = pizzaTodayTime + 242 * 60_000L
        if (butterTime <= nowMs) {
            val butterId = "uat_butter_today"
            meals += Meal(
                id = butterId,
                time = butterTime,
                items = listOf(MealItem("Butter Chicken", 500.0, 25.0)),
                name = "Butter Chicken"
            )
            doses += InsulinDose("d_butter_today", butterTime, 11.0, InsulinKind.BOLUS, butterId)
        }

        // Vergangene 12 Tage: Pizza, Linseneintopf, Apfelsaft+Brezel, Basal, Korrekturen, Sport, Alkohol, Krankheit
        for (back in 1..12) {
            val mTime = atDayHour(back, 12, 15)
            when (back % 3) {
                0 -> {
                    val mId = "m_pizza_$back"
                    meals += Meal(
                        id = mId, time = mTime,
                        items = listOf(MealItem("Pizza Salami", 250.0, 28.0, fPizza.id)),
                        name = "Pizza Salami",
                        fat = 27.5, protein = 30.0, kcal = 662.5, sugar = 8.75, fiber = 5.5
                    )
                    doses += InsulinDose("d_$mId", mTime - 12 * 60_000L, 8.0, InsulinKind.BOLUS, mId)
                }
                1 -> {
                    val mId = "m_lentils_$back"
                    meals += Meal(
                        id = mId, time = mTime,
                        items = listOf(MealItem("Linseneintopf", 300.0, 16.0, fLentils.id)),
                        name = "Linseneintopf",
                        fat = 7.5, protein = 19.5, kcal = 375.0, sugar = 4.5, fiber = 21.0
                    )
                    doses += InsulinDose("d_$mId", mTime, 4.5, InsulinKind.BOLUS, mId)
                }
                else -> {
                    val mId = "m_sweet_$back"
                    meals += Meal(
                        id = mId, time = mTime,
                        items = listOf(
                            MealItem("Apfelsaft", 250.0, 11.0, fJuice.id),
                            MealItem("Laugenbrezel", 80.0, 48.0, fBrezel.id)
                        ),
                        name = "Apfelsaft & Brezel",
                        fat = 2.4, protein = 6.6, kcal = 320.5, sugar = 26.6, fiber = 2.5
                    )
                    doses += InsulinDose("d_$mId", mTime - 15 * 60_000L, 7.0, InsulinKind.BOLUS, mId)
                }
            }
            // Abends Basal fuer TDD & Basal-Anteil (~44 % Basal)
            doses += InsulinDose("d_basal_$back", atDayHour(back, 22, 0), 12.0, InsulinKind.BASAL)
        }
        if (todayStart + 22 * 3_600_000L <= nowMs) {
            doses += InsulinDose("d_basal_0", todayStart + 22 * 3_600_000L, 12.0, InsulinKind.BASAL)
        }

        // Isolierte Korrektur-Boli (2 frueher, 2 neuer fuer ISF-Trend)
        listOf(10, 8, 4, 2).forEachIndexed { idx, bDay ->
            doses += InsulinDose("d_corr_$bDay", atDayHour(bDay, 16, 30), 2.0, InsulinKind.BOLUS)
        }

        // Sport-Einheiten
        activities += ActivityEvent("act_run_1", atDayHour(1, 17, 0), atDayHour(1, 17, 45), "Laufen", avgHr = 148, maxHr = 172, samples = 45)
        activities += ActivityEvent("act_run_2", atDayHour(5, 17, 0), atDayHour(5, 17, 40), "Laufen", avgHr = 142, maxHr = 168, samples = 40)
        activities += ActivityEvent("act_bike_1", atDayHour(3, 17, 0), atDayHour(3, 17, 50), "Radfahren", avgHr = 132, maxHr = 158, samples = 50)

        // Alkohol-Mahlzeiten (3x) + Alkohol-Notiz + Krankheits-Notiz
        listOf(2, 6, 9).forEach { bDay ->
            val aTime = atDayHour(bDay, 20, 30)
            meals += Meal(
                id = "m_beer_$bDay", time = aTime,
                items = listOf(MealItem("Biergarten Helles", 500.0, 3.2, fBeer.id)),
                name = "Biergarten Helles"
            )
        }
        notes += JournalNote("n_alc", atDayHour(4, 21, 0), "Weinabend mit Freunden", ContextTag.ALCOHOL)
        notes += JournalNote("n_ill", atDayHour(7, 9, 0), "Leichte Erkältung", ContextTag.ILLNESS)

        // 14 Tage realistische 5-Minuten-Glukosewerte erzeugen
        val seriesStart = nowMs - 14L * 86_400_000L
        val step = 5L * 60_000L
        val readings = ArrayList<GlucoseReading>()
        val riseTime = atDayHour(1, 10, 0) // Unerklaerter Anstieg gestern 10:00

        var t = seriesStart
        while (t <= nowMs) {
            val zdt = LocalDateTime.ofInstant(Instant.ofEpochMilli(t), zone)
            val minuteOfDay = zdt.hour * 60 + zdt.minute
            var mg = when (zdt.hour) {
                in 0..2 -> 132 - (minuteOfDay * 14) / 180 // fruehe Nacht -5 mg/dL/h
                in 3..5 -> 118 + ((minuteOfDay - 180) * 14) / 180 // leichter Dawn-Anstieg
                else -> 114
            }

            // Effekt von Mahlzeiten
            for (m in meals) {
                val dtMin = ((t - m.time) / 60_000L).toInt()
                if (dtMin in 0..360) {
                    mg += when {
                        m.name.contains("Pizza") -> when {
                            dtMin <= 85 -> (dtMin * 62) / 85
                            dtMin <= 180 -> 62 - ((dtMin - 85) * 32) / 95
                            else -> 30 + ((dtMin - 180) * 28) / 180 // FPE-Spaetanstieg
                        }
                        m.name.contains("Apfelsaft") -> when {
                            dtMin <= 40 -> (dtMin * 148) / 40
                            dtMin <= 70 -> 148
                            dtMin <= 150 -> 148 - ((dtMin - 70) * 144) / 80
                            else -> 4
                        }
                        m.name.contains("Linsen") -> when {
                            dtMin <= 90 -> (dtMin * 30) / 90
                            dtMin <= 240 -> 30 - ((dtMin - 90) * 26) / 150
                            else -> 4
                        }
                        m.name.contains("Butter") -> when {
                            dtMin <= 70 -> (dtMin * 36) / 70
                            else -> 36 - ((minOf(dtMin, 240) - 70) * 24) / 170
                        }
                        else -> when { // Bier -> leichter Anstieg, danach Hypo-Tendenz (< 54 mg/dL) nachts
                            dtMin <= 45 -> (dtMin * 22) / 45
                            dtMin <= 240 -> 22 - ((dtMin - 45) * 84) / 195
                            else -> -63
                        }
                    }
                }
            }

            // Effekt isolierter Korrekturen (195 -> 115)
            for (d in doses) {
                if (d.mealId.isEmpty() && d.kind == InsulinKind.BOLUS) {
                    val dtMin = ((t - d.time) / 60_000L).toInt()
                    val isRecent = d.id.endsWith("_4") || d.id.endsWith("_2")
                    val drop = if (isRecent) 90 else 68
                    if (dtMin in 0..180) {
                        mg = (195 - (dtMin * drop) / 180)
                    }
                }
            }

            // Effekt Sport (Abfall)
            for (a in activities) {
                val dtMin = ((t - a.start) / 60_000L).toInt()
                if (dtMin in 0..90) {
                    mg -= (minOf(dtMin, 45) * 42) / 45
                }
            }

            // Krankheits-Tag etwas hoeher (fuer Ausnahmen-Tagesvergleich)
            if (LocalDate.ofInstant(Instant.ofEpochMilli(t), zone) == today.minusDays(7)) {
                mg += 32
            }

            // Unerklaerter Anstieg gestern 10:00
            val riseMin = ((t - riseTime) / 60_000L).toInt()
            if (riseMin in 0..90) {
                mg += (riseMin * 55) / 90
            }

            val clamped = mg.coerceIn(48, 310)
            readings += GlucoseReading(clamped, Trend.STABLE, t)
            t += step
        }

        val ts = LongArray(readings.size) { readings[it].timestampEpochMillis }
        val vals = IntArray(readings.size) { readings[it].valueMgDl }
        val (filledEpisodes, _) = Episodes.fill(meals, emptyList(), ts, vals)

        val templates = listOf(
            MealTemplate("tpl_pizza", "Pizza Abends", listOf(MealItem("Pizza Salami", 250.0, 28.0, fPizza.id)), uses = 5, tags = setOf(MealTag.EVENING), favorite = true)
        )
        val therapy = TherapySettings(
            carbFactor = listOf(1.5, 1.2, 1.4),
            correctionFactor = listOf(40.0, 40.0, 40.0),
            basalMorning = 12.0,
            basalEvening = 12.0,
            minQuietCases = 3
        )
        val seededJournal = Journal(
            foods = listOf(fPizza, fJuice, fBrezel, fLentils, fBeer, fSpaghetti, fRice),
            templates = templates,
            meals = meals,
            doses = doses,
            activities = activities,
            therapy = therapy,
            episodes = filledEpisodes,
            notes = notes
        )

        val store = FileJournalStore(tempDir)
        runBlocking { store.save(seededJournal, de.glucobridge.domain.JournalPart.entries.toSet()) }
        val repo = JournalRepository(store)
        runBlocking { repo.journal.filterNotNull().first() }

        fakeGlucose = FakeGlucoseRepository(readings)
        vm = JournalViewModel(
            repo = repo,
            glucose = fakeGlucose,
            suggester = null,
            files = JournalFiles(appContext),
            lookup = FoodLookup("uat"),
            photos = mealPhotos,
            recognizer = null,
            bls = BlsStore(tempDir)
        )
        runBlocking { vm.journal.value }

        composeRule.setContent {
            GlucoBridgeTheme(darkTheme = darkThemeState.value) {
                Surface(
                    modifier = Modifier.fillMaxSize().systemBarsPadding(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    JournalScreen(vm = vm)
                }
            }
        }
    }

    @After
    fun tearDown() {
        mealPhotos.delete(pizzaTodayId)
        tempDir.deleteRecursively()
    }

    private fun writeSyntheticFoodPhoto(file: File, bgColor: Int, plateColor: Int) {
        val bmp = Bitmap.createBitmap(420, 320, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgColor)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        c.drawCircle(210f, 160f, 118f, p)
        p.color = plateColor
        c.drawCircle(210f, 160f, 92f, p)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        bmp.recycle()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun waitForText(text: String, substring: Boolean = false, timeoutMs: Long = 10_000L) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun clickClickableText(text: String, substring: Boolean = false) {
        composeRule.onAllNodes(hasText(text, substring = substring) and hasClickAction())
            .onFirst()
            .performScrollTo()
            .performClick()
    }

    private fun waitGone(text: String, substring: Boolean = false, timeoutMs: Long = 5_000L) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(300)
        val uiAuto = InstrumentationRegistry.getInstrumentation().uiAutomation
        val bmp = uiAuto.takeScreenshot()
        val out = File(uatDir, "$name.png")
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/glucobridge_uat")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        }
        bmp.recycle()
        assertTrue("Screenshot $name leer", out.exists() && out.length() > 1024L)
    }

    @Test
    fun full_uat_workflows_and_visual_audit() {
        // Warten bis Tagebuch geladen ist ("Eintragen" auf Reiter "Neu")
        waitForText("Eintragen")

        // 1. Heute-Tab: Verlauf + Liste -> MealDetailSheet (Fotos, GI-Analyse, Keywerte, Zutaten)
        composeRule.onNodeWithText("Heute").performScrollTo().performClick()
        waitForText("Verlauf")
        composeRule.waitForIdle()
        capture("uat_01_today_chart")

        composeRule.onNodeWithText("Liste").performClick()
        waitForText("Pizza Salami", substring = true)
        composeRule.onAllNodesWithText("Pizza Salami", substring = true).onFirst().performScrollTo().performClick()
        waitForText("Resorptions- / GI-Analyse")
        waitForText("Fotos (2)")
        composeRule.onNodeWithText("Bearbeiten").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Nochmal").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Resorptions- / GI-Analyse").performScrollTo().assertIsDisplayed()
        capture("uat_02_meal_detail_top")

        composeRule.onAllNodes(hasText("+4 h 02: Butter Chicken", substring = true) and hasClickAction())
            .onFirst()
            .performScrollTo()
            .performClick()
        waitForText("Schließen")
        composeRule.onNodeWithText("Folge-Mahlzeit (+", substring = true).performScrollTo()
        composeRule.onAllNodesWithText("125 g KH", substring = true).onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("Weiterer Bolus", substring = true).onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("11,0 IE", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Schließen").assertIsDisplayed()
        capture("uat_02b_meal_detail_tooltip")
        composeRule.onNodeWithText("Schließen").performClick()
        waitGone("Schließen")

        composeRule.onNodeWithText("Nährwerte & Zutaten", substring = true).performScrollTo()
        composeRule.onNodeWithText("davon Zucker", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Ballaststoffe", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Fotos (2)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Antippen zum Vergrößern").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Foto 1 der Mahlzeit").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Foto 2 der Mahlzeit").assertIsDisplayed()
        capture("uat_03_meal_detail_bottom")

        composeRule.onNodeWithText("✕").performClick()
        waitGone("Resorptions- / GI-Analyse")

        // 2. Neu-Tab + Offene Rohgewichte fertigwiegen + Tag-only-Notiz anlegen
        composeRule.onNodeWithText("Neu").performScrollTo().performClick()
        waitForText("Eintragen")
        waitForText("Rohgewicht gemerkt (2)")
        capture("uat_04_new_tab")

        composeRule.onAllNodes(hasText("Fertigwiegen") and hasClickAction()).onFirst().performScrollTo().performClick()
        waitForText("Roh ↔ Gekocht wiegen")
        composeRule.onNode(hasSetTextAction() and hasText("Gewicht gekocht", substring = true)).performTextInput("600")
        waitForText("Faktor 2,40×", substring = true)
        composeRule.onNodeWithText("Speichern").performClick()
        waitForText("Gekocht · 29,6 g", substring = true)
        capture("uat_04b_cook_weighed")
        composeRule.onNodeWithText("Abbrechen").performClick()
        waitGone("Gekocht · 29,6 g", substring = true)

        composeRule.onNodeWithText("Mehr").performScrollTo().performClick()
        composeRule.onNodeWithText("Notiz").performScrollTo().performClick()
        waitForText("Kontext / Ausnahme (optional)")
        composeRule.onAllNodesWithText("Krankheit").onFirst().performClick()
        composeRule.onNodeWithText("Speichern").performClick()
        waitGone("Kontext / Ausnahme (optional)")

        composeRule.onNodeWithText("Heute").performScrollTo().performClick()
        waitForText("Liste")
        composeRule.onNodeWithText("Liste").performClick()
        waitForText("Notiz · Krankheit", substring = true)
        composeRule.onNodeWithText("Notiz · Krankheit", substring = true).performScrollTo().performClick()
        waitForText("Notiz bearbeiten")
        composeRule.onNodeWithText("Keine").performClick()
        assertTrue(
            composeRule.onAllNodes(hasSetTextAction() and hasText("Krankheit", substring = true))
                .fetchSemanticsNodes().isEmpty()
        )
        composeRule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Kontrolle ok")
        composeRule.onNodeWithText("Speichern").performClick()
        waitGone("Notiz bearbeiten")
        waitForText("Kontrolle ok", substring = true)

        // 3. Lebensmittel-Tab: Uebersicht + neues Lebensmittel mit Zucker/Ballaststoffen anlegen
        composeRule.onNodeWithText("Lebensmittel").performScrollTo().performClick()
        waitForText("Pizza Salami")
        capture("uat_05_foods_tab")

        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("+ Neues Lebensmittel"))
        composeRule.onNodeWithText("+ Neues Lebensmittel").performClick()
        waitForText("+ Weitere Nährwerte (Zucker, Ballaststoffe, Fett, Eiweiß)")
        composeRule.onNodeWithText("+ Weitere Nährwerte (Zucker, Ballaststoffe, Fett, Eiweiß)").performScrollTo().performClick()
        waitForText("davon Zucker (g)")
        composeRule.onNode(hasSetTextAction() and hasText("Name")).performScrollTo().performTextInput("UAT Haferriegel")
        composeRule.onNode(hasSetTextAction() and hasText("KH je 100 g (g)")).performScrollTo().performTextInput("55")
        composeRule.onNode(hasSetTextAction() and hasText("davon Zucker (g)")).performScrollTo().performTextInput("14")
        composeRule.onNode(hasSetTextAction() and hasText("Ballaststoffe (g)")).performScrollTo().performTextInput("8")
        composeRule.onNodeWithText("Speichern").performClick()
        waitGone("Neues Lebensmittel")
        composeRule.waitUntil(5_000L) {
            vm.journal.value?.foods?.any { it.name == "UAT Haferriegel" && it.sugarPer100g == 14.0 && it.fiberPer100g == 8.0 } == true
        }

        // 4. Auswertung-Tab: alle 6 Unter-Tabs inkl. Klick auf Mahlzeit und Alkohol-Ausnahme
        clickClickableText("Auswertung")
        waitForText("Zeit im Zielbereich", substring = true)
        waitForText("24h-Tagesprofil", substring = true)
        capture("uat_06_analysis_overview")

        clickClickableText("Mahlzeiten")
        waitForText("Einfluss von Nährwerten", substring = true)
        waitForText("Pizza Salami", substring = true)
        capture("uat_07_analysis_meals")
        composeRule.onNodeWithText("Einzelne Verläufe (antippen für Details)").performScrollTo()
        composeRule.onAllNodes(hasText("Start ", substring = true) and hasClickAction())
            .onFirst()
            .performScrollTo()
            .performClick()
        waitForText("Resorptions- / GI-Analyse")
        composeRule.onNodeWithText("✕").performClick()
        waitGone("Resorptions- / GI-Analyse")

        clickClickableText("Bolus")
        waitForText("Insulinempfindlichkeit", substring = true)
        capture("uat_08_analysis_bolus")

        clickClickableText("Basal")
        waitForText("Wissenschaftliche Basal-Kriterien", substring = true)
        capture("uat_09_analysis_basal")

        clickClickableText("Bewegung")
        waitForText("Wirkung nach Sportart", substring = true)
        capture("uat_10_analysis_activity")

        clickClickableText("Ausnahmen", substring = true)
        waitForText("Alkohol (", substring = true)
        capture("uat_11_analysis_exceptions")
        composeRule.onAllNodesWithText("Weinabend", substring = true).onFirst().performScrollTo().performClick()
        waitForText("Notiz bearbeiten")
        composeRule.onNodeWithText("Abbrechen").performClick()
        waitGone("Notiz bearbeiten")

        // 5. Einstellungen-Tab: minQuietCases Chip -> Textfeld-Sync -> eigene Eingabe
        clickClickableText("Einstellungen")
        composeRule.onNodeWithText("Kleinere Werte zeigen Kurven früher an", substring = true).performScrollTo()
        clickClickableText("5")
        composeRule.waitUntil(5_000L) { vm.journal.value?.therapy?.minQuietCases == 5 }
        val quietField = composeRule.onNode(hasSetTextAction() and hasText("Eigene Mindestanzahl", substring = true))
        quietField.performScrollTo()
        assertTrue(
            composeRule.onAllNodesWithText("5").fetchSemanticsNodes().size >= 2
        )
        quietField.performTextReplacement("12")
        composeRule.waitUntil(5_000L) { vm.journal.value?.therapy?.minQuietCases == 12 }
        composeRule.onNodeWithText("Kleinere Werte zeigen Kurven früher an", substring = true).performScrollTo()
        capture("uat_12_settings_quiet")

        composeRule.onNodeWithText("Komplett-Backup (.zip) einlesen").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Lebensmittel-Datenbank als CSV teilen").assertIsDisplayed()
        composeRule.onNodeWithText("Komplett-Backup aller Datenbanken (.zip) teilen").assertIsDisplayed()
        capture("uat_12b_settings_backup")

        composeRule.runOnUiThread {
            vm.updateTherapy { it.copy(minQuietCases = 3) }
            fakeGlucose.setUnit(GlucoseUnit.MMOL_L)
            darkThemeState.value = true
        }
        composeRule.waitUntil(5_000L) { vm.journal.value?.therapy?.minQuietCases == 3 }

        // 6. mmol/L + Dark Theme: Ueberblick + MealDetailSheet pruefen
        clickClickableText("Auswertung")
        clickClickableText("Überblick")
        waitForText("mmol/L", substring = true)
        waitForText(">13,9", substring = true)
        capture("uat_13_overview_mmol_dark")

        clickClickableText("Heute")
        waitForText("Liste")
        composeRule.onNodeWithText("Liste").performClick()
        composeRule.onAllNodesWithText("Pizza Salami", substring = true).onFirst().performScrollTo().performClick()
        waitForText("Resorptions- / GI-Analyse")
        waitForText("mmol/L", substring = true)
        capture("uat_14_meal_detail_mmol_dark")
        composeRule.onNodeWithText("✕").performClick()
        waitGone("Resorptions- / GI-Analyse")

        // Kleine Sicherheitspruefung auf Journal-Konsistenz
        assertEquals(17, uatDir.listFiles { _, n -> n.startsWith("uat_") && n.endsWith(".png") }?.size ?: 0)
    }

    private class FakeGlucoseRepository(
        private val readings: List<GlucoseReading>
    ) : GlucoseRepository {
        private val _state = MutableStateFlow<GlucoseState>(GlucoseState.LoggedOut)
        private val _settings = MutableStateFlow(Settings())
        private val _sessionLost = MutableStateFlow(false)

        override val state: StateFlow<GlucoseState> = _state
        override val settings: StateFlow<Settings> = _settings
        override val aleAvailable: Boolean = false
        override val sessionLost: StateFlow<Boolean> = _sessionLost

        override suspend fun login(email: String, password: String) {}
        override suspend fun logout() {}
        override suspend fun refreshNow() {}
        override suspend fun pollIfDue(): Long = 60_000L
        override suspend fun historySince(sinceEpochMillis: Long): List<GlucoseReading> =
            readings.filter { it.timestampEpochMillis >= sinceEpochMillis }

        override suspend fun historyBetween(fromEpochMillis: Long, toEpochMillis: Long): List<GlucoseReading> =
            readings.filter { it.timestampEpochMillis in fromEpochMillis..toEpochMillis }

        override suspend fun clearHistory() {}
        override fun updateSettings(transform: (Settings) -> Settings) {
            _settings.value = transform(_settings.value)
        }

        fun setUnit(unit: GlucoseUnit) {
            _settings.value = _settings.value.copy(unit = unit)
        }
    }
}
