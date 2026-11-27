package de.glucobridge.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Fotos der Mahlzeiten: eine Datei je Mahlzeit im privaten Speicher der App (files/journal/photos).
 * Aufgenommen wird mit der Kamera-App des Geraets (die App selbst braucht keine Kamera-Berechtigung).
 */
class MealPhotos(private val appContext: Context) {
    private val dir get() = File(File(appContext.filesDir, "journal"), "photos")

    private fun safe(mealId: String): String = mealId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80)
    fun file(mealId: String): File = File(dir, safe(mealId) + ".jpg")
    fun exists(mealId: String): Boolean = file(mealId).let { it.exists() && it.length() > 0L }
    fun delete(mealId: String) { runCatching { file(mealId).delete() } }

    /** Ziel fuer die Kamera-App (FileProvider). */
    fun captureUri(mealId: String): Uri {
        dir.mkdirs()
        return FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file(mealId))
    }

    /** Verkleinert laden: die laengere Seite hoechstens etwa [maxSide] Pixel. null = kein (lesbares) Foto. */
    suspend fun load(mealId: String, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        val f = file(mealId)
        if (!f.exists()) return@withContext null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    /** Foto als JPEG fuer die Erkennung (verkleinert). */
    suspend fun jpeg(mealId: String, maxSide: Int = 1024): ByteArray? = withContext(Dispatchers.IO) {
        val bitmap = load(mealId, maxSide) ?: return@withContext null
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            out.toByteArray()
        }
    }
}
