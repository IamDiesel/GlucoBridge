package de.glucobridge.app.data

import android.content.Context
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodDedupe
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.FoodSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Lebensmittel online nachschlagen (Open Food Facts + optional USDA FoodData Central): per Strichcode oder
 * Suchtext. Gesendet wird nur der Strichcode bzw. Suchtext. Die Treffer sind noch nicht gespeichert -
 * uebernommen wird erst, wenn der Nutzer eine Position speichert.
 */
class FoodLookup(
    appVersion: String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val cacheFile: File? = null
) {
    private val userAgent = "GlucoBridge/$appVersion (Android)"

    /** Antwort mit Fehlerstatus; [busy] = der Dienst ist ueberlastet oder drosselt (spaeter noch einmal). */
    private class HttpStatus(val status: Int) : IOException("Open Food Facts antwortet mit $status") {
        val busy get() = status == 429 || status == 502 || status == 503 || status == 504
    }

    private class BusyException(message: String) : IOException(message)

    private data class CachedSearch(val foods: List<Food>, val atMs: Long)
    private data class CachedBarcode(val food: Food?, val atMs: Long)

    private val cacheLock = Any()
    private var cacheLoaded = false

    // Volltext-Cache (RAM + optional Datei): Treffer bleiben zeitlich unbegrenzt gueltig, leere Antworten 10 min.
    private val cache = object : LinkedHashMap<String, CachedSearch>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>?): Boolean = size > MAX_CACHED
    }

    // Strichcode-Cache im Speicher: Treffer zeitlich unbegrenzt (ausser bei forceRefresh), fehlende Codes 5 min.
    private val barcodeCache = object : LinkedHashMap<String, CachedBarcode>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedBarcode>?): Boolean = size > MAX_BARCODE_CACHED
    }

    /** Laedt den persistenten Suchcache einmalig in den Arbeitsspeicher (fuer Hintergrund-I/O gedacht). */
    fun warmCache() {
        val file = cacheFile ?: return
        val needsLoad = synchronized(cacheLock) { !cacheLoaded }
        if (!needsLoad) return
        val loaded = runCatching {
            if (file.exists()) deserializeCache(file.readText(Charsets.UTF_8)) else emptyMap()
        }.getOrDefault(emptyMap())
        synchronized(cacheLock) {
            if (!cacheLoaded) {
                for ((k, entry) in loaded) {
                    if (entry.second.isNotEmpty() && k !in cache) {
                        cache[k] = CachedSearch(entry.second, entry.first)
                    }
                }
                cacheLoaded = true
            }
        }
    }

    /** Exportiert den gesamten persistierten Suchcache als JSON (oder null, wenn leer). */
    fun exportCacheJson(): String? {
        warmCache()
        val snapshot = synchronized(cacheLock) {
            cache.entries.filter { it.value.foods.isNotEmpty() }
                .associate { it.key to (it.value.atMs to it.value.foods) }
        }
        return if (snapshot.isEmpty()) null else serializeCache(snapshot)
    }

    /** Mischt Suchcache-Eintraege aus einem Backup in Speicher und Cache-Datei. */
    fun importCacheJson(raw: String): Int {
        val loaded = runCatching { deserializeCache(raw) }.getOrDefault(emptyMap())
        if (loaded.isEmpty()) return 0
        warmCache()
        var added = 0
        val snapshot = synchronized(cacheLock) {
            for ((k, entry) in loaded) {
                if (entry.second.isEmpty()) continue
                val cur = cache[k]
                if (cur == null || cur.foods.isEmpty() || entry.first > cur.atMs) {
                    cache[k] = CachedSearch(entry.second, entry.first)
                    added++
                }
            }
            if (added > 0 && cacheFile != null) {
                cache.entries.filter { it.value.foods.isNotEmpty() }
                    .associate { it.key to (it.value.atMs to it.value.foods) }
            } else null
        }
        if (snapshot != null && cacheFile != null) {
            writeCacheFile(cacheFile, snapshot)
        }
        return added
    }

    /** Nicht-blockierender Blick in den RAM-Cache (keine Datei- oder Netz-I/O). */
    fun cachedSearch(query: String, includeUsda: Boolean = true): List<Food>? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        val key = cacheKey(trimmed, includeUsda)
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val entry = cache[key] ?: return null
            if (entry.foods.isNotEmpty() || now - entry.atMs < EMPTY_CACHE_TTL_MS) {
                return entry.foods
            }
            cache.remove(key)
            return null
        }
    }

    /** Produkt zu einem Strichcode; null, wenn es dort nicht steht oder keine Kohlenhydrate angegeben sind. */
    suspend fun byBarcode(code: String, forceRefresh: Boolean = false): Food? = withContext(Dispatchers.IO) {
        val digits = code.filter { it.isDigit() }
        if (digits.length !in 8..14) return@withContext null
        val bKey = digits.trimStart('0').ifEmpty { digits }
        if (!forceRefresh) {
            val now = System.currentTimeMillis()
            synchronized(cacheLock) {
                barcodeCache[bKey]?.let { cached ->
                    if (cached.food != null || now - cached.atMs < BARCODE_MISS_TTL_MS) {
                        return@withContext cached.food
                    }
                    barcodeCache.remove(bKey)
                }
            }
        }
        val body = try {
            getPatiently("https://world.openfoodfacts.org/api/v2/product/$digits.json?fields=$FIELDS")
        } catch (e: HttpStatus) {
            throw if (e.busy) busy(e) else e
        }
        val parsed = if (body == null) null else parseBarcodeResponse(body, digits)
        synchronized(cacheLock) {
            barcodeCache[bKey] = CachedBarcode(parsed, System.currentTimeMillis())
        }
        parsed
    }

    /**
     * Einheitliche Online-Suche ueber Open Food Facts (Search-a-licious + v2 + Legacy-Fallback) und optional
     * USDA FoodData Central (Foundation / SR Legacy / FNDDS). Beide laufen parallel; Duplikate werden vereint.
     */
    suspend fun search(
        query: String,
        includeUsda: Boolean = true,
        usdaApiKey: String = "",
        forceRefresh: Boolean = false
    ): List<Food> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()
        warmCache()
        val key = cacheKey(trimmed, includeUsda)
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            synchronized(cacheLock) { cache[key] }?.let { cached ->
                if (cached.foods.isNotEmpty() || now - cached.atMs < EMPTY_CACHE_TTL_MS) {
                    return@withContext cached.foods
                }
            }
        }

        val (offRes, usdaRes) = coroutineScope {
            val off = async {
                runCatching { searchOff(trimmed) }
                    .onFailure { if (it is CancellationException) throw it }
            }
            val usda = if (includeUsda) {
                async {
                    runCatching { searchUsda(trimmed, usdaApiKey) }
                        .onFailure { if (it is CancellationException) throw it }
                }
            } else null
            off.await() to usda?.await()
        }
        if (offRes.isFailure && (usdaRes == null || usdaRes.isFailure)) {
            throw (offRes.exceptionOrNull() ?: usdaRes?.exceptionOrNull() ?: IOException("Online-Suche fehlgeschlagen"))
        }

        val allSourcesSucceeded = offRes.isSuccess && (usdaRes == null || usdaRes.isSuccess)
        val combined = FoodDedupe.dedupeOnline(offRes.getOrNull().orEmpty() + usdaRes?.getOrNull().orEmpty())
        val ranked = FoodSearch.rank(combined, trimmed).take(PAGE_SIZE)
        val snapshot = if (allSourcesSucceeded) {
            synchronized(cacheLock) {
                cache[key] = CachedSearch(ranked, System.currentTimeMillis())
                if (ranked.isNotEmpty() && cacheFile != null) {
                    cache.entries.filter { it.value.foods.isNotEmpty() }
                        .associate { it.key to (it.value.atMs to it.value.foods) }
                } else null
            }
        } else null
        if (snapshot != null && cacheFile != null) {
            writeCacheFile(cacheFile, snapshot)
        }
        ranked
    }

    private val fileWriteLock = Any()

    private fun writeCacheFile(file: File, entries: Map<String, Pair<Long, List<Food>>>) {
        synchronized(fileWriteLock) {
            runCatching {
                val parent = file.absoluteFile.parentFile
                parent?.mkdirs()
                val tmp = File(parent, "${file.name}.tmp")
                tmp.writeText(serializeCache(entries), Charsets.UTF_8)
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Throwable) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    private suspend fun searchOff(trimmed: String): List<Food> = try {
        searchViaSearchalicious(trimmed)
    } catch (e: BusyException) {
        throw e
    } catch (e: HttpStatus) {
        if (e.busy) throw busy(e)
        legacySearch(trimmed)
    } catch (_: SerializationException) {
        legacySearch(trimmed)
    } catch (_: IllegalArgumentException) {
        legacySearch(trimmed)
    } catch (_: IOException) {
        legacySearch(trimmed)
    }

    private suspend fun searchViaSearchalicious(query: String): List<Food> {
        val clean = sanitizeLucene(query)
        if (clean.length < 2) return emptyList()
        val country = COUNTRY_TAGS[Locale.getDefault().country.uppercase(Locale.ROOT)]
        val countryClause = if (country != null) "countries:\"en:$country\"" else DACH_COUNTRIES_CLAUSE

        val localCodes = searchCodes("$clean $countryClause")
        val codes = LinkedHashSet<String>()
        val seenNorm = HashSet<String>()
        fun addCodes(list: List<String>) {
            for (c in list) {
                val norm = c.trimStart('0').ifEmpty { c }
                if (seenNorm.add(norm)) codes.add(c)
                if (codes.size >= SEARCH_LIMIT) break
            }
        }
        addCodes(localCodes)
        if (codes.size < ENOUGH_LOCAL) {
            val globalCodes = try {
                searchCodes(clean)
            } catch (e: HttpStatus) {
                if (codes.isEmpty()) throw if (e.busy) busy(e) else e
                emptyList()
            } catch (e: IOException) {
                if (codes.isEmpty()) throw e
                emptyList()
            }
            addCodes(globalCodes)
        }
        if (codes.isEmpty()) return emptyList()
        val batchUrl = "https://world.openfoodfacts.org/api/v2/search?code=${codes.joinToString(",")}&page_size=$SEARCH_LIMIT&fields=$FIELDS"
        return parseProducts(getPatiently(batchUrl))
    }

    private suspend fun searchCodes(luceneQuery: String): List<String> {
        val q = URLEncoder.encode(luceneQuery, "UTF-8")
        val url = "https://search.openfoodfacts.org/search?q=$q&page_size=$SEARCH_LIMIT&fields=code&langs=de&sort_by=-unique_scans_n"
        return parseSearchCodes(getPatiently(url))
    }

    private suspend fun legacySearch(query: String): List<Food> {
        val q = URLEncoder.encode(query, "UTF-8")
        val path = "/cgi/search.pl?search_terms=$q&search_simple=1&action=process&json=1&page_size=$PAGE_SIZE" +
            "&sort_by=unique_scans_n&fields=$FIELDS"
        val country = COUNTRY_TAGS[Locale.getDefault().country.uppercase(Locale.ROOT)]
        val local = if (country == null) emptyList() else try {
            parseProducts(getPatiently("https://world.openfoodfacts.org$path&tagtype_0=countries&tag_contains_0=contains&tag_0=$country"))
        } catch (e: HttpStatus) {
            if (e.busy) throw busy(e)
            emptyList()
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
        return if (local.size >= ENOUGH_LOCAL) local else try {
            local + parseProducts(getPatiently("https://world.openfoodfacts.org$path"))
        } catch (e: HttpStatus) {
            if (local.isEmpty()) throw if (e.busy) busy(e) else e
            local
        } catch (e: IOException) {
            if (local.isEmpty()) throw e
            local
        }
    }

    private suspend fun searchUsda(query: String, apiKey: String): List<Food> {
        val q = URLEncoder.encode(query, "UTF-8")
        val key = URLEncoder.encode(apiKey.trim().ifEmpty { "DEMO_KEY" }, "UTF-8")
        val url = "https://api.nal.usda.gov/fdc/v1/foods/search?query=$q&dataType=Foundation,SR%20Legacy,Survey%20(FNDDS)&pageSize=$USDA_PAGE_SIZE&api_key=$key"
        return parseUsdaResponse(getPatiently(url))
    }

    private fun busy(e: HttpStatus) =
        BusyException("Open Food Facts ist gerade überlastet (Antwort ${e.status}). Bitte in etwa einer Minute noch einmal versuchen.")

    /** Wie [get]; wiederholt einmal bei Server-Ueberlast oder voruebergehendem Netz-/Timeout-Fehler. */
    private suspend fun getPatiently(url: String): String? =
        try {
            get(url)
        } catch (e: HttpStatus) {
            if (!e.busy) throw e
            delay(RETRY_AFTER_MS)
            get(url)
        } catch (_: IOException) {
            delay(NETWORK_RETRY_MS)
            get(url)
        }

    /** GET; null bei "nicht gefunden". Antworten ueber [MAX_BYTES] werden abgelehnt. */
    private fun get(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { r ->
            val status = r.code
            if (status == 404) return null
            if (!r.isSuccessful) throw HttpStatus(status)
            val input = r.body?.byteStream() ?: return ""
            input.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("Antwort zu groß")
                }
                return String(out.toByteArray(), Charsets.UTF_8)
            }
        }
    }

    companion object {
        private const val FIELDS = "code,product_name,product_name_de,brands,nutriments,serving_quantity,serving_size"
        private const val PAGE_SIZE = 24
        private const val SEARCH_LIMIT = 24
        private const val USDA_PAGE_SIZE = 12
        /** Ab so vielen Treffern aus dem eigenen Land wird nicht mehr weltweit gesucht. */
        private const val ENOUGH_LOCAL = 8
        /** Land des Geraets -> Laender-Schlagwort bei Open Food Facts. */
        private val COUNTRY_TAGS = mapOf("DE" to "germany", "AT" to "austria", "CH" to "switzerland")
        private const val DACH_COUNTRIES_CLAUSE = "(countries:\"en:germany\" OR countries:\"en:austria\" OR countries:\"en:switzerland\")"
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_CACHED = 500
        private const val MAX_BARCODE_CACHED = 150
        private const val EMPTY_CACHE_TTL_MS = 10 * 60_000L
        private const val BARCODE_MISS_TTL_MS = 5 * 60_000L
        private const val RETRY_AFTER_MS = 2000L
        private const val NETWORK_RETRY_MS = 1000L

        private val LUCENE_SPECIAL = Regex("""[+\-&|!(){}\[\]^"~*?:\\/]""")
        private val WHITESPACE = Regex("""\s+""")
        private val SERVING_WEIGHT = Regex("""(\d+(?:[.,]\d+)?)\s*(g|ml)?\b""", RegexOption.IGNORE_CASE)
        private val SERVING_UNIT_WEIGHT = Regex("""\(?\s*\d+(?:[.,]\d+)?\s*(?:g|ml)\s*\)?""", RegexOption.IGNORE_CASE)

        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
        private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
        private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
        private fun JsonObject.str(key: String): String = prim(key)?.contentOrNull?.trim().orEmpty()
        private fun JsonObject.dbl(key: String): Double? = prim(key)?.doubleOrNull?.takeIf { !it.isNaN() }

        internal fun cacheKey(query: String, includeUsda: Boolean): String {
            val norm = query.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)
            return "$norm|${if (includeUsda) 1 else 0}"
        }

        internal fun serializeCache(entries: Map<String, Pair<Long, List<Food>>>): String = buildJsonObject {
            put("v", 1)
            put("entries", buildJsonArray {
                for ((key, pair) in entries) {
                    val (atMs, foods) = pair
                    add(buildJsonObject {
                        put("k", key)
                        put("at", atMs)
                        put("foods", buildJsonArray {
                            for (f in foods) {
                                add(buildJsonObject {
                                    put("n", f.name)
                                    put("c", f.carbsPer100g)
                                    if (f.portionName.isNotEmpty()) put("pn", f.portionName)
                                    if (f.portionGrams > 0.0) put("pg", f.portionGrams)
                                    put("s", f.source.name)
                                    if (f.barcode.isNotEmpty()) put("bc", f.barcode)
                                    f.fatPer100g?.let { put("f", it) }
                                    f.proteinPer100g?.let { put("p", it) }
                                    f.kcalPer100g?.let { put("kc", it) }
                                    f.sugarPer100g?.let { put("su", it) }
                                    f.fiberPer100g?.let { put("fi", it) }
                                    f.cookFactor?.let { put("cf", it) }
                                    f.cookRawGrams?.let { put("cr", it) }
                                    f.cookPreparedGrams?.let { put("cp", it) }
                                    f.preparedCarbsPer100g?.let { put("pc", it) }
                                    f.cookFactorSource?.let { put("cs", it.name) }
                                })
                            }
                        })
                    })
                }
            })
        }.toString()

        internal fun deserializeCache(raw: String): Map<String, Pair<Long, List<Food>>> {
            if (raw.isBlank()) return emptyMap()
            val root = jsonParser.parseToJsonElement(raw) as? JsonObject ?: return emptyMap()
            val arr = root.arr("entries") ?: return emptyMap()
            val out = LinkedHashMap<String, Pair<Long, List<Food>>>()
            for (el in arr) {
                val eo = el as? JsonObject ?: continue
                val key = eo.str("k")
                if (key.isEmpty()) continue
                val at = eo.prim("at")?.longOrNull ?: 0L
                val foodsArr = eo.arr("foods") ?: continue
                val foods = ArrayList<Food>(foodsArr.size)
                for (fel in foodsArr) {
                    val fo = fel as? JsonObject ?: continue
                    val name = fo.str("n")
                    val carbs = fo.dbl("c") ?: continue
                    if (name.isEmpty()) continue
                    val src = runCatching { FoodSource.valueOf(fo.str("s")) }.getOrDefault(FoodSource.BARCODE)
                    val cookSrc = fo.str("cs").takeIf { it.isNotEmpty() }?.let { sName ->
                        CookFactorSource.entries.firstOrNull { it.name == sName }
                    }
                    foods.add(
                        Food(
                            id = "",
                            name = name,
                            carbsPer100g = carbs,
                            portionName = fo.str("pn"),
                            portionGrams = fo.dbl("pg") ?: 0.0,
                            source = src,
                            barcode = fo.str("bc"),
                            fatPer100g = fo.dbl("f"),
                            proteinPer100g = fo.dbl("p"),
                            kcalPer100g = fo.dbl("kc"),
                            sugarPer100g = fo.dbl("su"),
                            fiberPer100g = fo.dbl("fi"),
                            cookFactor = fo.dbl("cf")?.takeIf { it in 0.2..8.0 },
                            cookRawGrams = fo.dbl("cr")?.takeIf { it > 0.0 },
                            cookPreparedGrams = fo.dbl("cp")?.takeIf { it > 0.0 },
                            preparedCarbsPer100g = fo.dbl("pc")?.takeIf { it in 0.0..100.0 },
                            cookFactorSource = cookSrc
                        )
                    )
                }
                if (foods.isNotEmpty()) out[key] = at to foods
            }
            return out
        }

        /** Vergleicht Strichcodes unabhaengig von einer fuehrenden Null (UPC-A 12 <-> EAN-13 13). */
        internal fun sameBarcode(a: String, b: String): Boolean = FoodDedupe.sameBarcode(a, b)

        internal fun sanitizeLucene(query: String): String =
            LUCENE_SPECIAL.replace(query, " ").replace(WHITESPACE, " ").trim()

        internal fun parseServing(servingQty: Double?, servingSize: String): Pair<String, Double> {
            val validQty = servingQty?.takeIf { !it.isNaN() && it > 0.0 && it <= 2000.0 }
            val trimmed = servingSize.trim()
            val textWeight = if (trimmed.isEmpty()) null else {
                val withUnit = Regex("""(\d+(?:[.,]\d+)?)\s*(g|ml)\b""", RegexOption.IGNORE_CASE).find(trimmed)
                val raw = withUnit?.groupValues?.get(1) ?: SERVING_WEIGHT.takeIf { trimmed.all { c -> c.isDigit() || c == '.' || c == ',' } }?.find(trimmed)?.groupValues?.get(1)
                raw?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0.0 && it <= 2000.0 }
            }
            val grams = validQty ?: textWeight ?: 0.0
            if (grams <= 0.0) return "" to 0.0
            val label = SERVING_UNIT_WEIGHT.replace(trimmed, "")
                .trim().trim('(', ')', '-', ',', ';')
                .trim()
            val name = if (label.isEmpty() || label.all { it.isDigit() || it == '.' || it == ',' }) "Portion" else label.take(24)
            return name to grams
        }

        internal fun parseSearchCodes(body: String?): List<String> {
            if (body.isNullOrBlank()) return emptyList()
            val root = jsonParser.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val hits = root.arr("hits") ?: return emptyList()
            return hits.mapNotNull { el ->
                (el as? JsonObject)?.str("code")?.filter { it.isDigit() }?.takeIf { it.length in 8..14 }
            }
        }

        internal fun parseBarcodeResponse(body: String, fallbackCode: String): Food? {
            val root = jsonParser.parseToJsonElement(body) as? JsonObject ?: return null
            if (root.prim("status")?.intOrNull == 0) return null
            return root.obj("product")?.let { parseProduct(it, fallbackCode) }
        }

        internal fun parseProducts(body: String?): List<Food> {
            if (body.isNullOrBlank()) return emptyList()
            val root = jsonParser.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val array = root.arr("products") ?: return emptyList()
            val out = ArrayList<Food>()
            for (el in array) {
                (el as? JsonObject)?.let { parseProduct(it, "") }?.let { out.add(it) }
            }
            return out
        }

        /** Liest Treffer aus USDA FoodData Central; zieht Ballaststoffe (1079) fuer verfuegbare KH (1005) ab. */
        internal fun parseUsdaResponse(body: String?): List<Food> {
            if (body.isNullOrBlank()) return emptyList()
            val root = jsonParser.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val array = root.arr("foods") ?: return emptyList()
            val out = ArrayList<Food>()
            for (el in array) {
                val obj = el as? JsonObject ?: continue
                val desc = obj.str("description")
                if (desc.isEmpty()) continue
                val nutrients = obj.arr("foodNutrients") ?: continue
                var carbsTotal: Double? = null
                var fiber: Double? = null
                var sugar: Double? = null
                var fat: Double? = null
                var protein: Double? = null
                var kcal: Double? = null
                for (nel in nutrients) {
                    val nu = nel as? JsonObject ?: continue
                    val id = nu.prim("nutrientId")?.intOrNull ?: continue
                    val v = nu.dbl("value") ?: continue
                    val unit = nu.str("unitName")
                    when (id) {
                        1005 -> carbsTotal = v
                        1079 -> fiber = v
                        2000 -> sugar = v
                        1063 -> sugar = sugar ?: v
                        1004 -> fat = v
                        1003 -> protein = v
                        1008, 2047 -> if (unit.isEmpty() || unit.equals("kcal", ignoreCase = true)) kcal = kcal ?: v
                    }
                }
                val rawCarbs = carbsTotal ?: continue
                if (rawCarbs < 0.0 || rawCarbs > 100.0) continue
                val availCarbs = (rawCarbs - (fiber ?: 0.0)).coerceIn(0.0, 100.0)
                val unit = obj.str("servingSizeUnit").lowercase(Locale.ROOT)
                val srvSize = obj.dbl("servingSize")?.takeIf { it > 0.0 && it <= 2000.0 && (unit == "g" || unit == "ml" || unit.isEmpty()) }
                val measure = obj.arr("foodMeasures")?.firstNotNullOfOrNull { m ->
                    val mo = m as? JsonObject ?: return@firstNotNullOfOrNull null
                    val gw = mo.dbl("gramWeight")?.takeIf { it > 0.0 && it <= 2000.0 } ?: return@firstNotNullOfOrNull null
                    mo.str("disseminationText").takeIf { it.isNotBlank() && it != "Quantity not specified" }?.take(24) to gw
                }
                val portionGrams = srvSize ?: measure?.second ?: 0.0
                val portionName = when {
                    srvSize != null -> "Portion"
                    measure?.first != null -> measure.first!!
                    portionGrams > 0.0 -> "Portion"
                    else -> ""
                }
                out.add(
                    Food(
                        id = "",
                        name = desc.take(80),
                        carbsPer100g = availCarbs,
                        portionName = portionName,
                        portionGrams = portionGrams,
                        source = FoodSource.USDA,
                        fatPer100g = fat?.takeIf { it >= 0.0 },
                        proteinPer100g = protein?.takeIf { it >= 0.0 },
                        kcalPer100g = kcal?.takeIf { it >= 0.0 },
                        sugarPer100g = sugar?.takeIf { it >= 0.0 },
                        fiberPer100g = fiber?.takeIf { it >= 0.0 }
                    )
                )
            }
            return out
        }

        internal fun parseProduct(p: JsonObject, fallbackCode: String = ""): Food? {
            val n = p.obj("nutriments") ?: return null
            val rawCarbs = n.dbl("carbohydrates_100g")?.takeIf { it in 0.0..100.0 }
            val prepCarbs = n.dbl("carbohydrates_prepared_100g")?.takeIf { it in 0.0..100.0 }
            val carbs = rawCarbs ?: prepCarbs ?: return null
            val name = p.str("product_name_de").ifEmpty { p.str("product_name") }
            if (name.isEmpty()) return null
            val brand = p.str("brands").substringBefore(',').removePrefix("xx:").trim()
            val (portionName, portionGrams) = parseServing(p.dbl("serving_quantity"), p.str("serving_size"))
            fun opt(key: String, preparedKey: String): Double? =
                (n.dbl(key) ?: n.dbl(preparedKey))?.takeIf { it >= 0.0 }
            val hasExplicitPrepared = rawCarbs != null && prepCarbs != null && prepCarbs >= 0.1 && abs(rawCarbs - prepCarbs) >= 1.0
            val derivedFactor = if (rawCarbs != null && prepCarbs != null && hasExplicitPrepared) {
                (rawCarbs / prepCarbs).takeIf { it in 0.2..8.0 }
            } else null
            return Food(
                id = "",
                name = (if (brand.isEmpty() || name.contains(brand, ignoreCase = true)) name else "$name ($brand)").take(80),
                carbsPer100g = carbs,
                portionName = portionName,
                portionGrams = portionGrams,
                source = FoodSource.BARCODE,
                barcode = p.str("code").filter { it.isDigit() }.ifEmpty { fallbackCode },
                fatPer100g = opt("fat_100g", "fat_prepared_100g"),
                proteinPer100g = opt("proteins_100g", "proteins_prepared_100g"),
                kcalPer100g = opt("energy-kcal_100g", "energy-kcal_prepared_100g"),
                sugarPer100g = opt("sugars_100g", "sugars_prepared_100g"),
                fiberPer100g = opt("fiber_100g", "fiber_prepared_100g"),
                cookFactor = derivedFactor,
                preparedCarbsPer100g = if (hasExplicitPrepared) prepCarbs else null,
                cookFactorSource = if (hasExplicitPrepared) CookFactorSource.PACKAGING else null
            )
        }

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
