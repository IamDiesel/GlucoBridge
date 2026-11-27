package de.glucobridge.photo

import android.graphics.BitmapFactory
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import de.glucobridge.domain.PhotoAnswer
import de.glucobridge.domain.PhotoRecognizer
import de.glucobridge.domain.PhotoResult
import de.glucobridge.domain.PhotoStatus
import de.glucobridge.domain.RecognizedFood
import java.io.IOException

/**
 * Foto-Erkennung mit Gemini Nano auf dem Geraet (ML Kit GenAI Prompt API, Stand: Beta). Das Bild verlaesst
 * das Geraet nicht. ABSCHALTBAR: mit glucobridge.photo=false in gradle.properties werden diese Datei und
 * die Abhaengigkeit nicht gebaut - die App laedt die Klasse nur per Namen und kommt ohne sie aus.
 * Nicht jedes Geraet kann das; dann meldet [status] UNAVAILABLE.
 */
class GeminiPhotoRecognizer : PhotoRecognizer {
    private val model by lazy { Generation.getClient() }

    override suspend fun status(): PhotoStatus = when (model.checkStatus()) {
        FeatureStatus.AVAILABLE -> PhotoStatus.READY
        FeatureStatus.DOWNLOADABLE -> PhotoStatus.DOWNLOADABLE
        FeatureStatus.DOWNLOADING -> PhotoStatus.DOWNLOADING
        else -> PhotoStatus.UNAVAILABLE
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
        val response = model.generateContent(
            generateContentRequest(ImagePart(bitmap), TextPart(PhotoAnswer.PROMPT)) {
                temperature = 0.2f
                topK = 10
            }
        )
        val text = response.candidates.firstOrNull()?.text.orEmpty()
        return PhotoAnswer.result(text)
    }
}
