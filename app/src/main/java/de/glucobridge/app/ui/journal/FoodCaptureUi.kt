package de.glucobridge.app.ui.journal

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSearch
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.Journal
import de.glucobridge.domain.NutritionScanResult
import de.glucobridge.domain.label
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Kompaktes gecachtes Vorschaubild fuer Lebensmittel-, Gericht- und Mahlzeit-Listen.
 * Belegt keinen Platz, wenn kein Foto gespeichert ist.
 */
@Composable
internal fun EntityThumbnail(
    vm: JournalViewModel,
    fileName: String,
    size: Dp = 44.dp,
    onClick: (() -> Unit)? = null
) {
    if (fileName.isBlank()) return
    val photoVersion by vm.photoVersion.collectAsStateWithLifecycle()
    val bmp by produceState<android.graphics.Bitmap?>(null, fileName, photoVersion) {
        value = vm.photos.loadThumbnail(fileName, maxSide = 144)
    }
    val loaded = bmp ?: return
    val mod = Modifier
        .padding(end = 10.dp)
        .size(size)
        .clip(RoundedCornerShape(8.dp))
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Image(
        bitmap = loaded.asImageBitmap(),
        contentDescription = "Foto",
        contentScale = ContentScale.Crop,
        modifier = mod
    )
}

/**
 * Dialog zum Einfuegen oder Auslesen von Naehrwerten aus beliebigem Text (z. B. aus Shop-Webseite oder Zwischenablage).
 */
@Composable
internal fun NutritionTextImportDialog(
    vm: JournalViewModel,
    title: String = "Nährwerte aus Text auslesen",
    onParsed: (NutritionScanResult) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var rawText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Füge die Nährwerttabelle oder Produktbeschreibung (z. B. von Google, Rewe, Edeka, Herstellerseite) hier ein.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        val clip = clipboard.getText()?.text.orEmpty()
                        if (clip.isBlank()) msg = "Zwischenablage ist leer."
                        else {
                            rawText = clip
                            msg = null
                        }
                    }
                ) { Text("Aus Zwischenablage einfügen") }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it; msg = null },
                    minLines = 4,
                    maxLines = 8,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Text / Nährwerttabelle") },
                    placeholder = { Text("z. B. Durchschnittliche Nährwerte je 100 g: Energie 350 kcal, Fett 4,5 g, Kohlenhydrate 62 g, davon Zucker 12 g …") }
                )
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Werte werden ausgelesen …", style = MaterialTheme.typography.bodySmall)
                }
                msg?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && rawText.isNotBlank(),
                onClick = {
                    busy = true
                    msg = null
                    scope.launch {
                        val parsed = vm.parseNutritionFromText(rawText)
                        busy = false
                        if (!parsed.hasAnyNutrient && parsed.name.isBlank()) {
                            msg = "Keine Nährwerte erkannt – bitte manuell im Formular eintragen."
                        } else {
                            onParsed(parsed)
                        }
                    }
                }
            ) { Text("Auslesen") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Abbrechen") }
        }
    )
}

private enum class BarcodeMissStep { MENU, ONLINE, LINK_EXISTING }

/**
 * Gefuehrter Ablauf nach einem Strichcode-Fehlschlag:
 *  1) Etikett fotografieren (On-Device OCR + Gemini Nano -> plausibilisierter FoodDialog)
 *  2) Ohne Etikett online suchen (Produkt-Vorderseite / Texteingabe / Google / Text-Import)
 *  3) Mit bestehendem Lebensmittel verknuepfen
 *  4) Manuell anlegen
 * [contextIsMeal] = true uebernimmt das gespeicherte Lebensmittel direkt in die aktuelle Mahlzeit/Vorlage,
 * false speichert es nur in der Lebensmittel-Liste.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BarcodeMissSheet(
    vm: JournalViewModel,
    journal: Journal,
    barcode: String,
    contextIsMeal: Boolean,
    onFoodResolved: (Food) -> Unit,
    onFoodResolvedWithGrams: ((Food, Double?) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    var step by remember(barcode) { mutableStateOf(BarcodeMissStep.MENU) }
    var busyLabel by remember { mutableStateOf<String?>(null) }
    var errMsg by remember { mutableStateOf<String?>(null) }
    var pendingCaptureFile by remember { mutableStateOf<String?>(null) }
    var captureKind by remember { mutableStateOf("label") } // "label" | "product"
    var draftEditorFood by remember { mutableStateOf<Pair<Food, Boolean>?>(null) } // food to isScanPrefill
    var textImportOpen by remember { mutableStateOf(false) }

    var onlineQuery by remember(barcode) { mutableStateOf("") }
    var onlineSearchTrigger by remember { mutableIntStateOf(0) }
    var linkQuery by remember { mutableStateOf("") }
    var capturedProductPhotoFile by remember { mutableStateOf("") }

    fun foodFromScan(res: NutritionScanResult, newFoodId: String = vm.newId(), extraPhoto: String = ""): Food = Food(
        id = newFoodId,
        name = res.name,
        carbsPer100g = res.carbsPer100g ?: 0.0,
        portionName = res.portionName,
        portionGrams = res.portionGrams ?: 0.0,
        source = FoodSource.PHOTO,
        barcode = barcode,
        fatPer100g = res.fatPer100g,
        proteinPer100g = res.proteinPer100g,
        kcalPer100g = res.kcalPer100g,
        sugarPer100g = res.sugarPer100g,
        fiberPer100g = res.fiberPer100g,
        photo = extraPhoto
    )

    fun processLabelJpeg(jpeg: ByteArray) {
        busyLabel = "Lese Nährwert-Etikett (OCR + KI) …"
        errMsg = null
        scope.launch {
            val res = vm.scanNutritionLabel(jpeg)
            busyLabel = null
            val prefill = foodFromScan(res, extraPhoto = capturedProductPhotoFile)
            draftEditorFood = prefill to true
            if (!res.hasAnyNutrient) {
                errMsg = "Konnte keine sicheren Zahlen lesen – bitte im Formular ergänzen."
            }
        }
    }

    fun processProductJpeg(jpeg: ByteArray, savedPhotoFile: String = "") {
        busyLabel = "Erkenne Produktname …"
        errMsg = null
        scope.launch {
            val q = vm.scanProductQuery(jpeg)
            busyLabel = null
            if (savedPhotoFile.isNotBlank()) capturedProductPhotoFile = savedPhotoFile
            if (q.isNotBlank()) {
                onlineQuery = q
                step = BarcodeMissStep.ONLINE
                onlineSearchTrigger++
            } else {
                step = BarcodeMissStep.ONLINE
                errMsg = "Produktname auf dem Foto nicht eindeutig lesbar – bitte kurz eintippen."
            }
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = pendingCaptureFile
        pendingCaptureFile = null
        if (!saved || file == null) return@rememberLauncherForActivityResult
        scope.launch {
            if (captureKind == "product") {
                val jpeg = vm.photos.jpegFile(file, 1600)
                if (jpeg != null) processProductJpeg(jpeg, savedPhotoFile = file)
                else errMsg = "Produktfoto konnte nicht gelesen werden."
            } else {
                val jpeg = vm.photos.consumeTempScanJpeg(file, 1600)
                if (jpeg != null) processLabelJpeg(jpeg)
                else errMsg = "Etikettfoto konnte nicht gelesen werden."
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val jpeg = vm.photos.readUriJpeg(uri, 1600)
            if (jpeg == null) {
                errMsg = "Bild konnte nicht geladen werden."
                return@launch
            }
            if (captureKind == "product") processProductJpeg(jpeg)
            else processLabelJpeg(jpeg)
        }
    }

    fun launchCamera(kind: String) {
        captureKind = kind
        errMsg = null
        val (uri, fileName) = if (kind == "product") {
            vm.photos.prepareCaptureFile(vm.photos.foodPhotoId(vm.newId()), append = false)
        } else {
            vm.photos.prepareTempScanUri("lbl_${barcode}")
        }
        pendingCaptureFile = fileName
        runCatching { camera.launch(uri) }
            .onFailure {
                pendingCaptureFile = null
                errMsg = "Keine Kamera-App gefunden."
            }
    }

    fun launchGallery(kind: String) {
        captureKind = kind
        errMsg = null
        gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { if (busyLabel == null) onDismiss() }, sheetState = sheetState) {
        BackHandler(enabled = step != BarcodeMissStep.MENU) {
            step = BarcodeMissStep.MENU
            errMsg = null
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Strichcode nicht gefunden", style = MaterialTheme.typography.titleLarge)
                    Text("Code $barcode", style = small, color = MaterialTheme.colorScheme.primary)
                }
                if (step != BarcodeMissStep.MENU) {
                    TextButton(onClick = { step = BarcodeMissStep.MENU; errMsg = null }) { Text("Zurück") }
                }
                TextButton(enabled = busyLabel == null, onClick = onDismiss) { Text("Schließen") }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (contextIsMeal) "Wird mit diesem Strichcode gespeichert und danach direkt in deine Mahlzeit übernommen."
                else "Wird mit diesem Strichcode in deinen Lebensmitteln gespeichert.",
                style = small, color = muted
            )

            busyLabel?.let { lbl ->
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text(lbl, style = small)
            }
            errMsg?.let { e ->
                Spacer(Modifier.height(8.dp))
                Text(e, style = small, color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(12.dp))
            when (step) {
                BarcodeMissStep.MENU -> {
                    Button(
                        enabled = busyLabel == null,
                        onClick = { launchCamera("label") },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Nährwert-Etikett fotografieren") }
                    TextButton(enabled = busyLabel == null, onClick = { launchGallery("label") }) {
                        Text("Etikett / Screenshot aus Galerie wählen")
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))

                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { step = BarcodeMissStep.ONLINE; errMsg = null },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Ohne Etikett: Produkt online suchen") }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        enabled = busyLabel == null,
                        onClick = { step = BarcodeMissStep.LINK_EXISTING; errMsg = null },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Mit vorhandenem Lebensmittel verknüpfen") }
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        enabled = busyLabel == null,
                        onClick = {
                            draftEditorFood = Food(
                                id = vm.newId(),
                                name = "",
                                carbsPer100g = 0.0,
                                source = FoodSource.OWN,
                                barcode = barcode,
                                photo = capturedProductPhotoFile
                            ) to false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Manuell anlegen (mit Strichcode)") }
                }

                BarcodeMissStep.ONLINE -> {
                    Text(
                        "Produktname eingeben oder Vorderseite fotografieren. Treffer werden automatisch mit Strichcode $barcode gespeichert.",
                        style = small, color = muted
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = busyLabel == null, onClick = { launchCamera("product") }) {
                            Text("Produktfoto (Vorderseite)")
                        }
                        OutlinedButton(enabled = busyLabel == null, onClick = { launchGallery("product") }) {
                            Text("Foto aus Galerie")
                        }
                        OutlinedButton(enabled = busyLabel == null, onClick = { textImportOpen = true }) {
                            Text("Text einfügen")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = onlineQuery,
                        onValueChange = { onlineQuery = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Produktname / Marke") },
                        trailingIcon = if (onlineQuery.isNotEmpty()) {
                            { TextButton(onClick = { onlineQuery = "" }) { Text("✕") } }
                        } else null
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = onlineQuery.trim().length >= 2 && busyLabel == null, onClick = { onlineSearchTrigger++ }) {
                            Text("Datenbanken suchen")
                        }
                        OutlinedButton(onClick = {
                            val qTerm = onlineQuery.trim().ifEmpty { barcode }
                            val url = "https://www.google.com/search?q=" + URLEncoder.encode("$qTerm nährwerte kohlenhydrate pro 100 g", "UTF-8")
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                .onFailure { errMsg = "Kein Browser gefunden." }
                        }) { Text("Bei Google suchen") }
                    }
                    Spacer(Modifier.height(8.dp))

                    // Eigene Lebensmittel passend zur Eingabe (z. B. direkt verknuepfen)
                    val ownHits = remember(journal.foods, onlineQuery) {
                        val q = onlineQuery.trim()
                        if (q.length < 2) emptyList()
                        else journal.foods.filter { FoodSearch.matches(it.name, q) }.take(5)
                    }
                    if (ownHits.isNotEmpty()) {
                        Text("Bereits in deinen Lebensmitteln (antippen = verknüpfen):", style = small, color = muted)
                        ownHits.forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        val saved = vm.linkBarcodeToFood(
                                            if (capturedProductPhotoFile.isNotBlank() && f.photo.isBlank()) f.copy(photo = capturedProductPhotoFile) else f,
                                            barcode
                                        )
                                        onFoodResolved(saved)
                                    }
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                EntityThumbnail(vm, f.photo, size = 38.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(f.source.label(), style = small, color = muted)
                                }
                                Text("${num(f.carbsPer100g)} /100 g", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            }
                            HorizontalDivider()
                        }
                        Spacer(Modifier.height(6.dp))
                    }

                    FoodLookupBar(
                        vm = vm,
                        query = onlineQuery,
                        showScan = false,
                        autoOnline = onlineQuery.trim().length >= 3,
                        ownMatchCount = ownHits.size,
                        searchTriggerSeq = onlineSearchTrigger,
                        scanTarget = "miss_online",
                        onFood = { picked ->
                            scope.launch {
                                val enriched = picked.let { f ->
                                    if (capturedProductPhotoFile.isNotBlank() && f.photo.isBlank()) f.copy(photo = capturedProductPhotoFile) else f
                                }
                                val saved = vm.linkBarcodeToFood(enriched, barcode)
                                onFoodResolved(saved)
                            }
                        }
                    )
                }

                BarcodeMissStep.LINK_EXISTING -> {
                    Text("Wähle ein bestehendes Lebensmittel – der Strichcode $barcode wird zusätzlich gespeichert.", style = small, color = muted)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = linkQuery,
                        onValueChange = { linkQuery = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Eigene Lebensmittel filtern") }
                    )
                    Spacer(Modifier.height(6.dp))
                    val matches = remember(journal.foods, linkQuery) {
                        val q = linkQuery.trim()
                        journal.foods
                            .filter { q.isEmpty() || FoodSearch.matches(it.name, q) }
                            .sortedWith(compareByDescending<Food> { it.favorite }.thenByDescending { it.uses }.thenBy { it.name.lowercase() })
                            .take(40)
                    }
                    if (matches.isEmpty()) {
                        Text("Kein passendes eigenes Lebensmittel vorhanden.", style = small, color = muted)
                    } else {
                        matches.forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        val saved = vm.linkBarcodeToFood(f, barcode)
                                        onFoodResolved(saved)
                                    }
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                EntityThumbnail(vm, f.photo, size = 38.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium)
                                    val barTxt = if (f.allBarcodes().isNotEmpty()) "Code ${f.allBarcodes().joinToString(", ")}" else f.source.label()
                                    Text(barTxt, style = small, color = muted)
                                }
                                Text("${num(f.carbsPer100g)} /100 g", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }

    if (textImportOpen) {
        NutritionTextImportDialog(
            vm = vm,
            onParsed = { parsed ->
                textImportOpen = false
                val prefill = foodFromScan(parsed.copy(name = parsed.name.ifBlank { onlineQuery.trim() }), extraPhoto = capturedProductPhotoFile)
                draftEditorFood = prefill to true
            },
            onDismiss = { textImportOpen = false }
        )
    }

    draftEditorFood?.let { (food, fromScan) ->
        FoodEditor(
            food = food,
            isNew = !fromScan,
            isPrefilledNew = fromScan,
            showMealGrams = contextIsMeal && onFoodResolvedWithGrams != null,
            vm = vm,
            onSave = { saved ->
                draftEditorFood = null
                scope.launch {
                    val persisted = vm.saveFoodBlocking(saved)
                    onFoodResolved(persisted)
                }
            },
            onSaveWithGrams = if (contextIsMeal && onFoodResolvedWithGrams != null) { saved, mealGrams ->
                draftEditorFood = null
                scope.launch {
                    val persisted = vm.saveFoodBlocking(saved)
                    onFoodResolvedWithGrams(persisted, mealGrams)
                }
            } else null,
            onDelete = { draftEditorFood = null },
            onDismiss = { draftEditorFood = null }
        )
    }
}
