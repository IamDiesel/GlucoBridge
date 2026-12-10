package de.glucobridge.app.ui.journal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.data.MealPhotos
import de.glucobridge.domain.PhotoResult

/**
 * Fotos zur Mahlzeit [mealId]: bis zu [MealPhotos.MAX_PHOTOS] Bilder per Kamera oder Galerie erfassen,
 * als Streifen anzeigen (Antippen vergroessert), einzeln loeschbar oder zur KI-Erkennung nutzen.
 */
@Composable
internal fun PhotoBar(
    vm: JournalViewModel,
    mealId: String,
    triggerCameraSeq: Int = 0,
    onCameraTriggered: () -> Unit = {},
    onFound: (PhotoResult, String?) -> Unit,
    entries: @Composable (photoLabel: String, busy: Boolean, takePhoto: () -> Unit) -> Unit
) {
    val ui by vm.photoUi.collectAsStateWithLifecycle()
    val photoVersion by vm.photoVersion.collectAsStateWithLifecycle()
    var localError by remember { mutableStateOf<String?>(null) }
    var appendNext by remember { mutableStateOf(false) }
    var zoomFile by remember { mutableStateOf<String?>(null) }
    val pictures by produceState<List<Pair<String, android.graphics.Bitmap>>>(emptyList(), mealId, photoVersion) {
        value = vm.photos.loadAll(mealId, 720)
    }

    LaunchedEffect(mealId) {
        localError = null
        if (ui.mealId.isNotEmpty() && ui.mealId != mealId && !ui.busy) vm.clearPhotoState()
    }
    LaunchedEffect(ui.resultSeq) {
        val r = ui.result
        if (r != null && ui.mealId == mealId) {
            onFound(r, ui.fileName)
            vm.consumePhotoResult()
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) vm.onPhotoCaptured(mealId)
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.importGalleryPhoto(mealId, uri, addAnother = appendNext)
    }
    val launchCamera = { addAnother: Boolean ->
        localError = null
        runCatching { camera.launch(vm.prepareCameraCapture(mealId, addAnother = addAnother)) }
            .onFailure { localError = "Keine Kamera-App gefunden." }
    }
    val launchGallery = { addAnother: Boolean ->
        localError = null
        appendNext = addAnother
        gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    LaunchedEffect(triggerCameraSeq) {
        if (triggerCameraSeq > 0) {
            onCameraTriggered()
            launchCamera(pictures.isNotEmpty() && pictures.size < MealPhotos.MAX_PHOTOS)
        }
    }

    val activeForThis = ui.mealId == mealId
    val busy = ui.busy && activeForThis
    val hasPhotos = pictures.isNotEmpty()
    val canAddMore = pictures.size < MealPhotos.MAX_PHOTOS
    entries(if (!hasPhotos) "Foto" else if (canAddMore) "+ Foto" else "Foto neu", busy) {
        launchCamera(hasPhotos && canAddMore)
    }
    if (hasPhotos) {
        PhotoGalleryStrip(
            vm = vm,
            mealId = mealId,
            pictures = pictures,
            busy = busy,
            canAddMore = canAddMore,
            onZoom = { zoomFile = it },
            onAddGallery = { launchGallery(true) }
        )
    } else {
        TextButton(enabled = !busy, onClick = { launchGallery(false) }) { Text("Foto aus Galerie wählen") }
    }
    PhotoStatusFeedback(ui, mealId, localError, vm)
    zoomFile?.let { f -> PhotoLightboxDialog(vm, f) { zoomFile = null } }
}

/** Vorschau und Aktionen zu bereits vorhandenen Mahlzeit-Fotos (z. B. im Mahlzeit-Blatt). */
@Composable
internal fun MealPhotoPreview(
    vm: JournalViewModel,
    mealId: String,
    onAddCamera: (() -> Unit)? = null
) {
    val ui by vm.photoUi.collectAsStateWithLifecycle()
    val photoVersion by vm.photoVersion.collectAsStateWithLifecycle()
    var zoomFile by remember { mutableStateOf<String?>(null) }
    val pictures by produceState<List<Pair<String, android.graphics.Bitmap>>>(emptyList(), mealId, photoVersion) {
        value = vm.photos.loadAll(mealId, 720)
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.importGalleryPhoto(mealId, uri, addAnother = true)
    }
    if (pictures.isEmpty()) return
    val busy = ui.busy && ui.mealId == mealId
    PhotoGalleryStrip(
        vm = vm,
        mealId = mealId,
        pictures = pictures,
        busy = busy,
        canAddMore = pictures.size < MealPhotos.MAX_PHOTOS,
        onZoom = { zoomFile = it },
        onAddCamera = onAddCamera,
        onAddGallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    )
    PhotoStatusFeedback(ui, mealId, null, vm)
    zoomFile?.let { f -> PhotoLightboxDialog(vm, f) { zoomFile = null } }
}

@Composable
private fun PhotoGalleryStrip(
    vm: JournalViewModel,
    mealId: String,
    pictures: List<Pair<String, android.graphics.Bitmap>>,
    busy: Boolean,
    canAddMore: Boolean,
    onZoom: (String) -> Unit,
    onAddCamera: (() -> Unit)? = null,
    onAddGallery: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            pictures.forEachIndexed { idx, (fileName, bmp) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(92.dp)) {
                    Box(Modifier.size(92.dp)) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Foto ${idx + 1} der Mahlzeit",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onZoom(fileName) }
                        )
                        Surface(
                            onClick = { if (!busy) vm.deletePhotoFile(mealId, fileName) },
                            enabled = !busy,
                            color = Color.Black.copy(alpha = 0.68f),
                            contentColor = Color.White,
                            shape = CircleShape,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(26.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("✕", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.recognizePhotoAsync(mealId, fileName) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Erkennen", maxLines = 1) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (canAddMore && onAddCamera != null) {
                TextButton(enabled = !busy, onClick = onAddCamera) { Text("+ Kamera") }
            }
            if (canAddMore) {
                TextButton(enabled = !busy, onClick = onAddGallery) { Text("+ Galerie") }
            }
            if (pictures.size > 1) {
                TextButton(enabled = !busy, onClick = { vm.deletePhoto(mealId) }) { Text("Alle Fotos löschen") }
            }
        }
    }
}

/** Vollbild-Ansicht eines gespeicherten Mahlzeit-Fotos. */
@Composable
internal fun PhotoLightboxDialog(vm: JournalViewModel, fileName: String, onDismiss: () -> Unit) {
    val bmp by produceState<android.graphics.Bitmap?>(null, fileName) {
        value = vm.photos.loadFile(fileName, 1600)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).clickable(onClick = onDismiss).padding(16.dp)
        ) {
            val loaded = bmp
            if (loaded != null) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = "Foto der Mahlzeit (vergrößert)",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().align(Alignment.Center)
                )
            }
            Surface(
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Schließen", color = Color.White)
                }
            }
            Spacer(Modifier.height(1.dp))
        }
    }
}

@Composable
private fun PhotoStatusFeedback(
    ui: JournalViewModel.PhotoUiState,
    mealId: String,
    localError: String?,
    vm: JournalViewModel
) {
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val active = ui.mealId == mealId
    if (active && ui.busy) Text("Erkenne Lebensmittel …", style = small, color = muted)
    val msg = localError ?: if (active) ui.message else null
    msg?.let { Text(it, style = small, color = if (localError != null) MaterialTheme.colorScheme.error else muted) }
    if (active && ui.canDownload) {
        TextButton(enabled = !ui.busy, onClick = { vm.preparePhotoAsync(mealId) }) { Text("Modell jetzt laden") }
    }
}
