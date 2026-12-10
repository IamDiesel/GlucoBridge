package de.glucobridge.app.ui.journal

import android.app.DatePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.domain.ActivityAnalytics
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityTracker
import de.glucobridge.domain.BasalAnalytics
import de.glucobridge.domain.BolusAnalytics
import de.glucobridge.domain.ContextDetector
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.InsulinDose
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.Outcome
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PlannedBolusKind
import de.glucobridge.domain.PlannedBolusStatus
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/*
 * REITER "HEUTE" - nachsehen, was eingetragen ist: ein Tag, als Verlauf (Tageskurve mit den Eintraegen als Marken)
 * oder als Liste. Eingetragen wird im Reiter "Neu"; hier steht nur, was noch zu uebertragen ist, und der Tag selbst.
 * Ein Eintrag laesst sich antippen und aendern - in der Liste direkt, im Verlauf ueber ein kleines Fenster.
 */

private const val DAY_MS = 24L * 60 * 60 * 1000

private fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** Beginn des Tages [daysBack] Tage vor dem Tagesbeginn [dayStartMs] - kalendarisch, auch ueber die Zeitumstellung. */
private fun dayStart(dayStartMs: Long, daysBack: Int): Long = Calendar.getInstance().apply {
    timeInMillis = dayStartMs
    add(Calendar.DAY_OF_YEAR, -daysBack)
}.timeInMillis

/** Wie viele Kalendertage [ms] vor dem Tagesbeginn [today] liegt (0 = heute). */
private fun daysBack(today: Long, ms: Long): Int = Math.round((today - startOfDay(ms)).toDouble() / DAY_MS).toInt().coerceAtLeast(0)

private fun sameYear(aMs: Long, bMs: Long): Boolean {
    val a = Calendar.getInstance().apply { timeInMillis = aMs }
    val b = Calendar.getInstance().apply { timeInMillis = bMs }
    return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
}

@Composable
internal fun TodayTab(
    vm: JournalViewModel,
    j: Journal,
    jumpToDayEpochMs: Long? = null,
    jumpDaySeq: Int = 0,
    onRepeat: (Meal) -> Unit = {},
    onInspectMeal: (Meal) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onOpenPlannedTimer: (PlannedBolus) -> Unit = {},
    onEdit: (Editing) -> Unit
) {
    LaunchedEffect(j.meals.size) { vm.refreshEpisodes() }
    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(30_000L) }
    }
    val context = LocalContext.current
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
    val today = startOfDay(now)
    // Der gezeigte Tag: 0 = heute, 1 = gestern, ... (jeder Kalendertag bis 365 Tage zurueck erreichbar).
    var back by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(jumpDaySeq) {
        if (jumpDaySeq > 0) {
            back = if (jumpToDayEpochMs != null) daysBack(today, jumpToDayEpochMs).coerceIn(0, 365) else 0
        }
    }
    var chart by rememberSaveable { mutableStateOf(true) }
    var activityDialog by remember { mutableStateOf<ActivityEvent?>(null) }
    var noteDialog by remember { mutableStateOf<JournalNote?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val from = dayStart(today, back)
    val to = dayStart(today, back - 1)
    val meals = j.meals.filter { it.time in from until to }
    val doses = j.doses.filter { it.time in from until to }
    val moves = j.activities.filter { it.start in from until to }
    val notes = j.notes.filter { it.time in from until to }

    val linkedGroups = remember(meals, doses) {
        val mealIds = meals.map { it.id }.toSet()
        doses.filter { it.mealId in mealIds }.groupBy { it.mealId }
    }
    val primaryDose = remember(meals, linkedGroups) {
        linkedGroups.mapValues { (mealId, list) ->
            val mealTime = meals.firstOrNull { it.id == mealId }?.time ?: 0L
            list.minByOrNull { kotlin.math.abs(it.time - mealTime) }
        }
    }
    val primaryDoseIds = remember(primaryDose) { primaryDose.values.filterNotNull().map { it.id }.toSet() }
    val looseDoses = remember(doses, primaryDoseIds) { doses.filter { it.id !in primaryDoseIds } }

    fun open(entry: Any) {
        when (entry) {
            is Meal -> onEdit(Editing.MealEdit(entry, primaryDose[entry.id] ?: j.doses.firstOrNull { it.mealId == entry.id }, false))
            is InsulinDose -> onEdit(Editing.DoseEdit(entry, false))
            is JournalNote -> noteDialog = entry
            is ActivityEvent -> activityDialog = entry
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        // Kompakte Libre-Status-Pille statt platzraubender Karte ueber dem Tagesdiagramm.
        TransferStatusPill(j, onOpenSettings = onOpenSettings)
        if (back == 0 && j.plannedBoluses.any { it.status == PlannedBolusStatus.PENDING }) {
            Spacer(Modifier.height(4.dp))
            ActiveBolusTimersBar(j.plannedBoluses, onOpenPlannedTimer)
            Spacer(Modifier.height(6.dp))
        }

        val locale = LocalConfiguration.current.locales.let { if (!it.isEmpty) it[0] else Locale.GERMANY }
        val midDay = from + DAY_MS / 2
        val headerDate = when {
            back <= 1 -> dayLabel(midDay, now) + SimpleDateFormat(", dd.MM.", locale).format(Date(midDay))
            sameYear(midDay, now) -> dayLabel(midDay, now)
            else -> SimpleDateFormat("EEEE, dd.MM.yyyy", locale).format(Date(midDay))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(enabled = back < 365, onClick = { back = (back + 1).coerceAtMost(365) }) { Text("‹") }
            Surface(
                onClick = {
                    val cal = Calendar.getInstance().apply { timeInMillis = midDay }
                    DatePickerDialog(
                        context,
                        { _, year, month, dayOfMonth ->
                            val chosen = Calendar.getInstance().apply {
                                set(year, month, dayOfMonth, 12, 0, 0)
                                set(Calendar.MILLISECOND, 0)
                            }.timeInMillis
                            back = daysBack(today, chosen).coerceIn(0, 365)
                        },
                        cal.get(Calendar.YEAR),
                        cal.get(Calendar.MONTH),
                        cal.get(Calendar.DAY_OF_MONTH)
                    ).apply {
                        datePicker.maxDate = today + DAY_MS - 1
                        datePicker.minDate = dayStart(today, 365)
                    }.show()
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    "$headerDate ▾",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp)
                )
            }
            if (back > 0) {
                TextButton(onClick = { back = 0 }) { Text("Heute") }
            }
            OutlinedButton(enabled = back > 0, onClick = { back = (back - 1).coerceAtLeast(0) }) { Text("›") }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = chart, onClick = { chart = true }, label = { Text("Verlauf") })
            FilterChip(selected = !chart, onClick = { chart = false }, label = { Text("Liste") })
            val bolus = doses.filter { it.kind == InsulinKind.BOLUS }.sumOf { it.units }
            val basal = doses.filter { it.kind == InsulinKind.BASAL }.sumOf { it.units }
            Text(
                "${num(meals.sumOf { it.carbs })} g KH · Bolus ${num(bolus)} · Basal ${num(basal)} IE",
                style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.End, modifier = Modifier.weight(1f)
            )
        }

        if (back == 0) {
            val active = vm.activeInsulin(now)
            val lastBolus = j.doses.lastOrNull { it.kind == InsulinKind.BOLUS && it.time <= now }
            if (lastBolus != null && now - lastBolus.time < 12 * 60 * 60_000L) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Letzter Bolus: ${num(lastBolus.units)} IE vor ${ago(now - lastBolus.time)}" +
                        (if (active > 0.05) " · noch aktiv etwa ${num(active)} IE" else ""),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        val empty = meals.isEmpty() && doses.isEmpty() && moves.isEmpty() && notes.isEmpty()
        if (chart) {
            DayChart(vm, j, unit, from, to, now, meals, doses, linkedGroups, primaryDose, moves, notes, onRepeat = onRepeat, onInspectMeal = onInspectMeal) { open(it) }
            if (empty) Text("An diesem Tag ist nichts eingetragen. Eintragen: Reiter „Neu“.", style = MaterialTheme.typography.bodyMedium, color = muted)
        } else {
            val pendingToday = if (back == 0) {
                j.plannedBoluses.filter { it.status == PlannedBolusStatus.PENDING }.sortedBy { it.plannedTime }
            } else emptyList()
            if (empty && pendingToday.isEmpty()) Text("An diesem Tag ist nichts eingetragen. Eintragen: Reiter „Neu“.", style = MaterialTheme.typography.bodyMedium, color = muted)
            pendingToday.forEach { p ->
                val pTitle = when (p.kind) {
                    PlannedBolusKind.SEA_EAT -> "${clock(p.plannedTime)}  Geplant: Jetzt essen (SEA)"
                    PlannedBolusKind.BASAL -> "${clock(p.plannedTime)}  Geplant: Basisinsulin"
                    PlannedBolusKind.SPLIT_BOLUS -> "${clock(p.plannedTime)}  Geplant: Bolus ${p.partIndex}/${p.partTotal}"
                }
                val pVal = if (p.kind == PlannedBolusKind.SEA_EAT) "Timer" else "${num(p.units)} IE"
                ListRow(pTitle, p.mealTitle.ifBlank { "Antippen zum Prüfen / Bestätigen" }, pVal) { onOpenPlannedTimer(p) }
                HorizontalDivider()
            }
            val rows: List<Pair<Long, Any>> = meals.map { it.time to it } + looseDoses.map { it.time to it } +
                moves.map { it.start to it } + notes.map { it.time to it }
            rows.sortedByDescending { it.first }.forEach { (_, entry) ->
                when (entry) {
                    is Meal -> ListRow("${clock(entry.time)}  ${mealTitle(entry)}", mealDetail(entry, primaryDose[entry.id], j), "${num(entry.carbs)} g") { onInspectMeal(entry) }
                    is InsulinDose -> ListRow(
                        "${clock(entry.time)}  ${if (entry.kind == InsulinKind.BASAL) "Basal" else "Bolus"}",
                        entry.note, "${num(entry.units)} IE"
                    ) { open(entry) }
                    is JournalNote -> {
                        val noteTag = ContextDetector.noteTag(entry)
                        val title = if (noteTag != null) "${clock(entry.time)}  Notiz · ${noteTag.label}" else "${clock(entry.time)}  Notiz"
                        ListRow(title, entry.text.trim().take(120), "") { open(entry) }
                    }
                    is ActivityEvent -> ListRow(
                        "${clock(entry.start)}  ${entry.type.ifBlank { "Bewegung" }}",
                        activityDetail(entry),
                        ago(ActivityTracker.endOf(entry, now) - entry.start)
                    ) { open(entry) }
                }
                HorizontalDivider()
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    noteDialog?.let { note ->
        NoteDialog(
            note, isNew = j.notes.none { it.id == note.id },
            onSave = { vm.saveNote(it); noteDialog = null },
            onDelete = { vm.deleteNote(note.id); noteDialog = null },
            onDismiss = { noteDialog = null }
        )
    }
    activityDialog?.let { event ->
        ActivityDialog(
            event, isNew = j.activities.none { it.id == event.id },
            onSave = { vm.saveActivity(it); activityDialog = null },
            onDelete = { vm.deleteActivity(event.id); activityDialog = null },
            onDismiss = { activityDialog = null }
        )
    }
}

private fun mealDetail(meal: Meal, dose: InsulinDose?, j: Journal): String {
    val base = if (meal.name.isBlank() && meal.items.size == 1 && !meal.items[0].carbsOnly) {
        "${num(meal.items[0].grams)} g"
    } else {
        meal.items.joinToString(", ") { if (it.isPlainCarbs) "KH" else it.name }.take(60)
    }
    return base +
        (if (dose != null) " · Bolus ${num(dose.units)} IE" else "") +
        (if (dose == null && meal.carbs >= 20.0 && MealAnalysis.bolusFor(meal, j.doses) <= 0.0) " · kein Bolus eingetragen" else "") +
        (if (meal.note.isNotBlank()) " · Notiz" else "")
}

internal enum class DayMarkKind { MEAL, BOLUS, BASAL, NOTE, ACTIVITY }

internal data class PointCluster<T>(
    val items: List<T>,
    val centerX: Float,
    val centerY: Float
)

/** Berechnet den horizontalen Versatz beim Zoomen um einen Fokus-Punkt, begrenzt auf die Plotbreite. */
internal fun zoomOffset(
    oldScale: Float,
    newScale: Float,
    oldOffset: Float,
    focalXInPlot: Float,
    plotW: Float
): Float {
    if (oldScale <= 0f || plotW <= 0f) return 0f
    val minOff = (plotW - plotW * newScale).coerceAtMost(0f)
    return (focalXInPlot - (focalXInPlot - oldOffset) * (newScale / oldScale)).coerceIn(minOff, 0f)
}

/**
 * Gruppiert raeumlich nah beieinander liegende Punkte derselben Spur, begrenzt aber die Gesamtbreite je Gruppe,
 * damit zeitlich auseinandergezogene Ketten nicht zu einem einzelnen Cluster verschmelzen.
 */
internal fun <T> clusterPoints(
    items: List<T>,
    xOf: (T) -> Float,
    yOf: (T) -> Float,
    thresholdPx: Float,
    maxSpanPx: Float = thresholdPx * 1.4f
): List<PointCluster<T>> {
    if (items.isEmpty()) return emptyList()
    data class Node(val item: T, val x: Float, val y: Float)
    class MutableCluster(first: Node) {
        val nodes = ArrayList<Node>(4).apply { add(first) }
        var minX = first.x
        var maxX = first.x
        var sumX = first.x.toDouble()
        var sumY = first.y.toDouble()
        val centerX: Float get() = (sumX / nodes.size).toFloat()
        val centerY: Float get() = (sumY / nodes.size).toFloat()
    }

    val sorted = items.map { Node(it, xOf(it), yOf(it)) }.sortedBy { it.x }
    val clusters = ArrayList<MutableCluster>()
    for (node in sorted) {
        var best: MutableCluster? = null
        var bestDist = Float.MAX_VALUE
        for (cl in clusters) {
            val newMinX = minOf(cl.minX, node.x)
            val newMaxX = maxOf(cl.maxX, node.x)
            if (newMaxX - newMinX > maxSpanPx) continue
            val distCenter = hypot(node.x - cl.centerX, node.y - cl.centerY)
            val nearMember = cl.nodes.any { hypot(node.x - it.x, node.y - it.y) <= thresholdPx }
            if ((distCenter <= thresholdPx || nearMember) && distCenter < bestDist) {
                best = cl
                bestDist = distCenter
            }
        }
        if (best != null) {
            best.nodes.add(node)
            best.minX = minOf(best.minX, node.x)
            best.maxX = maxOf(best.maxX, node.x)
            best.sumX += node.x
            best.sumY += node.y
        } else {
            clusters.add(MutableCluster(node))
        }
    }
    return clusters.map { cl ->
        PointCluster(
            items = cl.nodes.map { it.item },
            centerX = cl.centerX,
            centerY = cl.centerY
        )
    }
}

/** Sprechender Titel fuer eine Mahlzeit: zuerst eigener Name, sonst die enthaltenen Lebensmittel. */
internal fun mealTitle(meal: Meal): String {
    if (meal.name.isNotBlank()) return meal.name.trim()
    val named = meal.items.filter { !it.isPlainCarbs && it.name.isNotBlank() }
    return when {
        named.isEmpty() -> "Kohlenhydrate"
        named.size == 1 -> named[0].name.trim()
        named.size == 2 -> "${named[0].name.trim()}, ${named[1].name.trim()}"
        else -> "${named[0].name.trim()}, ${named[1].name.trim()} +${named.size - 2}"
    }
}

internal data class MealContext(
    val metrics: String,
    val detail: String,
    val note: String
)

internal fun mealContext(meal: Meal, linkedBolusUnits: Double? = null): MealContext {
    val title = mealTitle(meal)
    val singleSame = meal.items.size == 1 &&
        !meal.items[0].carbsOnly &&
        meal.items[0].name.trim().equals(title, ignoreCase = true)

    val metrics = buildList {
        add("${num(meal.carbs)} g KH")
        if (singleSame) add("${num(meal.items[0].grams)} g")
        if (linkedBolusUnits != null && linkedBolusUnits > 0.0) add("Bolus ${num(linkedBolusUnits)} IE")
        if (meal.items.any { it.isEstimated }) add("geschätzt")
    }.joinToString(" · ")

    val detail = if (singleSame || (meal.items.size == 1 && meal.items[0].isPlainCarbs)) {
        ""
    } else {
        val shown = meal.items.take(5).joinToString(" · ") { item ->
            when {
                item.isPlainCarbs -> "${num(item.carbs)} g KH"
                item.isNamedCarbs -> "${item.name.trim()} (${num(item.carbs)} g KH)"
                else -> "${item.name.trim()} (${num(item.grams)} g)"
            }
        }
        if (meal.items.size > 5) "$shown · +${meal.items.size - 5} weitere" else shown
    }

    return MealContext(
        metrics = metrics,
        detail = detail,
        note = meal.note.trim()
    )
}

private class DayMark(
    val id: String,
    val kind: DayMarkKind,
    val time: Long,
    val end: Long,
    val title: String,
    val metrics: String,
    val detail: String,
    val note: String,
    val entry: Any,
    val linkedMeal: Meal? = null
)

private data class ActivityBar(
    val mark: DayMark,
    val x0: Float,
    val x1: Float
)

private data class DayMarkPalette(
    val meal: Color,
    val insulin: Color,
    val note: Color,
    val activity: Color,
    val surface: Color,
    val badgeBg: Color,
    val badgeFg: Color
)

private fun DayMarkPalette.colorFor(kind: DayMarkKind): Color = when (kind) {
    DayMarkKind.MEAL -> meal
    DayMarkKind.BOLUS, DayMarkKind.BASAL -> insulin
    DayMarkKind.NOTE -> note
    DayMarkKind.ACTIVITY -> activity
}

/** Gemeinsames Symbol-Rendering fuer Diagramm, Legende und Detailkarte (1:1 identisch). */
private fun DrawScope.drawDayMarkSymbol(
    kind: DayMarkKind,
    center: Offset,
    radius: Float,
    palette: DayMarkPalette,
    halo: Boolean = false,
    sleep: Boolean = false
) {
    val strokePx = (radius * 0.34f).coerceIn(1.4.dp.toPx(), 2.2.dp.toPx())
    val haloPx = 1.8.dp.toPx()
    when (kind) {
        DayMarkKind.MEAL -> {
            if (halo) drawCircle(palette.surface, radius = radius + haloPx, center = center)
            drawCircle(palette.meal, radius = radius, center = center)
        }
        DayMarkKind.BOLUS -> {
            val tri = Path().apply {
                moveTo(center.x, center.y - radius * 1.08f)
                lineTo(center.x + radius * 1.05f, center.y + radius * 0.85f)
                lineTo(center.x - radius * 1.05f, center.y + radius * 0.85f)
                close()
            }
            if (halo) {
                drawPath(tri, palette.surface, style = Stroke(width = strokePx + haloPx * 1.6f, join = StrokeJoin.Round))
            }
            drawPath(tri, palette.insulin)
        }
        DayMarkKind.BASAL -> {
            val half = radius * 0.92f
            val corner = CornerRadius(2.4.dp.toPx(), 2.4.dp.toPx())
            if (halo) {
                val hHalf = half + haloPx
                drawRoundRect(
                    palette.surface,
                    topLeft = Offset(center.x - hHalf, center.y - hHalf),
                    size = Size(2 * hHalf, 2 * hHalf),
                    cornerRadius = corner
                )
            }
            drawRoundRect(
                palette.insulin.copy(alpha = 0.28f),
                topLeft = Offset(center.x - half, center.y - half),
                size = Size(2 * half, 2 * half),
                cornerRadius = corner
            )
            drawRoundRect(
                palette.insulin,
                topLeft = Offset(center.x - half, center.y - half),
                size = Size(2 * half, 2 * half),
                cornerRadius = corner,
                style = Stroke(width = strokePx)
            )
        }
        DayMarkKind.NOTE -> {
            val diamond = Path().apply {
                moveTo(center.x, center.y - radius)
                lineTo(center.x + radius, center.y)
                lineTo(center.x, center.y + radius)
                lineTo(center.x - radius, center.y)
                close()
            }
            if (halo) drawPath(diamond, palette.surface)
            drawPath(diamond, palette.note, style = Stroke(width = strokePx, join = StrokeJoin.Miter))
        }
        DayMarkKind.ACTIVITY -> {
            val w = radius * 2.4f
            val h = radius * 0.95f
            drawRoundRect(
                palette.activity.copy(alpha = if (sleep) 0.45f else 1f),
                topLeft = Offset(center.x - w / 2f, center.y - h / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(h / 2f, h / 2f)
            )
        }
    }
}

private fun timeRangeLabel(marks: List<DayMark>): String {
    val minT = marks.minOf { it.time }
    val maxT = marks.maxOf { maxOf(it.time, it.end) }
    val c0 = clock(minT)
    val c1 = clock(maxT)
    return if (c0 == c1) c0 else "$c0 – $c1"
}

/**
 * Tagesbild: Glukosekurve von 0 bis 24 Uhr mit Zielbereich und Mahlzeiten auf der Kurve, darunter getrennte
 * einheitliche Spuren fuer Bolus, Basal/Notizen und Bewegung. Ueberlappende Punkte werden mit Anzahl gebuendelt;
 * Antippen oeffnet unterhalb eine Detailkarte fuer alle Eintraege der Gruppe.
 */
@Composable
private fun DayChart(
    vm: JournalViewModel, journal: Journal, unit: GlucoseUnit, from: Long, to: Long, now: Long,
    meals: List<Meal>, doses: List<InsulinDose>, linkedGroups: Map<String, List<InsulinDose>>,
    primaryDose: Map<String, InsulinDose?>, moves: List<ActivityEvent>, notes: List<JournalNote>,
    onRepeat: (Meal) -> Unit, onInspectMeal: (Meal) -> Unit, onOpen: (Any) -> Unit
) {
    val c = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val muted = c.onSurfaceVariant
    val small = MaterialTheme.typography.labelSmall
    val readings by produceState<Pair<LongArray, IntArray>?>(null, from, to, now / 300_000L) { value = vm.readingsBetween(from, to) }
    val ts = readings?.first ?: LongArray(0)
    val values = readings?.second ?: IntArray(0)
    val (low, high) = vm.targetRange()
    var pickedIds by remember(from) { mutableStateOf<Set<String>>(emptySet()) }
    var scale by remember(from) { mutableFloatStateOf(1f) }
    var offsetX by remember(from) { mutableFloatStateOf(0f) }

    val palette = remember(c) {
        DayMarkPalette(
            meal = c.primary,
            insulin = c.tertiary,
            note = c.onSurfaceVariant,
            activity = c.secondary,
            surface = c.surface,
            badgeBg = c.inverseSurface,
            badgeFg = c.inverseOnSurface
        )
    }
    val badgePaint = remember(palette.badgeFg, density) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.badgeFg.toArgb()
            textSize = with(density) { 8.5.sp.toPx() }
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
    }

    val marks = remember(meals, doses, linkedGroups, primaryDose, moves, notes, now / 60_000L) {
        val mealsById = meals.associateBy { it.id }
        meals.map { m ->
            val linkedBolus = linkedGroups[m.id].orEmpty()
                .filter { it.kind == InsulinKind.BOLUS }
                .sumOf { it.units }
                .takeIf { it > 0.0 }
            val ctx = mealContext(m, linkedBolus)
            DayMark(m.id, DayMarkKind.MEAL, m.time, m.time, mealTitle(m), ctx.metrics, ctx.detail, ctx.note, m)
        } + doses.filter { it.kind == InsulinKind.BOLUS }.map { d ->
            val linkedMeal = if (d.mealId.isNotEmpty()) mealsById[d.mealId] else null
            val title = when {
                linkedMeal != null ->
                    if (primaryDose[linkedMeal.id]?.id == d.id) "Bolus zu ${mealTitle(linkedMeal)}"
                    else "Zusatz-Bolus zu ${mealTitle(linkedMeal)}"
                d.mealId.isNotEmpty() -> "Zusatz-Bolus"
                else -> "Bolus ohne Mahlzeit"
            }
            val calcNote = d.calculated?.takeIf { abs(it - d.units) >= 0.05 }?.let { " (gerechnet ${num(it)} IE)" }.orEmpty()
            val detail = linkedMeal?.let { "Mahlzeit: ${num(it.carbs)} g KH" }.orEmpty()
            DayMark(d.id, DayMarkKind.BOLUS, d.time, d.time, title, "${num(d.units)} IE$calcNote", detail, d.note.trim(), d, linkedMeal)
        } + doses.filter { it.kind == InsulinKind.BASAL }.map { d ->
            DayMark(d.id, DayMarkKind.BASAL, d.time, d.time, "Basal", "${num(d.units)} IE", "", d.note.trim(), d)
        } + notes.map { n ->
            val tag = ContextDetector.noteTag(n)
            val title = if (tag != null) "Notiz · ${tag.label}" else "Notiz"
            DayMark(n.id, DayMarkKind.NOTE, n.time, n.time, title, "", "", n.text.trim(), n)
        } + moves.map { a ->
            val end = ActivityTracker.endOf(a, now)
            DayMark(a.id, DayMarkKind.ACTIVITY, a.start, end, a.type.ifBlank { "Bewegung" }, ago(end - a.start), activityDetail(a), "", a)
        }
    }

    // Wert der Kurve zur Zeit t: naechster Messwert innerhalb von 20 Minuten.
    fun valueAt(t: Long): Float? {
        var best = -1
        var bestGap = 20L * 60_000L
        for (i in ts.indices) {
            val gap = abs(ts[i] - t)
            if (gap <= bestGap) { best = i; bestGap = gap }
        }
        return if (best >= 0) values[best].toFloat() else null
    }

    val heightDp = 292.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { heightDp.toPx() }
        val pad = with(density) { 12.dp.toPx() }
        val lane = with(density) { 72.dp.toPx() }
        val plotBottom = h - lane
        val plotW = (w - 2 * pad).coerceAtLeast(1f)
        val contentW = plotW * scale
        val minOff = (plotW - contentW).coerceAtMost(0f)
        val off = offsetX.coerceIn(minOff, 0f)
        val vMin = 40f
        val vMax = maxOf(250f, (values.maxOrNull() ?: 0) + 20f)
        fun xOf(t: Long): Float = pad + off + contentW * ((t - from).toFloat() / (to - from).toFloat()).coerceIn(0f, 1f)
        fun timeAtX(px: Float): Long = from + (((px - pad - off) / contentW).coerceIn(0f, 1f) * (to - from)).toLong()
        fun yOf(v: Float): Float = pad + (plotBottom - 2 * pad) * (1f - ((v - vMin) / (vMax - vMin)).coerceIn(0f, 1f))

        val bolusY = plotBottom + with(density) { 17.dp.toPx() }
        val basalY = plotBottom + with(density) { 39.dp.toPx() }
        val barY = plotBottom + with(density) { 60.dp.toPx() }
        val clusterThreshold = with(density) { 12.dp.toPx() }
        val midTarget = (low + high) / 2f

        val mealClusters = remember(marks, w, from, to, readings, low, high, scale, off) {
            clusterPoints(
                items = marks.filter { it.kind == DayMarkKind.MEAL },
                xOf = { xOf(it.time) },
                yOf = { yOf(valueAt(it.time) ?: midTarget) },
                thresholdPx = clusterThreshold
            ).map { cl ->
                if (cl.items.size >= 2) {
                    val avgTime = cl.items.map { it.time }.average().toLong()
                    cl.copy(centerY = yOf(valueAt(avgTime) ?: midTarget))
                } else cl
            }
        }
        val bolusClusters = remember(marks, w, from, to, h, scale, off) {
            clusterPoints(
                items = marks.filter { it.kind == DayMarkKind.BOLUS },
                xOf = { xOf(it.time) },
                yOf = { bolusY },
                thresholdPx = clusterThreshold
            )
        }
        val basalNoteClusters = remember(marks, w, from, to, h, scale, off) {
            clusterPoints(
                items = marks.filter { it.kind == DayMarkKind.BASAL || it.kind == DayMarkKind.NOTE },
                xOf = { xOf(it.time) },
                yOf = { basalY },
                thresholdPx = clusterThreshold
            ).map { cl ->
                if (cl.items.size > 1) {
                    cl.copy(items = cl.items.sortedWith(compareBy<DayMark> { it.kind.ordinal }.thenBy { it.time }))
                } else cl
            }
        }
        val pointClusters = remember(mealClusters, bolusClusters, basalNoteClusters) {
            mealClusters + bolusClusters + basalNoteClusters
        }
        val hasClusters = pointClusters.any { it.items.size > 1 }

        val activityBars = remember(marks, w, from, to, scale, off) {
            val minWidth = with(density) { 8.dp.toPx() }
            marks.filter { it.kind == DayMarkKind.ACTIVITY }.map { m ->
                val x0 = xOf(m.time)
                val x1 = maxOf(xOf(m.end), x0 + minWidth)
                ActivityBar(m, x0, x1)
            }
        }

        val band = c.tertiary.copy(alpha = 0.16f)
        val curve = c.onSurface
        val reach = with(density) { 26.dp.toPx() }
        val actGroupReach = with(density) { 16.dp.toPx() }
        val clustersState by rememberUpdatedState(pointClusters)
        val barsState by rememberUpdatedState(activityBars)
        val plotWState by rememberUpdatedState(plotW)
        val padState by rememberUpdatedState(pad)
        val wState by rememberUpdatedState(w)

        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(heightDp)) {
                Surface(color = c.surfaceVariant.copy(alpha = 0.5f), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxSize()) {}
                Canvas(
                    Modifier.fillMaxSize().pointerInput(from) {
                        val slop = viewConfiguration.touchSlop
                        fun applyZoomPan(e: androidx.compose.ui.input.pointer.PointerEvent) {
                            val oldScale = scale
                            val newScale = (oldScale * e.calculateZoom()).coerceIn(1f, 8f)
                            val pw = plotWState
                            val p = padState
                            val minO = (pw - pw * newScale).coerceAtMost(0f)
                            val centroid = e.calculateCentroid(useCurrent = true)
                            val focalInPlot = if (centroid.x.isFinite()) (centroid.x - p).coerceIn(0f, pw) else pw / 2f
                            val anchored = zoomOffset(oldScale, newScale, offsetX, focalInPlot, pw)
                            val panX = e.calculatePan().x
                            scale = newScale
                            offsetX = (anchored + (if (panX.isFinite()) panX else 0f)).coerceIn(minO, 0f)
                            e.changes.forEach { it.consume() }
                        }

                        awaitEachGesture {
                            val down1 = awaitFirstDown(requireUnconsumed = false)
                            var mode = "WAIT"
                            var horizontal = false
                            var lastDragX = down1.position.x
                            var wasMultiTouch = false
                            while (mode == "WAIT") {
                                val e = awaitPointerEvent()
                                if (e.changes.count { it.pressed } >= 2) {
                                    applyZoomPan(e)
                                    wasMultiTouch = true
                                    mode = "SECOND"
                                    break
                                }
                                val ch = e.changes.firstOrNull { it.id == down1.id }
                                if (ch == null || !ch.pressed) {
                                    mode = "UP"
                                    break
                                }
                                val dx = abs(ch.position.x - down1.position.x)
                                val dy = abs(ch.position.y - down1.position.y)
                                if (dx > slop || dy > slop) {
                                    horizontal = dx >= dy
                                    mode = "DRAG"
                                    if (horizontal && scale > 1.001f) {
                                        val minO = (plotWState - plotWState * scale).coerceAtMost(0f)
                                        offsetX = (offsetX + (ch.position.x - lastDragX)).coerceIn(minO, 0f)
                                        ch.consume()
                                    }
                                    lastDragX = ch.position.x
                                }
                            }

                            when (mode) {
                                "UP" -> {
                                    val tap = down1.position
                                    val minVisX = padState - 12f
                                    val maxVisX = wState - padState + 12f
                                    var bestCluster: PointCluster<DayMark>? = null
                                    var bestClusterDist = reach
                                    for (cl in clustersState) {
                                        if (cl.centerX !in minVisX..maxVisX) continue
                                        val d = hypot(cl.centerX - tap.x, cl.centerY - tap.y)
                                        if (d <= bestClusterDist) {
                                            bestCluster = cl
                                            bestClusterDist = d
                                        }
                                    }

                                    var bestBar: ActivityBar? = null
                                    var bestBarDist = reach
                                    for (bar in barsState) {
                                        if (bar.x1 < minVisX || bar.x0 > maxVisX) continue
                                        val clampedX = tap.x.coerceIn(bar.x0, bar.x1)
                                        val d = hypot(tap.x - clampedX, tap.y - barY)
                                        if (d <= bestBarDist) {
                                            bestBar = bar
                                            bestBarDist = d
                                        }
                                    }

                                    val newIds: Set<String> = when {
                                        bestCluster != null && (bestBar == null || bestClusterDist <= bestBarDist) ->
                                            bestCluster.items.map { it.id }.toSet()
                                        bestBar != null ->
                                            barsState.filter { bar ->
                                                val clampedX = tap.x.coerceIn(bar.x0, bar.x1)
                                                hypot(tap.x - clampedX, tap.y - barY) <= actGroupReach || bar.mark.id == bestBar.mark.id
                                            }.map { it.mark.id }.toSet()
                                        else -> emptySet()
                                    }
                                    pickedIds = if (newIds.isNotEmpty() && newIds != pickedIds) newIds else emptySet()
                                }
                                "DRAG", "SECOND" -> if (horizontal || mode == "SECOND") {
                                    while (true) {
                                        val e = awaitPointerEvent()
                                        val pressed = e.changes.filter { it.pressed }
                                        if (pressed.isEmpty()) break
                                        if (pressed.size >= 2) {
                                            applyZoomPan(e)
                                            wasMultiTouch = true
                                            lastDragX = pressed.first().position.x
                                        } else {
                                            val ch = pressed.first()
                                            if (wasMultiTouch) {
                                                wasMultiTouch = false
                                                lastDragX = ch.position.x
                                            } else if (scale > 1.001f) {
                                                val minO = (plotWState - plotWState * scale).coerceAtMost(0f)
                                                offsetX = (offsetX + (ch.position.x - lastDragX)).coerceIn(minO, 0f)
                                                ch.consume()
                                            }
                                            if (mode == "SECOND") ch.consume()
                                            lastDragX = ch.position.x
                                        }
                                    }
                                }
                            }
                        }
                    }
                ) {
                    // Zielbereich und Trennlinie zwischen Glukose+Mahlzeiten und Insulin/Kontext
                    drawRect(band, topLeft = Offset(pad, yOf(high.toFloat())), size = Size(w - 2 * pad, yOf(low.toFloat()) - yOf(high.toFloat())))
                    drawLine(muted.copy(alpha = 0.5f), Offset(pad, plotBottom), Offset(w - pad, plotBottom), strokeWidth = 1.dp.toPx())

                    clipRect(pad, 0f, w - pad, h) {
                        // Glukosekurve; bei einer Luecke von mehr als 20 Minuten wird neu angesetzt.
                        if (ts.isNotEmpty()) {
                            val path = Path()
                            var last = Long.MIN_VALUE
                            for (i in ts.indices) {
                                val x = xOf(ts[i])
                                val y = yOf(values[i].toFloat())
                                if (ts[i] - last > 20L * 60_000L) path.moveTo(x, y) else path.lineTo(x, y)
                                last = ts[i]
                            }
                            drawPath(path, curve, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }

                        // Jetzt-Linie am heutigen Tag
                        if (now in from until to) {
                            drawLine(muted.copy(alpha = 0.6f), Offset(xOf(now), pad), Offset(xOf(now), plotBottom), strokeWidth = 1.dp.toPx())
                        }

                        // Vertikale Bezugslinie fuer ausgewaehlte Marken (verbindet Mahlzeit, Bolus und Basal zeitlich)
                        val selCluster = pointClusters.firstOrNull { cl -> cl.items.any { it.id in pickedIds } }
                        val selBar = if (selCluster == null) activityBars.firstOrNull { it.mark.id in pickedIds } else null
                        val focusX = selCluster?.centerX ?: selBar?.let { (it.x0 + it.x1) / 2f }
                        if (focusX != null) {
                            drawLine(
                                palette.meal.copy(alpha = 0.35f),
                                Offset(focusX, pad),
                                Offset(focusX, h - 4.dp.toPx()),
                                strokeWidth = 1.2.dp.toPx()
                            )
                        }

                        // Bewegungen / Schlaf in der untersten Spur
                        for (bar in activityBars) {
                            if (bar.x1 < pad || bar.x0 > w - pad) continue
                            val on = bar.mark.id in pickedIds
                            val thick = (if (on) 9.5.dp else 7.dp).toPx()
                            val sleep = bar.mark.title == "Schlaf"
                            if (on) {
                                drawRoundRect(
                                    palette.activity.copy(alpha = 0.3f),
                                    topLeft = Offset(bar.x0 - 2.dp.toPx(), barY - thick / 2 - 2.dp.toPx()),
                                    size = Size((bar.x1 - bar.x0) + 4.dp.toPx(), thick + 4.dp.toPx()),
                                    cornerRadius = CornerRadius((thick + 4.dp.toPx()) / 2, (thick + 4.dp.toPx()) / 2)
                                )
                            }
                            drawRoundRect(
                                palette.activity.copy(alpha = if (sleep) 0.45f else 1f),
                                topLeft = Offset(bar.x0, barY - thick / 2),
                                size = Size(bar.x1 - bar.x0, thick),
                                cornerRadius = CornerRadius(thick / 2, thick / 2)
                            )
                        }
                    }

                    // Punkt-Marken (Mahlzeiten, Bolus, Basal, Notizen) inkl. Stapel-Vorschau & Zaehler-Badge
                    clipRect(0f, 0f, w, h) {
                        val badgeR = 6.2.dp.toPx()
                        val fm = badgePaint.fontMetrics
                        val visMinX = pad - 10.dp.toPx()
                        val visMaxX = w - pad + 10.dp.toPx()
                        for (cl in pointClusters) {
                            if (cl.centerX !in visMinX..visMaxX) continue
                            val lead = cl.items.first()
                            val center = Offset(cl.centerX, cl.centerY)
                            val selected = cl.items.any { it.id in pickedIds }
                            val r = (if (selected) 8.dp else 6.dp).toPx()
                            val leadColor = palette.colorFor(lead.kind)

                            if (selected) {
                                drawCircle(
                                    leadColor.copy(alpha = 0.55f),
                                    radius = r + 4.dp.toPx(),
                                    center = center,
                                    style = Stroke(width = 1.8.dp.toPx())
                                )
                            }

                            if (cl.items.size >= 2) {
                                val shiftX = if (center.x + 10.dp.toPx() <= w - pad) 3.2.dp.toPx() else -3.2.dp.toPx()
                                val backCenter = Offset(center.x + shiftX, center.y - 1.2.dp.toPx())
                                val backPalette = palette.copy(
                                    meal = palette.meal.copy(alpha = 0.45f),
                                    insulin = palette.insulin.copy(alpha = 0.45f),
                                    note = palette.note.copy(alpha = 0.45f)
                                )
                                drawDayMarkSymbol(cl.items[1].kind, backCenter, r * 0.92f, backPalette, halo = true)
                            }

                            drawDayMarkSymbol(lead.kind, center, r, palette, halo = true)

                            if (cl.items.size >= 2) {
                                val bx = (center.x + r * 0.9f).coerceIn(pad + badgeR, maxOf(pad + badgeR, w - pad - badgeR))
                                val by = (center.y - r * 0.9f).coerceIn(pad + badgeR, maxOf(pad + badgeR, h - badgeR))
                                drawCircle(palette.surface, radius = badgeR + 1.4.dp.toPx(), center = Offset(bx, by))
                                drawCircle(palette.badgeBg, radius = badgeR, center = Offset(bx, by))
                                val countLabel = if (cl.items.size > 9) "9+" else cl.items.size.toString()
                                drawContext.canvas.nativeCanvas.drawText(
                                    countLabel,
                                    bx,
                                    by - (fm.ascent + fm.descent) / 2f,
                                    badgePaint
                                )
                            }
                        }
                    }
                }

                // Beschriftung des Zielbereichs
                Text(
                    formatGlucose(high, unit), style = small, color = muted,
                    modifier = Modifier.offset(x = 14.dp, y = with(density) { (yOf(high.toFloat()).toDp() - 16.dp).coerceAtLeast(2.dp) })
                )
                Text(
                    formatGlucose(low, unit), style = small, color = muted,
                    modifier = Modifier.offset(x = 14.dp, y = with(density) { (yOf(low.toFloat()).toDp() + 2.dp).coerceAtMost(200.dp) })
                )
            }

            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                val timeLabels = if (scale <= 1.01f) {
                    listOf("00", "06", "12", "18", "24")
                } else {
                    (0..4).map { k -> clock(timeAtX(pad + plotW * k / 4f)) }
                }
                timeLabels.forEach { Text(it, style = small, color = muted) }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    enabled = scale > 1.01f,
                    onClick = {
                        val old = scale
                        val nw = (old / 1.5f).coerceIn(1f, 8f)
                        val finalScale = if (nw < 1.05f) 1f else nw
                        offsetX = zoomOffset(old, finalScale, offsetX, plotW / 2f, plotW)
                        scale = finalScale
                    },
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) { Text("−") }
                OutlinedButton(
                    enabled = scale < 7.99f,
                    onClick = {
                        val old = scale
                        val nw = (old * 1.5f).coerceIn(1f, 8f)
                        offsetX = zoomOffset(old, nw, offsetX, plotW / 2f, plotW)
                        scale = nw
                    },
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) { Text("+") }
                if (scale > 1.01f) {
                    TextButton(
                        onClick = { scale = 1f; offsetX = 0f },
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) { Text("Reset") }
                    Text(
                        "${String.format(Locale.GERMANY, "%.1f", scale)}×",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted
                    )
                } else {
                    Text(
                        "2 Finger = Zoom · Wischen = Schieben",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted
                    )
                }
            }
            Spacer(Modifier.height(6.dp))

            // Farb- und formgetreue Legende aus demselben Symbol-Renderer
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DayLegendItem(DayMarkKind.MEAL, "Mahlzeit", palette)
                DayLegendItem(DayMarkKind.BOLUS, "Bolus", palette)
                DayLegendItem(DayMarkKind.BASAL, "Basal", palette)
                DayLegendItem(DayMarkKind.NOTE, "Notiz", palette)
                DayLegendItem(DayMarkKind.ACTIVITY, "Bewegung", palette)
                if (hasClusters) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.size(14.dp)) {
                            val r = 5.5.dp.toPx()
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            drawCircle(palette.badgeBg, radius = r, center = Offset(cx, cy))
                            val fm = badgePaint.fontMetrics
                            drawContext.canvas.nativeCanvas.drawText("2", cx, cy - (fm.ascent + fm.descent) / 2f, badgePaint)
                        }
                        Spacer(Modifier.width(5.dp))
                        Text("Mehrere", style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
            }

            val selectedMarks = remember(marks, pickedIds) {
                marks.filter { it.id in pickedIds }.sortedWith(compareBy<DayMark> { it.time }.thenBy { it.kind.ordinal })
            }
            if (marks.isNotEmpty() && selectedMarks.isEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text("Marke antippen für Einzelheiten", style = MaterialTheme.typography.bodySmall, color = muted)
            }
            if (readings != null && ts.isEmpty()) {
                Text("Für diesen Tag ist kein Glukoseverlauf in der App gespeichert – die Mahlzeiten stehen deshalb auf einer Linie.", style = MaterialTheme.typography.bodySmall, color = muted)
            }

            // Detailkarte unterhalb der Legende: verdeckt nicht den Graphen und zeigt einzelne wie auch gebuendelte Eintraege vollstaendig.
            if (selectedMarks.isNotEmpty()) {
                Surface(
                    color = c.surface,
                    shape = RoundedCornerShape(16.dp),
                    shadowElevation = 3.dp,
                    tonalElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        if (selectedMarks.size > 1) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${selectedMarks.size} Einträge · ${timeRangeLabel(selectedMarks)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = c.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { pickedIds = emptySet() }) { Text("Schließen") }
                            }
                            HorizontalDivider()
                        }
                        selectedMarks.forEachIndexed { idx, m ->
                            if (idx > 0) HorizontalDivider()
                            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 4.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Canvas(Modifier.size(15.dp)) {
                                        drawDayMarkSymbol(
                                            kind = m.kind,
                                            center = Offset(size.width / 2f, size.height / 2f),
                                            radius = 4.8.dp.toPx(),
                                            palette = palette,
                                            sleep = m.kind == DayMarkKind.ACTIVITY && m.title == "Schlaf"
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    val glText = valueAt(m.time)?.let { " · ${formatGlucose(it.roundToInt(), unit)} ${unitLabel(unit)}" }.orEmpty()
                                    val timeText = clock(m.time) + (if (m.kind == DayMarkKind.ACTIVITY) " – ${clock(m.end)}" else "")
                                    Text(
                                        timeText + glText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = muted,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (selectedMarks.size == 1) {
                                        TextButton(
                                            onClick = { pickedIds = emptySet() },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) { Text("✕") }
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    m.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (m.metrics.isNotBlank()) {
                                    Text(m.metrics, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                }
                                if (m.detail.isNotBlank()) {
                                    Text(
                                        m.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = muted,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val entryReaction = remember(m.id, ts, now, journal.episodes) {
                                    dayEntryReaction(m.entry, journal, ts, values, from, to, now, low, unit)
                                }
                                entryReaction?.let { txt ->
                                    Text(
                                        txt,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.primary,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (m.note.isNotBlank()) {
                                    if (m.kind == DayMarkKind.NOTE) {
                                        Text(m.note, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                    } else {
                                        Text(
                                            "Notiz: ${m.note}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = muted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (m.entry is Meal) {
                                        TextButton(onClick = { pickedIds = emptySet(); onInspectMeal(m.entry) }) { Text("Details") }
                                    }
                                    TextButton(onClick = { pickedIds = emptySet(); onOpen(m.entry) }) { Text("Bearbeiten") }
                                    if (m.entry is Meal) {
                                        TextButton(onClick = { pickedIds = emptySet(); onRepeat(m.entry) }) { Text("Nochmal") }
                                    }
                                    if (m.entry is InsulinDose && m.linkedMeal != null) {
                                        TextButton(onClick = { pickedIds = emptySet(); onOpen(m.linkedMeal) }) { Text("Zur Mahlzeit") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayLegendItem(kind: DayMarkKind, label: String, palette: DayMarkPalette) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(14.dp)) {
            drawDayMarkSymbol(kind, Offset(size.width / 2f, size.height / 2f), 4.5.dp.toPx(), palette)
        }
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun dayEntryReaction(
    entry: Any,
    journal: Journal,
    ts: LongArray,
    values: IntArray,
    from: Long,
    to: Long,
    now: Long,
    lowTarget: Int,
    unit: GlucoseUnit
): String? = when (entry) {
    is Meal -> {
        val ep = journal.episodes.firstOrNull { it.mealId == entry.id && it.mealTime == entry.time }
        val o = ep?.let { Episodes.outcome(it) } ?: run {
            val horizon = minOf(to, now, entry.time + 240L * 60_000L)
            if (ts.isNotEmpty() && horizon - entry.time >= 60L * 60_000L) {
                val s = Episodes.valueAt(ts, values, entry.time)
                if (s > 0) {
                    var peak = s; var peakT = entry.time
                    for (i in ts.indices) {
                        if (ts[i] in entry.time..horizon && values[i] > peak) { peak = values[i]; peakT = ts[i] }
                    }
                    Outcome(
                        start = s,
                        peak = peak,
                        peakMinute = ((peakT - entry.time) / 60_000L).toInt(),
                        low = s,
                        lowMinute = 0,
                        after2h = if (horizon >= entry.time + 120L * 60_000L) {
                            Episodes.valueAt(ts, values, entry.time + 120L * 60_000L).takeIf { it > 0 }
                        } else null,
                        after3h = if (horizon >= entry.time + 180L * 60_000L) {
                            Episodes.valueAt(ts, values, entry.time + 180L * 60_000L).takeIf { it > 0 }
                        } else null
                    )
                } else null
            } else null
        }
        val tags = buildList {
            if (ContextDetector.isHypoRescue(entry, ep, journal.doses, lowTarget)) add("Hypo-KH")
            if (ContextDetector.containsAlcohol(entry, journal.templates.associateBy { it.id })) add("Alkohol")
            if (ContextDetector.hasNearbySport(entry.time, entry.time + 4L * 3_600_000L, journal.activities, now)) add("Sport")
            if (ContextDetector.hasMealStacking(entry, journal.meals, journal.doses)) add("überlagert")
        }
        val tagPrefix = if (tags.isEmpty()) "" else tags.joinToString(", ") + " · "
        val core = o?.let { out ->
            "Verlauf: ${formatGlucose(out.start, unit)} → Gipfel ${formatGlucose(out.peak, unit)} (${formatDelta(out.peak - out.start, unit)}) nach ${out.peakMinute} min" +
                (out.after3h?.let { " · 3 h ${formatGlucose(it, unit)}" }
                    ?: out.after2h?.let { " · 2 h ${formatGlucose(it, unit)}" }
                    ?: "")
        }
        if (core != null) tagPrefix + core else tagPrefix.trimEnd(' ', '·').ifEmpty { null }
    }
    is InsulinDose -> if (entry.kind == InsulinKind.BOLUS && entry.mealId.isEmpty()) {
        BolusAnalytics.bolusOutcome(entry, ts, values, minOf(now, to))?.let { b ->
            val endTxt = b.after3h?.let { "${formatGlucose(it, unit)} (3 h)" } ?: "${formatGlucose(b.nadir, unit)} (Tief)"
            "Wirkung: ${formatGlucose(b.start, unit)} → $endTxt · ${formatDelta((-b.dropPerUnit).roundToInt(), unit)}/IE"
        }
    } else null
    is ActivityEvent -> {
        val end = minOf(to, now, ActivityTracker.endOf(entry, now))
        if (ActivityTracker.isSleep(entry)) {
            BasalAnalytics.nightOutcome(maxOf(from, entry.start), end, ts, values)?.let { (s, e, drift) ->
                "Nacht: ${formatGlucose(s, unit)} → ${formatGlucose(e, unit)} (${formatDelta(drift.roundToInt(), unit)}/h)"
            }
        } else {
            ActivityAnalytics.activityOutcome(entry, end, ts, values, journal)?.let { a ->
                "Glukose: ${formatGlucose(a.startVal, unit)} → ${formatGlucose(a.endVal, unit)} (${formatDelta(a.duringDelta, unit)})" +
                    (a.postLow?.let { " · Tief danach ${formatGlucose(it, unit)}" } ?: "") +
                    (if (a.withIob) " · IOB ${num(a.startIob)} IE" else "")
            }
        }
    }
    else -> null
}
