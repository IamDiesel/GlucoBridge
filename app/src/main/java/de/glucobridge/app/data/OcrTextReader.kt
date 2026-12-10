package de.glucobridge.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Lokaler On-Device OCR-Texterkenner (ML Kit Text Recognition) fuer Naehrwert-Etiketten und Produktfotos.
 * Laeuft komplett ohne Internet und ergaenzt Gemini Nano (oder springt ein, falls Gemini Nano nicht verfuegbar ist).
 */
class OcrTextReader {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun readText(jpeg: ByteArray): String = withContext(Dispatchers.Default) {
        if (jpeg.isEmpty()) return@withContext ""
        val bitmap = decodeForOcr(jpeg, 1600) ?: return@withContext ""
        try {
            val result = withTimeout(10_000L) { processBitmap(bitmap) }
            sortLines(result)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ""
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun processBitmap(bitmap: Bitmap): Text = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { txt -> if (cont.isActive) cont.resume(txt) }
            .addOnFailureListener { e -> if (cont.isActive) cont.resumeWithException(e) }
    }

    private fun sortLines(text: Text): String {
        data class PositionedLine(val top: Int, val left: Int, val value: String)
        val lines = ArrayList<PositionedLine>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val t = line.text.trim()
                if (t.isEmpty()) continue
                val box = line.boundingBox
                lines.add(PositionedLine(box?.top ?: 0, box?.left ?: 0, t))
            }
        }
        if (lines.isEmpty()) return text.text.trim()
        // Zeilen mit aehnlicher Y-Position zusammenfassen (wichtig fuer mehrspaltige Naehrwerttabellen)
        lines.sortWith(compareBy<PositionedLine> { it.top }.thenBy { it.left })
        val merged = ArrayList<String>()
        var currentRow = mutableListOf<PositionedLine>()
        var anchorTop = lines.first().top
        for (l in lines) {
            if (kotlin.math.abs(l.top - anchorTop) <= 18) {
                currentRow.add(l)
            } else {
                currentRow.sortBy { it.left }
                merged.add(currentRow.joinToString(" | ") { it.value })
                currentRow = mutableListOf(l)
                anchorTop = l.top
            }
        }
        if (currentRow.isNotEmpty()) {
            currentRow.sortBy { it.left }
            merged.add(currentRow.joinToString(" | ") { it.value })
        }
        return merged.joinToString("\n")
    }

    private fun decodeForOcr(jpeg: ByteArray, maxSide: Int): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@runCatching null
        val longest = maxOf(bmp.width, bmp.height)
        if (longest > maxSide) {
            val ratio = maxSide.toFloat() / longest.toFloat()
            val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt().coerceAtLeast(1), (bmp.height * ratio).toInt().coerceAtLeast(1), true)
            if (scaled !== bmp) bmp.recycle()
            scaled
        } else bmp
    }.getOrNull()
}
