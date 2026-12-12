package de.glucobridge.app.di

import android.content.Context
import androidx.room.Room
import de.glucobridge.app.data.EncryptedSessionStore
import de.glucobridge.app.data.GlucoBridgeDatabase
import de.glucobridge.app.data.RoomHistoryStore
import de.glucobridge.app.data.SharedPrefsSettingsStore
import de.glucobridge.app.data.SharedPrefsLowDecisionStore
import de.glucobridge.app.data.ExportSettingsStore
import de.glucobridge.app.export.ExportManager
import de.glucobridge.app.export.HealthConnectExporter
import de.glucobridge.app.export.NightscoutUploader
import de.glucobridge.app.export.ExportSync
import de.glucobridge.data.repository.GlucoseRepositoryImpl
import de.glucobridge.data.repository.SourceSelector
import de.glucobridge.data.rest.LibreLinkUpRestSource
import de.glucobridge.app.wear.WearSyncer
import de.glucobridge.app.wear.WatchEntryBridge
import de.glucobridge.app.widget.GlucoWidgetSyncer
import de.glucobridge.app.alarm.BolusTimerManager
import de.glucobridge.app.alarm.GlucoseAlerter
import de.glucobridge.domain.GlucoseRepository

/** Manuelles Constructor-DI (schlank). Einziger Ort, an dem konkrete Klassen verdrahtet werden. */
class AppContainer(context: Context) {
    private val restSource = LibreLinkUpRestSource()
    private val aleSource = AleSourceLoader.tryLoad()   // null, wenn IP-Zone fehlt -> REST

    private val selector = SourceSelector(ale = aleSource, rest = restSource)
    private val sessionStore = EncryptedSessionStore(context.applicationContext)
    private val db = Room.databaseBuilder(
        context.applicationContext,
        GlucoBridgeDatabase::class.java,
        "glucobridge.db"
    ).build()
    private val historyStore = RoomHistoryStore(db.glucoseDao())
    val settingsStore = SharedPrefsSettingsStore(context.applicationContext)

    private val lowDecisionStore = SharedPrefsLowDecisionStore(context.applicationContext)

    // --- Tagebuch (Mahlzeiten, Insulin, Lebensmittel): eigener Bestand, getrennt vom Glukose-Verlauf ---
    val journalRepository = de.glucobridge.data.repository.JournalRepository(
        de.glucobridge.data.repository.FileJournalStore(java.io.File(context.applicationContext.filesDir, "journal"))
    )
    val watchActivityLog = de.glucobridge.app.data.WatchActivityLog(context.applicationContext)

    val glucoseRepository: GlucoseRepository = GlucoseRepositoryImpl(
        selector = selector,
        sessionStore = sessionStore,
        historyStore = historyStore,
        settingsStore = settingsStore,
        decisionStore = lowDecisionStore,
        journalFlow = journalRepository.journal,
        liveWatchProvider = {
            watchActivityLog.snapshot().current?.let {
                de.glucobridge.domain.LiveWatchSignal(it.state, it.exercise, it.hr, it.hrAt, it.receivedAt)
            }
        }
    )
    /** Lebensmittel online nachschlagen (Open Food Facts + USDA) mit persistentem Such-Cache. */
    val foodLookup = de.glucobridge.app.data.FoodLookup(
        appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?",
        cacheFile = java.io.File(context.applicationContext.cacheDir, "food_lookup_cache.json")
    )
    /** Nachschlagetabelle des Bundeslebensmittelschluessels (leer, bis der Nutzer die Datei einliest). */
    val blsStore = de.glucobridge.data.repository.BlsStore(java.io.File(context.applicationContext.filesDir, "journal"))
    /** Persoenliche Alias-Zuordnungen fuer die Foto-Erkennung. */
    val photoAliasStore = de.glucobridge.data.repository.PhotoAliasStore(java.io.File(context.applicationContext.filesDir, "journal"))
    /** Fotos der Mahlzeiten (privater Speicher der App). */
    val mealPhotos = de.glucobridge.app.data.MealPhotos(context.applicationContext)

    /** Privates Zusatzmodul fuer den Uebertrag von Tagebuch-Eintraegen (git-ignoriert); ohne es gibt es die Funktion nicht. */
    val journalTransfer: de.glucobridge.domain.JournalTransfer? = runCatching {
        Class.forName("de.glucobridge.transfer.Transfer").getDeclaredConstructor(android.content.Context::class.java)
            .newInstance(context.applicationContext) as de.glucobridge.domain.JournalTransfer
    }.getOrNull().also { de.glucobridge.domain.JournalTransfers.current = it }
    /** Foto-Erkennung auf dem Geraet; null, wenn der abschaltbare Teil nicht mitgebaut ist. */
    private val photoLoad = runCatching {
        Class.forName("de.glucobridge.photo.GeminiPhotoRecognizer").getDeclaredConstructor().newInstance()
            as de.glucobridge.domain.PhotoRecognizer
    }
    val photoRecognizer: de.glucobridge.domain.PhotoRecognizer? = photoLoad.getOrNull()
    /** Warum die Erkennung fehlt (fuer die Anzeige) - z. B. "ClassNotFoundException", wenn der Teil nicht mitgebaut ist. */
    val photoProblem: String? = photoLoad.exceptionOrNull()?.let { e -> (e.cause ?: e).javaClass.simpleName }
    /** Lesen fremder Dateien (Uebernahme) und Export des Tagebuchs. */
    val journalFiles = de.glucobridge.app.data.JournalFiles(context.applicationContext)
    /** Dosis-Rechnung aus dem privaten Modul; null, wenn es in diesem Stand fehlt (dann keine Rechnung). */
    val doseSuggester: de.glucobridge.domain.DoseSuggester? = runCatching {
        Class.forName("de.glucobridge.dosing.FactorDoseSuggester").getDeclaredConstructor().newInstance()
            as de.glucobridge.domain.DoseSuggester
    }.getOrNull()
    val wearSyncer = WearSyncer(context.applicationContext, glucoseRepository)
    @Suppress("unused")
    private val widgetSyncer = GlucoWidgetSyncer(context.applicationContext, glucoseRepository)
    val glucoseAlerter = GlucoseAlerter(context.applicationContext, glucoseRepository)
    val bolusTimerManager = BolusTimerManager(context.applicationContext, journalRepository, glucoseRepository)
    val watchDraftStore = de.glucobridge.app.wear.WatchDraftStore(context.applicationContext)
    val watchEntryBridge = WatchEntryBridge(
        context = context.applicationContext,
        journalRepo = journalRepository,
        glucoseRepo = glucoseRepository,
        doseSuggester = doseSuggester,
        blsStore = blsStore,
        photoRecognizer = photoRecognizer,
        bolusTimerManager = bolusTimerManager,
        draftStore = watchDraftStore
    )

    // --- Export (Teil 2) ---
    val exportSettingsStore = ExportSettingsStore(context.applicationContext)
    val exportManager = ExportManager(context.applicationContext, historyStore)
    val healthConnectExporter = HealthConnectExporter(context.applicationContext)
    val nightscoutUploader = NightscoutUploader()
    @Suppress("unused")
    private val exportSync = ExportSync(glucoseRepository, exportSettingsStore, healthConnectExporter, nightscoutUploader, journalRepository)

    val aleAvailable: Boolean get() = selector.aleAvailable

    /** Gibt es eine gespeicherte Sitzung? (fuer den Autostart nach Neustart/Update) */
    suspend fun hasSession(): Boolean = runCatching { sessionStore.load() != null }.getOrDefault(false)
}
