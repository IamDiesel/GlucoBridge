package de.glucobridge.app.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Export-Konfiguration. Nicht-sensibles in SharedPrefs, Nightscout-Secret verschluesselt. */
data class ExportSettings(
    /** Stunden zurueck; RANGE_ALL = kompletter Verlauf; RANGE_CUSTOM = customFromMs..customToMs. */
    val rangeHours: Int = 24,
    /** Eigener Zeitraum: jeweils Tagesbeginn (lokale Zeit) von "von" und "bis". */
    val customFromMs: Long = 0L,
    val customToMs: Long = 0L,
    val healthConnectEnabled: Boolean = false,
    val healthConnectImportActivities: Boolean = false,
    val nightscoutEnabled: Boolean = false,
    val nightscoutUrl: String = ""
) {
    companion object {
        const val RANGE_ALL = 0
        const val RANGE_CUSTOM = -1
    }
}

class ExportSettingsStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("glucobridge_export", Context.MODE_PRIVATE)

    private val secure by lazy {
        val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            app, "glucobridge_export_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun load(): ExportSettings {
        val d = ExportSettings()
        var nsUrl = secure.getString(K_NS_URL, null)
        if (nsUrl == null) {
            val legacy = prefs.getString(K_NS_URL, d.nightscoutUrl) ?: d.nightscoutUrl
            if (legacy.isNotEmpty()) {
                secure.edit().putString(K_NS_URL, legacy).apply()
                prefs.edit().remove(K_NS_URL).apply()
            }
            nsUrl = legacy
        }
        return ExportSettings(
            rangeHours = prefs.getInt(K_RANGE, d.rangeHours),
            customFromMs = prefs.getLong(K_FROM, d.customFromMs),
            customToMs = prefs.getLong(K_TO, d.customToMs),
            healthConnectEnabled = prefs.getBoolean(K_HC, d.healthConnectEnabled),
            healthConnectImportActivities = prefs.getBoolean(K_HC_IMPORT, d.healthConnectImportActivities),
            nightscoutEnabled = prefs.getBoolean(K_NS, d.nightscoutEnabled),
            nightscoutUrl = nsUrl
        )
    }

    fun save(s: ExportSettings) {
        secure.edit().putString(K_NS_URL, s.nightscoutUrl).apply()
        prefs.edit()
            .putInt(K_RANGE, s.rangeHours)
            .putLong(K_FROM, s.customFromMs)
            .putLong(K_TO, s.customToMs)
            .putBoolean(K_HC, s.healthConnectEnabled)
            .putBoolean(K_HC_IMPORT, s.healthConnectImportActivities)
            .putBoolean(K_NS, s.nightscoutEnabled)
            .remove(K_NS_URL)
            .apply()
    }

    var nightscoutSecret: String
        get() = secure.getString(K_NS_SECRET, "") ?: ""
        set(v) { secure.edit().putString(K_NS_SECRET, v).apply() }

    var usdaApiKey: String
        get() = secure.getString(K_USDA_KEY, "") ?: ""
        set(v) { secure.edit().putString(K_USDA_KEY, v.trim()).apply() }

    /** Exportiert nicht-sensible Export-/Sync-Konfiguration (ohne API-Secrets oder Keys). */
    fun exportNonSensitiveLines(): List<String> {
        val s = load()
        return listOf(
            "rangeHours=${s.rangeHours}",
            "customFromMs=${s.customFromMs}",
            "customToMs=${s.customToMs}",
            "healthConnectEnabled=${s.healthConnectEnabled}",
            "healthConnectImportActivities=${s.healthConnectImportActivities}",
            "nightscoutEnabled=${s.nightscoutEnabled}",
            "nightscoutUrl=${s.nightscoutUrl.replace('\n', ' ').replace('\r', ' ')}"
        )
    }

    /** Uebernimmt nicht-sensible Export-/Sync-Konfiguration aus einem Backup (Secrets bleiben lokal). */
    fun importNonSensitiveLines(lines: List<String>): Boolean {
        val map = lines.mapNotNull { line ->
            val eq = line.indexOf('=')
            if (eq <= 0) null else line.substring(0, eq).trim() to line.substring(eq + 1)
        }.toMap()
        if (map.isEmpty()) return false
        val cur = load()
        save(
            cur.copy(
                rangeHours = map["rangeHours"]?.toIntOrNull() ?: cur.rangeHours,
                customFromMs = map["customFromMs"]?.toLongOrNull() ?: cur.customFromMs,
                customToMs = map["customToMs"]?.toLongOrNull() ?: cur.customToMs,
                healthConnectEnabled = map["healthConnectEnabled"]?.let { it == "true" } ?: cur.healthConnectEnabled,
                healthConnectImportActivities = map["healthConnectImportActivities"]?.let { it == "true" }
                    ?: cur.healthConnectImportActivities,
                nightscoutEnabled = map["nightscoutEnabled"]?.let { it == "true" } ?: cur.nightscoutEnabled,
                nightscoutUrl = map["nightscoutUrl"]?.trim()?.takeIf { it.isNotEmpty() } ?: cur.nightscoutUrl
            )
        )
        return true
    }

    private companion object {
        const val K_RANGE = "range_hours"
        const val K_FROM = "custom_from_ms"
        const val K_TO = "custom_to_ms"
        const val K_HC = "hc_enabled"
        const val K_HC_IMPORT = "hc_import_activities"
        const val K_NS = "ns_enabled"
        const val K_NS_URL = "ns_url"
        const val K_NS_SECRET = "ns_secret"
        const val K_USDA_KEY = "usda_api_key"
    }
}
