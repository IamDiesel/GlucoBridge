package de.glucobridge.app.ui.journal

import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.app.ui.zoneColor
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.AbsorptionSpeed
import de.glucobridge.domain.BolusSplitSpec
import de.glucobridge.domain.Journal
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.MealDetailReport
import de.glucobridge.domain.MealTimelineMarker
import de.glucobridge.domain.TimingAssessment
import de.glucobridge.domain.TimingVerdict
import de.glucobridge.domain.TimelineMarkerKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Detailauswertung einer einzelnen Mahlzeit (Verlauf -45..+360 min, SEA, Resorptionstempo / Quasi-GI,
 * alle Keywerte, Zutaten- & Naehrwertaufschluesselung inkl. FPE sowie Fotos).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MealDetailSheet(
    vm: JournalViewModel,
    journal: Journal,
    meal: Meal,
    onEdit: (Editing) -> Unit,
    onRepeat: (Meal) -> Unit,
    onOpenMeal: ((Meal) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val photoVersion by vm.photoVersion.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
    val (lowTarget, highTarget) = vm.targetRange()

    val reportState by produceState<MealDetailReport?>(null, meal, journal, lowTarget, highTarget) {
        value = vm.loadMealDetail(meal)
    }
    val pictures by produceState<List<Pair<String, android.graphics.Bitmap>>>(emptyList(), meal.id, photoVersion) {
        value = vm.photos.loadAll(meal.id, 900)
    }
    var showIob by remember { mutableStateOf(true) }
    var showComparison by remember { mutableStateOf(true) }
    var zoomFile by remember { mutableStateOf<String?>(null) }
    var chartSelection by remember(meal.id) { mutableStateOf<MealChartSelection?>(null) }
    var pendingCaptureFile by remember { mutableStateOf<String?>(null) }
    var confirmDeleteMeal by remember(meal.id) { mutableStateOf(false) }
    var confirmDeletePhoto by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = pendingCaptureFile
        pendingCaptureFile = null
        if (ok && file != null) {
            vm.updateMealPhotos(meal.id)
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val imported = vm.importEntityPhoto(meal.id, uri, append = true)
                if (imported != null) vm.updateMealPhotos(meal.id)
            }
        }
    }

    val primaryDose = remember(meal.id, journal.doses) {
        MealAnalysis.dosesForMeal(meal, journal.doses).minByOrNull { abs(it.time - meal.time) }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(mealTitle(meal), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "${dayLabel(meal.time)}, ${clock(meal.time)} · ${num(meal.carbs)} g KH",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted
                    )
                }
                TextButton(onClick = onDismiss) { Text("✕") }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { onEdit(Editing.MealEdit(meal, primaryDose, false)) }) {
                    Text("Bearbeiten")
                }
                OutlinedButton(onClick = { onRepeat(meal) }) {
                    Text("Nochmal")
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { confirmDeleteMeal = true }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            }
            HorizontalDivider()

            val scrollBlocker = rememberSheetScrollBlocker()
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .nestedScroll(scrollBlocker)
                    .verticalScroll(rememberScrollState())
            ) {

                val report = reportState
                if (report == null) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(24.dp))
                    return@Column
                }

            val postExtraMeals = report.markers.filter { it.kind == TimelineMarkerKind.EXTRA_MEAL && it.minuteOffset > 0 }
            val badges = buildList {
                val quietLabel = if (report.quiet && postExtraMeals.isNotEmpty()) "Ruhig (0–3 h)" else if (report.quiet) "Ruhig" else "Mit Einfluss"
                add(quietLabel to (if (report.quiet) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant))
                if (postExtraMeals.isNotEmpty()) {
                    val label = if (postExtraMeals.size == 1) {
                        "Folge-Mahlzeit (${formatMinuteOffset(postExtraMeals.first().minuteOffset)})"
                    } else {
                        "${postExtraMeals.size} Folge-Mahlzeiten (ab ${formatMinuteOffset(postExtraMeals.first().minuteOffset)})"
                    }
                    add(label to zoneColor(Zone.HIGH).copy(alpha = 0.2f))
                }
                if (report.hasSport) add("Sport" to MaterialTheme.colorScheme.surfaceVariant)
                if (report.stacked) add("Überlagert" to MaterialTheme.colorScheme.surfaceVariant)
                report.contexts.forEach { add(it.label to MaterialTheme.colorScheme.surfaceVariant) }
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                badges.forEach { (b, bg) ->
                    Surface(color = bg, shape = RoundedCornerShape(8.dp)) {
                        Text(b, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            if (report.points.size >= 2) {
                MealDetailChart(
                    report = report,
                    unit = unit,
                    lowTarget = lowTarget,
                    highTarget = highTarget,
                    showIob = showIob,
                    showComparison = showComparison,
                    selection = chartSelection,
                    onSelect = { chartSelection = it }
                )
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = showIob, onClick = { showIob = !showIob }, label = { Text("Bolus-Wirkung (IOB)") })
                    if (report.expectedComparison != null) {
                        FilterChip(
                            selected = showComparison,
                            onClick = { showComparison = !showComparison },
                            label = { Text("Vergleich (Ø ruhig)") }
                        )
                    }
                }
            } else {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Noch keine ausreichenden Messwerte rund um diese Mahlzeit.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            val extraMarkers = report.markers.filter { it.kind != TimelineMarkerKind.MEAL }
            if (extraMarkers.isNotEmpty()) {
                val symbolPalette = mealTimelinePalette()
                Spacer(Modifier.height(6.dp))
                extraMarkers.forEach { mk ->
                    val minTxt = formatMinuteOffset(mk.minuteOffset)
                    val isSelected = chartSelection?.let { sel ->
                        sel.focusedMarker == mk ||
                            sel.focusedCluster?.markers?.contains(mk) == true ||
                            (sel.focusedCluster == null && sel.focusedMarker == null && abs(sel.minuteOffset - mk.minuteOffset) <= 5)
                    } == true
                    val isExtraMeal = mk.kind == TimelineMarkerKind.EXTRA_MEAL
                    Surface(
                        color = when {
                            isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            isExtraMeal -> zoneColor(Zone.HIGH).copy(alpha = 0.1f)
                            else -> Color.Transparent
                        },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                chartSelection = if (chartSelection?.focusedMarker == mk) null
                                else MealChartSelection(minuteOffset = mk.minuteOffset, focusedMarker = mk)
                            }
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TimelineMarkerIcon(mk.kind, symbolPalette)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "$minTxt: ${mk.label}" + (if (mk.detail.isNotBlank()) " (${mk.detail})" else ""),
                                style = small,
                                fontWeight = if (isExtraMeal || isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isExtraMeal || isSelected) MaterialTheme.colorScheme.onSurface else muted,
                                modifier = Modifier.weight(1f)
                            )
                            val followUpMeal = if (isExtraMeal && onOpenMeal != null) {
                                val targetMs = meal.time + mk.minuteOffset * 60_000L
                                journal.meals.filter { it.id != meal.id }.minByOrNull { abs(it.time - targetMs) }
                                    ?.takeIf { abs(it.time - targetMs) <= 120_000L }
                            } else null
                            if (followUpMeal != null) {
                                TextButton(onClick = { onOpenMeal?.invoke(followUpMeal) }) {
                                    Text("Öffnen ›")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            AbsorptionAnalysisCard(report, unit)
            report.timingAssessment?.let { ta ->
                Spacer(Modifier.height(8.dp))
                BolusTimingCard(ta, report)
            }

            SectionTitle("Keywerte")
            KeyMetricsGrid(report, unit)

            if (meal.note.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("Notiz: ${meal.note}", style = MaterialTheme.typography.bodyMedium, color = muted)
            }

            SectionTitle("Nährwerte & Zutaten (${report.itemBreakdowns.size})")
            NutritionSummaryBlock(report)
            Spacer(Modifier.height(6.dp))
            report.itemBreakdowns.forEach { bd ->
                val item = bd.item
                val nut = bd.nutrition
                val extras = listOfNotNull(
                    nut.sugar?.let { "Zucker ${num(it)} g" },
                    nut.fiber?.let { "Ballastst. ${num(it)} g" },
                    nut.fat?.let { "Fett ${num(it)} g" },
                    nut.protein?.let { "Eiweiß ${num(it)} g" },
                    nut.fpe?.takeIf { it >= 0.1 }?.let { "${num(it)} FPE" }
                )
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        val weightTxt = if (item.carbsOnly) "" else " (${num(item.grams)} g)"
                        Text(
                            (if (item.isPlainCarbs) "Kohlenhydrate" else item.name) + weightTxt,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        val sub = buildList {
                            add("Anteil ${bd.carbSharePct} %")
                            if (item.isEstimated) add("KH geschätzt")
                            addAll(extras)
                        }.joinToString(" · ")
                        Text(sub, style = small, color = if (item.isEstimated) MaterialTheme.colorScheme.error else muted)
                    }
                    Text("${num(item.carbs)} g KH", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                }
                HorizontalDivider()
            }

            SectionTitle("Fotos (${pictures.size})")
            if (pictures.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pictures.forEachIndexed { i, (fileName, bmp) ->
                        Box(Modifier.size(120.dp)) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Foto ${i + 1} der Mahlzeit",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(120.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { zoomFile = fileName }
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .clickable { confirmDeletePhoto = fileName }
                            ) {
                                Text(
                                    "✕",
                                    style = small,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                Text("Antippen zum Vergrößern", style = small, color = muted, modifier = Modifier.padding(top = 4.dp))
            } else {
                Text("Noch kein Foto gespeichert.", style = small, color = muted)
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val (uri, file) = vm.photos.prepareCaptureFile(meal.id, append = true)
                    pendingCaptureFile = file
                    cameraLauncher.launch(uri)
                }) { Text("+ Foto (Kamera)") }
                OutlinedButton(onClick = {
                    galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("+ Galerie") }
            }

            Spacer(Modifier.height(28.dp))
            }
        }
    }

    zoomFile?.let { fileName ->
        PhotoLightboxDialog(vm, fileName) { zoomFile = null }
    }
    if (confirmDeleteMeal) {
        AlertDialog(
            onDismissRequest = { confirmDeleteMeal = false },
            title = { Text("Mahlzeit löschen?") },
            text = { Text("„${mealTitle(meal)}“ (${num(meal.carbs)} g KH) und verknüpften Bolus endgültig entfernen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteMeal = false
                    vm.deleteMeal(meal.id, primaryDose?.id)
                    onDismiss()
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteMeal = false }) { Text("Abbrechen") } }
        )
    }
    confirmDeletePhoto?.let { fileName ->
        AlertDialog(
            onDismissRequest = { confirmDeletePhoto = null },
            title = { Text("Foto entfernen?") },
            text = { Text("Dieses Foto der Mahlzeit endgültig löschen?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeletePhoto = null
                    vm.deleteEntityPhoto(fileName)
                    vm.updateMealPhotos(meal.id)
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDeletePhoto = null }) { Text("Abbrechen") } }
        )
    }
}

internal enum class MealKeyPointKind { START, PEAK, RETURN, LOW }

internal data class MealKeyPoint(
    val id: String,
    val minuteOffset: Int,
    val mgDl: Int,
    val title: String,
    val detail: String,
    val kind: MealKeyPointKind
)

internal data class MealMarkerCluster(
    val id: String,
    val centerX: Float,
    val centerY: Float,
    val minuteOffset: Int,
    val markers: List<MealTimelineMarker>
)

internal data class MealSportBar(
    val marker: MealTimelineMarker,
    val x0: Float,
    val x1: Float,
    val centerY: Float
)

internal sealed interface MealChartHit {
    data class KeyPointHit(val point: MealKeyPoint) : MealChartHit
    data class MarkerClusterHit(val cluster: MealMarkerCluster) : MealChartHit
    data class SportBarHit(val bar: MealSportBar) : MealChartHit
}

internal data class MealChartSelection(
    val minuteOffset: Int,
    val focusedCluster: MealMarkerCluster? = null,
    val focusedKeyPoint: MealKeyPoint? = null,
    val focusedMarker: MealTimelineMarker? = null
)

internal data class MealTimelinePalette(
    val curve: Color,
    val rise: Color,
    val bolus: Color,
    val basal: Color,
    val extraMeal: Color,
    val extraBolus: Color,
    val sport: Color,
    val note: Color,
    val surface: Color,
    val primary: Color,
    val badgeBg: Color,
    val badgeText: Color
)

@Composable
private fun mealTimelinePalette(): MealTimelinePalette {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return MealTimelinePalette(
        curve = MaterialTheme.colorScheme.onSurface,
        rise = MaterialTheme.colorScheme.primary,
        bolus = MaterialTheme.colorScheme.tertiary,
        basal = if (dark) Color(0xFF4DB6AC) else Color(0xFF00796B),
        extraMeal = zoneColor(Zone.HIGH),
        extraBolus = MaterialTheme.colorScheme.secondary,
        sport = zoneColor(Zone.IN_RANGE),
        note = MaterialTheme.colorScheme.onSurfaceVariant,
        surface = MaterialTheme.colorScheme.surface,
        primary = MaterialTheme.colorScheme.primary,
        badgeBg = MaterialTheme.colorScheme.onSurfaceVariant,
        badgeText = MaterialTheme.colorScheme.surface
    )
}

internal fun formatMinuteOffset(min: Int): String = when {
    min == 0 -> "zur Mahlzeit"
    min > 0 -> if (min < 60) "+$min min" else "+${min / 60} h ${"%02d".format(min % 60)}"
    else -> {
        val a = -min
        if (a < 60) "−$a min" else "−${a / 60} h ${"%02d".format(a % 60)}"
    }
}

internal fun interpolatedGlucoseAt(points: List<Pair<Int, Int>>, minute: Int): Int? {
    if (points.isEmpty()) return null
    val exact = points.firstOrNull { it.first == minute }
    if (exact != null) return exact.second
    val idx = points.indexOfFirst { it.first > minute }.let { if (it < 0) points.size else it }
    if (idx == 0) {
        val first = points.first()
        return if (first.first - minute <= 15) first.second else null
    }
    if (idx == points.size) {
        val last = points.last()
        return if (minute - last.first <= 15) last.second else null
    }
    val p1 = points[idx - 1]
    val p2 = points[idx]
    val dt = p2.first - p1.first
    if (dt <= 0 || dt > 30) return null
    val frac = (minute - p1.first).toDouble() / dt.toDouble()
    return (p1.second + (p2.second - p1.second) * frac).roundToInt()
}

internal fun nearestPointMinute(points: List<Pair<Int, Int>>, targetMinute: Int): Int? =
    points.minByOrNull { abs(it.first - targetMinute) }?.first

internal fun clusterMealMarkers(
    markers: List<MealTimelineMarker>,
    xOf: (Int) -> Float,
    yOf: (MealTimelineMarker) -> Float,
    thresholdPx: Float
): List<MealMarkerCluster> {
    if (markers.isEmpty()) return emptyList()
    val sorted = markers.sortedWith(compareBy<MealTimelineMarker> { it.minuteOffset }.thenBy { it.kind.ordinal })
    val clusters = ArrayList<MealMarkerCluster>()
    var group = mutableListOf(sorted.first())
    var anchorX = xOf(sorted.first().minuteOffset)

    fun flush() {
        val avgMin = group.map { it.minuteOffset }.average().roundToInt()
        val id = group.joinToString("|") { "${it.minuteOffset}:${it.kind}:${it.label}" }
        clusters.add(MealMarkerCluster(id, xOf(avgMin), yOf(group.first()), avgMin, group.toList()))
    }

    for (i in 1 until sorted.size) {
        val mk = sorted[i]
        val cx = xOf(mk.minuteOffset)
        if (abs(cx - anchorX) <= thresholdPx) {
            group.add(mk)
        } else {
            flush()
            group = mutableListOf(mk)
            anchorX = cx
        }
    }
    flush()
    return clusters
}

internal fun hitTestMealChart(
    tapX: Float,
    tapY: Float,
    keyPoints: List<MealKeyPoint>,
    keyX: (MealKeyPoint) -> Float,
    keyY: (MealKeyPoint) -> Float,
    curveClusters: List<MealMarkerCluster>,
    laneClusters: List<MealMarkerCluster>,
    sportBars: List<MealSportBar>,
    reachPx: Float
): MealChartHit? {
    var bestHit: MealChartHit? = null
    var bestDist = reachPx

    for (cl in curveClusters) {
        val d = hypot(cl.centerX - tapX, cl.centerY - tapY)
        if (d <= bestDist) {
            bestDist = d
            bestHit = MealChartHit.MarkerClusterHit(cl)
        }
    }
    for (cl in laneClusters) {
        val d = hypot(cl.centerX - tapX, cl.centerY - tapY)
        if (d <= bestDist) {
            bestDist = d
            bestHit = MealChartHit.MarkerClusterHit(cl)
        }
    }
    for (bar in sportBars) {
        val clampedX = tapX.coerceIn(bar.x0, bar.x1)
        val d = hypot(clampedX - tapX, bar.centerY - tapY)
        if (d <= bestDist) {
            bestDist = d
            bestHit = MealChartHit.SportBarHit(bar)
        }
    }
    for (pt in keyPoints) {
        val d = hypot(keyX(pt) - tapX, keyY(pt) - tapY)
        if (d <= bestDist) {
            bestDist = d
            bestHit = MealChartHit.KeyPointHit(pt)
        }
    }
    return bestHit
}

internal fun markersNearMinute(
    markers: List<MealTimelineMarker>,
    minute: Int,
    windowMin: Int = 5
): List<MealTimelineMarker> = markers.filter { m ->
    val endM = m.endMinuteOffset
    if (m.kind == TimelineMarkerKind.SPORT && endM != null) {
        val lo = minOf(m.minuteOffset, endM) - windowMin
        val hi = maxOf(m.minuteOffset, endM) + windowMin
        minute in lo..hi
    } else {
        abs(m.minuteOffset - minute) <= windowMin
    }
}

internal fun keyPointsNearMinute(
    keyPoints: List<MealKeyPoint>,
    minute: Int,
    windowMin: Int = 5
): List<MealKeyPoint> = keyPoints.filter { abs(it.minuteOffset - minute) <= windowMin }

private fun iobAt(iobCurve: List<Pair<Int, Double>>, minute: Int): Double? {
    if (iobCurve.isEmpty()) return null
    val exact = iobCurve.firstOrNull { it.first == minute }
    if (exact != null) return exact.second
    val idx = iobCurve.indexOfFirst { it.first > minute }.let { if (it < 0) iobCurve.size else it }
    if (idx == 0) return if (iobCurve.first().first - minute <= 15) iobCurve.first().second else null
    if (idx == iobCurve.size) return if (minute - iobCurve.last().first <= 15) iobCurve.last().second else null
    val p1 = iobCurve[idx - 1]
    val p2 = iobCurve[idx]
    val dt = p2.first - p1.first
    if (dt <= 0) return p1.second
    return p1.second + (p2.second - p1.second) * ((minute - p1.first).toDouble() / dt)
}

private fun expectedDeltaAt(minutes: List<Int>, mid: List<Int>, targetMin: Int): Int? {
    if (minutes.size < 2 || minutes.size != mid.size) return null
    val idx = minutes.indexOfFirst { it > targetMin }.let { if (it < 0) minutes.size else it }
    if (idx == 0) return if (minutes.first() - targetMin <= 15) mid.first() else null
    if (idx == minutes.size) return if (targetMin - minutes.last() <= 15) mid.last() else null
    val m1 = minutes[idx - 1]; val m2 = minutes[idx]
    val dt = m2 - m1
    if (dt <= 0) return mid[idx - 1]
    return (mid[idx - 1] + (mid[idx] - mid[idx - 1]) * ((targetMin - m1).toDouble() / dt)).roundToInt()
}

private fun DrawScope.drawMealTimelineSymbol(
    kind: TimelineMarkerKind,
    center: Offset,
    radius: Float,
    palette: MealTimelinePalette,
    halo: Boolean = false
) {
    val outline = Stroke(width = 1.6f * (radius / 5f).coerceAtLeast(1f))
    when (kind) {
        TimelineMarkerKind.MEAL -> {
            if (halo) drawCircle(palette.surface, radius = radius + 1.8f, center = center)
            drawCircle(palette.primary, radius = radius, center = center)
        }
        TimelineMarkerKind.EXTRA_MEAL -> {
            if (halo) drawCircle(palette.surface, radius = radius + 2.0f, center = center)
            drawCircle(palette.extraMeal, radius = radius, center = center)
        }
        TimelineMarkerKind.BOLUS -> {
            val h = radius * 1.15f
            val w = radius * 1.05f
            if (halo) {
                val bg = Path().apply {
                    moveTo(center.x, center.y - h - 2f)
                    lineTo(center.x + w + 2.2f, center.y + h + 1.5f)
                    lineTo(center.x - w - 2.2f, center.y + h + 1.5f)
                    close()
                }
                drawPath(bg, palette.surface)
            }
            val tri = Path().apply {
                moveTo(center.x, center.y - h)
                lineTo(center.x + w, center.y + h)
                lineTo(center.x - w, center.y + h)
                close()
            }
            drawPath(tri, palette.bolus)
        }
        TimelineMarkerKind.EXTRA_BOLUS -> {
            val h = radius * 1.1f
            val w = radius * 1.0f
            val tri = Path().apply {
                moveTo(center.x, center.y - h)
                lineTo(center.x + w, center.y + h)
                lineTo(center.x - w, center.y + h)
                close()
            }
            drawPath(tri, palette.surface)
            drawPath(tri, palette.extraBolus, style = outline)
        }
        TimelineMarkerKind.BASAL -> {
            val half = radius * 0.92f
            if (halo) {
                drawRect(
                    palette.surface,
                    topLeft = Offset(center.x - half - 1.8f, center.y - half - 1.8f),
                    size = Size((half + 1.8f) * 2f, (half + 1.8f) * 2f)
                )
            }
            drawRect(
                palette.basal,
                topLeft = Offset(center.x - half, center.y - half),
                size = Size(half * 2f, half * 2f)
            )
        }
        TimelineMarkerKind.NOTE -> {
            val d = radius * 1.05f
            val diamond = Path().apply {
                moveTo(center.x, center.y - d)
                lineTo(center.x + d, center.y)
                lineTo(center.x, center.y + d)
                lineTo(center.x - d, center.y)
                close()
            }
            if (halo) drawPath(diamond, palette.surface, style = Stroke(width = outline.width + 2.5f))
            drawPath(diamond, palette.note)
        }
        TimelineMarkerKind.SPORT -> {
            val barH = radius * 0.9f
            drawRoundRect(
                palette.sport,
                topLeft = Offset(center.x - radius * 1.35f, center.y - barH / 2f),
                size = Size(radius * 2.7f, barH),
                cornerRadius = CornerRadius(barH / 2f, barH / 2f)
            )
        }
    }
}

@Composable
private fun TimelineMarkerIcon(kind: TimelineMarkerKind, palette: MealTimelinePalette) {
    Canvas(Modifier.size(14.dp)) {
        drawMealTimelineSymbol(kind, Offset(size.width / 2f, size.height / 2f), 4.6.dp.toPx(), palette)
    }
}

@Composable
private fun MealLegendItem(kind: TimelineMarkerKind?, label: String, palette: MealTimelinePalette, customColor: Color? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(14.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            if (kind != null) {
                drawMealTimelineSymbol(kind, Offset(cx, cy), 4.2.dp.toPx(), palette)
            } else if (customColor != null) {
                drawLine(customColor, Offset(1.dp.toPx(), cy), Offset(size.width - 1.dp.toPx(), cy), strokeWidth = 2.4.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MealDetailChart(
    report: MealDetailReport,
    unit: GlucoseUnit,
    lowTarget: Int,
    highTarget: Int,
    showIob: Boolean,
    showComparison: Boolean,
    selection: MealChartSelection?,
    onSelect: (MealChartSelection?) -> Unit
) {
    val palette = mealTimelinePalette()
    val lineColor = palette.curve
    val baselineColor = palette.note
    val primary = palette.primary
    val tertiary = palette.bolus
    val secondary = palette.extraBolus
    val warnColor = zoneColor(Zone.HIGH)
    val lowAlertColor = zoneColor(Zone.LOW)
    val sportColor = palette.sport
    val extraMealColor = palette.extraMeal
    val speedColor = when (report.absorptionSpeed) {
        AbsorptionSpeed.FAST -> warnColor
        AbsorptionSpeed.MEDIUM -> primary
        AbsorptionSpeed.SLOW -> tertiary
        AbsorptionSpeed.FLAT, AbsorptionSpeed.PENDING -> baselineColor
    }
    val zoneInRangeColor = zoneColor(Zone.IN_RANGE)
    val textArgb = baselineColor.toArgb()
    val speedArgb = speedColor.toArgb()
    val extraMealArgb = extraMealColor.toArgb()
    val primaryArgb = primary.toArgb()
    val badgePaint = remember(palette.badgeText) {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            color = palette.badgeText.toArgb()
        }
    }

    val leadMin = report.leadMin
    val startMgDl = report.startMgDl
    val peakMgDl = report.peakMgDl
    val peakMinute = report.peakMinute
    val peakDelta = report.peakDelta
    val lowMgDl = report.lowMgDl
    val lowMinute = report.lowMinute
    val lowDelta = report.lowDelta
    val onsetMinute = report.onsetMinute
    val returnMin = report.returnToBaselineMinute
    val expected = if (showComparison) report.expectedComparison else null

    val minX = minOf(-30, leadMin?.let { (-it - 10).coerceAtLeast(-45) } ?: -30)
    val maxX = 360

    val allVals = buildList {
        report.points.forEach { add(it.second) }
        add(lowTarget)
        add(highTarget)
        if (expected != null && startMgDl != null) {
            expected.lo.forEach { add(startMgDl + it) }
            expected.hi.forEach { add(startMgDl + it) }
        }
    }
    val minY = (allVals.minOrNull() ?: 60) - 12
    val maxY = maxOf((allVals.maxOrNull() ?: 200) + 18, minY + 40)
    val midTarget = (lowTarget + highTarget) / 2

    val keyPoints = remember(report, unit, lowTarget) {
        buildList {
            if (peakMgDl != null && peakMinute != null && peakDelta != null) {
                add(MealKeyPoint("peak", peakMinute, peakMgDl, "Maximum", "${formatDelta(peakDelta, unit)} → ${formatGlucose(peakMgDl, unit)} ($peakMinute min)", MealKeyPointKind.PEAK))
            }
            if (lowMgDl != null && lowMinute != null && lowDelta != null && (lowDelta <= -15 || lowMgDl < lowTarget)) {
                add(MealKeyPoint("low", lowMinute, lowMgDl, "Tiefpunkt (Nadir)", "${formatDelta(lowDelta, unit)} → ${formatGlucose(lowMgDl, unit)} ($lowMinute min)", MealKeyPointKind.LOW))
            }
            if (returnMin != null && startMgDl != null) {
                val retMg = interpolatedGlucoseAt(report.points, returnMin) ?: startMgDl
                add(MealKeyPoint("return", returnMin, retMg, "Abgebaut (≈Start)", "${formatGlucose(retMg, unit)} ${unitLabel(unit)} nach $returnMin min", MealKeyPointKind.RETURN))
            }
            if (startMgDl != null) {
                add(MealKeyPoint("start", 0, startMgDl, "Startwert (Mahlzeit)", "${formatGlucose(startMgDl, unit)} ${unitLabel(unit)}", MealKeyPointKind.START))
            }
        }
    }

    val chartHeight = 244.dp
    val density = LocalDensity.current

    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val totalW = with(density) { maxWidth.toPx() }
            val totalH = with(density) { chartHeight.toPx() }
            val left = with(density) { 46.dp.toPx() }
            val right = (totalW - with(density) { 10.dp.toPx() }).coerceAtLeast(left + 1f)
            val top = with(density) { 24.dp.toPx() }
            val plotBottom = (totalH - with(density) { 46.dp.toPx() }).coerceAtLeast(top + 40f)
            val plotW = (right - left).coerceAtLeast(1f)
            val plotH = (plotBottom - top).coerceAtLeast(1f)

            fun x(m: Int): Float = left + plotW * (m - minX).toFloat() / (maxX - minX).toFloat()
            fun y(v: Int): Float = (plotBottom - plotH * (v - minY).toFloat() / (maxY - minY).toFloat()).coerceIn(top, plotBottom)
            fun minuteAtX(px: Float): Int = (minX + ((px - left) / plotW).coerceIn(0f, 1f) * (maxX - minX)).roundToInt()

            val insulinY = plotBottom + with(density) { 11.dp.toPx() }
            val sportY = plotBottom + with(density) { 23.dp.toPx() }
            val clusterThreshold = with(density) { 12.dp.toPx() }

            val curveClusters = remember(report.markers, totalW, minX, minY, maxY) {
                clusterMealMarkers(
                    markers = report.markers.filter { it.kind == TimelineMarkerKind.EXTRA_MEAL },
                    xOf = { x(it).coerceIn(left, right) },
                    yOf = { m -> y(interpolatedGlucoseAt(report.points, m.minuteOffset) ?: startMgDl ?: midTarget) },
                    thresholdPx = clusterThreshold
                )
            }
            val laneClusters = remember(report.markers, totalW, totalH, minX) {
                clusterMealMarkers(
                    markers = report.markers.filter {
                        it.kind == TimelineMarkerKind.BOLUS ||
                            it.kind == TimelineMarkerKind.EXTRA_BOLUS ||
                            it.kind == TimelineMarkerKind.BASAL ||
                            it.kind == TimelineMarkerKind.NOTE
                    },
                    xOf = { x(it).coerceIn(left, right) },
                    yOf = { insulinY },
                    thresholdPx = clusterThreshold
                )
            }
            val sportBars = remember(report.markers, totalW, totalH, minX) {
                val minBarW = with(density) { 10.dp.toPx() }
                report.markers.filter { it.kind == TimelineMarkerKind.SPORT }.map { mk ->
                    val x0 = x(mk.minuteOffset).coerceIn(left, right)
                    val rawEnd = mk.endMinuteOffset?.let { x(it).coerceIn(left, right) } ?: x0
                    MealSportBar(mk, x0, maxOf(rawEnd, x0 + minBarW).coerceAtMost(right), sportY)
                }
            }

            val selectionState by rememberUpdatedState(selection)
            val onSelectState by rememberUpdatedState(onSelect)
            val keyPointsState by rememberUpdatedState(keyPoints)
            val curveClustersState by rememberUpdatedState(curveClusters)
            val laneClustersState by rememberUpdatedState(laneClusters)
            val sportBarsState by rememberUpdatedState(sportBars)
            val leftState by rememberUpdatedState(left)
            val rightState by rememberUpdatedState(right)
            val plotWState by rememberUpdatedState(plotW)
            val plotHState by rememberUpdatedState(plotH)
            val topState by rememberUpdatedState(top)
            val plotBottomState by rememberUpdatedState(plotBottom)
            val reachPx = with(density) { 26.dp.toPx() }
            val reTapPx = with(density) { 12.dp.toPx() }

            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(chartHeight)
                    .pointerInput(report, minY, maxY, minX) {
                        val slop = viewConfiguration.touchSlop
                        fun xCur(m: Int): Float = leftState + plotWState * (m - minX).toFloat() / (maxX - minX).toFloat()
                        fun yCur(v: Int): Float = (plotBottomState - plotHState * (v - minY).toFloat() / (maxY - minY).toFloat()).coerceIn(topState, plotBottomState)
                        fun minAt(px: Float): Int = (minX + ((px - leftState) / plotWState).coerceIn(0f, 1f) * (maxX - minX)).roundToInt()

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var horizontal = false
                            var moved = false
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) {
                                    if (!moved) {
                                        val tap = down.position
                                        val hit = hitTestMealChart(
                                            tapX = tap.x,
                                            tapY = tap.y,
                                            keyPoints = keyPointsState,
                                            keyX = { xCur(it.minuteOffset).coerceIn(leftState, rightState) },
                                            keyY = { yCur(it.mgDl) },
                                            curveClusters = curveClustersState,
                                            laneClusters = laneClustersState,
                                            sportBars = sportBarsState,
                                            reachPx = reachPx
                                        )
                                        val cur = selectionState
                                        when (hit) {
                                            is MealChartHit.MarkerClusterHit -> {
                                                onSelectState(
                                                    if (cur?.focusedCluster?.id == hit.cluster.id) null
                                                    else MealChartSelection(hit.cluster.minuteOffset, focusedCluster = hit.cluster)
                                                )
                                            }
                                            is MealChartHit.SportBarHit -> {
                                                onSelectState(
                                                    if (cur?.focusedMarker == hit.bar.marker) null
                                                    else MealChartSelection(hit.bar.marker.minuteOffset, focusedMarker = hit.bar.marker)
                                                )
                                            }
                                            is MealChartHit.KeyPointHit -> {
                                                onSelectState(
                                                    if (cur?.focusedKeyPoint?.id == hit.point.id) null
                                                    else MealChartSelection(hit.point.minuteOffset, focusedKeyPoint = hit.point)
                                                )
                                            }
                                            null -> if (tap.x in (leftState - 12f)..(rightState + 12f)) {
                                                val snapMin = nearestPointMinute(report.points, minAt(tap.x))
                                                if (snapMin != null) {
                                                    val alreadyPureSame = cur != null &&
                                                        cur.focusedCluster == null &&
                                                        cur.focusedKeyPoint == null &&
                                                        cur.focusedMarker == null &&
                                                        abs(xCur(cur.minuteOffset) - tap.x) <= reTapPx
                                                    onSelectState(if (alreadyPureSame) null else MealChartSelection(snapMin))
                                                }
                                            }
                                        }
                                    }
                                    break
                                }
                                val dx = abs(ch.position.x - down.position.x)
                                val dy = abs(ch.position.y - down.position.y)
                                if (!moved && (dx > slop || dy > slop)) {
                                    moved = true
                                    horizontal = dx >= dy
                                    if (!horizontal) break
                                }
                                if (moved && horizontal) {
                                    ch.consume()
                                    nearestPointMinute(report.points, minAt(ch.position.x))?.let { snapMin ->
                                        onSelectState(MealChartSelection(snapMin))
                                    }
                                }
                            }
                        }
                    }
            ) {
                val firstPostExtra = report.markers
                    .filter { it.kind == TimelineMarkerKind.EXTRA_MEAL && it.minuteOffset > 0 }
                    .minByOrNull { it.minuteOffset }

                // Zielbereich & Einfluss-Tönung ab erster Folge-Mahlzeit
                val yHi = y(highTarget)
                val yLo = y(lowTarget)
                drawRect(
                    color = zoneInRangeColor.copy(alpha = 0.13f),
                    topLeft = Offset(left, yHi),
                    size = Size(plotW, (yLo - yHi).coerceAtLeast(2f))
                )
                if (firstPostExtra != null) {
                    val xExtraStart = x(firstPostExtra.minuteOffset).coerceIn(left, right)
                    drawRect(
                        color = extraMealColor.copy(alpha = 0.07f),
                        topLeft = Offset(xExtraStart, top),
                        size = Size((right - xExtraStart).coerceAtLeast(0f), plotH)
                    )
                }

                // SEA-Spanne (Bolus -> Mahlzeit t=0)
                if (leadMin != null && leadMin != 0) {
                    val bolusMin = (-leadMin).coerceIn(minX, maxX)
                    val xA = minOf(x(bolusMin), x(0))
                    val xB = maxOf(x(bolusMin), x(0))
                    drawRect(
                        color = tertiary.copy(alpha = 0.14f),
                        topLeft = Offset(xA, top),
                        size = Size((xB - xA).coerceAtLeast(2f), plotH)
                    )
                    drawLine(
                        color = tertiary.copy(alpha = 0.8f),
                        start = Offset(x(bolusMin), top),
                        end = Offset(x(bolusMin), plotBottom),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                    )
                }

                // Essen t=0 & Trennlinie zur unteren Marker-Spur
                drawLine(
                    color = baselineColor.copy(alpha = 0.65f),
                    start = Offset(x(0), top),
                    end = Offset(x(0), plotBottom),
                    strokeWidth = 1.5.dp.toPx()
                )
                drawLine(
                    color = baselineColor.copy(alpha = 0.35f),
                    start = Offset(left, plotBottom),
                    end = Offset(right, plotBottom),
                    strokeWidth = 1.dp.toPx()
                )

                // Stunden-Raster
                for (h in 1..6) {
                    val xh = x(h * 60)
                    drawLine(
                        color = baselineColor.copy(alpha = 0.18f),
                        start = Offset(xh, top),
                        end = Offset(xh, plotBottom),
                        strokeWidth = 1f
                    )
                }

                // Gestrichelte Linien für weitere Mahlzeiten im Verlauf
                for (cl in curveClusters) {
                    drawLine(
                        color = extraMealColor.copy(alpha = 0.78f),
                        start = Offset(cl.centerX, top),
                        end = Offset(cl.centerX, plotBottom),
                        strokeWidth = 1.4.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 5f))
                    )
                }

                // Startwert-Referenzlinie + positive Fläche (iAUC)
                if (startMgDl != null) {
                    val y0 = y(startMgDl)
                    drawLine(
                        color = baselineColor.copy(alpha = 0.55f),
                        start = Offset(left, y0),
                        end = Offset(right, y0),
                        strokeWidth = 1.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                    )
                    val post = report.points.filter { it.first >= 0 }
                    if (post.size >= 2) {
                        val areaPath = Path().apply {
                            moveTo(x(post.first().first), y0)
                            post.forEach { (m, v) -> lineTo(x(m), y(maxOf(startMgDl, v))) }
                            lineTo(x(post.last().first), y0)
                            close()
                        }
                        drawPath(areaPath, primary.copy(alpha = 0.12f))
                    }
                }

                clipRect(left, top, right, plotBottom) {
                    // Vergleichskurve (ruhiger Durchschnitt)
                    if (expected != null && startMgDl != null && expected.minutes.size >= 2) {
                        val band = Path().apply {
                            expected.minutes.forEachIndexed { idx, m ->
                                val px = x(m); val py = y(startMgDl + expected.hi[idx])
                                if (idx == 0) moveTo(px, py) else lineTo(px, py)
                            }
                            for (idx in expected.minutes.lastIndex downTo 0) {
                                lineTo(x(expected.minutes[idx]), y(startMgDl + expected.lo[idx]))
                            }
                            close()
                        }
                        drawPath(band, tertiary.copy(alpha = 0.12f))
                        val med = Path().apply {
                            expected.minutes.forEachIndexed { idx, m ->
                                val px = x(m); val py = y(startMgDl + expected.mid[idx])
                                if (idx == 0) moveTo(px, py) else lineTo(px, py)
                            }
                        }
                        drawPath(
                            med,
                            tertiary.copy(alpha = 0.7f),
                            style = Stroke(width = 1.6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 5f)))
                        )
                    }

                    // IOB-Verlauf am unteren Rand
                    val iobPts = report.iobCurve
                    val maxIob = iobPts.maxOfOrNull { it.second } ?: 0.0
                    if (showIob && maxIob > 0.1 && iobPts.size >= 2) {
                        val maxIobPx = plotH * 0.28f
                        val fillPath = Path().apply {
                            moveTo(x(iobPts.first().first), plotBottom)
                            iobPts.forEach { (m, u) -> lineTo(x(m), plotBottom - maxIobPx * (u / maxIob).toFloat()) }
                            lineTo(x(iobPts.last().first), plotBottom)
                            close()
                        }
                        drawPath(fillPath, secondary.copy(alpha = 0.18f))
                        val strokePath = Path().apply {
                            iobPts.forEachIndexed { idx, (m, u) ->
                                val px = x(m); val py = plotBottom - maxIobPx * (u / maxIob).toFloat()
                                if (idx == 0) moveTo(px, py) else lineTo(px, py)
                            }
                        }
                        drawPath(strokePath, secondary.copy(alpha = 0.55f), style = Stroke(width = 1.3.dp.toPx()))
                    }

                    // CGM-Kurve (Gaps > 30 min unterbrechen statt falsch interpolieren)
                    val curve = Path().apply {
                        report.points.forEachIndexed { idx, (m, v) ->
                            val px = x(m); val py = y(v)
                            val prevM = if (idx > 0) report.points[idx - 1].first else m
                            if (idx == 0 || m - prevM > 30) moveTo(px, py) else lineTo(px, py)
                        }
                    }
                    drawPath(
                        curve,
                        lineColor,
                        style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )

                    // Hervorhebung der Anstiegsphase (GI-Indikator)
                    if (onsetMinute != null && peakMinute != null && peakMinute > onsetMinute) {
                        val risePts = report.points.filter { it.first in onsetMinute..peakMinute }
                        if (risePts.size >= 2) {
                            val risePath = Path().apply {
                                risePts.forEachIndexed { idx, (m, v) ->
                                    val px = x(m); val py = y(v)
                                    val prevM = if (idx > 0) risePts[idx - 1].first else m
                                    if (idx == 0 || m - prevM > 30) moveTo(px, py) else lineTo(px, py)
                                }
                            }
                            drawPath(
                                risePath,
                                speedColor,
                                style = Stroke(width = 3.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    }
                }

                // Sport-Balken in der untersten Eventspur
                for (bar in sportBars) {
                    val isSel = selection?.focusedMarker == bar.marker ||
                        (selection != null && selection.focusedCluster == null && selection.focusedKeyPoint == null &&
                            bar.marker in markersNearMinute(listOf(bar.marker), selection.minuteOffset, 5))
                    val barH = (if (isSel) 7.dp else 5.dp).toPx()
                    if (isSel) {
                        drawRoundRect(
                            sportColor.copy(alpha = 0.3f),
                            topLeft = Offset(bar.x0 - 2.dp.toPx(), bar.centerY - barH / 2f - 2.dp.toPx()),
                            size = Size((bar.x1 - bar.x0) + 4.dp.toPx(), barH + 4.dp.toPx()),
                            cornerRadius = CornerRadius((barH + 4.dp.toPx()) / 2f, (barH + 4.dp.toPx()) / 2f)
                        )
                    }
                    drawRoundRect(
                        sportColor,
                        topLeft = Offset(bar.x0, bar.centerY - barH / 2f),
                        size = Size((bar.x1 - bar.x0).coerceAtLeast(4.dp.toPx()), barH),
                        cornerRadius = CornerRadius(barH / 2f, barH / 2f)
                    )
                }

                // Untere Event-Cluster (Bolus, weiterer Bolus, Notiz)
                val badgeR = 5.4.dp.toPx()
                badgePaint.textSize = 8.2.sp.toPx()
                val fm = badgePaint.fontMetrics
                for (cl in laneClusters) {
                    val lead = cl.markers.first()
                    val center = Offset(cl.centerX, cl.centerY)
                    val isSel = selection?.focusedCluster?.id == cl.id ||
                        (selection?.focusedMarker != null && selection.focusedMarker in cl.markers)
                    val r = (if (isSel) 6.2.dp else 4.8.dp).toPx()
                    if (isSel) {
                        drawCircle(
                            primary.copy(alpha = 0.55f),
                            radius = r + 3.5.dp.toPx(),
                            center = center,
                            style = Stroke(width = 1.6.dp.toPx())
                        )
                    }
                    drawMealTimelineSymbol(lead.kind, center, r, palette, halo = true)
                    if (cl.markers.size >= 2) {
                        val bx = (center.x + r * 0.95f).coerceIn(left + badgeR, right - badgeR)
                        val by = center.y - r * 0.7f
                        drawCircle(palette.surface, radius = badgeR + 1.2.dp.toPx(), center = Offset(bx, by))
                        drawCircle(palette.badgeBg, radius = badgeR, center = Offset(bx, by))
                        val cnt = if (cl.markers.size > 9) "9+" else cl.markers.size.toString()
                        drawContext.canvas.nativeCanvas.drawText(cnt, bx, by - (fm.ascent + fm.descent) / 2f, badgePaint)
                    }
                }

                // Folge-Mahlzeiten direkt auf der Glukose-Kurve (wie in HeuteUi)
                for (cl in curveClusters) {
                    val center = Offset(cl.centerX, cl.centerY)
                    val isSel = selection?.focusedCluster?.id == cl.id ||
                        (selection?.focusedMarker != null && selection.focusedMarker in cl.markers) ||
                        (selection != null && selection.focusedCluster == null && selection.focusedKeyPoint == null &&
                            abs(selection.minuteOffset - cl.minuteOffset) <= 5)
                    val r = (if (isSel) 7.dp else 5.5.dp).toPx()
                    if (isSel) {
                        drawCircle(
                            extraMealColor.copy(alpha = 0.55f),
                            radius = r + 3.5.dp.toPx(),
                            center = center,
                            style = Stroke(width = 1.8.dp.toPx())
                        )
                    }
                    drawMealTimelineSymbol(TimelineMarkerKind.EXTRA_MEAL, center, r, palette, halo = true)
                    if (cl.markers.size >= 2) {
                        val bx = (center.x + r * 0.9f).coerceIn(left + badgeR, right - badgeR)
                        val by = (center.y - r * 0.9f).coerceIn(top + badgeR, plotBottom - badgeR)
                        drawCircle(palette.surface, radius = badgeR + 1.2.dp.toPx(), center = Offset(bx, by))
                        drawCircle(palette.badgeBg, radius = badgeR, center = Offset(bx, by))
                        val cnt = if (cl.markers.size > 9) "9+" else cl.markers.size.toString()
                        drawContext.canvas.nativeCanvas.drawText(cnt, bx, by - (fm.ascent + fm.descent) / 2f, badgePaint)
                    }
                }

                // Beschriftungen & Keypunkte
                val labelPaint = Paint().apply {
                    isAntiAlias = true
                    textSize = 10.sp.toPx()
                    color = textArgb
                }
                val speedPaint = Paint().apply {
                    isAntiAlias = true
                    textSize = 10.sp.toPx()
                    color = speedArgb
                    isFakeBoldText = true
                }
                val extraMealPaint = Paint().apply {
                    isAntiAlias = true
                    textSize = 9.5.sp.toPx()
                    color = extraMealArgb
                    isFakeBoldText = true
                }

                drawContext.canvas.nativeCanvas.drawText(formatGlucose(highTarget, unit), 2.dp.toPx(), yHi + 3.dp.toPx(), labelPaint)
                drawContext.canvas.nativeCanvas.drawText(formatGlucose(lowTarget, unit), 2.dp.toPx(), yLo + 3.dp.toPx(), labelPaint)

                listOf(0, 60, 120, 180, 240, 300, 360).forEach { m ->
                    val lbl = if (m == 0) "0" else "${m / 60}h"
                    val wLbl = labelPaint.measureText(lbl)
                    val xPos = (x(m) - wLbl / 2f).coerceIn(left, right - wLbl)
                    drawContext.canvas.nativeCanvas.drawText(lbl, xPos, size.height - 4.dp.toPx(), labelPaint)
                }

                val occupiedTopRanges = ArrayList<Pair<Float, Float>>()

                keyPoints.forEach { pt ->
                    val kx = x(pt.minuteOffset).coerceIn(left, right)
                    val ky = y(pt.mgDl)
                    val kpSelected = selection?.focusedKeyPoint?.id == pt.id
                    if (kpSelected) {
                        drawCircle(primary.copy(alpha = 0.55f), radius = 8.dp.toPx(), center = Offset(kx, ky), style = Stroke(width = 1.8.dp.toPx()))
                    }
                    when (pt.kind) {
                        MealKeyPointKind.PEAK -> {
                            drawCircle(speedColor, radius = 4.5.dp.toPx(), center = Offset(kx, ky))
                            val lbl = "Max ${formatDelta(peakDelta ?: 0, unit)} (${pt.minuteOffset}m)"
                            val wLbl = speedPaint.measureText(lbl)
                            val padLbl = 5.dp.toPx()
                            val tx = if (kx + padLbl + wLbl > right) (kx - wLbl - padLbl).coerceAtLeast(left) else kx + padLbl
                            val ty = if (ky < top + 14.dp.toPx()) ky + 13.dp.toPx() else ky - 6.dp.toPx()
                            drawContext.canvas.nativeCanvas.drawText(lbl, tx, ty, speedPaint)
                            if (ty <= top + 18.dp.toPx()) occupiedTopRanges.add(tx to (tx + wLbl))
                        }
                        MealKeyPointKind.LOW -> {
                            drawCircle(lowAlertColor, radius = 4.dp.toPx(), center = Offset(kx, ky))
                            val lowLbl = "Tief ${formatGlucose(pt.mgDl, unit)}"
                            val wLbl = labelPaint.measureText(lowLbl)
                            val padLbl = 5.dp.toPx()
                            val tx = if (kx + padLbl + wLbl > right) (kx - wLbl - padLbl).coerceAtLeast(left) else kx + padLbl
                            drawContext.canvas.nativeCanvas.drawText(lowLbl, tx, (ky + 11.dp.toPx()).coerceAtMost(plotBottom - 3.dp.toPx()), labelPaint)
                        }
                        MealKeyPointKind.RETURN -> {
                            drawCircle(primary, radius = 4.dp.toPx(), center = Offset(kx, ky))
                            val retLbl = "≈Start ${pt.minuteOffset}m"
                            val wLbl = labelPaint.measureText(retLbl)
                            val padLbl = 4.dp.toPx()
                            val tx = if (kx + padLbl + wLbl > right) (kx - wLbl - padLbl).coerceAtLeast(left) else kx + padLbl
                            val ty = (ky - 6.dp.toPx()).coerceAtLeast(top + 10.dp.toPx())
                            drawContext.canvas.nativeCanvas.drawText(retLbl, tx, ty, labelPaint)
                            if (ty <= top + 18.dp.toPx()) occupiedTopRanges.add(tx to (tx + wLbl))
                        }
                        MealKeyPointKind.START -> Unit
                    }
                }

                if (leadMin != null && leadMin != 0) {
                    val seaLabel = if (leadMin > 0) "SEA ${leadMin}m" else "+${-leadMin}m"
                    val bolusMin = (-leadMin).coerceIn(minX, maxX)
                    val wSea = labelPaint.measureText(seaLabel)
                    val seaX = (maxOf(x(0), x(bolusMin)) + 6.dp.toPx()).coerceAtMost(right - wSea)
                    drawContext.canvas.nativeCanvas.drawText(seaLabel, seaX, top + 10.dp.toPx(), labelPaint)
                    occupiedTopRanges.add(seaX to (seaX + wSea))
                }

                // Kompakte Pillen für Folge-Mahlzeiten am oberen Rand ihrer Linie
                for (cl in curveClusters) {
                    val leadMk = cl.markers.first()
                    val shortCarb = leadMk.detail.removeSuffix(" KH").trim().ifEmpty { leadMk.label.take(10) }
                    val pillText = if (cl.markers.size > 1) "+$shortCarb (${cl.markers.size}×)" else "+$shortCarb"
                    val tw = extraMealPaint.measureText(pillText)
                    val hPad = 4.5.dp.toPx()
                    val boxW = tw + 2f * hPad
                    val boxH = 13.5.dp.toPx()
                    val preferredRightX = cl.centerX + 3.dp.toPx()
                    val boxX = if (preferredRightX + boxW <= right) preferredRightX else (cl.centerX - 3.dp.toPx() - boxW).coerceAtLeast(left)
                    val overlapsRow1 = occupiedTopRanges.any { (a, b) -> boxX <= b + 4.dp.toPx() && boxX + boxW >= a - 4.dp.toPx() }
                    val boxY = if (overlapsRow1) top + 17.dp.toPx() else top + 2.dp.toPx()
                    if (!overlapsRow1) occupiedTopRanges.add(boxX to (boxX + boxW))

                    drawRoundRect(
                        color = palette.surface.copy(alpha = 0.92f),
                        topLeft = Offset(boxX, boxY),
                        size = Size(boxW, boxH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawRoundRect(
                        color = extraMealColor.copy(alpha = 0.2f),
                        topLeft = Offset(boxX, boxY),
                        size = Size(boxW, boxH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawRoundRect(
                        color = extraMealColor.copy(alpha = 0.85f),
                        topLeft = Offset(boxX, boxY),
                        size = Size(boxW, boxH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        style = Stroke(width = 0.9.dp.toPx())
                    )
                    drawContext.canvas.nativeCanvas.drawText(pillText, boxX + hPad, boxY + boxH - 3.2.dp.toPx(), extraMealPaint)
                }

                // Interaktiver vertikaler Cursor + schwebende Wert-Pille im reservierten oberen Streifen
                if (selection != null) {
                    val sx = x(selection.minuteOffset).coerceIn(left, right)
                    drawLine(
                        color = primary.copy(alpha = 0.85f),
                        start = Offset(sx, top - 4.dp.toPx()),
                        end = Offset(sx, size.height - 15.dp.toPx()),
                        strokeWidth = 1.4.dp.toPx()
                    )
                    val sVal = interpolatedGlucoseAt(report.points, selection.minuteOffset)
                    if (sVal != null) {
                        val sy = y(sVal)
                        drawCircle(palette.surface, radius = 6.8.dp.toPx(), center = Offset(sx, sy))
                        drawCircle(primary, radius = 5.dp.toPx(), center = Offset(sx, sy))
                    }
                    val cursorTime = clock(report.meal.time + selection.minuteOffset * 60_000L)
                    val cursorValTxt = sVal?.let { v ->
                        val d = startMgDl?.let { " (${formatDelta(v - it, unit)})" }.orEmpty()
                        " · ${formatGlucose(v, unit)}$d"
                    } ?: " · ${formatMinuteOffset(selection.minuteOffset)}"
                    val pillTxt = cursorTime + cursorValTxt
                    val pillPaint = Paint().apply {
                        isAntiAlias = true
                        textSize = 10.sp.toPx()
                        color = primaryArgb
                        isFakeBoldText = true
                    }
                    val pTw = pillPaint.measureText(pillTxt)
                    val pPadX = 6.dp.toPx()
                    val pW = (pTw + 2f * pPadX).coerceAtMost(right - left)
                    val pH = 16.dp.toPx()
                    val pX = (sx - pW / 2f).coerceIn(left, (right - pW).coerceAtLeast(left))
                    val pY = 2.dp.toPx()
                    drawRoundRect(
                        color = palette.surface,
                        topLeft = Offset(pX, pY),
                        size = Size(pW, pH),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                    )
                    drawRoundRect(
                        color = primary,
                        topLeft = Offset(pX, pY),
                        size = Size(pW, pH),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                        style = Stroke(width = 1.1.dp.toPx())
                    )
                    drawContext.canvas.nativeCanvas.drawText(pillTxt, pX + pPadX, pY + pH - 4.2.dp.toPx(), pillPaint)
                }
            }
        }

        if (selection != null) {
            Spacer(Modifier.height(6.dp))
            MealDetailTooltipCard(
                report = report,
                selection = selection,
                keyPoints = keyPoints,
                unit = unit,
                showIob = showIob,
                expected = expected,
                palette = palette,
                onClose = { onSelect(null) }
            )
        }

        Spacer(Modifier.height(6.dp))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MealLegendItem(null, "Kurve", palette, customColor = lineColor)
            if (onsetMinute != null) MealLegendItem(null, "Anstieg (GI)", palette, customColor = speedColor)
            if (report.markers.any { it.kind == TimelineMarkerKind.BOLUS }) MealLegendItem(TimelineMarkerKind.BOLUS, "Bolus", palette)
            if (report.markers.any { it.kind == TimelineMarkerKind.EXTRA_MEAL }) MealLegendItem(TimelineMarkerKind.EXTRA_MEAL, "Folge-Mahlzeit", palette)
            if (report.markers.any { it.kind == TimelineMarkerKind.EXTRA_BOLUS }) MealLegendItem(TimelineMarkerKind.EXTRA_BOLUS, "Weiterer Bolus", palette)
            if (report.markers.any { it.kind == TimelineMarkerKind.BASAL }) MealLegendItem(TimelineMarkerKind.BASAL, "Basal", palette)
            if (report.markers.any { it.kind == TimelineMarkerKind.SPORT }) MealLegendItem(TimelineMarkerKind.SPORT, "Sport", palette)
            if (report.markers.any { it.kind == TimelineMarkerKind.NOTE }) MealLegendItem(TimelineMarkerKind.NOTE, "Notiz", palette)
            if (showIob && report.iobCurve.any { it.second > 0.1 }) MealLegendItem(null, "IOB", palette, customColor = secondary)
            if (expected != null) MealLegendItem(null, "Ø ruhig", palette, customColor = tertiary)
        }
        if (selection == null) {
            Text(
                "Antippen oder wischen im Graphen für Werte & Details",
                style = MaterialTheme.typography.labelSmall,
                color = baselineColor,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun MealDetailTooltipCard(
    report: MealDetailReport,
    selection: MealChartSelection,
    keyPoints: List<MealKeyPoint>,
    unit: GlucoseUnit,
    showIob: Boolean,
    expected: de.glucobridge.domain.Reaction?,
    palette: MealTimelinePalette,
    onClose: () -> Unit
) {
    val start = report.startMgDl
    val selMin = selection.minuteOffset
    val selVal = interpolatedGlucoseAt(report.points, selMin)
    val iob = if (showIob) iobAt(report.iobCurve, selMin)?.takeIf { it >= 0.05 } else null
    val expDelta = expected?.let { expectedDeltaAt(it.minutes, it.mid, selMin) }

    val matchingKeyPoints = if (selection.focusedKeyPoint != null) {
        listOf(selection.focusedKeyPoint)
    } else {
        keyPointsNearMinute(keyPoints, selMin)
    }
    val matchingMarkers = when {
        selection.focusedCluster != null ->
            (selection.focusedCluster.markers + markersNearMinute(report.markers, selection.focusedCluster.minuteOffset, windowMin = 2)).distinct()
        selection.focusedMarker != null ->
            (listOf(selection.focusedMarker) + markersNearMinute(report.markers, selection.focusedMarker.minuteOffset, windowMin = 2)).distinct()
        else -> markersNearMinute(report.markers, selMin, windowMin = 5)
    }.sortedWith(compareBy<MealTimelineMarker> { it.minuteOffset }.thenBy { it.kind.ordinal })

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${clock(report.meal.time + selMin * 60_000L)} · ${formatMinuteOffset(selMin)}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onClose,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("Schließen")
                }
            }

            val glucoseLine = buildList {
                if (selVal != null) {
                    val deltaStr = start?.let { " (${formatDelta(selVal - it, unit)})" }.orEmpty()
                    add("${formatGlucose(selVal, unit)} ${unitLabel(unit)}$deltaStr")
                } else {
                    add("Keine Messung (Lücke)")
                }
                iob?.let { add("IOB ${num(it)} IE") }
                expDelta?.let { add("Ø ruhig ${formatDelta(it, unit)}") }
            }.joinToString(" · ")

            Text(
                glucoseLine,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (matchingKeyPoints.isNotEmpty() || matchingMarkers.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                HorizontalDivider()
                Spacer(Modifier.height(6.dp))
            }

            matchingKeyPoints.forEach { pt ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val ptColor = when (pt.kind) {
                        MealKeyPointKind.PEAK -> palette.primary
                        MealKeyPointKind.LOW -> zoneColor(Zone.LOW)
                        MealKeyPointKind.RETURN -> palette.primary
                        MealKeyPointKind.START -> palette.curve
                    }
                    Canvas(Modifier.size(14.dp)) {
                        drawCircle(ptColor, radius = 4.2.dp.toPx(), center = Offset(size.width / 2f, size.height / 2f))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${pt.title}: ${pt.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            matchingMarkers.forEach { mk ->
                val isExtraMeal = mk.kind == TimelineMarkerKind.EXTRA_MEAL
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TimelineMarkerIcon(mk.kind, palette)
                    Spacer(Modifier.width(8.dp))
                    val prefix = if (isExtraMeal) "Folge-Mahlzeit: " else ""
                    val suffix = if (mk.detail.isNotBlank()) " (${mk.detail})" else ""
                    Text(
                        "$prefix${mk.label}$suffix",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isExtraMeal) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isExtraMeal) palette.extraMeal else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun AbsorptionAnalysisCard(report: MealDetailReport, unit: GlucoseUnit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val badgeColor = when (report.absorptionSpeed) {
        AbsorptionSpeed.FAST -> zoneColor(Zone.HIGH)
        AbsorptionSpeed.MEDIUM -> MaterialTheme.colorScheme.primary
        AbsorptionSpeed.SLOW -> MaterialTheme.colorScheme.tertiary
        AbsorptionSpeed.FLAT, AbsorptionSpeed.PENDING -> muted
    }
    val onset = report.onsetMinute
    val slope = report.maxRiseRatePer10Min
    val peakMin = report.peakMinute
    val retMin = report.returnToBaselineMinute
    val hint = report.compositionHint

    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Resorptions- / GI-Analyse", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(report.absorptionSpeed.label, style = MaterialTheme.typography.labelMedium, color = badgeColor, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            if (report.absorptionSpeed == AbsorptionSpeed.PENDING) {
                Text(
                    "Für eine Resorptions-Einschätzung werden mindestens 45 Minuten Glukoseverlauf nach der Mahlzeit benötigt.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted
                )
            } else {
                val rateTxt = slope?.let {
                    val v = if (unit == GlucoseUnit.MG_DL) it else it / 18.0182
                    "+${String.format(Locale.GERMANY, "%.1f", v)}\u00A0${unitLabel(unit)}/10\u00A0min"
                } ?: "—"
                val peakTxt = peakMin?.let { "$it\u00A0min" } ?: "—"
                val onsetTxt = onset?.let { "nach\u00A0$it\u00A0min" } ?: "flach"
                val retTxt = retMin?.let { "$it\u00A0min" } ?: (report.lateRiseDelta?.let { if (it >= 15) "Spätanstieg nach 3\u00A0h (${formatDelta(it, unit)})" else "über 6\u00A0h leicht erhöht" } ?: "—")
                Text(
                    "Anstieg: $onsetTxt · Max.\u00A0$rateTxt\nGipfel: $peakTxt · Abgebaut: $retTxt",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (hint != null) {
                Spacer(Modifier.height(4.dp))
                Text(hint, style = small, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun KeyMetricsGrid(report: MealDetailReport, unit: GlucoseUnit) {
    val start = report.startMgDl
    val peakDelta = report.peakDelta
    val peakMin = report.peakMinute
    val peakMg = report.peakMgDl
    val lowMg = report.lowMgDl
    val lowMin = report.lowMinute
    val after2 = report.after2h
    val after3 = report.after3h
    val after4 = report.after4h
    val after6 = report.after6h
    val iAuc = report.iAucMgDlMin
    val calc = report.calculatedBolus
    val lead = report.leadMin
    val effRatio = report.effectiveGramsPerUnit
    val preTrend = report.preTrendPerMin

    val startTxt = start?.let { s ->
        val trendTxt = preTrend?.let { tr ->
            val v = if (unit == GlucoseUnit.MG_DL) tr * 10.0 else (tr * 10.0) / 18.0182
            val sign = if (v > 0.05) "+" else if (v < -0.05) "−" else "±"
            " (Vortrend $sign${String.format(Locale.GERMANY, "%.1f", abs(v))}/10m)"
        } ?: ""
        "${formatGlucose(s, unit)} ${unitLabel(unit)}$trendTxt"
    } ?: "—"

    val peakTxt = if (peakDelta != null && peakMg != null && peakMin != null) {
        "${formatDelta(peakDelta, unit)} → ${formatGlucose(peakMg, unit)} ($peakMin min)"
    } else "—"

    val lowTxt = if (lowMg != null && lowMin != null) {
        val dTxt = report.lowDelta?.let { "${formatDelta(it, unit)} → " } ?: ""
        "$dTxt${formatGlucose(lowMg, unit)} ($lowMin min)"
    } else "—"

    val retTxt = report.returnToBaselineMinute?.let { "$it min" } ?: "innerhalb 6 h nicht"

    val iAucTxt = iAuc?.let { area ->
        val perHour = area / 60.0
        val disp = if (unit == GlucoseUnit.MG_DL) perHour.roundToInt().toString() else String.format(Locale.GERMANY, "%.1f", perHour / 18.0182)
        "$disp ${unitLabel(unit)}·h"
    } ?: "—"

    val milestones = listOfNotNull(
        after2?.let { "2h ${formatGlucose(it, unit)}" },
        after3?.let { "3h ${formatGlucose(it, unit)}" },
        after4?.let { "4h ${formatGlucose(it, unit)}" },
        after6?.let { "6h ${formatGlucose(it, unit)}" }
    ).joinToString(" · ").ifEmpty { "—" }

    val bolusTxt = if (report.totalBolus > 0.0) {
        val parts = if (report.doses.size >= 2) {
            " (" + report.doses.joinToString(" + ") { num(it.units) } + " IE)"
        } else ""
        "${num(report.totalBolus)} IE$parts" + (calc?.let { " · Vorschlag ${num(it)}" } ?: "")
    } else "ohne Bolus"

    val basalTxt = report.recentBasal24h?.let { b ->
        val agoTxt = report.recentBasalTime?.let { " (zuletzt ${clock(it)})" }.orEmpty()
        "${num(b)} IE$agoTxt"
    } ?: "—"

    val seaTxt = when {
        lead == null -> "—"
        lead == 0 -> "0 min (zum Essen)"
        lead > 0 -> "$lead min davor"
        else -> "${-lead} min danach"
    }

    val rows = listOf(
        "Startwert" to startTxt,
        "Maximum / Anstieg" to peakTxt,
        "Tiefpunkt (Nadir)" to lowTxt,
        "Dauer bis abgebaut" to retTxt,
        "Verlauf (2h / 3h / 4h / 6h)" to milestones,
        "Fläche über Start (iAUC)" to iAucTxt,
        "Zeit über Zielbereich" to "${report.timeAboveTargetMin} min",
        "Bolus" to bolusTxt,
        "Basal (24 h)" to basalTxt,
        "Spritz-Ess-Abstand (SEA)" to seaTxt,
        "Aktives Insulin zu Beginn" to "${num(report.startIob)} IE",
        "Effektiver Faktor" to (effRatio?.let { "${num(it)} g KH / IE" } ?: "—")
    )

    Column(Modifier.fillMaxWidth()) {
        rows.forEach { (k, v) ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    k,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.44f)
                )
                Text(
                    v,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(0.56f)
                )
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NutritionSummaryBlock(report: MealDetailReport) {
    val n = report.nutrition
    val pills = listOfNotNull(
        "KH ${num(n.carbs)} g",
        n.sugar?.let { s -> "davon Zucker ${num(s)} g" + (n.sugarSharePct?.let { " ($it %)" } ?: "") },
        n.fiber?.let { "Ballaststoffe ${num(it)} g" },
        n.fat?.let { "Fett ${num(it)} g" },
        n.protein?.let { "Eiweiß ${num(it)} g" },
        n.fpe?.let { "${num(it)} FPE" },
        n.kcal?.let { "${num(it)} kcal" }
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        pills.forEach { p ->
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                Text(p, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }
    }
}

@Composable
private fun BolusTimingCard(assessment: TimingAssessment, report: MealDetailReport) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val badgeColor = when (assessment.verdict) {
        TimingVerdict.ON_TARGET -> zoneColor(Zone.IN_RANGE)
        TimingVerdict.SEA_TOO_SHORT, TimingVerdict.LATE_RISE_NEEDS_SPLIT -> zoneColor(Zone.HIGH)
        TimingVerdict.SEA_TOO_LONG_OR_FIRST_TOO_BIG, TimingVerdict.CHECK_TOTAL_DOSE -> MaterialTheme.colorScheme.error
        TimingVerdict.PENDING, TimingVerdict.DISTURBED -> muted
    }
    val seaLabel = assessment.seaMin?.let { sea ->
        when {
            sea > 0 -> "SEA $sea min"
            sea == 0 -> "SEA 0 min"
            else -> "${-sea} min danach"
        }
    }
    val splitLabel = assessment.split?.let { s ->
        val amounts = if (report.doses.size >= 2) report.doses.joinToString(" + ") { "${num(it.units)} IE" } else ""
        "Split ${BolusSplitSpec.humanLabel(s.toSpec())}" + (if (amounts.isNotEmpty()) " ($amounts)" else "")
    }
    val timingMeta = listOfNotNull(seaLabel, splitLabel).joinToString(" · ")

    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Bolus-Timing & Split-Bewertung",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    assessment.verdict.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = badgeColor,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (timingMeta.isNotEmpty()) {
                Text(timingMeta, style = small, color = MaterialTheme.colorScheme.primary)
            }
            Text(assessment.headline, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (assessment.detail.isNotBlank()) {
                Text(assessment.detail, style = small, color = muted)
            }
            assessment.suggestion?.let { tip ->
                Text("Tipp: $tip", style = small, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
