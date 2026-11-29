package de.glucobridge.app

import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.ui.journal.FOOD_FRESHNESS_MAX_AGE_MS
import de.glucobridge.app.ui.journal.isFoodStaleForOnlineCheck
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodDedupe
import de.glucobridge.domain.FoodSource
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FoodLookupTest {
    @Test fun barcode_comparison_ignores_leading_zeros_and_punctuation() {
        assertTrue(FoodLookup.sameBarcode("001234567890", "0001234567890"))
        assertTrue(FoodLookup.sameBarcode(" 400-123 456 ", "400123456"))
        assertFalse(FoodLookup.sameBarcode("", "400123"))
        assertFalse(FoodLookup.sameBarcode("400123", "400124"))
    }

    @Test fun sanitize_lucene_strips_operators_and_collapses_spaces() {
        assertEquals("Müsli Bio Schoko 50%", FoodLookup.sanitizeLucene("Müsli (Bio) + Schoko: 50%!"))
    }

    @Test fun parse_serving_handles_unitless_numbers_and_rejects_invalid_weights() {
        val cube = FoodLookup.parseServing(null, "1 Cube (6.52 g)")
        assertEquals("1 Cube", cube.first)
        assertEquals(6.52, cube.second, 1e-9)

        val unitless = FoodLookup.parseServing(null, "33")
        assertEquals("Portion", unitless.first)
        assertEquals(33.0, unitless.second, 1e-9)

        val ml = FoodLookup.parseServing(250.0, "250 ml")
        assertEquals("Portion", ml.first)
        assertEquals(250.0, ml.second, 1e-9)

        assertEquals("" to 0.0, FoodLookup.parseServing(null, ""))
        assertEquals("" to 0.0, FoodLookup.parseServing(5000.0, ""))
        assertEquals("" to 0.0, FoodLookup.parseServing(null, "5000 g"))
    }

    @Test fun parses_search_codes_barcode_response_and_prepared_products() {
        val codes = FoodLookup.parseSearchCodes("""{"hits":[{"code":"4001234567890"},{"code":"abc"},{"code":"123"}]}""")
        assertEquals(listOf("4001234567890"), codes)

        assertNull(FoodLookup.parseBarcodeResponse("""{"status":0}""", "4001234567890"))

        val single = FoodLookup.parseBarcodeResponse(
            """{"status":1,"product":{"product_name_de":"Schoko Müsli","brands":"xx:Alnatura, Bio","serving_quantity":null,"serving_size":"40 g","nutriments":{"carbohydrates_100g":58.5,"sugars_100g":14.2,"fiber_100g":7.8,"fat_100g":12.0,"proteins_100g":9.5,"energy-kcal_100g":390}}}""",
            "4001234567890"
        )!!
        assertEquals("Schoko Müsli (Alnatura)", single.name)
        assertEquals(58.5, single.carbsPer100g, 1e-9)
        assertEquals(14.2, single.sugarPer100g!!, 1e-9)
        assertEquals(7.8, single.fiberPer100g!!, 1e-9)
        assertEquals(12.0, single.fatPer100g!!, 1e-9)
        assertEquals(9.5, single.proteinPer100g!!, 1e-9)
        assertEquals(390.0, single.kcalPer100g!!, 1e-9)
        assertEquals("Portion", single.portionName)
        assertEquals(40.0, single.portionGrams, 1e-9)
        assertEquals(FoodSource.BARCODE, single.source)
        assertEquals("4001234567890", single.barcode)

        val prepared = FoodLookup.parseProducts(
            """{"products":[{"code":"4009999999999","product_name":"Tomatensuppe","brands":"xx:Knorr","nutriments":{"carbohydrates_prepared_100g":6.4,"fat_prepared_100g":1.2}}]}"""
        ).single()
        assertEquals("Tomatensuppe (Knorr)", prepared.name)
        assertEquals(6.4, prepared.carbsPer100g, 1e-9)
        assertEquals(1.2, prepared.fatPer100g!!, 1e-9)
    }

    @Test fun parses_usda_response_with_net_carbs_measures_and_cross_source_dedup() {
        val usdaJson = """
            {
              "foods": [
                {
                  "description": "Apples, raw",
                  "foodNutrients": [
                    {"nutrientId": 1005, "unitName": "G", "value": 13.81},
                    {"nutrientId": 1079, "unitName": "G", "value": 2.4},
                    {"nutrientId": 2000, "unitName": "G", "value": 10.39},
                    {"nutrientId": 1004, "unitName": "G", "value": 0.17},
                    {"nutrientId": 1003, "unitName": "G", "value": 0.26},
                    {"nutrientId": 1008, "unitName": "KCAL", "value": 52.0},
                    {"nutrientId": 1062, "unitName": "kJ", "value": 218.0}
                  ],
                  "foodMeasures": [
                    {"disseminationText": "1 medium", "gramWeight": 182.0}
                  ]
                },
                {
                  "description": "Missing carbs",
                  "foodNutrients": [
                    {"nutrientId": 1008, "unitName": "KCAL", "value": 100.0}
                  ]
                }
              ]
            }
        """.trimIndent()
        val usda = FoodLookup.parseUsdaResponse(usdaJson)
        assertEquals(1, usda.size)
        val apple = usda.single()
        assertEquals("Apples, raw", apple.name)
        assertEquals(11.41, apple.carbsPer100g, 1e-9)
        assertEquals(10.39, apple.sugarPer100g!!, 1e-9)
        assertEquals(2.4, apple.fiberPer100g!!, 1e-9)
        assertEquals(0.17, apple.fatPer100g!!, 1e-9)
        assertEquals(0.26, apple.proteinPer100g!!, 1e-9)
        assertEquals(52.0, apple.kcalPer100g!!, 1e-9)
        assertEquals("1 medium", apple.portionName)
        assertEquals(182.0, apple.portionGrams, 1e-9)
        assertEquals(FoodSource.USDA, apple.source)

        val off = FoodLookup.parseProducts(
            """{"products":[{"code":"4001111111111","product_name_de":"Apples, raw","nutriments":{"carbohydrates_100g":11.5}}]}"""
        )
        val combined = FoodDedupe.dedupeOnline(off + usda)
        assertEquals(1, combined.size)
        assertEquals(FoodSource.BARCODE, combined.single().source)
        assertEquals(182.0, combined.single().portionGrams, 1e-9)
        assertEquals(52.0, combined.single().kcalPer100g!!, 1e-9)
    }

    @Test fun cacheKey_normalizes_whitespace_case_and_usda_flag() {
        assertEquals(
            FoodLookup.cacheKey("  Haferflocken   Bio ", includeUsda = true),
            FoodLookup.cacheKey("haferflocken bio", includeUsda = true)
        )
        assertTrue(
            FoodLookup.cacheKey("Hafer", includeUsda = true) !=
                FoodLookup.cacheKey("Hafer", includeUsda = false)
        )
    }

    @Test fun persistent_search_cache_has_unlimited_validity_and_roundtrips() {
        val tempFile = File.createTempFile("food_cache_test", ".json").apply { deleteOnExit() }
        val oneYearAgo = System.currentTimeMillis() - 365L * 24 * 60 * 60_000L
        val sample = Food(
            id = "",
            name = "Haferdrink Ungesüßt (Oatly)",
            carbsPer100g = 0.0,
            portionName = "Glas",
            portionGrams = 200.0,
            source = FoodSource.BARCODE,
            barcode = "7394376616501",
            fatPer100g = 1.5,
            proteinPer100g = 0.3,
            kcalPer100g = 29.0,
            sugarPer100g = 0.0,
            fiberPer100g = 0.8
        )
        val key = FoodLookup.cacheKey("Oatly Haferdrink", includeUsda = true)
        tempFile.writeText(FoodLookup.serializeCache(mapOf(key to (oneYearAgo to listOf(sample)))), Charsets.UTF_8)

        val reader = FoodLookup(appVersion = "test", cacheFile = tempFile)
        assertNull(reader.cachedSearch("Oatly Haferdrink", includeUsda = true))
        reader.warmCache()

        val loaded = reader.cachedSearch("  oatly   haferdrink ", includeUsda = true)!!
        assertEquals(1, loaded.size)
        assertEquals(sample, loaded.single())
    }

    @Test fun isFoodStaleForOnlineCheck_respects_three_month_boundary_and_sources() {
        val now = 2_000_000_000_000L
        val underLimit = now - (FOOD_FRESHNESS_MAX_AGE_MS - 1_000L)
        val atLimit = now - FOOD_FRESHNESS_MAX_AGE_MS

        assertFalse(isFoodStaleForOnlineCheck(Food("", "Temp", 10.0, source = FoodSource.BARCODE), now))
        assertFalse(isFoodStaleForOnlineCheck(Food("o1", "Eigen", 10.0, source = FoodSource.OWN, verifiedAt = 0L), now))
        assertFalse(isFoodStaleForOnlineCheck(Food("b1", "Apfel", 11.4, source = FoodSource.BLS, lastUsed = 1L), now))

        val freshBarcode = Food("f1", "Riegel", 50.0, source = FoodSource.BARCODE, barcode = "4001", verifiedAt = underLimit)
        assertFalse(isFoodStaleForOnlineCheck(freshBarcode, now))

        val staleBarcode = freshBarcode.copy(verifiedAt = atLimit)
        assertTrue(isFoodStaleForOnlineCheck(staleBarcode, now))

        val legacyUsdaOldUse = Food("u1", "Oats", 60.0, source = FoodSource.USDA, lastUsed = atLimit, verifiedAt = 0L)
        assertTrue(isFoodStaleForOnlineCheck(legacyUsdaOldUse, now))

        val legacyUsdaRecentUse = legacyUsdaOldUse.copy(lastUsed = underLimit)
        assertFalse(isFoodStaleForOnlineCheck(legacyUsdaRecentUse, now))
    }

    @Test fun partial_source_failure_returns_results_without_poisoning_cache_and_full_success_persists() = runBlocking {
        var failOff = true
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url
                val (code, body) = when {
                    url.host.contains("openfoodfacts.org") && failOff -> 500 to "{}"
                    url.host == "search.openfoodfacts.org" -> 200 to """{"hits":[{"code":"4001234567890"}]}"""
                    url.host == "world.openfoodfacts.org" -> 200 to """{"products":[{"code":"4001234567890","product_name_de":"Haferflocken","nutriments":{"carbohydrates_100g":58.0}}]}"""
                    url.host == "api.nal.usda.gov" -> 200 to """{"foods":[{"description":"Oats, raw","foodNutrients":[{"nutrientId":1005,"value":66.0},{"nutrientId":1079,"value":10.0}]}]}"""
                    else -> 404 to "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val cacheFile = File.createTempFile("food_lookup_partial", ".json").apply {
            delete()
            deleteOnExit()
        }
        val lookup = FoodLookup(appVersion = "test", client = client, cacheFile = cacheFile)

        // Teilfehler (OFF 500, USDA 200): Treffer werden geliefert, aber nicht dauerhaft gecached
        val partial = lookup.search("Oats", includeUsda = true, forceRefresh = false)
        assertEquals(1, partial.size)
        assertEquals(FoodSource.USDA, partial.single().source)
        assertNull(lookup.cachedSearch("Oats", includeUsda = true))
        assertFalse(cacheFile.exists())

        // Vollstaendiger Erfolg (OFF + USDA 200): Ergebnis landet im Speicher- und Datei-Cache
        failOff = false
        val full = lookup.search("Oats", includeUsda = true, forceRefresh = false)
        assertEquals(2, full.size)
        assertEquals(2, lookup.cachedSearch("Oats", includeUsda = true)!!.size)
        assertTrue(cacheFile.exists() && cacheFile.length() > 0L)
    }

    @Test fun parseProduct_extracts_explicit_prepared_carbs_and_roundtrips_cache() {
        val productJson = """{"status":1,"product":{"code":"8076800195057","product_name_de":"Spaghetti No. 5","brands":"Barilla","nutriments":{"carbohydrates_100g":71.2,"carbohydrates_prepared_100g":30.9}}}"""
        val food = FoodLookup.parseBarcodeResponse(productJson, "8076800195057")!!
        assertEquals(71.2, food.carbsPer100g, 0.01)
        assertEquals(30.9, food.preparedCarbsPer100g!!, 0.01)
        assertEquals(CookFactorSource.PACKAGING, food.cookFactorSource)
        assertEquals(71.2 / 30.9, food.cookFactor!!, 0.02)
        assertEquals(30.9, food.cookedCarbsPer100g()!!, 0.01)

        val serialized = FoodLookup.serializeCache(mapOf("spaghetti|1" to (12345L to listOf(food))))
        val roundTripped = FoodLookup.deserializeCache(serialized)["spaghetti|1"]!!.second.single()
        assertEquals(food.cookFactor!!, roundTripped.cookFactor!!, 0.001)
        assertEquals(30.9, roundTripped.preparedCarbsPer100g!!, 0.01)
        assertEquals(CookFactorSource.PACKAGING, roundTripped.cookFactorSource)
    }
}
