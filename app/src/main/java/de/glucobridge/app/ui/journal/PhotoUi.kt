package de.glucobridge.app.ui.journal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import de.glucobridge.domain.PhotoStatus
import de.glucobridge.domain.PhotoResult
import kotlinx.coroutines.launch

/**
 * Foto zur Mahlzeit [mealId]: aufnehmen (Kamera-App des Geraets), klein anzeigen, Lebensmittel darauf erkennen
 * lassen. Was erkannt wird, geht als Liste an [onFound] - dort wird jedem Lebensmittel sein Wert zugeordnet und
 * es landet als Position in der Mahlzeit. [entries] zeichnet die Einstiege (Kacheln oder Knopfzeile) und bekommt
 * dafuer die Beschriftung des Foto-Knopfs, ob gerade gearbeitet wird, und die Aktion "Foto aufnehmen".
 * Ohne Erkennung (Teil abgeschaltet oder Geraet kann es nicht) bleibt das Foto als Anhang.
 */
@Composable
internal fun PhotoBar(
    vm: JournalViewModel, mealId: String, onFound: (PhotoResult) -> Unit,
    entries: @Composable (photoLabel: String, busy: Boolean, takePhoto: () -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Zaehler: nach jeder Aufnahme das Bild neu laden.
    var version by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var canDownload by remember { mutableStateOf(false) }
    val picture by produceState<android.graphics.Bitmap?>(null, mealId, version) { value = vm.photos.load(mealId, 720) }

    fun recognize() {
        scope.launch {
            busy = true
            message = null
            canDownload = false
            runCatching {
                when (vm.photoStatus()) {
                    null -> message = "Foto gespeichert. Die Erkennung ist in diesem Stand der App nicht enthalten" +
                        (vm.photoProblem?.let { " ($it)" } ?: "") + "."
                    PhotoStatus.UNAVAILABLE -> message = "Foto gespeichert. Die Erkennung auf dem Gerät steht hier nicht zur Verfügung."
                    PhotoStatus.DOWNLOADING -> message = "Das Modell für die Erkennung wird gerade geladen – bitte später „Erkennen“ antippen."
                    PhotoStatus.DOWNLOADABLE -> {
                        canDownload = true
                        message = "Für die Erkennung muss einmalig ein Modell auf das Gerät geladen werden (groß, am besten im WLAN)."
                    }
                    PhotoStatus.READY -> {
                        val result = vm.recognizePhoto(mealId)
                        if (result.foods.isEmpty()) {
                            message = "Auf dem Foto wurde nichts erkannt."
                        } else {
                            onFound(result)
                            message = (if (result.dish.isNotEmpty()) "Erkannt: „${result.dish}“. " else "") +
                                "${result.foods.size} Zutaten eingetragen – Mengen sind geschätzt, rote Werte auch. Bitte prüfen."
                        }
                    }
                }
            }.onFailure { message = "Erkennung fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}" }
            busy = false
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) {
            version++
            recognize()
        }
    }

    entries(if (picture == null) "Foto" else "Neues Foto", busy) {
        message = null
        runCatching { camera.launch(vm.photos.captureUri(mealId)) }
            .onFailure { message = "Keine Kamera-App gefunden." }
    }
    picture?.let { bmp ->
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(bitmap = bmp.asImageBitmap(), contentDescription = "Foto der Mahlzeit", modifier = Modifier.height(64.dp))
            TextButton(enabled = !busy, onClick = { recognize() }) { Text("Erneut erkennen") }
            TextButton(enabled = !busy, onClick = { vm.photos.delete(mealId); version++; message = null }) { Text("Foto löschen") }
        }
    }
    if (busy) Text("Erkenne Lebensmittel …", style = small, color = muted)
    message?.let { Text(it, style = small, color = muted) }
    if (canDownload) {
        TextButton(enabled = !busy, onClick = {
            scope.launch {
                busy = true
                runCatching { vm.preparePhoto { bytes -> message = "Lade Modell … ${bytes / 1_000_000} MB" } }
                    .onSuccess { canDownload = false; message = "Modell geladen."; busy = false; recognize() }
                    .onFailure { message = "Download fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}"; busy = false }
            }
        }) { Text("Modell jetzt laden") }
    }
}
