package de.glucobridge.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Fotos der Mahlzeiten: bis zu [MAX_PHOTOS] Dateien je Mahlzeit im privaten Speicher der App (files/journal/photos).
 * Hauptfoto bleibt `<id>.jpg` (abwaertskompatibel), weitere Fotos `<id>_2.jpg` ... `<id>_6.jpg`.
 */
class MealPhotos(private val appContext: Context) {
    private val dir get() = File(File(appContext.filesDir, "journal"), "photos")
    private val thumbCache = object : LruCache<String, Bitmap>(96) {}

    private fun safe(mealId: String): String = mealId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80)
    fun foodPhotoId(foodId: String): String = "food_${safe(foodId)}"
    fun templatePhotoId(templateId: String): String = "tpl_${safe(templateId)}"

    private fun invalidateThumb(fileName: String) {
        thumbCache.remove(fileName)
    }

    private fun invalidateEntityThumbs(entityId: String) {
        for (slot in 1..MAX_PHOTOS) thumbCache.remove(fileForSlot(entityId, slot).name)
    }
    private fun fileForSlot(mealId: String, slot: Int): File =
        File(dir, if (slot <= 1) "${safe(mealId)}.jpg" else "${safe(mealId)}_$slot.jpg")

    fun file(mealId: String): File = fileForSlot(mealId, 1)

    fun safeFile(fileName: String): File? {
        if (fileName.isBlank() || '/' in fileName || '\\' in fileName || ".." in fileName || !fileName.endsWith(".jpg")) return null
        val base = fileName.removeSuffix(".jpg")
        if (base.isBlank() || base.none { it.isLetterOrDigit() }) return null
        return File(dir, fileName)
    }

    /** Alle vorhandenen Fotodateien dieser Mahlzeit in Aufnahmereihenfolge. */
    fun files(mealId: String): List<File> =
        (1..MAX_PHOTOS).map { fileForSlot(mealId, it) }.filter { it.exists() && it.length() > 0L }

    fun count(mealId: String): Int = files(mealId).size
    fun hasFreeSlot(mealId: String): Boolean = count(mealId) < MAX_PHOTOS
    fun exists(mealId: String): Boolean = files(mealId).isNotEmpty()

    fun deleteFile(fileName: String) {
        invalidateThumb(fileName)
        safeFile(fileName)?.let { runCatching { it.delete() } }
    }

    fun delete(mealId: String) {
        invalidateEntityThumbs(mealId)
        for (f in (1..MAX_PHOTOS).map { fileForSlot(mealId, it) }) {
            runCatching { f.delete() }
        }
    }

    private fun targetSlotFile(mealId: String, append: Boolean): File {
        if (!append) return fileForSlot(mealId, 1)
        val free = (1..MAX_PHOTOS).map { fileForSlot(mealId, it) }.firstOrNull { !it.exists() || it.length() == 0L }
        return free ?: fileForSlot(mealId, MAX_PHOTOS)
    }

    /** Ziel fuer die Kamera-App (FileProvider). [append] = true waehlt den naechsten freien Slot. */
    fun prepareCaptureFile(mealId: String, append: Boolean = false): Pair<Uri, String> {
        dir.mkdirs()
        val f = targetSlotFile(mealId, append)
        invalidateThumb(f.name)
        return FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", f) to f.name
    }

    /** Bereitet eine temporaere Kamera-Datei fuer einen Einmal-Scan (Etikett / Vorderseite) vor. */
    fun prepareTempScanUri(tag: String): Pair<Uri, String> {
        dir.mkdirs()
        val name = "${safe(tag)}_scan.jpg"
        val f = File(dir, name)
        runCatching { f.delete() }
        return FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", f) to name
    }

    /** Liest ein temporaeres Scan-Foto als skaliertes JPEG und loescht die Temporaerdatei anschliessend. */
    suspend fun consumeTempScanJpeg(fileName: String, maxSide: Int = 1600): ByteArray? = withContext(Dispatchers.IO) {
        val f = safeFile(fileName)?.takeIf { it.exists() && it.length() > 0L } ?: return@withContext null
        try {
            decodeScaled(f.path, maxSide)?.let { compressJpeg(it) }
        } finally {
            runCatching { f.delete() }
        }
    }

    /** Liest eine URI (z. B. Screenshot aus Galerie) direkt als skaliertes JPEG, ohne sie dauerhaft zu speichern. */
    suspend fun readUriJpeg(uri: Uri, maxSide: Int = 1600): ByteArray? = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "uri_scan_${System.nanoTime()}.tmp")
        try {
            val input = appContext.contentResolver.openInputStream(uri) ?: return@withContext null
            input.use { src ->
                tmp.outputStream().use { dst ->
                    val buf = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) throw IOException("Foto zu gross")
                        dst.write(buf, 0, n)
                    }
                }
            }
            decodeScaled(tmp.path, maxSide)?.let { compressJpeg(it) }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun captureUri(mealId: String): Uri = prepareCaptureFile(mealId, append = false).first

    /** Schnelles gecachtes Thumbnail fuer Listen-Eintraege. */
    suspend fun loadThumbnail(fileName: String, maxSide: Int = 144): Bitmap? = withContext(Dispatchers.IO) {
        if (fileName.isBlank()) return@withContext null
        thumbCache.get(fileName)?.takeIf { !it.isRecycled }?.let { return@withContext it }
        val f = safeFile(fileName)?.takeIf { it.exists() && it.length() > 0L } ?: return@withContext null
        val bmp = decodeScaled(f.path, maxSide) ?: return@withContext null
        thumbCache.put(fileName, bmp)
        bmp
    }

    /** Verkleinert laden (inkl. EXIF-Drehung): die laengere Seite hoechstens [maxSide] Pixel. null = kein Foto. */
    suspend fun load(mealId: String, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        val f = files(mealId).firstOrNull() ?: return@withContext null
        decodeScaled(f.path, maxSide)
    }

    suspend fun loadFile(fileName: String, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        val f = safeFile(fileName)?.takeIf { it.exists() && it.length() > 0L } ?: return@withContext null
        decodeScaled(f.path, maxSide)
    }

    suspend fun loadAll(mealId: String, maxSide: Int): List<Pair<String, Bitmap>> = withContext(Dispatchers.IO) {
        files(mealId).mapNotNull { f -> decodeScaled(f.path, maxSide)?.let { f.name to it } }
    }

    /** Foto aus einer Galerie-Uri uebernehmen, ausrichten und als JPEG speichern. Gibt Dateiname oder null zurueck. */
    suspend fun importPhoto(mealId: String, uri: Uri, append: Boolean = false): String? = withContext(Dispatchers.IO) {
        val safeId = safe(mealId)
        if (safeId.isEmpty()) return@withContext null
        dir.mkdirs()
        val dest = targetSlotFile(mealId, append)
        val tmp = File(dir, "${safeId}_pick.tmp")
        val outTmp = File(dir, "${dest.name}.tmp")
        try {
            val input = appContext.contentResolver.openInputStream(uri) ?: return@withContext null
            input.use { src ->
                tmp.outputStream().use { dst ->
                    val buf = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) throw IOException("Foto zu gross")
                        dst.write(buf, 0, n)
                    }
                }
            }
            val bmp = decodeScaled(tmp.path, 1600) ?: return@withContext null
            try {
                outTmp.outputStream().use { out ->
                    if (!bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)) throw IOException("JPEG-Kodierung fehlgeschlagen")
                }
            } finally {
                bmp.recycle()
            }
            try {
                Files.move(outTmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Throwable) {
                Files.move(outTmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            if (dest.exists() && dest.length() > 0L) {
                invalidateThumb(dest.name)
                dest.name
            } else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmp.delete() }
            runCatching { outTmp.delete() }
        }
    }

    /** Abwaertskompatibler Wrapper. */
    suspend fun importFromUri(mealId: String, uri: Uri): Boolean = importPhoto(mealId, uri, append = false) != null

    private fun decodeScaled(path: String, maxSide: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@runCatching null
        val oriented = applyExif(path, decoded)
        val longest = maxOf(oriented.width, oriented.height)
        if (maxSide > 0 && longest > maxSide) {
            val ratio = maxSide.toFloat() / longest.toFloat()
            val w = (oriented.width * ratio).toInt().coerceAtLeast(1)
            val h = (oriented.height * ratio).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(oriented, w, h, true)
            if (scaled !== oriented) oriented.recycle()
            scaled
        } else oriented
    }.getOrNull()

    private fun applyExif(path: String, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /** Foto als JPEG fuer die Erkennung (gedreht und verkleinert). */
    suspend fun jpeg(mealId: String, maxSide: Int = 1024): ByteArray? =
        load(mealId, maxSide)?.let { compressJpeg(it) }

    suspend fun jpegFile(fileName: String, maxSide: Int = 1024): ByteArray? =
        loadFile(fileName, maxSide)?.let { compressJpeg(it) }

    /** Alle dauerhaft gespeicherten Foto-Dateien (ohne temporaere Scan-Dateien). */
    fun allPhotoFiles(): List<File> {
        val d = dir
        if (!d.exists()) return emptyList()
        return d.listFiles { f ->
            f.isFile && f.length() > 0L && f.name.endsWith(".jpg") && !f.name.endsWith("_scan.jpg")
        }?.sortedBy { it.name }.orEmpty()
    }

    fun totalPhotoBytes(): Long = allPhotoFiles().sumOf { it.length() }

    /**
     * Uebernimmt ein Foto aus einem Backup-Stream, falls lokal noch nicht vorhanden.
     * Gibt true zurueck, wenn die Datei neu geschrieben wurde.
     */
    fun importPhotoStream(fileName: String, input: java.io.InputStream, maxBytes: Long = 20L * 1024 * 1024): Boolean {
        if (fileName.endsWith("_scan.jpg")) return false
        val target = safeFile(fileName) ?: return false
        if (target.exists() && target.length() > 0L) return false
        dir.mkdirs()
        val tmp = File(dir, "${target.name}.imp")
        try {
            tmp.outputStream().use { dst ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Foto im Backup zu groß ($fileName)")
                    dst.write(buf, 0, n)
                }
                if (total <= 0L) return false
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            invalidateThumb(target.name)
            return true
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun compressJpeg(bitmap: Bitmap): ByteArray = try {
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            out.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }

    companion object {
        const val MAX_PHOTOS = 6
        private const val MAX_IMPORT_BYTES = 50L * 1024 * 1024
    }
}
