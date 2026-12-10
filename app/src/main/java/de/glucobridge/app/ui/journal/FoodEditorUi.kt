package de.glucobridge.app.ui.journal

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.CookingEstimator
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodSource
import de.glucobridge.domain.NutritionLabelParser
import de.glucobridge.domain.NutritionScanResult
import de.glucobridge.domain.label
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun FoodDialog(
    food: Food,
    isNew: Boolean,
    isPrefilledNew: Boolean = false,
    statsLine: String? = null,
    vm: JournalViewModel? = null,
    onSave: (Food) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) = FoodEditor(
    food = food,
    isNew = isNew,
    isPrefilledNew = isPrefilledNew,
    statsLine = statsLine,
    vm = vm,
    onSave = onSave,
    onDelete = onDelete,
    onDismiss = onDismiss
)

/**
 * Vollbild-Editor fuer Lebensmittel: Etikett-/Text-Auslesung, Makros mit Live-Plausibilisierung,
 * optional direkte Portionsmenge fuer eine Mahlzeit, Koch-Umrechnung, Produktfoto & Multi-Strichcodes.
 * Loescht ersetzte/entfernte Fotos erst beim Speichern und raeumt neu erzeugte Fotos beim Verwerfen auf.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FoodEditor(
    food: Food,
    isNew: Boolean,
    isPrefilledNew: Boolean = false,
    showMealGrams: Boolean = false,
    statsLine: String? = null,
    vm: JournalViewModel? = null,
    onSave: (Food) -> Unit,
    onSaveWithGrams: ((Food, Double?) -> Unit)? = null,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val effectiveId = remember(food.id) { food.id.ifBlank { vm?.newId().orEmpty() } }

    var name by remember(food.id, food.name) { mutableStateOf(food.name) }
    var c100 by remember(food.id, food.name) { mutableStateOf<Double?>(if (isNew) null else food.carbsPer100g) }
    var sugar100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.sugarPer100g) }
    var fiber100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.fiberPer100g) }
    var fat100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.fatPer100g) }
    var prot100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.proteinPer100g) }
    var kcal100 by remember(food.id, food.name) { mutableStateOf<Double?>(food.kcalPer100g) }
    var showExtras by remember(food.id, food.name) {
        mutableStateOf(
            food.sugarPer100g != null || food.fiberPer100g != null ||
                food.fatPer100g != null || food.proteinPer100g != null || food.kcalPer100g != null
        )
    }
    var cookFactor by remember(food.id, food.name) { mutableStateOf(food.cookFactor) }
    var cookRawGrams by remember(food.id, food.name) { mutableStateOf(food.cookRawGrams) }
    var cookPreparedGrams by remember(food.id, food.name) { mutableStateOf(food.cookPreparedGrams) }
    var preparedCarbs by remember(food.id, food.name) { mutableStateOf(food.preparedCarbsPer100g) }
    var cookSource by remember(food.id, food.name) { mutableStateOf(food.cookFactorSource) }
    var defaultCooked by remember(food.id, food.name) { mutableStateOf(food.defaultCooked) }
    var pendingRawGrams by remember(food.id, food.name) { mutableStateOf(food.pendingRawGrams) }
    var weighDialog by remember(food.id, food.name) { mutableStateOf(false) }
    var portionName by remember(food.id, food.name) { mutableStateOf(food.portionName) }
    var portionGrams by remember(food.id, food.name) { mutableStateOf<Double?>(food.portionGrams.takeIf { it > 0.0 }) }
    var mealGrams by remember(food.id) { mutableStateOf<Double?>(food.portionGrams.takeIf { showMealGrams && it > 0.0 }) }
    var tags by remember(food.id, food.name) { mutableStateOf(food.tags) }
    var favorite by remember(food.id, food.name) { mutableStateOf(food.favorite) }
    var confirmDelete by remember(food.id) { mutableStateOf(false) }
    var confirmDiscard by remember(food.id) { mutableStateOf(false) }

    var photoFile by remember(food.id, food.photo) { mutableStateOf(food.photo) }
    val pendingRemovePhotos = remember(food.id) { mutableStateListOf<String>() }
    val addedSessionPhotos = remember(food.id) { mutableStateListOf<String>() }
    var barcodes by remember(food.id, food.barcode, food.extraBarcodes) { mutableStateOf(food.allBarcodes()) }
    var sourceOverride by remember(food.id, food.source) { mutableStateOf(food.source) }
    var zoomPhoto by remember { mutableStateOf<String?>(null) }
    var barcodeConflict by remember { mutableStateOf<String?>(null) }
    var labelScanBusy by remember { mutableStateOf(false) }
    var labelScanInfo by remember { mutableStateOf<String?>(null) }
    var textImportOpen by remember { mutableStateOf(false) }
    var pendingLabelTempFile by remember { mutableStateOf<String?>(null) }
    var pendingProductFile by remember { mutableStateOf<String?>(null) }

    val initialC100 = if (isNew) null else food.carbsPer100g
    val isDirty = name.trim() != food.name ||
        c100 != initialC100 ||
        sugar100 != food.sugarPer100g ||
        fiber100 != food.fiberPer100g ||
        fat100 != food.fatPer100g ||
        prot100 != food.proteinPer100g ||
        kcal100 != food.kcalPer100g ||
        portionName.trim() != food.portionName ||
        (portionGrams ?: 0.0) != food.portionGrams ||
        tags != food.tags ||
        favorite != food.favorite ||
        photoFile != food.photo ||
        barcodes != food.allBarcodes() ||
        cookFactor != food.cookFactor ||
        preparedCarbs != food.preparedCarbsPer100g ||
        defaultCooked != food.defaultCooked ||
        pendingRawGrams != food.pendingRawGrams ||
        isPrefilledNew

    fun discardAndClose() {
        if (vm != null) {
            addedSessionPhotos.forEach { file ->
                if (file != food.photo) vm.deleteEntityPhoto(file)
            }
        }
        onDismiss()
    }

    fun requestClose() {
        if (isDirty) confirmDiscard = true else discardAndClose()
    }

    fun applyScanResult(res: NutritionScanResult) {
        if (res.name.isNotBlank() && name.isBlank()) name = res.name
        res.carbsPer100g?.let { c100 = it }
        res.sugarPer100g?.let { sugar100 = it }
        res.fiberPer100g?.let { fiber100 = it }
        res.fatPer100g?.let { fat100 = it }
        res.proteinPer100g?.let { prot100 = it }
        res.kcalPer100g?.let { kcal100 = it }
        if (res.portionName.isNotBlank() && portionName.isBlank()) portionName = res.portionName
        if (res.portionGrams != null && portionGrams == null) portionGrams = res.portionGrams
        if (res.sugarPer100g != null || res.fiberPer100g != null || res.fatPer100g != null ||
            res.proteinPer100g != null || res.kcalPer100g != null
        ) {
            showExtras = true
        }
        if (isNew || isPrefilledNew || sourceOverride == FoodSource.OWN) {
            sourceOverride = FoodSource.PHOTO
        }
        labelScanInfo = when {
            !res.hasAnyNutrient -> "Keine sicheren Nährwerte erkannt – bitte manuell prüfen."
            res.usedAi -> "Werte übernommen (KI + OCR) – bitte prüfen."
            else -> "Werte übernommen (OCR / Text) – bitte prüfen."
        }
    }

    val labelCameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val tempFile = pendingLabelTempFile
        pendingLabelTempFile = null
        if (ok && tempFile != null && vm != null) {
            labelScanBusy = true
            labelScanInfo = null
            scope.launch {
                val jpeg = vm.photos.consumeTempScanJpeg(tempFile, maxSide = 1600)
                if (jpeg != null) {
                    val res = vm.scanNutritionLabel(jpeg)
                    labelScanBusy = false
                    applyScanResult(res)
                } else {
                    labelScanBusy = false
                    labelScanInfo = "Foto konnte nicht geladen werden."
                }
            }
        }
    }

    val labelGalleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null && vm != null) {
            labelScanBusy = true
            labelScanInfo = null
            scope.launch {
                val jpeg = vm.photos.readUriJpeg(uri, maxSide = 1600)
                if (jpeg != null) {
                    val res = vm.scanNutritionLabel(jpeg)
                    labelScanBusy = false
                    applyScanResult(res)
                } else {
                    labelScanBusy = false
                    labelScanInfo = "Bild konnte nicht gelesen werden."
                }
            }
        }
    }

    val productCameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = pendingProductFile
        pendingProductFile = null
        if (ok && file != null && vm != null) {
            val old = photoFile
            if (old.isNotBlank() && old != file && old !in pendingRemovePhotos) pendingRemovePhotos.add(old)
            if (file !in addedSessionPhotos) addedSessionPhotos.add(file)
            photoFile = file
            vm.bumpPhotoVersion()
        }
    }

    val productGalleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null && vm != null && effectiveId.isNotBlank()) {
            scope.launch {
                val imported = vm.importEntityPhoto(vm.photos.foodPhotoId(effectiveId), uri)
                if (imported != null) {
                    val old = photoFile
                    if (old.isNotBlank() && old != imported && old !in pendingRemovePhotos) pendingRemovePhotos.add(old)
                    if (imported !in addedSessionPhotos) addedSessionPhotos.add(imported)
                    photoFile = imported
                }
            }
        }
    }

    val c = c100
    val validation = remember(c100, sugar100, fiber100, fat100, prot100, kcal100) {
        NutritionLabelParser.validate(c100, sugar100, fiber100, fat100, prot100, kcal100)
    }
    val canDelete = !isNew && !isPrefilledNew && food.id.isNotEmpty()
    val canSave = name.isNotBlank() && c != null && validation.isValid
    val cookedPreview = preparedCarbs?.takeIf { it in 0.0..100.0 }
        ?: cookFactor?.takeIf { it in 0.2..8.0 && c != null }?.let { (c!! / it).coerceIn(0.0, 100.0) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Surface(Modifier.fillMaxSize().imePadding(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                BackHandler { requestClose() }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { requestClose() }) { Text("Abbrechen") }
                    Text(
                        if (isNew || isPrefilledNew || food.id.isEmpty()) "Neues Lebensmittel" else "Lebensmittel bearbeiten",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        maxLines = 1
                    )
                    Button(
                        enabled = canSave,
                        onClick = {
                            if (c != null) {
                                if (vm != null) {
                                    pendingRemovePhotos.forEach { file ->
                                        if (file != photoFile) vm.deleteEntityPhoto(file)
                                    }
                                }
                                val cleanBars = barcodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                                val savedFood = food.copy(
                                    id = effectiveId.ifBlank { food.id },
                                    name = name.trim(),
                                    carbsPer100g = c,
                                    portionName = portionName.trim(),
                                    portionGrams = portionGrams ?: 0.0,
                                    tags = tags,
                                    favorite = favorite,
                                    source = sourceOverride,
                                    barcode = cleanBars.firstOrNull().orEmpty(),
                                    extraBarcodes = cleanBars.drop(1),
                                    photo = photoFile,
                                    fatPer100g = fat100,
                                    proteinPer100g = prot100,
                                    kcalPer100g = kcal100,
                                    sugarPer100g = sugar100,
                                    fiberPer100g = fiber100,
                                    cookFactor = cookFactor,
                                    cookRawGrams = cookRawGrams,
                                    cookPreparedGrams = cookPreparedGrams,
                                    preparedCarbsPer100g = preparedCarbs,
                                    cookFactorSource = cookSource,
                                    defaultCooked = defaultCooked,
                                    pendingRawGrams = pendingRawGrams
                                )
                                val mg = mealGrams?.takeIf { it > 0.0 }
                                if (showMealGrams && onSaveWithGrams != null && mg != null) {
                                    onSaveWithGrams(savedFood, mg)
                                } else {
                                    onSave(savedFood)
                                }
                            }
                        }
                    ) {
                        Text(if (showMealGrams && (mealGrams ?: 0.0) > 0.0) "Speichern & in Mahlzeit" else "Speichern")
                    }
                }
                HorizontalDivider()

                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (vm != null) {
                        Text("Etikett / Text auslesen", style = small, color = muted)
                        Spacer(Modifier.height(4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                enabled = !labelScanBusy,
                                onClick = {
                                    val (uri, tempFile) = vm.photos.prepareTempScanUri("food_label")
                                    pendingLabelTempFile = tempFile
                                    labelCameraLauncher.launch(uri)
                                }
                            ) { Text("Etikett-Foto") }
                            OutlinedButton(
                                enabled = !labelScanBusy,
                                onClick = {
                                    labelGalleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }
                            ) { Text("Screenshot") }
                            OutlinedButton(
                                enabled = !labelScanBusy,
                                onClick = { textImportOpen = true }
                            ) { Text("Text einfügen") }
                        }
                        if (labelScanBusy) {
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        labelScanInfo?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = small, color = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Name") }
                    )
                    Spacer(Modifier.height(8.dp))
                    NumberField("KH je 100 g", c100, { c100 = it }, Modifier.fillMaxWidth(), "g")

                    if (!showExtras) {
                        TextButton(onClick = { showExtras = true }) {
                            Text("+ Weitere Nährwerte (Zucker, Ballaststoffe, Fett, Eiweiß)")
                        }
                    } else {
                        Spacer(Modifier.height(8.dp))
                        Text("Weitere Nährwerte (je 100 g, optional)", style = small)
                        Spacer(Modifier.height(4.dp))
                        NumberField("davon Zucker", sugar100, { sugar100 = it }, Modifier.fillMaxWidth(), "g")
                        Spacer(Modifier.height(6.dp))
                        NumberField("Ballaststoffe", fiber100, { fiber100 = it }, Modifier.fillMaxWidth(), "g")
                        Spacer(Modifier.height(6.dp))
                        NumberField("Fett", fat100, { fat100 = it }, Modifier.fillMaxWidth(), "g")
                        Spacer(Modifier.height(6.dp))
                        NumberField("Eiweiß", prot100, { prot100 = it }, Modifier.fillMaxWidth(), "g")
                        Spacer(Modifier.height(6.dp))
                        NumberField("Energie", kcal100, { kcal100 = it }, Modifier.fillMaxWidth(), "kcal")
                        TextButton(onClick = { showExtras = false }) { Text("Weitere Nährwerte ausblenden") }
                    }

                    validation.errors.forEach { err ->
                        Spacer(Modifier.height(4.dp))
                        Text("Fehler: $err", style = small, color = MaterialTheme.colorScheme.error)
                    }
                    validation.warnings.forEach { warn ->
                        Spacer(Modifier.height(4.dp))
                        Text("Hinweis: $warn", style = small, color = MaterialTheme.colorScheme.tertiary)
                    }

                    if (showMealGrams) {
                        SectionTitle("Menge für diese Mahlzeit (optional)")
                        NumberField("Menge jetzt gegessen", mealGrams, { mealGrams = it }, Modifier.fillMaxWidth(), "g")
                        val p = portionGrams
                        if (p != null && p > 0.0) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(1, 2, 3).forEach { n ->
                                    FilterChip(
                                        selected = mealGrams == p * n,
                                        onClick = { mealGrams = p * n },
                                        label = { Text("$n × ${portionName.ifBlank { "Portion" }}") }
                                    )
                                }
                            }
                        }
                        if (mealGrams != null && mealGrams!! > 0.0 && c != null) {
                            val effC = cookedPreview?.takeIf { defaultCooked } ?: c
                            Text("= ${num(mealGrams!! * effC / 100.0)} g KH", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        }
                    }

                    SectionTitle("Zubereitung & Portion")
                    if (cookedPreview != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Text("Zubereitung (roh ↔ gekocht)", style = small, fontWeight = FontWeight.Bold)
                                val weightTxt = if (cookRawGrams != null && cookPreparedGrams != null) {
                                    " · ${num(cookRawGrams!!)} g → ${num(cookPreparedGrams!!)} g"
                                } else ""
                                val factorTxt = cookFactor?.let { "${String.format(Locale.GERMANY, "%.2f", it)}×" } ?: ""
                                Text(
                                    "gekocht ${num(cookedPreview)} g KH/100 g" +
                                        (if (factorTxt.isNotEmpty()) " ($factorTxt$weightTxt)" else "") +
                                        (cookSource?.let { " · ${it.label}" } ?: ""),
                                    style = small
                                )
                                FilterChip(
                                    selected = defaultCooked,
                                    onClick = { defaultCooked = !defaultCooked },
                                    label = { Text(if (defaultCooked) "✓ Standard beim Eintragen: Gekocht" else "Standard beim Eintragen: Roh") }
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { weighDialog = true }) { Text("Wiegen / Ändern") }
                                    TextButton(onClick = {
                                        cookFactor = null
                                        cookRawGrams = null
                                        cookPreparedGrams = null
                                        preparedCarbs = null
                                        cookSource = null
                                        defaultCooked = false
                                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    } else {
                        TextButton(onClick = { weighDialog = true }) {
                            Text("+ Koch-Umrechnung (roh ↔ gekocht)")
                        }
                    }
                    if (pendingRawGrams != null && pendingRawGrams!! > 0.0) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Gemerktes Rohgewicht: ${num(pendingRawGrams!!)} g",
                                style = small,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { pendingRawGrams = null }) { Text("Entfernen") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = portionName,
                        onValueChange = { portionName = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Übliche Portion heißt (z. B. Scheibe)") }
                    )
                    Spacer(Modifier.height(8.dp))
                    NumberField("Übliche Portion wiegt", portionGrams, { portionGrams = it }, Modifier.fillMaxWidth(), "g")
                    Spacer(Modifier.height(8.dp))
                    Text("Passt zu (mehrere möglich)", style = small)
                    TagChips(tags) { tags = tags.toggled(it) }
                    FilterChip(
                        selected = favorite,
                        onClick = { favorite = !favorite },
                        label = { Text(if (favorite) "★ Favorit – steht auf dem Start" else "☆ Kein Favorit") }
                    )

                    if (vm != null) {
                        SectionTitle("Produktfoto & Strichcodes")
                        if (photoFile.isNotBlank()) {
                            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                EntityThumbnail(vm = vm, fileName = photoFile, size = 56.dp) { zoomPhoto = photoFile }
                                Text("Antippen zum Vergrößern", style = small, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    val old = photoFile
                                    photoFile = ""
                                    if (old.isNotBlank() && old != food.photo) {
                                        vm.deleteEntityPhoto(old)
                                    } else if (old.isNotBlank() && old !in pendingRemovePhotos) {
                                        pendingRemovePhotos.add(old)
                                    }
                                }) { Text("Entfernen", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = {
                                if (effectiveId.isNotBlank()) {
                                    val (uri, file) = vm.photos.prepareCaptureFile(vm.photos.foodPhotoId(effectiveId), append = false)
                                    pendingProductFile = file
                                    productCameraLauncher.launch(uri)
                                }
                            }) { Text("Produktfoto") }
                            OutlinedButton(onClick = {
                                productGalleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }) { Text("Galerie") }
                            OutlinedButton(onClick = {
                                FoodLookup.scan(
                                    context,
                                    onCode = { scanned ->
                                        barcodeConflict = vm.findBarcodeConflict(scanned, excludeFoodId = effectiveId)
                                        if (scanned !in barcodes) barcodes = barcodes + scanned
                                    },
                                    onError = { barcodeConflict = it }
                                )
                            }) { Text("+ Strichcode") }
                        }
                        if (barcodes.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                barcodes.forEach { code ->
                                    FilterChip(
                                        selected = true,
                                        onClick = { barcodes = barcodes.filterNot { it == code } },
                                        label = { Text("$code ✕") }
                                    )
                                }
                            }
                        }
                        barcodeConflict?.let { msg ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (msg.startsWith("Kein") || msg.contains("fehl")) msg
                                else "Hinweis: Strichcode war bisher verknüpft mit: $msg (wird übernommen).",
                                style = small,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    statsLine?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = small, color = MaterialTheme.colorScheme.primary)
                    }
                    if (canDelete) {
                        Spacer(Modifier.height(10.dp))
                        Text("Ändern wirkt auf künftige Einträge; alte Mahlzeiten behalten ihre Werte.", style = small, color = muted)
                        TextButton(onClick = { confirmDelete = true }) {
                            Text("Lebensmittel löschen", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Spacer(Modifier.height(28.dp))
                }
            }
        }
    }

    if (weighDialog) {
        val rawCarbs = c ?: 0.0
        CookWeighDialog(
            foodName = name.ifBlank { food.name },
            rawCarbsPer100g = rawCarbs,
            currentFactor = cookFactor,
            currentRawGrams = cookRawGrams,
            currentCookedGrams = cookPreparedGrams,
            pendingRawGrams = pendingRawGrams,
            estimate = remember(name, rawCarbs) { CookingEstimator.estimate(name, rawCarbs) },
            hasSavedConversion = cookFactor != null || preparedCarbs != null,
            vm = vm,
            onSaveFactor = { factor, rawGrams, cookedGrams ->
                cookFactor = factor
                cookRawGrams = rawGrams
                cookPreparedGrams = cookedGrams
                preparedCarbs = null
                cookSource = CookFactorSource.USER
                defaultCooked = true
                pendingRawGrams = null
                weighDialog = false
            },
            onSavePendingRaw = { rawGrams ->
                pendingRawGrams = rawGrams
                weighDialog = false
            },
            onDeleteFactor = if (cookFactor != null || preparedCarbs != null) {
                {
                    cookFactor = null
                    cookRawGrams = null
                    cookPreparedGrams = null
                    preparedCarbs = null
                    cookSource = null
                    defaultCooked = false
                    weighDialog = false
                }
            } else null,
            onDismiss = { weighDialog = false }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Lebensmittel löschen?") },
            text = { Text("„${food.name}“ aus deiner Liste entfernen? Alte Mahlzeiten behalten ihre Werte.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Änderungen verwerfen?") },
            text = { Text("Ungespeicherte Änderungen am Lebensmittel verwerfen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    discardAndClose()
                }) { Text("Verwerfen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Weiter bearbeiten") } }
        )
    }

    if (textImportOpen && vm != null) {
        NutritionTextImportDialog(
            vm = vm,
            onParsed = { res ->
                textImportOpen = false
                applyScanResult(res)
            },
            onDismiss = { textImportOpen = false }
        )
    }

    zoomPhoto?.let { fileName ->
        if (vm != null) PhotoLightboxDialog(vm, fileName) { zoomPhoto = null }
    }
}
