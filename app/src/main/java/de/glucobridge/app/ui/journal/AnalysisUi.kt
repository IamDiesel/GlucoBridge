package de.glucobridge.app.ui.journal

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.SectionTitle
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.app.ui.zoneColor
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.ActivityReport
import de.glucobridge.domain.AgpHour
import de.glucobridge.domain.BasalReport
import de.glucobridge.domain.BolusReport
import de.glucobridge.domain.ContextDetector
import de.glucobridge.domain.ContextTag
import de.glucobridge.domain.Episode
import de.glucobridge.domain.Episodes
import de.glucobridge.domain.ExceptionReport
import de.glucobridge.domain.FoodReactionSummary
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalNote
import de.glucobridge.domain.MacroImpactReport
import de.glucobridge.domain.Meal
import de.glucobridge.domain.MealAnalysis
import de.glucobridge.domain.OverviewReport
import de.glucobridge.domain.Reaction
import de.glucobridge.domain.Rise
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/* AUSWERTUNG: Ueberblick (TIR/AGP), Mahlzeiten & Lebensmittel, Bolus, Basal, Bewegung/Sport und Ausnahmen. */

private fun formatError(mgdl: Int, unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MG_DL) "$mgdl mg/dL" else "${String.format(Locale.GERMANY, "%.1f", mgdl / 18.0182)} mmol/L"

private fun formatRatePerHour(mgdlPerH: Double, unit: GlucoseUnit): String {
    val v = if (unit == GlucoseUnit.MG_DL) mgdlPerH else mgdlPerH / 18.0182
    val sign = if (v > 0.05) "+" else if (v < -0.05) "−" else "±"
    return "$sign${String.format(Locale.GERMANY, "%.1f", abs(v))} ${unitLabel(unit)}/h"
}

private fun formatGlucoseFloat(mgdl: Double, unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MG_DL) mgdl.roundToInt().toString()
    else String.format(Locale.GERMANY, "%.1f", mgdl / 18.0182)

private fun shortDate(ms: Long): String = SimpleDateFormat("dd.MM.", Locale.getDefault()).format(Date(ms))

/**
 * Erfahrungskurve als kleines Diagramm: optionale Einzelverlaeufe im Hintergrund ("Spaghetti"), 80%-Band
 * und Median-Linie gegenueber dem Startwert. Funktioniert fuer 4 h, 6 h und 12 h.
 */
@Composable
internal fun ReactionChart(
    r: Reaction,
    unit: GlucoseUnit = GlucoseUnit.MG_DL,
    modifier: Modifier = Modifier,
    spaghetti: List<List<Int?>> = emptyList()
) {
    val accent = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
    val textArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    Canvas(modifier.fillMaxWidth().height(132.dp)) {
        val left = 48.dp.toPx()
        val right = size.width - 10.dp.toPx()
        val top = 10.dp.toPx()
        val bottom = size.height - 22.dp.toPx()
        val lastMinute = (r.minutes.lastOrNull() ?: 240).coerceAtLeast(1)
        val allSpaghetti = spaghetti.flatten().filterNotNull()
        val rawMin = minOf(r.lo.minOrNull() ?: 0, allSpaghetti.minOrNull() ?: 0, 0) - 5
        val rawMax = maxOf(r.hi.maxOrNull() ?: 0, allSpaghetti.maxOrNull() ?: 0, 0) + 5
        val maxV = maxOf(rawMax, 15)
        val minV = minOf(rawMin, -15)
        fun x(minute: Int): Float = left + (right - left) * minute / lastMinute.toFloat()
        fun y(v: Int): Float = bottom - (bottom - top) * (v - minV) / (maxV - minV).toFloat()

        val paint = Paint().apply {
            isAntiAlias = true
            color = textArgb
            textSize = 10.sp.toPx()
        }
        val dashLen = 4.dp.toPx()
        drawLine(grid, Offset(left, y(0)), Offset(right, y(0)), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashLen, dashLen), 0f))
        paint.textAlign = Paint.Align.CENTER
        val maxHour = lastMinute / 60
        val hourStep = if (maxHour > 6) 2 else 1
        for (h in hourStep..maxHour step hourStep) {
            drawLine(grid.copy(alpha = 0.12f), Offset(x(h * 60), top), Offset(x(h * 60), bottom), 0.75.dp.toPx())
            drawContext.canvas.nativeCanvas.drawText("$h h", x(h * 60), size.height - 5.dp.toPx(), paint)
        }
        paint.textAlign = Paint.Align.RIGHT
        val labelPad = 4.dp.toPx()
        val yTopLbl = maxOf(top + paint.textSize * 0.85f, y(maxV - 5) + 3.dp.toPx())
        drawContext.canvas.nativeCanvas.drawText(formatDelta(maxV - 5, unit), left - labelPad, yTopLbl, paint)
        drawContext.canvas.nativeCanvas.drawText("Start", left - labelPad, (y(0) + paint.textSize * 0.35f).coerceIn(top + paint.textSize, bottom), paint)
        if (minV + 5 < -8) {
            val yMinLbl = minOf(bottom - 1.dp.toPx(), y(minV + 5))
            drawContext.canvas.nativeCanvas.drawText(formatDelta(minV + 5, unit), left - labelPad, yMinLbl, paint)
        }

        for (series in spaghetti) {
            if (series.size < 2) continue
            val p = Path()
            var started = false
            for (i in r.minutes.indices) {
                val dv = series.getOrNull(i) ?: continue
                val px = x(r.minutes[i])
                val py = y(dv)
                if (!started) { p.moveTo(px, py); started = true } else p.lineTo(px, py)
            }
            if (started) drawPath(p, accent.copy(alpha = 0.25f), style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round))
        }

        if (r.minutes.size >= 2) {
            val band = Path().apply {
                moveTo(x(r.minutes[0]), y(r.hi[0]))
                for (i in 1 until r.minutes.size) lineTo(x(r.minutes[i]), y(r.hi[i]))
                for (i in r.minutes.indices.reversed()) lineTo(x(r.minutes[i]), y(r.lo[i]))
                close()
            }
            drawPath(band, accent.copy(alpha = 0.22f))
            val mid = Path().apply {
                moveTo(x(r.minutes[0]), y(r.mid[0]))
                for (i in 1 until r.minutes.size) lineTo(x(r.minutes[i]), y(r.mid[i]))
            }
            drawPath(mid, accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun TableHeaderRow(left: String, right: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(left, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(right, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

/** Die Erfahrungskurve in Zahlen; mit [base] (aktueller Messwert) zusaetzlich als absolute Werte. */
@Composable
internal fun ReactionTable(r: Reaction, base: Int?, unit: GlucoseUnit = GlucoseUnit.MG_DL) {
    val small = MaterialTheme.typography.bodySmall
    val maxH = ((r.minutes.lastOrNull() ?: 240) / 60).coerceAtLeast(1)
    val hours = if (maxH > 6) listOf(1, 2, 4, 6, 9, 12).filter { it <= maxH } else (1..maxH).toList()
    Text(
        if (base != null) "Verlauf (${unitLabel(unit)} · Änderung → geschätzter Wert)"
        else "Verlauf (Änderung in ${unitLabel(unit)})",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    for (hour in hours) {
        val (lo, mid, hi) = r.at(hour * 60) ?: continue
        Text(
            "nach $hour h: ${formatDelta(mid, unit)} (meist ${formatDelta(lo, unit)} bis ${formatDelta(hi, unit)})" +
                (if (base != null) "  →  ${formatGlucose(base + mid, unit)} (${formatGlucose(base + lo, unit)}–${formatGlucose(base + hi, unit)})" else ""),
            style = small
        )
    }
    if (r.peakMid > 0 && r.peakMinuteMid > 0) {
        Text("Gipfel meist ${formatDelta(r.peakMid, unit)} ${unitLabel(unit)} nach etwa ${r.peakMinuteMid} min.", style = small)
    }
}

/**
 * Block in der Mahlzeit-Eingabe: wie es nach aehnlichen Mahlzeiten/Lebensmitteln mit Bolus bisher verlief.
 */
@Composable
internal fun ReactionBlock(r: Reaction, base: Int?, unit: GlucoseUnit = GlucoseUnit.MG_DL) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    SectionTitle("Erfahrung")
    Text("So verlief es bisher nach: ${r.basis} mit Bolus (${r.n} Fälle).", style = MaterialTheme.typography.bodyMedium)
    ReactionChart(r, unit)
    ReactionTable(r, base, unit)
    Text(
        "Band = 8 von 10 bisherigen Fällen (${unitLabel(unit)}). Das ist Erfahrung, keine Dosierungsempfehlung.",
        style = small, color = muted
    )
}

/** Was nach einer vergangenen Mahlzeit tatsaechlich geschah. */
@Composable
internal fun OutcomeLine(e: Episode, unit: GlucoseUnit = GlucoseUnit.MG_DL) {
    val o = Episodes.outcome(e) ?: return
    Text(
        "So verlief es: Start ${formatGlucose(o.start, unit)}, Gipfel ${formatGlucose(o.peak, unit)} (${formatDelta(o.peak - o.start, unit)}) nach ${o.peakMinute} min" +
            (o.after3h?.let { ", nach 3 h ${formatGlucose(it, unit)}" } ?: "") +
            (o.after6h?.let { ", nach 6 h ${formatGlucose(it, unit)}" } ?: "") +
            (if (o.low < o.start - 20) ", tiefster Wert ${formatGlucose(o.low, unit)} nach ${o.lowMinute} min" else "") +
            " ${unitLabel(unit)}.",
        style = MaterialTheme.typography.bodyMedium
    )
}

/** Reiter "Auswertung". */
@Composable
internal fun AnalysisTab(
    vm: JournalViewModel,
    j: Journal,
    onInspectMeal: (Meal) -> Unit = {},
    onOpenDay: (Long) -> Unit = {},
    onEdit: (Editing) -> Unit
) {
    LaunchedEffect(j.meals.size) { vm.refreshEpisodes() }
    val glucoseSettings by vm.glucoseSettings.collectAsStateWithLifecycle()
    val unit = glucoseSettings.unit
    val (lowTarget, highTarget) = vm.targetRange()

    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var days by rememberSaveable { mutableIntStateOf(30) }
    var sportIobFilter by rememberSaveable { mutableIntStateOf(0) } // 0 = alle, 1 = mit IOB, 2 = ohne Bolus
    var noteDialog by remember { mutableStateOf<JournalNote?>(null) }

    val analyticsState by produceState<JournalViewModel.FullAnalytics?>(
        null, days, sportIobFilter, j, lowTarget, highTarget
    ) {
        val iobFlag = when (sportIobFilter) {
            1 -> true
            2 -> false
            else -> null
        }
        value = vm.loadAnalytics(days, iobFlag)
    }

    val analytics = analyticsState
    val exCount = analytics?.exceptions?.totalCount ?: 0
    val subTabs = listOf(
        "Überblick",
        "Mahlzeiten",
        "Bolus",
        "Basal",
        "Bewegung",
        if (exCount > 0) "Ausnahmen ($exCount)" else "Ausnahmen"
    )
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val bodyScroll = rememberScrollState()
    LaunchedEffect(subTab) { bodyScroll.scrollTo(0) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            subTabs.forEachIndexed { idx, label ->
                FilterChip(selected = subTab == idx, onClick = { subTab = idx }, label = { Text(label) })
            }
        }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(bodyScroll).padding(top = 4.dp)) {
            if (subTab != 1) {
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Zeitraum:", style = small, color = muted)
                    listOf(7, 14, 30, 90).forEach { d ->
                        FilterChip(selected = days == d, onClick = { days = d }, label = { Text("$d T") })
                    }
                }
            }
            Spacer(Modifier.height(6.dp))

            when (subTab) {
                0 -> OverviewSection(vm, j, analytics, lowTarget, highTarget, unit, onEdit)
                1 -> MealsSection(j, analytics?.macroImpact, lowTarget, highTarget, unit, onInspectMeal)
                2 -> BolusSection(j, analytics?.bolus, unit, onEdit)
                3 -> BasalSection(j, analytics?.basal, unit, onOpenDay)
                4 -> ActivitySection(j, analytics?.activity, sportIobFilter, onIobFilter = { sportIobFilter = it }, unit, onOpenDay)
                else -> ExceptionsSection(
                    j = j,
                    report = analytics?.exceptions,
                    unit = unit,
                    onInspectMeal = onInspectMeal,
                    onEditNote = { noteDialog = it }
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    noteDialog?.let { note ->
        NoteDialog(
            note = note,
            isNew = false,
            onSave = { vm.saveNote(it); noteDialog = null },
            onDelete = { vm.deleteNote(note.id); noteDialog = null },
            onDismiss = { noteDialog = null }
        )
    }
}

@Composable
private fun OverviewSection(
    vm: JournalViewModel,
    j: Journal,
    analytics: JournalViewModel.FullAnalytics?,
    lowTarget: Int,
    highTarget: Int,
    unit: GlucoseUnit,
    onEdit: (Editing) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val rises by produceState<List<Rise>>(emptyList(), j) { value = vm.unexplainedRises() }
    val check = remember(j.episodes, j.meals, j.doses, j.activities, j.notes, j.therapy) { MealAnalysis.selfCheck(j) }

    val ov = analytics?.overview
    if (analytics == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
    } else if (ov == null) {
        Text("Für die letzten ${analytics.days} Tage liegen noch zu wenige Glukosewerte in der App vor.", style = MaterialTheme.typography.bodyMedium, color = muted)
    } else {
        SectionTitle("Zeit im Zielbereich (${ov.days} Tage)")
        TirBar(ov, unit)
        Spacer(Modifier.height(10.dp))
        Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                KpiCol("Ø Glukose", "${formatGlucoseFloat(ov.meanMgDl, unit)} ${unitLabel(unit)}")
                KpiCol("GMI", "${String.format(Locale.GERMANY, "%.1f", ov.gmiPct)} %")
                KpiCol("Streuung (CV)", "${ov.cvPct.roundToInt()} %")
            }
        }
        val bolusRep = analytics.bolus
        val basalRep = analytics.basal
        val tdd = bolusRep?.avgTdd
        if (tdd != null && tdd > 0.0) {
            Spacer(Modifier.height(8.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        KpiCol("Ø Bolus / Tag", "${num(bolusRep.avgDailyBolus ?: 0.0)} IE")
                        KpiCol("Ø Basal / Tag", "${num(bolusRep.avgDailyBasal ?: 0.0)} IE")
                        KpiCol("Ø Gesamt (TDD)", "${num(tdd)} IE")
                    }
                    basalRep?.basalShareOfTddPct?.let { share ->
                        Spacer(Modifier.height(4.dp))
                        Text("Basal-Anteil: $share %", style = small, color = muted)
                    }
                }
            }
        }
        if (ov.agp.size >= 6) {
            SectionTitle("24h-Tagesprofil (AGP)")
            AgpChart(ov.agp, lowTarget, highTarget, unit)
            Text("Dunkle Linie = Median (${unitLabel(unit)}), inneres Band = 50 % der Werte (25.–75.), äußeres = 80 % (10.–90.).", style = small, color = muted)
        }
    }

    if (check != null) {
        SectionTitle("Treffgenauigkeit Mahlzeiten-Erfahrungskurve")
        Text(
            "Geprüft an ${check.n} Mahlzeiten: ${(check.inBand * 100).roundToInt()} % lagen im Band (Soll: 80 %).",
            style = MaterialTheme.typography.bodyMedium
        )
        listOf("1 h", "2 h", "3 h").forEachIndexed { i, label ->
            Text(
                "nach $label: Mitte Ø ${formatError(check.error[i], unit)} daneben (ohne Kurve ${formatError(check.errorFlat[i], unit)}).",
                style = small
            )
        }
    }

    if (rises.isNotEmpty()) {
        SectionTitle("Anstiege ohne Eintrag (letzte 3 Tage)")
        Text(
            "Antippen öffnet die Eingabe zur passenden Zeit.",
            style = small, color = muted
        )
        TableHeaderRow("Zeitpunkt · Verlauf (${unitLabel(unit)})", "Anstieg (${unitLabel(unit)})")
        rises.forEach { rise ->
            ListRow(
                "${dayLabel(rise.start)}  ${clock(rise.start)}",
                "von ${formatGlucose(rise.startValue, unit)} auf ${formatGlucose(rise.peakValue, unit)} ${unitLabel(unit)} bis ${clock(rise.peak)}",
                formatDelta(rise.delta, unit)
            ) { onEdit(Editing.MealEdit(Meal(vm.newId(), rise.start, emptyList()), null, true)) }
            HorizontalDivider()
        }
    }
}

@Composable
private fun KpiCol(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TirBar(ov: OverviewReport, unit: GlucoseUnit) {
    val lowColor = zoneColor(Zone.LOW)
    val veryLowColor = Color(0xFFB71C1C)
    val inColor = zoneColor(Zone.IN_RANGE)
    val highColor = zoneColor(Zone.HIGH)
    val veryHighColor = Color(0xFFE65100)
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val segments = listOf(
        ov.veryLowPct to veryLowColor,
        ov.lowPct to lowColor,
        ov.inRangePct to inColor,
        ov.highPct to highColor,
        ov.veryHighPct to veryHighColor
    )
    Canvas(Modifier.fillMaxWidth().height(18.dp)) {
        var x = 0f
        val r = CornerRadius(9.dp.toPx(), 9.dp.toPx())
        drawRoundRect(trackColor, size = size, cornerRadius = r)
        val clip = Path().apply {
            addRoundRect(RoundRect(0f, 0f, size.width, size.height, r))
        }
        clipPath(clip) {
            for ((pct, col) in segments) {
                val w = (size.width * (pct / 100.0)).toFloat().coerceAtLeast(0f)
                if (w > 0f && x < size.width) {
                    val drawW = minOf(w, size.width - x)
                    drawRect(col, topLeft = Offset(x, 0f), size = Size(drawW, size.height))
                    x += drawW
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    val legend = listOf(
        Triple("<${formatGlucose(54, unit)} ${unitLabel(unit)}", ov.veryLowPct, veryLowColor),
        Triple("Tief", ov.lowPct, lowColor),
        Triple("Ziel", ov.inRangePct, inColor),
        Triple("Hoch", ov.highPct, highColor),
        Triple(">${formatGlucose(250, unit)} ${unitLabel(unit)}", ov.veryHighPct, veryHighColor)
    )
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        legend.forEach { (lbl, pct, col) ->
            if (pct >= 0.5 || lbl == "Ziel") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(10.dp)) { drawCircle(col) }
                    Spacer(Modifier.width(4.dp))
                    Text("$lbl ${pct.roundToInt()} %", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun AgpChart(agp: List<AgpHour>, lowTarget: Int, highTarget: Int, unit: GlucoseUnit) {
    val lineColor = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val bandColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
    val textArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    Canvas(Modifier.fillMaxWidth().height(155.dp)) {
        val left = 44.dp.toPx()
        val right = size.width - 10.dp.toPx()
        val top = 10.dp.toPx()
        val bottom = size.height - 20.dp.toPx()
        val minV = minOf(lowTarget, agp.minOf { it.p10 }) - 10
        val maxV = maxOf(highTarget, agp.maxOf { it.p90 }) + 10
        val span = (maxV - minV).coerceAtLeast(30)
        fun x(h: Int): Float = left + (right - left) * h / 23f
        fun y(v: Int): Float = bottom - (bottom - top) * (v - minV) / span.toFloat()

        drawRect(bandColor, topLeft = Offset(left, y(highTarget)), size = Size(right - left, (y(lowTarget) - y(highTarget)).coerceAtLeast(0f)))

        val p10p90 = Path().apply {
            moveTo(x(agp.first().hour), y(agp.first().p90))
            for (h in agp.drop(1)) lineTo(x(h.hour), y(h.p90))
            for (h in agp.reversed()) lineTo(x(h.hour), y(h.p10))
            close()
        }
        drawPath(p10p90, lineColor.copy(alpha = 0.16f))

        val p25p75 = Path().apply {
            moveTo(x(agp.first().hour), y(agp.first().p75))
            for (h in agp.drop(1)) lineTo(x(h.hour), y(h.p75))
            for (h in agp.reversed()) lineTo(x(h.hour), y(h.p25))
            close()
        }
        drawPath(p25p75, lineColor.copy(alpha = 0.30f))

        val med = Path().apply {
            moveTo(x(agp.first().hour), y(agp.first().p50))
            for (h in agp.drop(1)) lineTo(x(h.hour), y(h.p50))
        }
        drawPath(med, onSurface, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))

        val paint = Paint().apply { isAntiAlias = true; color = textArgb; textSize = 10.sp.toPx(); textAlign = Paint.Align.CENTER }
        for (hr in listOf(0, 6, 12, 18, 23)) {
            val lbl = if (hr == 23) "24" else "%02d".format(hr)
            drawContext.canvas.nativeCanvas.drawText(lbl, x(hr), size.height - 4.dp.toPx(), paint)
        }
        paint.textAlign = Paint.Align.RIGHT
        val labelPad = 4.dp.toPx()
        drawContext.canvas.nativeCanvas.drawText(formatGlucose(highTarget, unit), left - labelPad, (y(highTarget) + 3.dp.toPx()).coerceIn(top + paint.textSize, bottom), paint)
        drawContext.canvas.nativeCanvas.drawText(formatGlucose(lowTarget, unit), left - labelPad, (y(lowTarget) + 3.dp.toPx()).coerceIn(top + paint.textSize, bottom), paint)
    }
}

@Composable
private fun MealsSection(
    j: Journal,
    macroImpact: MacroImpactReport?,
    lowTarget: Int,
    highTarget: Int,
    unit: GlucoseUnit,
    onInspectMeal: (Meal) -> Unit
) {
    var onlyQuiet by rememberSaveable { mutableStateOf(true) }
    var sortMode by rememberSaveable { mutableIntStateOf(0) } // 0 = haeufigste, 1 = hoechster Gipfel, 2 = Streuung
    var expandedKey by rememberSaveable { mutableStateOf<String?>(null) }

    val cases = remember(j.episodes, j.meals, j.doses, j.activities, j.notes, j.therapy) {
        MealAnalysis.cases(j).sortedByDescending { it.meal.time }
    }
    val summaries = remember(j.episodes, j.meals, j.doses, j.activities, j.notes, j.therapy, onlyQuiet, sortMode) {
        val list = MealAnalysis.byDishOrFood(j, onlyQuiet = onlyQuiet)
        when (sortMode) {
            1 -> list.sortedByDescending { it.avgPeakDelta }
            2 -> list.sortedByDescending { it.lateRiseCount }
            else -> list
        }
    }
    val byPart = remember(j.episodes, j.meals, j.doses, j.activities, j.notes, j.therapy, onlyQuiet) {
        MealAnalysis.byDayPart(j, onlyQuiet = onlyQuiet)
    }
    val hypoStats = remember(j.episodes, j.meals, j.doses, lowTarget, highTarget) {
        MealAnalysis.hypoRescues(j, lowTarget, highTarget)
    }

    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val minReq = j.therapy.minQuietCases.coerceIn(1, 20)

    Text(
        "Auswertung umfasst alle gespeicherten Mahlzeiten mit eingetragenem Bolus und mindestens 4 h Verlauf (${cases.size} von ${j.meals.size}, ruhig: ${cases.count { it.quiet }}). Mindestanzahl: $minReq.",
        style = MaterialTheme.typography.bodyMedium
    )
    if (cases.size < minReq) {
        Spacer(Modifier.height(6.dp))
        Text(
            "Neue Einträge zählen automatisch, sobald 4–6 h vergangen sind. Unter Einstellungen lässt sich auch ein LibreView-Export einlesen.",
            style = small, color = muted
        )
    }

    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = onlyQuiet, onClick = { onlyQuiet = !onlyQuiet }, label = { Text(if (onlyQuiet) "Nur ruhige Fälle" else "Alle Fälle (inkl. Sport)") })
        listOf("Häufigste", "Höchster Gipfel", "Spätanstieg").forEachIndexed { i, lbl ->
            FilterChip(selected = sortMode == i, onClick = { sortMode = i }, label = { Text(lbl) })
        }
    }

    if (summaries.isNotEmpty()) {
        SectionTitle("Gerichte & Lebensmittel (${summaries.size})")
        TableHeaderRow("Gericht / Lebensmittel", "Ø Gipfel (${unitLabel(unit)})")
        summaries.take(25).forEach { s ->
            DishReactionRow(s, expanded = expandedKey == s.key, unit = unit, j = j, onToggle = {
                expandedKey = if (expandedKey == s.key) null else s.key
            }, onInspectMeal = onInspectMeal)
            HorizontalDivider()
        }
        if (summaries.size > 25) {
            Text("… und ${summaries.size - 25} weitere.", style = small, color = muted)
        }
    }

    if (macroImpact != null && macroImpact.hasAnyComparison) {
        SectionTitle("Einfluss von Nährwerten")
        val fpeHi = macroImpact.fpeHighLateDelta
        val fpeLo = macroImpact.fpeLowLateDelta
        if (fpeHi != null && fpeLo != null) {
            ListRow(
                "Fett & Eiweiß (3→6 h Spätphase)",
                "≥ 1,5 FPE (${macroImpact.fpeHighCount}×): ${formatDelta(fpeHi, unit)} vs. < 1,5 FPE (${macroImpact.fpeLowCount}×): ${formatDelta(fpeLo, unit)} ${unitLabel(unit)}",
                "${formatDelta(fpeHi - fpeLo, unit)} ${unitLabel(unit)}",
                onClick = null
            )
            HorizontalDivider()
        }
        val sugHiMin = macroImpact.sugarHighPeakMin
        val sugLoMin = macroImpact.sugarLowPeakMin
        val sugHiPeak = macroImpact.sugarHighPeakDelta
        val sugLoPeak = macroImpact.sugarLowPeakDelta
        if (sugHiMin != null && sugLoMin != null) {
            val peakInfo = if (sugHiPeak != null && sugLoPeak != null) {
                " · Gipfel ${formatDelta(sugHiPeak, unit)} vs. ${formatDelta(sugLoPeak, unit)} ${unitLabel(unit)}"
            } else ""
            ListRow(
                "Zuckeranteil (≥ 35 % vs. < 35 % der KH)",
                "Zuckerreich (${macroImpact.sugarHighCount}×) nach $sugHiMin min vs. komplex (${macroImpact.sugarLowCount}×) nach $sugLoMin min$peakInfo",
                "${sugHiMin} vs. ${sugLoMin} min",
                onClick = null
            )
            HorizontalDivider()
        }
        val fibHi = macroImpact.fiberHighPeakDelta
        val fibLo = macroImpact.fiberLowPeakDelta
        if (fibHi != null && fibLo != null) {
            ListRow(
                "Ballaststoffe (≥ 6 g vs. < 6 g)",
                "Ballaststoffreich (${macroImpact.fiberHighCount}×): Gipfel ${formatDelta(fibHi, unit)} vs. niedrig (${macroImpact.fiberLowCount}×): ${formatDelta(fibLo, unit)} ${unitLabel(unit)}",
                "${formatDelta(fibHi - fibLo, unit)} ${unitLabel(unit)}",
                onClick = null
            )
            HorizontalDivider()
        }
    }

    if (byPart.isNotEmpty()) {
        SectionTitle("Erfahrungskurve je Tageszeit")
        byPart.forEach { (part, r) ->
            Text("${part.label.replaceFirstChar { it.uppercase() }} · ${r.n} Fälle", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            ReactionChart(r, unit)
            ReactionTable(r, null, unit)
            Spacer(Modifier.height(10.dp))
        }
    }

    hypoStats?.let { hs ->
        SectionTitle("Hypo-Korrektur ohne Bolus (${hs.count}×)")
        Text(
            "Im Schnitt ${num(hs.avgCarbs)} g KH → Anstieg ${formatDelta(hs.avgRisePer10g, unit)} ${unitLabel(unit)} je 10 g KH · danach >Ziel in ${hs.overshootPct} %.",
            style = MaterialTheme.typography.bodyMedium
        )
    }

    if (cases.isNotEmpty()) {
        SectionTitle("Einzelne Verläufe (antippen für Details)")
        TableHeaderRow("Mahlzeit · Verlauf (${unitLabel(unit)})", "Gipfel (${unitLabel(unit)})")
        cases.take(MAX_ROWS).forEach { c ->
            val o = Episodes.outcome(c.episode) ?: return@forEach
            val ctxTags = buildList {
                if (c.hasSport) add("Sport")
                if (c.stacked) add("überlagert")
                c.contexts.forEach { add(it.label) }
            }
            val leadTxt = c.leadMin?.let { if (it == 0) "SEA 0 min" else if (it > 0) "SEA $it min" else "nachher" }
            val sub = buildList {
                add("${num(c.meal.carbs)} g KH · ${num(c.units)} IE")
                if (leadTxt != null) add(leadTxt)
                add("Start ${formatGlucose(o.start, unit)} → Gipfel ${formatGlucose(o.peak, unit)} (${o.peakMinute} min)")
                o.after3h?.let { add("3 h ${formatGlucose(it, unit)}") }
                if (ctxTags.isNotEmpty()) add(ctxTags.joinToString(", "))
            }.joinToString(" · ")
            ListRow(
                "${shortDate(c.meal.time)} ${clock(c.meal.time)}  ${mealTitle(c.meal)}".take(48),
                sub,
                formatDelta(o.peak - o.start, unit)
            ) { onInspectMeal(c.meal) }
            HorizontalDivider()
        }
        if (cases.size > MAX_ROWS) Text("… und ${cases.size - MAX_ROWS} ältere.", style = small, color = muted)
    }
}

@Composable
private fun DishReactionRow(
    s: FoodReactionSummary,
    expanded: Boolean,
    unit: GlucoseUnit,
    j: Journal,
    onToggle: () -> Unit,
    onInspectMeal: (Meal) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val tag = if (s.isDish) "Gericht" else "Lebensmittel"
    val macroNote = listOfNotNull(
        s.avgFat?.takeIf { it >= 15.0 }?.let { "Fett Ø ${num(it)} g" },
        s.avgProtein?.takeIf { it >= 20.0 }?.let { "Eiweiß Ø ${num(it)} g" }
    ).joinToString(", ")
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    "$tag · ${s.quietCount} ruhig (${s.totalCount} gesamt) · Ø ${num(s.avgCarbs)} g KH" +
                        (s.avgAfter3h?.let { " · 3 h ${formatDelta(it, unit)} ${unitLabel(unit)}" } ?: "") +
                        (if (macroNote.isNotEmpty()) " · $macroNote" else "") +
                        (if (s.lateRiseCount > 0) " · ${s.lateRiseCount}× Spätanstieg" else ""),
                    style = small, color = muted
                )
                s.bestTimingHint?.let { hint ->
                    Text(hint, style = small, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text("Ø ${formatDelta(s.avgPeakDelta, unit)}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            val reaction = s.reaction
            if (reaction != null) {
                val mins = reaction.minutes
                val spaghetti = s.cases.take(8).map { c -> mins.map { m -> c.episode.delta(m) } }
                ReactionChart(reaction, unit, spaghetti = spaghetti)
                ReactionTable(reaction, null, unit)
            } else {
                Text("Unter der aktuellen Mindestanzahl (${j.therapy.minQuietCases}) – Einzelverläufe:", style = small, color = muted)
            }
            s.cases.take(6).forEach { c ->
                val o = Episodes.outcome(c.episode) ?: return@forEach
                Row(
                    Modifier.fillMaxWidth().clickable { onInspectMeal(c.meal) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${shortDate(c.meal.time)} ${clock(c.meal.time)} · ${num(c.meal.carbs)} g KH · ${num(c.units)} IE",
                        style = small, modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${formatDelta(o.peak - o.start, unit)} ${unitLabel(unit)} (${o.peakMinute} min)" + (if (!c.quiet) " *" else ""),
                        style = small, fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun BolusSection(j: Journal, report: BolusReport?, unit: GlucoseUnit, onEdit: (Editing) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    if (report == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val minN = j.therapy.minQuietCases.coerceIn(1, 20)

    SectionTitle("Korrektur-Bolus (ohne Mahlzeit)")
    if (report.corrections.isEmpty()) {
        Text("Keine isolierten Korrektur-Boli (±3 h ohne Mahlzeit) im gewählten Zeitraum gefunden.", style = small, color = muted)
    } else {
        Text(
            "Gefunden: ${report.corrections.size} isolierte Korrekturen (davon ${report.quietCorrections.size} ruhig, Mindestanzahl $minN).",
            style = MaterialTheme.typography.bodyMedium
        )
        report.observedCfOverall?.let { cf ->
            Text(
                "Beobachteter Abfall je 1 IE: Ø ${formatDelta((-cf).roundToInt(), unit)} ${unitLabel(unit)}.",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary
            )
        }
        val avgTdd = report.avgTdd
        val ref1800 = report.referenceIsf1800
        val earlyIsf = report.isfEarlierMedian
        val recentIsf = report.isfRecentMedian
        if (avgTdd != null || (earlyIsf != null && recentIsf != null)) {
            Spacer(Modifier.height(6.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Insulinempfindlichkeit (ISF & Orientierung)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (avgTdd != null && ref1800 != null) {
                        val b = report.avgDailyBolus
                        val ba = report.avgDailyBasal
                        val splitTxt = if (b != null && ba != null) " (${num(b)} IE Bolus + ${num(ba)} IE Basal)" else ""
                        Text(
                            "Ø Tagesdosis (TDD): ${num(avgTdd)} IE$splitTxt · Orientierung nach 1800er-Regel: ~${formatGlucose(ref1800.roundToInt(), unit)} ${unitLabel(unit)}/IE",
                            style = small, color = muted
                        )
                    }
                    if (earlyIsf != null && recentIsf != null) {
                        Text(
                            "Verlauf ruhige Korrekturen: früher Ø ${formatDelta((-earlyIsf).roundToInt(), unit)} → zuletzt Ø ${formatDelta((-recentIsf).roundToInt(), unit)} ${unitLabel(unit)}/IE",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
        report.correctionCurvePerUnit?.let { r ->
            Spacer(Modifier.height(4.dp))
            ReactionChart(r, unit)
            ReactionTable(r, null, unit)
        }
        if (report.corrections.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            TableHeaderRow("Korrektur · Verlauf (${unitLabel(unit)})", "Wirkung (${unitLabel(unit)}/IE)")
        }
        report.corrections.take(12).forEach { c ->
            val desc = "${num(c.dose.units)} IE · Start ${formatGlucose(c.start, unit)} → " +
                (c.after3h?.let { "3 h ${formatGlucose(it, unit)}" } ?: "Tief ${formatGlucose(c.nadir, unit)}") +
                (if (!c.quiet) " · nicht ruhig" else "")
            ListRow(
                "${shortDate(c.dose.time)} ${clock(c.dose.time)}  Bolus",
                desc,
                formatDelta((-c.dropPerUnit).roundToInt(), unit)
            ) { onEdit(Editing.DoseEdit(c.dose, false)) }
            HorizontalDivider()
        }
        if (report.corrections.size > 12) {
            Text("… und ${report.corrections.size - 12} weitere.", style = small, color = muted)
        }
    }

    if (report.seaBuckets.isNotEmpty()) {
        SectionTitle("Spritz-Ess-Abstand (SEA)")
        TableHeaderRow("Abstand · Verlauf (${unitLabel(unit)})", "Ø Gipfel (${unitLabel(unit)})")
        report.seaBuckets.forEach { b ->
            ListRow(
                "${b.label} (${b.count}×)",
                "Gipfel nach Ø ${b.medianPeakMin} min" + (b.medianAfter3h?.let { " · nach 3 h ${formatDelta(it, unit)}" } ?: ""),
                formatDelta(b.medianPeakDelta, unit),
                onClick = null
            )
            HorizontalDivider()
        }
    }

    report.splitComparison?.let { sc ->
        SectionTitle("Split-Bolus vs. Einzelbolus")
        TableHeaderRow("Strategie · Verlauf (${unitLabel(unit)})", "Ø Gipfel (${unitLabel(unit)})")
        val singleDetail = listOfNotNull(
            sc.singleMedianLateDelta?.let { "Spätanstieg 3–6 h ${formatDelta(it, unit)}" },
            sc.singleHypoPct?.let { "Hypo-Anteil $it %" }
        ).joinToString(" · ")
        ListRow(
            "Einzelbolus (${sc.singleCount}×)",
            singleDetail,
            sc.singleMedianPeak?.let { formatDelta(it, unit) } ?: "–",
            onClick = null
        )
        HorizontalDivider()
        val splitDetail = listOfNotNull(
            sc.splitMedianLateDelta?.let { "Spätanstieg 3–6 h ${formatDelta(it, unit)}" },
            sc.splitHypoPct?.let { "Hypo-Anteil $it %" }
        ).joinToString(" · ")
        ListRow(
            "Split-Bolus (${sc.splitCount}×)",
            splitDetail,
            sc.splitMedianPeak?.let { formatDelta(it, unit) } ?: "–",
            onClick = null
        )
        HorizontalDivider()
    }

    val activeParts = report.byDayPart.filter { it.correctionCount > 0 || it.mealCount > 0 }
    if (activeParts.isNotEmpty()) {
        SectionTitle("Abgleich nach Tageszeit")
        activeParts.forEach { dp ->
            val title = dp.part.label.replaceFirstChar { it.uppercase() }
            val observedCf = dp.observedCf
            val median3h = dp.medianMeal3hDelta
            val line1 = if (observedCf != null) {
                "Korrektur (${dp.correctionCount}×): Ø ${formatDelta((-observedCf).roundToInt(), unit)} ${unitLabel(unit)}/IE" +
                    (dp.configuredCf?.let { " (eingestellt ${formatGlucose(it.roundToInt(), unit)} ${unitLabel(unit)}/IE)" } ?: "")
            } else null
            val line2 = if (median3h != null) {
                "Mahlzeiten (${dp.mealCount}×): nach 3 h ${formatDelta(median3h, unit)} ${unitLabel(unit)}" +
                    (dp.configuredCarbFactor?.let { " (Faktor ${num(it)} IE/10 g KH)" } ?: "")
            } else null
            if (line1 != null || line2 != null) {
                ListRow(title, listOfNotNull(line1, line2).joinToString("\n"), "", onClick = null)
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun BasalSection(j: Journal, report: BasalReport?, unit: GlucoseUnit, onOpenDay: (Long) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    if (report == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val minN = j.therapy.minQuietCases.coerceIn(1, 20)
    var nightFilter by rememberSaveable { mutableIntStateOf(0) } // 0 = ruhig, 1 = nach Sport, 2 = nach Alkohol

    SectionTitle("Nacht- & Nüchtern-Drift (${j.therapy.basalName})")
    Text(
        "Ausgewertet werden Schlafphasen (bzw. 00–06 Uhr) mindestens 4 h nach letzter Mahlzeit/Bolus: " +
            "${report.quietNights.size} ruhig, ${report.sportNights.size} nach Sport, ${report.alcoholNights.size} nach Alkohol.",
        style = MaterialTheme.typography.bodyMedium
    )
    report.quietDriftPerHour?.let { d ->
        Spacer(Modifier.height(4.dp))
        Text(
            "Ruhige Nächte: Drift im Median ${formatRatePerHour(d, unit)}" +
                (report.sportDriftPerHour?.let { " · nach Sport ${formatRatePerHour(it, unit)}" } ?: "") +
                (report.alcoholDriftPerHour?.let { " · nach Alkohol ${formatRatePerHour(it, unit)}" } ?: ""),
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary
        )
    } ?: Text("Für eine ruhige Nachtkurve braucht es mindestens $minN ruhige Nächte.", style = small, color = muted)

    report.quietCurve?.let { r ->
        Spacer(Modifier.height(6.dp))
        ReactionChart(r, unit, spaghetti = report.quietNights.take(10).map { it.hourlyDeltas })
        ReactionTable(r, null, unit)
    }

    val earlyD = report.quietEarlyDriftPerHour
    val dawnD = report.quietDawnDriftPerHour
    val beamMed = report.quietBeamMedian
    val basalShare = report.basalShareOfTddPct
    val lowFpeLate = report.lowFpeLateDriftPerHour
    val qDrift = report.quietDriftPerHour
    if (qDrift != null || (earlyD != null && dawnD != null) || beamMed != null || basalShare != null || lowFpeLate != null) {
        Spacer(Modifier.height(8.dp))
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Wissenschaftliche Basal-Kriterien", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                qDrift?.let { d ->
                    val corrTxt = "±${formatGlucoseFloat(5.0, unit)} ${unitLabel(unit)}/h"
                    val status = when {
                        abs(d) <= 3.0 -> "sehr stabil (Zielkorridor $corrTxt)"
                        abs(d) <= 5.0 -> "im Zielkorridor ($corrTxt)"
                        d < -5.0 -> "starker Abfall (> ${formatGlucoseFloat(5.0, unit)} ${unitLabel(unit)}/h)"
                        else -> "deutlicher Anstieg (> +${formatGlucoseFloat(5.0, unit)} ${unitLabel(unit)}/h)"
                    }
                    Text("• Gesamte Nacht: ${formatRatePerHour(d, unit)} – $status", style = small)
                }
                if (earlyD != null && dawnD != null) {
                    Text(
                        "• Frühe Nacht (00–03 h): ${formatRatePerHour(earlyD, unit)} · Morgen/Dawn (03–06 h): ${formatRatePerHour(dawnD, unit)}",
                        style = small
                    )
                }
                beamMed?.let { b ->
                    val bHint = when {
                        b >= 50 -> " (≥ +${formatGlucoseFloat(50.0, unit)} ${unitLabel(unit)} Abfall – mögl. Überbasalisierung)"
                        b <= -30 -> " (≤ −${formatGlucoseFloat(30.0, unit)} ${unitLabel(unit)} Anstieg – mögl. Basalmangel / Dawn)"
                        else -> " (unauffällig)"
                    }
                    Text("• BeAM (Schlafengehen − Morgen): ${formatDelta(b, unit)} ${unitLabel(unit)}$bHint", style = small)
                }
                basalShare?.let { pct ->
                    val shareHint = when {
                        pct > 55 -> " (> 55 % – eher hoch)"
                        pct < 35 -> " (< 35 % – eher niedrig)"
                        else -> " (üblich ca. 40–50 %)"
                    }
                    val tddTxt = report.avgTdd?.let { " von ${num(it)} IE TDD" } ?: ""
                    Text("• Basal-Anteil: $pct %$tddTxt$shareHint", style = small)
                }
                lowFpeLate?.let { lf ->
                    Text("• 4–6 h nach fettarmen Mahlzeiten (< 1 FPE): ${formatRatePerHour(lf, unit)}", style = small)
                }
            }
        }
    }

    if (report.doseGroups.isNotEmpty()) {
        SectionTitle("Vergleich nach Basaldosis (24 h)")
        TableHeaderRow("Basaldosis (24 h)", "Drift (${unitLabel(unit)}/h)")
        report.doseGroups.forEach { g ->
            ListRow("${num(g.units)} IE", "${g.nights} ruhige Nächte", formatRatePerHour(g.medianDriftPerHour, unit), onClick = null)
            HorizontalDivider()
        }
    }

    if (report.phaseBuckets.isNotEmpty()) {
        SectionTitle("Wirkverlauf nach Stunden seit ${j.therapy.basalName}-Gabe")
        Text(
            "Empirischer Glukose-Drift in ruhigen 2h-Abschnitten (mind. 4 h nach Mahlzeit/Bolus, ohne Sport/Ausnahmen) – zeigt, wie stabil dein Basal über die Wirkdauer trägt.",
            style = small,
            color = muted
        )
        Spacer(Modifier.height(4.dp))
        TableHeaderRow("Stunden nach Gabe", "Drift (${unitLabel(unit)}/h)")
        report.phaseBuckets.forEach { b ->
            ListRow(b.label, "${b.samples} ruhige 2h-Abschnitte", formatRatePerHour(b.medianDriftPerHour, unit), onClick = null)
            HorizontalDivider()
        }
    }

    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Ruhige Nächte", "Nach Sport", "Nach Alkohol").forEachIndexed { idx, lbl ->
            FilterChip(selected = nightFilter == idx, onClick = { nightFilter = idx }, label = { Text(lbl) })
        }
    }
    val list = when (nightFilter) {
        1 -> report.sportNights
        2 -> report.alcoholNights
        else -> report.quietNights
    }
    if (list.isEmpty()) {
        Text("Keine Nächte in dieser Kategorie.", style = small, color = muted)
    } else {
        TableHeaderRow("Nacht · Verlauf (${unitLabel(unit)})", "Drift (${unitLabel(unit)}/h)")
        list.take(20).forEach { n ->
            val label = "${shortDate(n.start)} · ${if (n.fromSleep) "Schlaf" else "Nacht"} ${clock(n.start)}–${clock(n.end)}"
            val sub = "${formatGlucose(n.startVal, unit)} → ${formatGlucose(n.endVal, unit)} ${unitLabel(unit)} (Tief ${formatGlucose(n.minVal, unit)})" +
                (n.basalUnits24h?.let { " · Basal ${num(it)} IE" } ?: "")
            ListRow(label, sub, formatRatePerHour(n.driftPerHour, unit)) { onOpenDay(n.start) }
            HorizontalDivider()
        }
        if (list.size > 20) {
            Text("… und ${list.size - 20} weitere.", style = small, color = muted)
        }
    }
}

@Composable
private fun ActivitySection(
    j: Journal,
    report: ActivityReport?,
    iobFilter: Int,
    onIobFilter: (Int) -> Unit,
    unit: GlucoseUnit,
    onOpenDay: (Long) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    if (report == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    var expandedType by rememberSaveable { mutableStateOf<String?>(null) }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Alle Einheiten", "Mit Bolus (IOB ≥ 0,5 IE)", "Ohne Bolus").forEachIndexed { idx, lbl ->
            FilterChip(selected = iobFilter == idx, onClick = { onIobFilter(idx) }, label = { Text(lbl) })
        }
    }
    Text("IOB = noch aktives Bolus-Insulin im Körper (Insulin on Board).", style = small, color = muted)

    if (report.byType.isEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text("Noch keine ausgewerteten Trainings oder Spaziergänge (ab 10 min) mit Glukosedaten in diesem Zeitraum.", style = small, color = muted)
        return
    }

    SectionTitle("Wirkung nach Sportart (${report.cases.size} Einheiten)")
    TableHeaderRow("Sportart · Kennwerte", "Ø Verlauf (${unitLabel(unit)} / 30 min)")
    report.byType.forEach { s ->
        val expanded = expandedType == s.type
        Column(Modifier.fillMaxWidth().clickable { expandedType = if (expanded) null else s.type }.padding(vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${s.type} (${s.count}×)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    val meta = buildList {
                        add("Ø ${s.avgDurationMin} min")
                        s.avgHr?.let { add("Ø Puls $it bpm") }
                        s.medianPostLow?.let { add("Tief danach ${formatGlucose(it, unit)} ${unitLabel(unit)} (Hypo ${s.hypoAfterPct} %)") }
                    }.joinToString(" · ")
                    Text(meta, style = small, color = muted)
                    val iobCompare = when {
                        s.withIobDeltaPer30Min != null && s.noIobDeltaPer30Min != null ->
                            "mit Bolus (${s.withIobCount}×): ${formatDelta(s.withIobDeltaPer30Min!!.roundToInt(), unit)} · ohne Bolus (${s.noIobCount}×): ${formatDelta(s.noIobDeltaPer30Min!!.roundToInt(), unit)} ${unitLabel(unit)}/30 min"
                        s.withIobDeltaPer30Min != null ->
                            "mit Bolus (${s.withIobCount}×): ${formatDelta(s.withIobDeltaPer30Min!!.roundToInt(), unit)} ${unitLabel(unit)}/30 min"
                        s.noIobDeltaPer30Min != null ->
                            "ohne Bolus (${s.noIobCount}×): ${formatDelta(s.noIobDeltaPer30Min!!.roundToInt(), unit)} ${unitLabel(unit)}/30 min"
                        else -> ""
                    }
                    if (iobCompare.isNotEmpty()) Text(iobCompare, style = small, color = muted)
                }
                Text(
                    formatDelta(s.medianDeltaPer30Min.roundToInt(), unit),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold
                )
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                s.postCurve?.let { curve ->
                    ReactionChart(curve, unit, spaghetti = s.cases.take(8).map { it.postDeltas })
                    ReactionTable(curve, null, unit)
                } ?: Text("Nachwirkungskurve ab ${j.therapy.minQuietCases} Einheiten.", style = small, color = muted)
                s.cases.take(6).forEach { c ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenDay(c.event.start) }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${shortDate(c.event.start)} ${clock(c.event.start)} (${c.durationMin} min): " +
                                "${formatGlucose(c.startVal, unit)} → ${formatGlucose(c.endVal, unit)} ${unitLabel(unit)} (${formatDelta(c.duringDelta, unit)})" +
                                (if (c.withIob) " · IOB ${num(c.startIob)} IE" else ""),
                            style = small,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (s.cases.size > 6) {
                    Text("… und ${s.cases.size - 6} weitere.", style = small, color = muted)
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun ExceptionsSection(
    j: Journal,
    report: ExceptionReport?,
    unit: GlucoseUnit,
    onInspectMeal: (Meal) -> Unit,
    onEditNote: (JournalNote) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    if (report == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }

    if (report.alcoholCases.isEmpty() && report.comparisons.isEmpty()) {
        Text(
            "Noch keine Ausnahmen im gewählten Zeitraum. Alkoholische Getränke (z. B. Bier, Wein, Cocktail) erkennt die App " +
                "automatisch aus den Mahlzeiten; Krankheit, Stress oder einen neuen Sensor markierst du über „Neu → Mehr → Notiz“.",
            style = MaterialTheme.typography.bodyMedium, color = muted
        )
        return
    }

    SectionTitle("Alkohol (${report.alcoholCases.size} Anlässe)")
    if (report.alcoholCases.isEmpty()) {
        Text("Kein Alkohol im gewählten Zeitraum erkannt.", style = small, color = muted)
    } else {
        val driftTxt = report.alcoholNightDrift?.let { a ->
            "Nacht-Drift: ${formatRatePerHour(a, unit)}" +
                (report.quietNightDrift?.let { q -> " (ruhig ${formatRatePerHour(q, unit)})" } ?: "")
        }.orEmpty()
        Text(
            "Unter Zielgrenze in den 12 h danach: ${report.alcoholHypoPct} %" +
                (if (driftTxt.isNotEmpty()) " · $driftTxt" else ""),
            style = MaterialTheme.typography.bodyMedium
        )
        report.alcoholCurve?.let { curve ->
            Spacer(Modifier.height(6.dp))
            ReactionChart(curve, unit, spaghetti = report.alcoholCases.take(8).map { it.hourlyDeltas })
            ReactionTable(curve, null, unit)
        } ?: Text("Verlaufskurve ab ${j.therapy.minQuietCases} Anlässen.", style = small, color = muted)

        if (report.alcoholCases.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            TableHeaderRow("Anlass · Verlauf (${unitLabel(unit)})", "Abfall (${unitLabel(unit)})")
        }
        report.alcoholCases.take(10).forEach { a ->
            ListRow(
                "${shortDate(a.time)} ${clock(a.time)}  ${a.label}",
                "Start ${formatGlucose(a.startVal, unit)} → Tief ${formatGlucose(a.minVal, unit)} ${unitLabel(unit)} nach ${String.format(Locale.GERMANY, "%.1f", a.minHour)} h" +
                    (if (a.hypo) " · Tief!" else ""),
                formatDelta(a.minVal - a.startVal, unit)
            ) {
                if (a.fromMeal) {
                    val candidates = j.meals.filter { abs(it.time - a.time) <= 10L * 60_000L && ContextDetector.containsAlcohol(it) }
                    val meal = candidates.firstOrNull {
                        it.name.equals(a.label, ignoreCase = true) || a.label.contains(it.name, ignoreCase = true)
                    } ?: candidates.minByOrNull { abs(it.time - a.time) }
                        ?: j.meals.filter { abs(it.time - a.time) <= 5L * 60_000L }.minByOrNull { abs(it.time - a.time) }
                    if (meal != null) onInspectMeal(meal)
                } else {
                    val note = j.notes.filter {
                        ContextDetector.noteTag(it) == ContextTag.ALCOHOL && abs(it.time - a.time) <= 10L * 60_000L
                    }.minByOrNull { abs(it.time - a.time) }
                    if (note != null) onEditNote(note)
                }
            }
            HorizontalDivider()
        }
    }

    if (report.comparisons.isNotEmpty()) {
        SectionTitle("Vergleich zu ruhigen Tagen")
        report.comparisons.forEach { cmp ->
            val details = buildList {
                val mean = cmp.meanMgDl
                val qMean = cmp.quietMeanMgDl
                if (mean != null && qMean != null) {
                    add("Ø Glukose ${formatGlucoseFloat(mean, unit)} vs. ${formatGlucoseFloat(qMean, unit)} ${unitLabel(unit)}")
                }
                val tir = cmp.tirPct
                val qTir = cmp.quietTirPct
                if (tir != null && qTir != null) {
                    add("Ziel ${tir.roundToInt()} % vs. ${qTir.roundToInt()} %")
                }
                val nd = cmp.nightDriftPerHour
                val qNd = cmp.quietNightDriftPerHour
                if (nd != null && qNd != null) {
                    add("Nacht ${formatRatePerHour(nd, unit)} vs. ${formatRatePerHour(qNd, unit)}")
                }
                val bol = cmp.dailyBolus
                val qBol = cmp.quietDailyBolus
                if (bol != null && qBol != null && qBol > 0.0) {
                    add("Bolus ${num(bol)} vs. ${num(qBol)} IE/Tag")
                }
            }.joinToString("\n")
            ListRow("${cmp.tag.label} (${cmp.days} Tage)", details, "", onClick = null)
            HorizontalDivider()
        }
    }
}

private const val MAX_ROWS = 40
