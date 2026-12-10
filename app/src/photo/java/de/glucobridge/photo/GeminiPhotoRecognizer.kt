package de.glucobridge.photo

import android.graphics.BitmapFactory
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import de.glucobridge.domain.CookingEstimator
import de.glucobridge.domain.NutritionLabelParser
import de.glucobridge.domain.NutritionScanResult
import de.glucobridge.domain.PhotoAnswer
import de.glucobridge.domain.PhotoRecognizer
import de.glucobridge.domain.PhotoResult
import de.glucobridge.domain.PhotoStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foto-Erkennung mit Gemini Nano auf dem Geraet (ML Kit GenAI Prompt API, Stand: Beta). Das Bild verlaesst
 * das Geraet nicht. ABSCHALTBAR: mit glucobridge.photo=false in gradle.properties werden diese Datei und
 * die Abhaengigkeit nicht gebaut - die App laedt die Klasse nur per Namen und kommt ohne sie aus.
 * Nicht jedes Geraet kann das; dann meldet [status] UNAVAILABLE.
 */
class GeminiPhotoRecognizer : PhotoRecognizer {
    private val model by lazy { Generation.getClient() }
    private val warmedUp = AtomicBoolean(false)

    override suspend fun status(): PhotoStatus = when (model.checkStatus()) {
        FeatureStatus.AVAILABLE -> PhotoStatus.READY
        FeatureStatus.DOWNLOADABLE -> PhotoStatus.DOWNLOADABLE
        FeatureStatus.DOWNLOADING -> PhotoStatus.DOWNLOADING
        else -> PhotoStatus.UNAVAILABLE
    }

    override suspend fun warmup() {
        if (warmedUp.compareAndSet(false, true)) {
            runCatching {
                if (model.checkStatus() == FeatureStatus.AVAILABLE) model.warmup()
            }.onFailure { warmedUp.set(false) }
        }
    }

    override suspend fun prepare(onProgress: (Long) -> Unit) {
        model.download().collect { status ->
            when (status) {
                is DownloadStatus.DownloadProgress -> onProgress(status.totalBytesDownloaded)
                is DownloadStatus.DownloadFailed -> throw IOException(status.e.message ?: "Download fehlgeschlagen")
                else -> {}
            }
        }
    }

    override suspend fun recognize(jpeg: ByteArray): PhotoResult {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw IOException("Bild nicht lesbar")
        return try {
            suspend fun runOnce(temp: Float, timeoutMs: Long): PhotoResult {
                val response = withTimeout(timeoutMs) {
                    model.generateContent(
                        generateContentRequest(ImagePart(bitmap), TextPart(PhotoAnswer.PROMPT)) {
                            temperature = temp
                            topK = 10
                            maxOutputTokens = 256
                        }
                    )
                }
                return PhotoAnswer.result(response.candidates.firstOrNull()?.text.orEmpty())
            }

            val first = try {
                runOnce(0.2f, 40_000L)
            } catch (e: CancellationException) {
                throw e
            } catch (firstErr: Throwable) {
                runCatching { model.warmup() }
                delay(300L)
                return runOnce(0.1f, 35_000L)
            }
            if (first.foods.isNotEmpty()) return first
            runCatching { model.warmup() }
            delay(300L)
            runCatching { runOnce(0.1f, 35_000L) }.getOrDefault(first)
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun estimateCookFactor(foodName: String, rawCarbsPer100g: Double): Double? {
        if (foodName.isBlank()) return null
        if (model.checkStatus() != FeatureStatus.AVAILABLE) return null
        val prompt = "Estimate the typical cooking yield factor (cooked weight divided by dry/raw weight) for " +
            "\"$foodName\" (${rawCarbsPer100g.toInt()} g carbs per 100 g raw) when boiled/cooked as commonly eaten. " +
            "Reply with ONLY one decimal number (example: 2.3), or '-' if unknown or not cooked."
        return runCatching {
            val response = withTimeout(10_000L) {
                model.generateContent(
                    generateContentRequest(TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 5
                        maxOutputTokens = 16
                    }
                )
            }
            CookingEstimator.parseAiFactor(response.candidates.firstOrNull()?.text.orEmpty())
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            null
        }
    }

    override suspend fun recognizeNutritionLabel(jpeg: ByteArray, ocrText: String): NutritionScanResult? {
        if (model.checkStatus() != FeatureStatus.AVAILABLE) return null
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val ocrFallback = NutritionLabelParser.parseFreeText(ocrText)
        val prompt = buildString {
            append(NutritionLabelParser.LABEL_PROMPT)
            if (ocrText.isNotBlank()) {
                append("\n\nOCR text from label:\n")
                append(ocrText.take(1500))
            }
        }
        return try {
            val response = withTimeout(30_000L) {
                model.generateContent(
                    generateContentRequest(ImagePart(bitmap), TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 5
                        maxOutputTokens = 200
                    }
                )
            }
            val rawAi = response.candidates.firstOrNull()?.text.orEmpty()
            val parsed = NutritionLabelParser.parseStructured(rawAi, rawFallback = ocrText, usedAi = true)
            NutritionLabelParser.merge(parsed, ocrFallback).copy(usedAi = true, rawText = ocrText)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun recognizeProductName(jpeg: ByteArray, ocrText: String): String? {
        if (model.checkStatus() != FeatureStatus.AVAILABLE) return null
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val prompt = buildString {
            append(NutritionLabelParser.PRODUCT_PROMPT)
            if (ocrText.isNotBlank()) {
                append("\n\nVisible package text (OCR):\n")
                append(ocrText.take(800))
            }
        }
        return try {
            val response = withTimeout(25_000L) {
                model.generateContent(
                    generateContentRequest(ImagePart(bitmap), TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 5
                        maxOutputTokens = 64
                    }
                )
            }
            val rawAi = response.candidates.firstOrNull()?.text.orEmpty()
            NutritionLabelParser.parseProductQuery(rawAi, ocrFallback = ocrText).ifBlank { null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun parseNutritionText(rawText: String): NutritionScanResult? {
        if (rawText.isBlank()) return null
        if (model.checkStatus() != FeatureStatus.AVAILABLE) return null
        val fallback = NutritionLabelParser.parseFreeText(rawText)
        val prompt = NutritionLabelParser.TEXT_PROMPT + "\n\nText:\n" + rawText.take(2500)
        return try {
            val response = withTimeout(18_000L) {
                model.generateContent(
                    generateContentRequest(TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 5
                        maxOutputTokens = 180
                    }
                )
            }
            val rawAi = response.candidates.firstOrNull()?.text.orEmpty()
            val parsed = NutritionLabelParser.parseStructured(rawAi, rawFallback = rawText, usedAi = true)
            NutritionLabelParser.merge(parsed, fallback).copy(usedAi = true, rawText = rawText)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun parseSpokenMeal(spokenText: String): PhotoResult? {
        if (spokenText.isBlank()) return null
        if (model.checkStatus() != FeatureStatus.AVAILABLE) return null
        val prompt =
            "A German person spoke what they ate: \"${spokenText.take(300)}\". " +
                "List each food item with estimated grams (g) and carbs per 100g. " +
                "Reply ONLY using lines in this exact format:\n" +
                "Gericht: <short dish name or ->\n" +
                "<German food name>; <grams>g; <gegart or roh>; <carbs per 100g>"
        return try {
            val response = withTimeout(8_000L) {
                model.generateContent(
                    generateContentRequest(TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 5
                        maxOutputTokens = 160
                    }
                )
            }
            val raw = response.candidates.firstOrNull()?.text.orEmpty()
            PhotoAnswer.result(raw).takeIf { it.foods.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }
}
