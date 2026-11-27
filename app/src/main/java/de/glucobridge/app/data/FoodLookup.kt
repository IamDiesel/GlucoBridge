package de.glucobridge.app.data

import android.content.Context
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.FoodSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Lebensmittel nachschlagen bei Open Food Facts (offene Datenbank, ODbL): per Strichcode oder Suchtext.
 * Gesendet wird nur der Strichcode bzw. der Suchtext. Die Treffer sind noch keine Lebensmittel der eigenen
 * Datenbank (Kennung leer) - uebernommen wird erst, was der Nutzer waehlt.
 * Die Angaben dort pflegen Freiwillige; sie koennen fehlen oder falsch sein.
 */
class FoodLookup(appVersion: String) {
    private val userAgent = "GlucoBridge/$appVersion (Android)"

    /** Antwort mit Fehlerstatus; [busy] = der Dienst ist ueberlastet oder drosselt (spaeter noch einmal). */
    private class HttpStatus(val status: Int) : IOException("Open Food Facts antwortet mit $status") {
        val busy get() = status == 429 || status == 502 || status == 503 || status == 504
    }

    // Schon beantwortete Suchen: dieselbe Frage geht kein zweites Mal hinaus. Der Dienst erlaubt nur wenige
    // Suchen je Minute und antwortet bei Ueberlast mit 503.
    private val cache = object : LinkedHashMap<String, List<Food>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Food>>?): Boolean = size > MAX_CACHED
    }

    /** Produkt zu einem Strichcode; null, wenn es dort nicht steht oder keine Kohlenhydrate angegeben sind. */
    suspend fun byBarcode(code: String): Food? = withContext(Dispatchers.IO) {
        val digits = code.filter { it.isDigit() }
        if (digits.length !in 8..14) return@withContext null
        val body = get("https://world.openfoodfacts.org/api/v2/product/$digits.json?fields=$FIELDS") ?: return@withContext null
        val json = JSONObject(body)
        if (json.optInt("status", 1) == 0) return@withContext null
        json.optJSONObject("product")?.let { toFood(it, digits) }
    }

    /**
     * Volltextsuche nach verpackten Produkten. Erst nur Produkte, die im eigenen Land verkauft werden (meist
     * gesehene zuerst); kommen dabei wenige zusammen, zusaetzlich weltweit. Die Treffer werden danach so
     * geordnet, dass Namen, die mit dem Suchwort beginnen, oben stehen. Hoechstens [PAGE_SIZE] Treffer.
     */
    suspend fun search(query: String): List<Food> = withContext(Dispatchers.IO) {
        val key = query.trim().lowercase()
        synchronized(cache) { cache[key] }?.let { return@withContext it }
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val path = "/cgi/search.pl?search_terms=$q&search_simple=1&action=process&json=1&page_size=$PAGE_SIZE" +
            "&sort_by=unique_scans_n&fields=$FIELDS"
        val country = COUNTRY_TAGS[Locale.getDefault().country.uppercase(Locale.ROOT)]
        val local = if (country == null) emptyList() else try {
            products(getPatiently("https://world.openfoodfacts.org$path&tagtype_0=countries&tag_contains_0=contains&tag_0=$country"))
        } catch (e: HttpStatus) {
            if (e.busy) throw busy(e)   // ueberlastet: nicht gleich mit der naechsten Abfrage nachsetzen
            emptyList()
        } catch (e: org.json.JSONException) {
            emptyList()
        }
        val all = if (local.size >= ENOUGH_LOCAL) local else try {
            local + products(getPatiently("https://world.openfoodfacts.org$path"))
        } catch (e: HttpStatus) {
            if (local.isEmpty()) throw if (e.busy) busy(e) else e
            local   // die weltweite Ergaenzung fehlt - die Treffer aus dem eigenen Land reichen
        }
        val ranked = FoodSearch.rank(all, query).take(PAGE_SIZE)
        if (ranked.isNotEmpty()) synchronized(cache) { cache[key] = ranked }
        ranked
    }

    private fun busy(e: HttpStatus) =
        IOException("Open Food Facts ist gerade überlastet (Antwort ${e.status}). Bitte in etwa einer Minute noch einmal versuchen.")

    /** Wie [get]; meldet der Dienst Ueberlast, einmal kurz warten und es noch einmal versuchen. */
    private suspend fun getPatiently(url: String): String? =
        try {
            get(url)
        } catch (e: HttpStatus) {
            if (!e.busy) throw e
            delay(RETRY_AFTER_MS)
            get(url)
        }

    private fun products(body: String?): List<Food> {
        val array = body?.let { JSONObject(it).optJSONArray("products") } ?: return emptyList()
        val out = ArrayList<Food>()
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { toFood(it, "") }?.let { out.add(it) }
        }
        return out
    }

    /** GET; null bei "nicht gefunden". Antworten ueber [MAX_BYTES] werden abgelehnt. */
    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept", "application/json")
            val status = c.responseCode
            if (status == 404) return null
            if (status !in 200..299) throw HttpStatus(status)
            c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("Antwort zu groß")
                }
                return String(out.toByteArray(), Charsets.UTF_8)
            }
        } finally {
            c.disconnect()
        }
    }

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()

    private fun toFood(p: JSONObject, fallbackCode: String): Food? {
        val n = p.optJSONObject("nutriments") ?: return null
        val carbs = n.optDouble("carbohydrates_100g")
        if (carbs.isNaN() || carbs < 0.0 || carbs > 100.0) return null
        val name = p.text("product_name_de").ifEmpty { p.text("product_name") }
        if (name.isEmpty()) return null
        val brand = p.text("brands").substringBefore(',').trim()
        val serving = p.optDouble("serving_quantity").takeIf { !it.isNaN() && it > 0.0 && it <= 2000.0 }
        fun opt(key: String): Double? = n.optDouble(key).takeIf { !it.isNaN() && it >= 0.0 }
        return Food(
            id = "",
            name = (if (brand.isEmpty() || name.contains(brand, ignoreCase = true)) name else "$name ($brand)").take(80),
            carbsPer100g = carbs,
            portionName = if (serving != null) "Portion" else "",
            portionGrams = serving ?: 0.0,
            source = FoodSource.BARCODE,
            barcode = p.text("code").filter { it.isDigit() }.ifEmpty { fallbackCode },
            fatPer100g = opt("fat_100g"),
            proteinPer100g = opt("proteins_100g"),
            kcalPer100g = opt("energy-kcal_100g")
        )
    }

    companion object {
        private const val FIELDS = "code,product_name,product_name_de,brands,nutriments,serving_quantity"
        private const val PAGE_SIZE = 20
        /** Ab so vielen Treffern aus dem eigenen Land wird nicht mehr weltweit gesucht. */
        private const val ENOUGH_LOCAL = 8
        /** Land des Geraets -> Laender-Schlagwort bei Open Food Facts. */
        private val COUNTRY_TAGS = mapOf("DE" to "germany", "AT" to "austria", "CH" to "switzerland")
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_CACHED = 40
        private const val RETRY_AFTER_MS = 2500L

        /**
         * Strichcode mit der Kamera lesen - ueber den Code-Scanner der Google-Play-Dienste: eigenes Bild,
         * keine Kamera-Berechtigung fuer die App, zurueck kommt nur der gelesene Code.
         */
        fun scan(context: Context, onCode: (String) -> Unit, onError: (String) -> Unit) {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)
                .build()
            runCatching {
                GmsBarcodeScanning.getClient(context, options).startScan()
                    .addOnSuccessListener { barcode ->
                        val value = barcode.rawValue
                        if (value.isNullOrBlank()) onError("Kein Strichcode gelesen.") else onCode(value)
                    }
                    .addOnFailureListener { e -> onError("Scanner nicht verfügbar: ${e.message ?: e.javaClass.simpleName}") }
            }.onFailure { e -> onError("Scanner nicht verfügbar: ${e.message ?: e.javaClass.simpleName}") }
        }
    }
}
