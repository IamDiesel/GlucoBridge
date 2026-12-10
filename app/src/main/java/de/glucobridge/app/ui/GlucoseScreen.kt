package de.glucobridge.app.ui

import android.graphics.Paint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import android.content.res.Configuration
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.ui.journal.ActiveBolusTimersBar
import de.glucobridge.app.ui.journal.EntryIcon
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.TargetRange
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.BasalChartMode
import de.glucobridge.domain.ChartMark
import de.glucobridge.domain.ChartSpan
import de.glucobridge.domain.Forecast
import de.glucobridge.domain.GapPolicy
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.InsulinChartData
import de.glucobridge.domain.InsulinKind
import de.glucobridge.domain.Journal
import de.glucobridge.domain.JournalMarks
import de.glucobridge.domain.PlannedBolus
import de.glucobridge.domain.PollPolicy
import de.glucobridge.domain.QuickLaunchAction
import de.glucobridge.domain.bandAt
import de.glucobridge.domain.extremeAt
import de.glucobridge.domain.Settings
import de.glucobridge.domain.TrendConfig
import de.glucobridge.domain.TrendSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

@Composable
fun GlucoseScreen(
    vm: GlucoseViewModel,
    modifier: Modifier = Modifier,
    journal: Journal? = null,
    plannedBoluses: List<PlannedBolus> = emptyList(),
    onOpenPlannedTimer: ((PlannedBolus) -> Unit)? = null,
    onQuickAction: ((QuickLaunchAction) -> Unit)? = null,
    onOpenAnalytics: (() -> Unit)? = null
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    // Letzter gueltiger Stand: bleibt bei einem Abruffehler sichtbar (statt aufs Login zu springen).
    var lastContent by remember { mutableStateOf<GlucoseState.Content?>(null) }
    LaunchedEffect(state) {
        when (val st = state) {
            is GlucoseState.Content -> lastContent = st
            GlucoseState.LoggedOut -> lastContent = null
            else -> Unit
        }
    }

    when (val s = state) {
        GlucoseState.LoggedOut -> CenteredForm(modifier) { LoginForm(vm, null) }
        is GlucoseState.Error -> {
            // Der Zustand bringt den letzten gueltigen Stand mit (samt Luecken-Vermerk).
            val last = s.last ?: lastContent
            when {
                // Nur ein fehlgeschlagener Login gehoert ins Login-Formular.
                s.duringLogin -> CenteredForm(modifier) { LoginForm(vm, s.message) }
                last != null -> ValueView(last, settings, vm, modifier, errorMessage = s.message, journal = journal, plannedBoluses = plannedBoluses, onOpenPlannedTimer = onOpenPlannedTimer, onQuickAction = onQuickAction, onOpenAnalytics = onOpenAnalytics)
                else -> CenteredForm(modifier) { FetchError(vm, s.message) }
            }
        }
        GlucoseState.Loading -> CenteredForm(modifier) { CircularProgressIndicator() }
        is GlucoseState.Content -> ValueView(s, settings, vm, modifier, journal = journal, plannedBoluses = plannedBoluses, onOpenPlannedTimer = onOpenPlannedTimer, onQuickAction = onQuickAction, onOpenAnalytics = onOpenAnalytics)
    }
}

/** Abruffehler ohne bisherigen Wert (z. B. offline beim Start): Meldung + erneut versuchen. */
@Composable
private fun FetchError(vm: GlucoseViewModel, message: String) {
    Text("Abruf fehlgeschlagen", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(20.dp))
    Button(onClick = { vm.refresh() }) { Text("Erneut versuchen") }
    Spacer(Modifier.height(8.dp))
    Text(
        "Die App versucht es auch von selbst weiter.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun CenteredForm(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) { content() }
}

@Composable
private fun LoginForm(vm: GlucoseViewModel, errorMessage: String?) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    Text("Anmelden", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(20.dp))
    OutlinedTextField(
        value = email,
        onValueChange = { email = it },
        label = { Text("E-Mail") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
            autoCorrectEnabled = false
        ),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text("Passwort") },
        singleLine = true,
        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
            autoCorrectEnabled = false
        ),
        trailingIcon = {
            TextButton(onClick = { passwordVisible = !passwordVisible }) {
                Text(if (passwordVisible) "Verbergen" else "Zeigen")
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
    if (errorMessage != null) {
        Spacer(Modifier.height(12.dp))
        Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
    Spacer(Modifier.height(20.dp))
    Button(
        onClick = { vm.login(email, password) },
        enabled = email.isNotBlank() && password.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) { Text("Login") }
    Spacer(Modifier.height(8.dp))
    Text(
        "Eigene LibreLinkUp-Zugangsdaten. Kein medizinisches Produkt.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

// Zeitraeume des Diagramms in Stunden: bis 24 h aus dem laufenden Zustand, darueber aus der Datenbank.
private val CHART_RANGES_H = listOf(3, 6, 12, 24, 72, 168, 336, 720)
private const val MAX_CHART_POINTS = 1200

private fun chartRangeLabel(h: Int): String = if (h <= 24) "$h h" else "${h / 24} T"

/**
 * Viele Tage ergeben zehntausende Punkte - zu viel zum fluessigen Zeichnen. Je Zeitabschnitt bleiben
 * deshalb nur Tiefst- und Hoechstwert stehen: die Kurve sieht gleich aus, Ausschlaege gehen nicht verloren.
 */
private fun downsample(points: List<GlucoseReading>, maxPoints: Int): List<GlucoseReading> {
    if (points.size <= maxPoints) return points
    val sorted = points.sortedBy { it.timestampEpochMillis }
    val t0 = sorted.first().timestampEpochMillis
    val span = (sorted.last().timestampEpochMillis - t0).coerceAtLeast(1L)
    val buckets = maxPoints / 2
    val out = ArrayList<GlucoseReading>(maxPoints + 2)
    var i = 0
    for (b in 0 until buckets) {
        val end = t0 + span * (b + 1) / buckets
        var lo: GlucoseReading? = null
        var hi: GlucoseReading? = null
        while (i < sorted.size && (b == buckets - 1 || sorted[i].timestampEpochMillis <= end)) {
            val r = sorted[i]
            if (lo == null || r.valueMgDl < lo.valueMgDl) lo = r
            if (hi == null || r.valueMgDl > hi.valueMgDl) hi = r
            i++
        }
        if (lo == null || hi == null) continue
        when {
            lo === hi -> out.add(lo)
            lo.timestampEpochMillis < hi.timestampEpochMillis -> { out.add(lo); out.add(hi) }
            else -> { out.add(hi); out.add(lo) }
        }
    }
    // Das Ende der Kurve muss der wirklich letzte Wert sein (er wird als "aktuell" markiert).
    val last = sorted.last()
    if (out.isEmpty() || out.last().timestampEpochMillis < last.timestampEpochMillis) out.add(last)
    return out
}

/**
 * Beruhigt die Kurve: Live-Werte sind roh und springen von Minute zu Minute, die Verlaufspunkte des
 * Servers sind geglaettet (Trend UNKNOWN). Wo ein Verlaufspunkt in der Naehe liegt, wird nur er
 * gezeichnet; Live-Werte bleiben, wo der Verlauf (noch) fehlt - vor allem im juengsten Stueck.
 */
private fun calmSeries(points: List<GlucoseReading>): List<GlucoseReading> {
    val sorted = points.sortedBy { it.timestampEpochMillis }
    val smooth = sorted.filter { it.trend == Trend.UNKNOWN }
    if (smooth.isEmpty() || smooth.size == sorted.size) return sorted
    val times = LongArray(smooth.size) { smooth[it].timestampEpochMillis }
    val out = ArrayList<GlucoseReading>(sorted.size)
    val lastIndex = sorted.size - 1
    for ((i, r) in sorted.withIndex()) {
        if (r.trend == Trend.UNKNOWN || i == lastIndex) { out.add(r); continue }
        // Naechstgelegenen Verlaufspunkt suchen (binaere Suche).
        var lo = 0
        var hi = times.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (times[m] < r.timestampEpochMillis) lo = m + 1 else hi = m
        }
        val after = if (lo < times.size) times[lo] - r.timestampEpochMillis else Long.MAX_VALUE
        val before = if (lo > 0) r.timestampEpochMillis - times[lo - 1] else Long.MAX_VALUE
        if (minOf(after, before) > CALM_COVER_MS) out.add(r)
    }
    return out
}
private const val CALM_COVER_MS = 7L * 60_000L + 30_000L

/** "fällt mit 1,2 pro Minute" - in der Anzeige-Einheit. */
private fun rateText(ratePerMin: Double, unit: GlucoseUnit): String {
    val a = abs(ratePerMin)
    val shown = if (unit == GlucoseUnit.MG_DL) String.format("%.1f", a) else String.format("%.2f", a / 18.0182)
    return when {
        a < 0.25 -> "kaum Bewegung"
        ratePerMin < 0 -> "fällt mit $shown pro Minute"
        else -> "steigt mit $shown pro Minute"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ValueView(
    s: GlucoseState.Content, settings: Settings, vm: GlucoseViewModel, modifier: Modifier,
    errorMessage: String? = null, journal: Journal? = null,
    plannedBoluses: List<PlannedBolus> = emptyList(),
    onOpenPlannedTimer: ((PlannedBolus) -> Unit)? = null,
    onQuickAction: ((QuickLaunchAction) -> Unit)? = null,
    onOpenAnalytics: (() -> Unit)? = null
) {
    val zone = settings.target.zoneFor(s.reading.valueMgDl)
    // Die Uhrzeit laeuft mit: bleiben Werte aus, muessen Alter und Ueberbrueckung von selbst weiterzaehlen.
    val now by produceState(System.currentTimeMillis(), s.reading.timestampEpochMillis) {
        while (true) {
            value = System.currentTimeMillis()
            delay(20_000L)
        }
    }
    // Veralteten Wert nie wie einen aktuellen zeigen: grau, ohne Trendpfeil, mit Hinweis.
    val stale = s.reading.isStale(now, PollPolicy.staleThresholdMs(settings))
    // Luecke: ein Abrufversuch hat ergeben, dass seit mindestens 3 Minuten kein neuer Wert kam (der Sensor
    // liefert sonst jede Minute). Das blosse Alter genuegt nicht - zwischen zwei Abrufen altert jeder Wert.
    val gapMs = (now - s.reading.timestampEpochMillis).coerceAtLeast(0L)
    val inGap = GapPolicy.active(s.sensor.gap, s.reading) && gapMs >= GapPolicy.NOTICE_MS
    val forecastWindowMs = (settings.forecastHorizonMinutes.coerceIn(15, 60) + 2) * 60_000L
    // Die Vorschau bleibt waehrend einer Luecke stehen, solange sie reicht - als Ueberbrueckung.
    val fcVisible = if (inGap) gapMs <= forecastWindowMs else !stale
    val color = when {
        stale -> MaterialTheme.colorScheme.onSurfaceVariant
        inGap -> zoneColor(zone).copy(alpha = 0.6f)
        else -> zoneColor(zone)
    }
    var showLowEvents by remember { mutableStateOf(false) }
    var quickMenuOpen by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var rangeHours by rememberSaveable { mutableStateOf(24) }
    // null = Live-Ansicht bis jetzt; sonst manuell verschobenes Zeitfenster-Ende.
    var windowEndMs by rememberSaveable { mutableStateOf<Long?>(null) }
    val spanMs = rangeHours * 3_600_000L
    val effectiveEnd = (windowEndMs ?: now).coerceAtMost(now)
    val effectiveStart = effectiveEnd - spanMs

    // Bis 24 h (live) reicht der laufende Zustand; fuer laengere Zeitraeume oder beim Zurueckscrollen
    // laedt die Datenbank stufenweise nach.
    var loadedFromMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var dbHistory by remember { mutableStateOf<List<GlucoseReading>>(emptyList()) }
    val needDb = rangeHours > 24 || windowEndMs != null || effectiveStart < (s.history.firstOrNull()?.timestampEpochMillis ?: now)
    LaunchedEffect(needDb, effectiveStart, s.reading.timestampEpochMillis) {
        if (!needDb) return@LaunchedEffect
        val curLoaded = loadedFromMs
        if (curLoaded == null || effectiveStart - spanMs < curLoaded) {
            val targetFrom = effectiveStart - maxOf(spanMs * 2L, 48L * 3_600_000L)
            val fetched = runCatching { vm.historySince(targetFrom) }.getOrNull()
            if (fetched != null) {
                dbHistory = fetched
                loadedFromMs = targetFrom
            }
        }
    }
    val allReadings = remember(s.history, dbHistory, needDb) {
        if (!needDb || dbHistory.isEmpty()) s.history
        else {
            val lastDb = dbHistory.lastOrNull()?.timestampEpochMillis ?: 0L
            val tail = s.history.filter { it.timestampEpochMillis > lastDb }
            if (tail.isEmpty()) dbHistory else dbHistory + tail
        }
    }
    val visible = remember(allReadings, effectiveStart, effectiveEnd) {
        allReadings.filter { it.timestampEpochMillis in effectiveStart..effectiveEnd }
    }
    // Fuers Zeichnen beruhigt (geglaettete Verlaufspunkte statt roher Live-Werte, wo vorhanden) und
    // ausgeduennt; die Kennzahlen darunter rechnen mit allen Werten.
    val chartPoints = remember(visible) { downsample(calmSeries(visible), MAX_CHART_POINTS) }
    // Tagebuch-Marken am unteren Rand: nur Mahlzeiten/Bewegung - Bolus & Basal erscheinen als eigene Abbaukurven.
    val chartMarks = remember(
        journal?.meals,
        effectiveStart,
        effectiveEnd,
        settings.chartShowMeals
    ) {
        if (journal == null || !settings.chartShowMeals) emptyList()
        else JournalMarks.between(
            journal = journal,
            from = effectiveStart,
            to = effectiveEnd,
            includeMeals = true,
            includeBolus = false,
            includeBasal = false
        )
    }
    val chartSpans = remember(journal?.activities, effectiveStart, effectiveEnd, now) {
        if (journal == null) emptyList() else JournalMarks.spans(journal, effectiveStart, effectiveEnd, now)
    }
    val insulinData = remember(
        journal?.doses,
        journal?.therapy,
        effectiveStart,
        effectiveEnd,
        settings.chartShowBolus,
        settings.chartBasalMode
    ) {
        if (journal == null || (!settings.chartShowBolus && settings.chartBasalMode == BasalChartMode.OFF)) {
            InsulinChartData(emptyList(), emptyList(), 0.0, 0.0, emptyList(), settings.chartBasalMode)
        } else {
            JournalMarks.insulinSeries(
                journal = journal,
                from = effectiveStart,
                to = effectiveEnd,
                includeBolus = settings.chartShowBolus,
                basalMode = settings.chartBasalMode
            )
        }
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            scope.launch {
                refreshing = true
                try { vm.refresh().join() } finally { refreshing = false }
            }
        },
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Text(formatGlucose(s.reading.valueMgDl, settings.unit), fontSize = 64.sp, fontWeight = FontWeight.Bold, color = color)
                    Spacer(Modifier.width(8.dp))
                    // Berechneter Pfeil aus wenigen Werten: blass.
                    val weakArrow = settings.trendSource == TrendSource.COMPUTED && s.trend?.weak == true
                    if (!stale) Text(
                        trendGlyph(s.reading.trend), fontSize = 44.sp,
                        color = if (weakArrow) color.copy(alpha = 0.45f) else color
                    )
                }
                if (onQuickAction != null) {
                    Box(Modifier.align(Alignment.CenterEnd)) {
                        val accentQuick = MaterialTheme.colorScheme.primary
                        Surface(
                            onClick = { quickMenuOpen = !quickMenuOpen },
                            shape = CircleShape,
                            color = if (quickMenuOpen) accentQuick else accentQuick.copy(alpha = 0.16f),
                            contentColor = if (quickMenuOpen) MaterialTheme.colorScheme.onPrimary else accentQuick,
                            border = if (quickMenuOpen) null else BorderStroke(1.2.dp, accentQuick.copy(alpha = 0.55f)),
                            tonalElevation = 2.dp,
                            shadowElevation = if (quickMenuOpen) 4.dp else 1.dp
                        ) {
                            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                Text(if (quickMenuOpen) "✕" else "+", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        DropdownMenu(
                            expanded = quickMenuOpen,
                            onDismissRequest = { quickMenuOpen = false }
                        ) {
                            listOf(
                                Triple("Foto", 0, QuickLaunchAction.PHOTO),
                                Triple("Strichcode", 2, QuickLaunchAction.BARCODE),
                                Triple("Suchen / Favoriten", 3, QuickLaunchAction.FAVORITE),
                                Triple("Mahlzeit eintragen", 1, QuickLaunchAction.MEAL),
                                Triple("Bolus", 4, QuickLaunchAction.BOLUS),
                                Triple("Basal", 5, QuickLaunchAction.BASAL)
                            ).forEach { (label, iconKind, action) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    leadingIcon = { EntryIcon(iconKind, 20.dp) },
                                    onClick = {
                                        quickMenuOpen = false
                                        onQuickAction(action)
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Text("${unitLabel(settings.unit)} · ${ageLabel(s.reading.timestampEpochMillis, now)}", style = MaterialTheme.typography.titleMedium)
            val info = s.trend
            if (inGap) {
                // Keine neuen Werte: letzten Wert mit Alter zeigen und mit der Vorschau ueberbruecken.
                val minutes = gapMs / 60_000L
                val reachable = s.sensor.gap?.serverReachable ?: (errorMessage == null)
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Spacer(Modifier.height(4.dp))
                Text(
                    "Keine neuen Werte seit $minutes min",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (reachable) "Der Server antwortet – der Sensor meldet gerade nichts (z. B. Sensorfehler in der Libre-App)."
                    else "Keine Verbindung zum Server.",
                    style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.Center
                )
                val fc = info?.forecast
                val band = fc?.bandAt(gapMs / 60_000.0)
                if (fc != null && band != null) {
                    Text(
                        "geschätzt jetzt ${formatGlucose(band.second, settings.unit)} " +
                            "(${formatGlucose(band.first, settings.unit)}–${formatGlucose(band.third, settings.unit)})",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    val ex = fc.extremeAt(gapMs / 60_000.0)
                    if (ex != null) {
                        Text(
                            "im Extremfall jetzt ${formatGlucose(ex, settings.unit)}",
                            style = MaterialTheme.typography.bodyMedium, color = zoneColor(Zone.LOW)
                        )
                    }
                    Text(
                        "Schätzung aus dem Verlauf vor der Lücke, reicht bis ${settings.forecastHorizonMinutes} min.",
                        style = MaterialTheme.typography.bodySmall, color = muted
                    )
                } else {
                    val risky = GapPolicy.atRisk(settings, s.reading, info)
                    Text(
                        if (risky) "Aktueller Wert unbekannt – bitte blutig messen." else "Aktueller Wert unbekannt.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (risky) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            // Tempo, Vorschau und Extremfall - nur zu einem aktuellen Wert (max. 2-3 Zeilen).
            if (!inGap && !stale && info != null) {
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Spacer(Modifier.height(4.dp))
                Text(rateText(info.ratePerMin, settings.unit), style = MaterialTheme.typography.bodyMedium, color = muted)
                val fc = info.forecast
                if (fc != null) {
                    val limit = if (settings.alarmLowEnabled) settings.alarmLowMgDl else settings.target.lowMgDl
                    val targetMin = fc.stepMinutes.lastOrNull() ?: 15
                    val midEnd = fc.stepMid.lastOrNull() ?: fc.mid[2]
                    val loEnd = fc.stepLo.lastOrNull() ?: fc.lo[2]
                    val hiEnd = fc.stepHi.lastOrNull() ?: fc.hi[2]
                    Text(
                        "in $targetMin min wahrscheinlich ${formatGlucose(midEnd, settings.unit)} " +
                            "(${formatGlucose(loEnd, settings.unit)}–${formatGlucose(hiEnd, settings.unit)})",
                        style = MaterialTheme.typography.bodyMedium, color = muted
                    )
                    val sEx = fc.stepExtreme
                    if (sEx != null && sEx.isNotEmpty()) {
                        val minutes = fc.extremeMinutesTo(limit)
                        val tail = if (minutes != null && minutes > 0) {
                            " · frühestens in $minutes min unter ${formatGlucose(limit, settings.unit)}"
                        } else ""
                        Text(
                            "im Extremfall ${formatGlucose(sEx.last(), settings.unit)}$tail",
                            style = MaterialTheme.typography.bodyMedium, color = zoneColor(Zone.LOW)
                        )
                    }
                }
            }
            // Auffaelligkeiten des Sensors: nur kennzeichnen - alarmiert wird unabhaengig davon.
            if (!inGap) {
                val drop = s.sensor.suddenDrop
                if (drop != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Sehr schneller Abfall (${formatGlucose(drop, settings.unit)} in wenigen Minuten). Kann echt sein " +
                            "oder Druck auf dem Sensor – im Zweifel blutig messen.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
                val dip = s.sensor.bridgedDip
                if (dip != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Einbruch um ${fmtTime(dip.timestampEpochMillis)} auf ${formatGlucose(dip.valueMgDl, settings.unit)} " +
                            "hat sich sofort erholt – vermutlich eine Sensorstörung. Pfeil und Vorschau lassen ihn aus.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (errorMessage != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Letzter Abruf fehlgeschlagen: $errorMessage",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall
                )
            }

            // Rueckfragen: Tiefs, die vermutlich Fehlalarme waren (juengstes zuerst).
            s.sensor.openEvents.asReversed().forEach { event ->
                Spacer(Modifier.height(12.dp))
                LowEventCard(event, settings, onVerdict = { vm.setLowVerdict(event, it) })
            }

            if (onOpenPlannedTimer != null && plannedBoluses.isNotEmpty()) {
                ActiveBolusTimersBar(
                    plannedBoluses = plannedBoluses,
                    onOpen = onOpenPlannedTimer,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CHART_RANGES_H.forEach { h ->
                    FilterChip(
                        selected = rangeHours == h,
                        onClick = { rangeHours = h; windowEndMs = null },
                        label = { Text(chartRangeLabel(h)) }
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            // key(rangeHours): beim Wechsel der Zeitskala Zoom/Verschiebung/Cursor zuruecksetzen, nicht beim Panning.
            key(rangeHours) {
                val minEndAllowed = now - 365L * 86_400_000L
                val refCutoff = now - 7L * 86_400_000L
                val referenceBolusMax = remember(journal?.doses, refCutoff) {
                    journal?.doses
                        ?.filter { it.kind == InsulinKind.BOLUS && it.time >= refCutoff && it.units > 0.0 }
                        ?.maxOfOrNull { it.units } ?: 6.0
                }
                val referenceBasalMax = remember(journal?.doses, refCutoff) {
                    journal?.doses
                        ?.filter { it.kind == InsulinKind.BASAL && it.time >= refCutoff && it.units > 0.0 }
                        ?.maxOfOrNull { it.units } ?: 15.0
                }
                GlucoseChart(
                    history = chartPoints,
                    windowStartMs = effectiveStart,
                    windowEndMs = effectiveEnd,
                    target = settings.target,
                    unit = settings.unit,
                    alarmLowMgDl = if (settings.alarmLowEnabled) settings.alarmLowMgDl else null,
                    alarmHighMgDl = if (settings.alarmHighEnabled) settings.alarmHighMgDl else null,
                    forecast = s.trend?.forecast?.takeIf { fcVisible && windowEndMs == null },
                    marks = chartMarks,
                    spans = chartSpans,
                    insulin = insulinData,
                    referenceBolusMax = referenceBolusMax,
                    referenceBasalMax = referenceBasalMax,
                    referenceBasalRate = (referenceBasalMax / 24.0).coerceAtLeast(0.25),
                    isLive = windowEndMs == null,
                    onShiftWindow = { deltaMs ->
                        val baseEnd = windowEndMs ?: now
                        val nextEnd = (baseEnd + deltaMs).coerceIn(minEndAllowed, now)
                        windowEndMs = if (nextEnd >= now - 30_000L) null else nextEnd
                    },
                    onJumpToLive = { windowEndMs = null },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                )
            }

            // Vorschau-Ausschnitt sowohl im Hoch- als auch im Querformat scrollbar sichtbar.
            val panelForecast = s.trend?.forecast?.takeIf { fcVisible }
            if (panelForecast != null) {
                Spacer(Modifier.height(8.dp))
                ForecastPanel(
                    history = s.history, fc = panelForecast, settings = settings,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    replaced = s.sensor.replaced,
                    nowMs = if (inGap) now else null
                )
            }

            Spacer(Modifier.height(16.dp))
            StatsRow(visible, settings, onOpenAnalytics = onOpenAnalytics)

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { showLowEvents = true }) { Text("Tief-Ereignisse bearbeiten") }

            Spacer(Modifier.height(8.dp))
            Text(
                "Zum Aktualisieren nach unten ziehen",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }
    }
    if (showLowEvents) LowEventsDialog(vm, settings, onDismiss = { showLowEvents = false })
}

// Waehrend einer Luecke bleibt die Vorschau so lange stehen, wie ihre Zeitachse reicht.
private const val FORECAST_VISIBLE_MS = 17L * 60_000L

/**
 * Kennzahlen des angezeigten Zeitraums, zeitgewichtet: jeder Messpunkt gilt bis zum naechsten
 * (hoechstens 20 min). Reines Zaehlen der Punkte waere verzerrt, weil die Werte ungleich dicht
 * liegen (minuetliche Abrufe neben 15-min-Punkten aus dem Server-Verlauf).
 */
@Composable
private fun StatsRow(
    readings: List<GlucoseReading>,
    settings: Settings,
    onOpenAnalytics: (() -> Unit)? = null
) {
    // Nur neu rechnen, wenn sich Daten oder Zielbereich aendern (bei vielen Tagen zehntausende Werte).
    val stats = remember(readings, settings.target) { computeStats(readings, settings.target) } ?: return
    val rowMod = Modifier.fillMaxWidth().let { if (onOpenAnalytics != null) it.clickable(onClick = onOpenAnalytics) else it }
    Column(rowMod, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Stat("Im Ziel", "${stats.inRangePct} %")
            Stat("Ø", formatGlucose(stats.avg, settings.unit))
            Stat("Min", formatGlucose(stats.min, settings.unit))
            Stat("Max", formatGlucose(stats.max, settings.unit))
        }
        if (onOpenAnalytics != null) {
            Text(
                "Auswertung & AGP öffnen ›",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

private class ChartStats(val inRangePct: Int, val avg: Int, val min: Int, val max: Int)

private fun computeStats(readings: List<GlucoseReading>, target: TargetRange): ChartStats? {
    if (readings.size < 2) return null
    val sorted = readings.sortedBy { it.timestampEpochMillis }
    var total = 0L
    var inRange = 0L
    var weightedSum = 0.0
    var min = Int.MAX_VALUE
    var max = Int.MIN_VALUE
    for (i in sorted.indices) {
        val v = sorted[i].valueMgDl
        val w = if (i < sorted.lastIndex) {
            (sorted[i + 1].timestampEpochMillis - sorted[i].timestampEpochMillis).coerceIn(0L, 20L * 60_000L)
        } else 60_000L
        total += w
        if (target.zoneFor(v) == Zone.IN_RANGE) inRange += w
        weightedSum += v.toDouble() * w
        if (v < min) min = v
        if (v > max) max = v
    }
    if (total <= 0L) return null
    return ChartStats((inRange * 100 / total).toInt(), (weightedSum / total).roundToInt(), min, max)
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GlucoseChart(
    history: List<GlucoseReading>,
    windowStartMs: Long,
    windowEndMs: Long,
    target: TargetRange,
    unit: GlucoseUnit,
    alarmLowMgDl: Int? = null,
    alarmHighMgDl: Int? = null,
    forecast: Forecast? = null,
    marks: List<ChartMark> = emptyList(),
    spans: List<ChartSpan> = emptyList(),
    insulin: InsulinChartData = InsulinChartData(emptyList(), emptyList(), 0.0),
    referenceBolusMax: Double = 6.0,
    referenceBasalMax: Double = 15.0,
    referenceBasalRate: Double = 0.6,
    isLive: Boolean = true,
    onShiftWindow: (Long) -> Unit = {},
    onJumpToLive: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val pts = remember(history) { history.sortedBy { it.timestampEpochMillis } }

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var cursorIndex by remember { mutableStateOf<Int?>(null) }

    // Fixierbare Y-Skala (fuer Glukose + IE-Abbaukurven) & automatisches Einfrieren waehrend des Ziehens.
    var yLocked by rememberSaveable { mutableStateOf(false) }
    var isPanning by remember { mutableStateOf(false) }
    var frozenMinV by remember { mutableFloatStateOf(0f) }
    var frozenMaxV by remember { mutableFloatStateOf(0f) }
    var frozenMaxBolus by remember { mutableStateOf(0.0) }
    var frozenMaxBasal by remember { mutableStateOf(0.0) }
    var frozenMaxBasalRate by remember { mutableStateOf(0.0) }

    // Plot-Metriken aus dem letzten Draw (fuer Gesten/Buttons: Clamping + Tap->Index)
    var plotLeftPx by remember { mutableFloatStateOf(46f) }
    var plotWpx by remember { mutableFloatStateOf(0f) }
    var contentWpx by remember { mutableFloatStateOf(0f) }
    var offPx by remember { mutableFloatStateOf(0f) }
    var minOffsetPx by remember { mutableFloatStateOf(0f) }

    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val lineColor = MaterialTheme.colorScheme.onSurface
    // Kurve im Zielbereich in der Akzentfarbe; ausserhalb faerbt sie sich in der Zonenfarbe.
    val accent = MaterialTheme.colorScheme.primary
    val lowZoneColor = zoneColor(Zone.LOW)
    val highZoneColor = zoneColor(Zone.HIGH)
    val inRangeZoneColor = zoneColor(Zone.IN_RANGE)
    fun zoneCol(z: Zone): Color = when (z) {
        Zone.LOW -> lowZoneColor
        Zone.HIGH -> highZoneColor
        Zone.IN_RANGE -> inRangeZoneColor
    }
    val surfaceColor = MaterialTheme.colorScheme.surface
    val darkSurface = surfaceColor.luminance() < 0.5f
    // Mahlzeiten (Tertiaer), Bolus-Abbaukurve (Sekundaer/Violett), Basal-Abbaukurve (Teal).
    val journalColor = MaterialTheme.colorScheme.tertiary
    val bolusColor = MaterialTheme.colorScheme.secondary
    val basalColor = if (darkSurface) Color(0xFF4DB6AC) else Color(0xFF00796B)
    val axisArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val mutedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val boxBg = MaterialTheme.colorScheme.inverseSurface
    val boxTextArgb = MaterialTheme.colorScheme.inverseOnSurface.toArgb()

    val values = remember(pts) { pts.map { it.valueMgDl } }
    val t0 = windowStartMs
    val t1 = windowEndMs.coerceAtLeast(t0 + 60_000L)
    val ptsLastT = pts.lastOrNull()?.timestampEpochMillis ?: 0L
    // Vorschau nur, wenn sie zum letzten gezeichneten Punkt gehoert. Dann reicht die Zeitachse
    // 17 Minuten in die Zukunft, und der Wertebereich schliesst Faecher und Extremlinie ein.
    val fc = forecast?.takeIf { isLive && pts.isNotEmpty() && it.anchorTs == ptsLastT }
    val tAxis1 = t1 + (if (fc != null) (fc.horizonMinutes + 2) * 60_000L else 0L)
    val fcLow = if (fc == null) Int.MAX_VALUE else minOf(fc.stepLo.min(), fc.stepExtreme?.min() ?: Int.MAX_VALUE)
    val fcHigh = fc?.stepHi?.max() ?: Int.MIN_VALUE
    val minValData = values.minOrNull() ?: target.lowMgDl
    val maxValData = values.maxOrNull() ?: target.highMgDl
    val autoMinV = (minOf(minValData, target.lowMgDl, fcLow) - 15).toFloat()
    val autoMaxV = (maxOf(maxValData, target.highMgDl, fcHigh) + 15).toFloat()
    // Ueber mehrere Tage: Datum unter der Uhrzeit, Tageswechsel als Linie, Cursor mit Datum.
    val multiDay = t1 - t0 > 20L * 3_600_000L

    val hasBolusCurve = insulin.points.size >= 2 && insulin.points.any { it.bolusIob > 0.01 }
    val hasBasalRateCurve = insulin.basalMode == BasalChartMode.ACTIVITY_RATE && insulin.points.size >= 2 && insulin.maxBasalRate > 0.01
    val hasBasalDepotCurve = insulin.basalMode == BasalChartMode.REMAINING_DEPOT && insulin.points.size >= 2 && insulin.points.any { it.basalIob > 0.01 }
    val hasAnyCurve = hasBolusCurve || hasBasalRateCurve || hasBasalDepotCurve

    val autoMaxBolus = remember(insulin.points, hasBolusCurve) {
        if (hasBolusCurve) (insulin.points.maxOfOrNull { it.bolusIob } ?: 0.0) else 0.0
    }
    val autoMaxBasal = remember(insulin.points, hasBasalDepotCurve) {
        if (hasBasalDepotCurve) (insulin.points.maxOfOrNull { it.basalIob } ?: 0.0) else 0.0
    }
    val autoMaxBasalRate = remember(insulin.maxBasalRate, hasBasalRateCurve) {
        if (hasBasalRateCurve) insulin.maxBasalRate else 0.0
    }
    val holdScale = (yLocked || isPanning) && frozenMaxV > frozenMinV
    val minV = if (holdScale) frozenMinV else autoMinV
    val maxV = if (holdScale) frozenMaxV else autoMaxV
    val span = (maxV - minV).coerceAtLeast(1f)
    val maxBolusUnits = (if (holdScale && frozenMaxBolus > 0.1) frozenMaxBolus else autoMaxBolus).coerceAtLeast(0.5)
    val maxBasalUnits = (if (holdScale && frozenMaxBasal > 0.1) frozenMaxBasal else autoMaxBasal).coerceAtLeast(0.5)
    val maxBasalRate = (if (holdScale && frozenMaxBasalRate > 0.02) frozenMaxBasalRate else autoMaxBasalRate).coerceAtLeast(0.25)

    fun snapshotYScale() {
        frozenMinV = minV
        frozenMaxV = maxV
        val curB = if (holdScale) frozenMaxBolus else autoMaxBolus
        frozenMaxBolus = if (curB > 0.1) curB else referenceBolusMax.coerceAtLeast(4.0)
        val curL = if (holdScale) frozenMaxBasal else autoMaxBasal
        frozenMaxBasal = if (curL > 0.1) curL else referenceBasalMax.coerceAtLeast(10.0)
        val curR = if (holdScale) frozenMaxBasalRate else autoMaxBasalRate
        frozenMaxBasalRate = if (curR > 0.02) curR else referenceBasalRate.coerceAtLeast(0.25)
    }

    val curPts by rememberUpdatedState(pts)
    val curFc by rememberUpdatedState(fc)
    val curT0 by rememberUpdatedState(t0)
    val curTAxis1 by rememberUpdatedState(tAxis1)
    val curShiftWindow by rememberUpdatedState(onShiftWindow)
    val curSnapshotYScale by rememberUpdatedState(::snapshotYScale)

    fun idxFromX(x: Float): Int? {
        val pList = curPts
        val totalSpan = curTAxis1 - curT0
        if (pList.isEmpty() || contentWpx <= 0f || totalSpan <= 0L) return null
        val frac = ((x - plotLeftPx - offPx) / contentWpx).coerceIn(0f, 1f)
        val t = curT0 + (frac * totalSpan).toLong()
        var best = 0
        var bestDist = Long.MAX_VALUE
        for (i in pList.indices) {
            val d = abs(pList[i].timestampEpochMillis - t)
            if (d < bestDist) { bestDist = d; best = i }
        }
        val f = curFc
        if (f != null) {
            val mins = f.stepMinutes
            for (k in mins.indices) {
                val d = abs(f.anchorTs + mins[k] * 60_000L - t)
                if (d < bestDist) { bestDist = d; best = pList.size + k }
            }
        }
        return best
    }

    fun currentCursorScreenX(): Float? {
        val ci = cursorIndex ?: return null
        val pList = curPts
        val totalSpan = curTAxis1 - curT0
        if (contentWpx <= 0f || totalSpan <= 0L) return null
        val ts = when {
            ci in pList.indices -> pList[ci].timestampEpochMillis
            else -> {
                val f = curFc ?: return null
                val k = ci - pList.size
                if (k !in f.stepMinutes.indices) return null
                f.anchorTs + f.stepMinutes[k] * 60_000L
            }
        }
        val frac = (ts - curT0).toFloat() / totalSpan.toFloat()
        return plotLeftPx + offPx + frac * contentWpx
    }

    Column(modifier) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(228.dp).pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                val cursorDismissRadius = 20.dp.toPx()
                val cursorGrabRadius = 30.dp.toPx()

                awaitEachGesture {
                    val down1 = awaitFirstDown(requireUnconsumed = false)
                    val startCursorX = currentCursorScreenX()

                    // Erste Beruehrung klassifizieren: SECOND (2 Finger) / UP (Tipp) / DRAG (Wisch) / null (Halten)
                    var horizontal = false
                    val outcome = withTimeoutOrNull(longPressTimeout) {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.changes.count { it.pressed } >= 2) return@withTimeoutOrNull "SECOND"
                            val c = e.changes.firstOrNull { it.id == down1.id }
                            if (c != null && !c.pressed) return@withTimeoutOrNull "UP"
                            if (c != null) {
                                val dx = abs(c.position.x - down1.position.x)
                                val dy = abs(c.position.y - down1.position.y)
                                if (dx > slop || dy > slop) { horizontal = dx >= dy; return@withTimeoutOrNull "DRAG" }
                            }
                        }
                        @Suppress("UNREACHABLE_CODE") "UP"
                    }

                    when (outcome) {
                        null -> {
                            // Halten -> Cursor an der Stelle, Ziehen scrubbt ihn
                            cursorIndex = idxFromX(down1.position.x)
                            while (true) {
                                val e = awaitPointerEvent()
                                val pressed = e.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size >= 2) {
                                    val zoom = e.calculateZoom()
                                    if (zoom != 1f) scale = (scale * zoom).coerceIn(1f, 10f)
                                    offsetX = (offsetX + e.calculatePan().x).coerceIn(minOffsetPx, 0f)
                                    e.changes.forEach { it.consume() }
                                } else {
                                    val c = pressed.first()
                                    cursorIndex = idxFromX(c.position.x)
                                    c.consume()
                                }
                            }
                        }
                        "UP" -> {
                            // Tipp auf aktiven Cursor blendet ihn aus; sonst Cursor an getippter Stelle setzen.
                            if (startCursorX != null && abs(down1.position.x - startCursorX) <= cursorDismissRadius) {
                                cursorIndex = null
                            } else {
                                cursorIndex = idxFromX(down1.position.x)
                            }
                        }
                        "DRAG" -> if (horizontal) {
                            // Clever: Ziehen auf dem Cursor verschiebt den Cursor; sonst verschiebt Wischen den Zeitraum.
                            val scrubCursor = startCursorX != null && abs(down1.position.x - startCursorX) <= cursorGrabRadius
                            if (!scrubCursor) {
                                curSnapshotYScale()
                                isPanning = true
                            }
                            try {
                                var lastX = down1.position.x
                                while (true) {
                                    val e = awaitPointerEvent()
                                    val pressed = e.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    if (pressed.size >= 2) {
                                        val zoom = e.calculateZoom()
                                        if (zoom != 1f) scale = (scale * zoom).coerceIn(1f, 10f)
                                        offsetX = (offsetX + e.calculatePan().x).coerceIn(minOffsetPx, 0f)
                                        e.changes.forEach { it.consume() }
                                        lastX = pressed.first().position.x
                                    } else {
                                        val c = pressed.first()
                                        if (scrubCursor) {
                                            cursorIndex = idxFromX(c.position.x)
                                        } else {
                                            val dx = c.position.x - lastX
                                            val oldOff = offsetX
                                            val newOff = (oldOff + dx).coerceIn(minOffsetPx, 0f)
                                            offsetX = newOff
                                            val consumedByZoom = newOff - oldOff
                                            val leftoverDx = dx - consumedByZoom
                                            if (abs(leftoverDx) > 0.25f && contentWpx > 0f) {
                                                val spanMs = (curTAxis1 - curT0).coerceAtLeast(1L)
                                                val deltaMs = (-leftoverDx / contentWpx * spanMs).toLong()
                                                if (deltaMs != 0L) {
                                                    cursorIndex = null
                                                    curShiftWindow(deltaMs)
                                                }
                                            }
                                        }
                                        c.consume()
                                        lastX = c.position.x
                                    }
                                }
                            } finally {
                                isPanning = false
                            }
                        }
                        // vertikaler Wisch: nicht konsumieren -> Seiten-Scroll greift
                        else -> {
                            // "SECOND" -> Zoom + Pan mit zwei Fingern
                            while (true) {
                                val e = awaitPointerEvent()
                                val pressed = e.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size >= 2) {
                                    val zoom = e.calculateZoom()
                                    if (zoom != 1f) scale = (scale * zoom).coerceIn(1f, 10f)
                                    offsetX = (offsetX + e.calculatePan().x).coerceIn(minOffsetPx, 0f)
                                    e.changes.forEach { it.consume() }
                                } else {
                                    pressed.first().consume()
                                }
                            }
                        }
                    }
                }
            }
        ) {
            val w = size.width
            val h = size.height
            val mLeft = 46f
            val mRight = 18f
            val mTop = 4f
            // Platz unter dem Diagramm nach der echten Schriftgroesse bemessen: die Achsenbeschriftung
            // sass vorher teils im Diagramm und kollidierte dort mit der Zahl am Tiefstwert.
            val axisText = 10.sp.toPx()
            val mBottom = axisText + 14f + (if (multiDay) axisText + 4f else 0f)   // 2. Zeile = Datum
            val plotLeft = mLeft
            val plotTop = mTop
            val plotRight = w - mRight
            val plotBottom = h - mBottom
            val plotW = plotRight - plotLeft
            val plotH = plotBottom - plotTop

            val contentW = plotW * scale
            val minOff = (plotW - contentW).coerceAtMost(0f)
            val off = offsetX.coerceIn(minOff, 0f)

            // Metriken zuruckschreiben
            plotLeftPx = plotLeft
            plotWpx = plotW
            contentWpx = contentW
            offPx = off
            minOffsetPx = minOff

            fun sx(frac: Float): Float = plotLeft + off + frac * contentW
            fun sxTime(t: Long): Float = sx((t - t0).toFloat() / (tAxis1 - t0).coerceAtLeast(1L).toFloat())
            // Oben und unten innen Platz lassen, damit die Zahlen an Hoechst- und Tiefstwert im
            // Diagramm bleiben; bei aktiven Insulin-Abbaukurven bleibt unten ein eigener Streifen frei.
            val labelInset = 11.sp.toPx() + 16f
            val glucoseBottomInset = if (hasAnyCurve) maxOf(labelInset, plotH * 0.24f) else labelInset
            fun sy(v: Float): Float =
                plotTop + labelInset + (plotH - labelInset - glucoseBottomInset).coerceAtLeast(1f) * (1f - (v - minV) / span)
            fun syBolus(u: Double): Float = plotBottom - (plotH * 0.25f) * (u / maxBolusUnits).toFloat().coerceAtLeast(0f)
            fun syBasal(u: Double): Float = plotBottom - (plotH * 0.18f) * (u / maxBasalUnits).toFloat().coerceAtLeast(0f)
            fun syBasalRate(r: Double): Float = plotBottom - (plotH * 0.16f) * (r / maxBasalRate).toFloat().coerceAtLeast(0f)
            // Position nach ZEIT, nicht nach Index: die Messpunkte liegen ungleich dicht, und die
            // Zeit-Beschriftung der x-Achse rechnet ebenfalls linear in der Zeit.
            fun fracOf(i: Int): Float =
                if (tAxis1 <= t0) 0f else (pts[i].timestampEpochMillis - t0).toFloat() / (tAxis1 - t0).toFloat()
            fun timeAtScreenX(px: Float): Long {
                val fracData = ((px - plotLeft - off) / contentW).coerceIn(0f, 1f)
                return t0 + (fracData * (tAxis1 - t0)).toLong()
            }

            // Y-Grid + Labels (links Glukose)
            val yLabelPaint = Paint().apply {
                isAntiAlias = true; color = axisArgb; textSize = 10.sp.toPx()
                textAlign = Paint.Align.RIGHT
            }
            for (tick in niceTicks(minV, maxV, 5)) {
                val y = sy(tick.toFloat())
                if (y < plotTop - 1 || y > plotBottom + 1) continue
                drawLine(gridColor, Offset(plotLeft, y), Offset(plotRight, y), 1f)
                drawContext.canvas.nativeCanvas.drawText(formatGlucose(tick, unit), plotLeft - 6f, y + 3.5f, yLabelPaint)
            }

            // Zielbereich-Band
            val bandTop = sy(target.highMgDl.toFloat())
            val bandBottom = sy(target.lowMgDl.toFloat())
            // Dezente Flaeche, Grenzen gestrichelt (wie auf der Uhr).
            drawRect(
                color = Color(0x1F2E7D32),
                topLeft = Offset(plotLeft, bandTop),
                size = Size(plotW, (bandBottom - bandTop).coerceAtLeast(0f))
            )
            val bandDash = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)
            drawLine(gridColor.copy(alpha = 0.45f), Offset(plotLeft, bandTop), Offset(plotRight, bandTop), 1.5f, pathEffect = bandDash)
            drawLine(gridColor.copy(alpha = 0.45f), Offset(plotLeft, bandBottom), Offset(plotRight, bandBottom), 1.5f, pathEffect = bandDash)

            // Alarmgrenzen (gestrichelt) - nur, wenn sie im dargestellten Wertebereich liegen
            val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
            listOf(alarmLowMgDl to lowZoneColor, alarmHighMgDl to highZoneColor).forEach { (limit, c) ->
                if (limit != null) {
                    val y = sy(limit.toFloat())
                    if (y in plotTop..plotBottom) {
                        drawLine(c, Offset(plotLeft, y), Offset(plotRight, y), strokeWidth = 2f, pathEffect = dash)
                    }
                }
            }

            // X-Grid + Zeit-Labels
            val xLabelPaint = Paint().apply {
                isAntiAlias = true; color = axisArgb; textSize = axisText
                textAlign = Paint.Align.CENTER
            }
            for (k in 0..3) {
                val px = plotLeft + plotW * k / 3f
                drawLine(gridColor, Offset(px, plotTop), Offset(px, plotBottom), 1f)
                val t = timeAtScreenX(px)
                // Grundlinie so, dass die Schrift vollstaendig UNTER der Achse steht.
                val line1 = plotBottom + axisText + 4f
                drawContext.canvas.nativeCanvas.drawText(fmtTime(t), px, line1, xLabelPaint)
                if (multiDay) {
                    drawContext.canvas.nativeCanvas.drawText(fmtDate(t), px, line1 + axisText + 2f, xLabelPaint)
                }
            }
            // Tageswechsel (Mitternacht) als etwas kraeftigere senkrechte Linie.
            if (multiDay && tAxis1 > t0) {
                val zone = ZoneId.systemDefault()
                var day = Instant.ofEpochMilli(t0).atZone(zone).toLocalDate().plusDays(1)
                var guard = 0
                while (guard++ < 62) {
                    val midnight = day.atStartOfDay(zone).toInstant().toEpochMilli()
                    if (midnight > t1) break
                    val mx = sxTime(midnight)
                    if (mx in plotLeft..plotRight) {
                        drawLine(gridColor.copy(alpha = 0.35f), Offset(mx, plotTop), Offset(mx, plotBottom), 2f)
                    }
                    day = day.plusDays(1)
                }
            }

            // Bolus- und Basal-Verlaeufe kompakt im unteren Bereich unter dem CGM-Verlauf.
            if (hasAnyCurve) {
                clipRect(plotLeft, plotTop, plotRight, plotBottom) {
                    val ptsIns = insulin.points
                    if (hasBasalRateCurve) {
                        val area = Path().apply {
                            moveTo(sxTime(ptsIns.first().time), plotBottom)
                            for (p in ptsIns) lineTo(sxTime(p.time), syBasalRate(p.basalRatePerHour))
                            lineTo(sxTime(ptsIns.last().time), plotBottom)
                            close()
                        }
                        drawPath(area, basalColor.copy(alpha = 0.14f))
                        val line = Path().apply {
                            ptsIns.forEachIndexed { idx, p ->
                                val px = sxTime(p.time); val py = syBasalRate(p.basalRatePerHour)
                                if (idx == 0) moveTo(px, py) else lineTo(px, py)
                            }
                        }
                        drawPath(
                            line,
                            basalColor.copy(alpha = 0.85f),
                            style = Stroke(width = 2.4f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f))
                        )
                    } else if (hasBasalDepotCurve) {
                        val area = Path().apply {
                            moveTo(sxTime(ptsIns.first().time), plotBottom)
                            for (p in ptsIns) lineTo(sxTime(p.time), syBasal(p.basalIob))
                            lineTo(sxTime(ptsIns.last().time), plotBottom)
                            close()
                        }
                        drawPath(area, basalColor.copy(alpha = 0.14f))
                        val line = Path().apply {
                            ptsIns.forEachIndexed { idx, p ->
                                val px = sxTime(p.time); val py = syBasal(p.basalIob)
                                if (idx == 0) moveTo(px, py) else lineTo(px, py)
                            }
                        }
                        drawPath(
                            line,
                            basalColor.copy(alpha = 0.85f),
                            style = Stroke(width = 2.4f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f))
                        )
                    }
                    if (hasBolusCurve) {
                        val area = Path().apply {
                            moveTo(sxTime(ptsIns.first().time), plotBottom)
                            for (p in ptsIns) lineTo(sxTime(p.time), syBolus(p.bolusIob))
                            lineTo(sxTime(ptsIns.last().time), plotBottom)
                            close()
                        }
                        drawPath(area, bolusColor.copy(alpha = 0.20f))
                        val line = Path().apply {
                            ptsIns.forEachIndexed { idx, p ->
                                val px = sxTime(p.time); val py = syBolus(p.bolusIob)
                                if (idx == 0) moveTo(px, py) else lineTo(px, py)
                            }
                        }
                        drawPath(line, bolusColor.copy(alpha = 0.9f), style = Stroke(width = 2.6f, cap = StrokeCap.Round))
                    }
                }
            }

            // CGM-Verlauf + Vorschau (oder Leerhinweis bei Datenluecke, Diagramm bleibt schiebbar).
            if (pts.size < 2) {
                val emptyPaint = Paint().apply {
                    isAntiAlias = true
                    color = mutedTextColor.toArgb()
                    textSize = 13.sp.toPx()
                    textAlign = Paint.Align.CENTER
                }
                drawContext.canvas.nativeCanvas.drawText(
                    "Keine Glukosewerte in diesem Zeitraum",
                    (plotLeft + plotRight) / 2f,
                    (plotTop + plotBottom) / 2f,
                    emptyPaint
                )
            } else {
                clipRect(plotLeft, plotTop, plotRight, plotBottom) {
                    val lastIdx = pts.size - 1
                    val curve = Path().apply {
                        moveTo(sx(fracOf(0)), sy(values[0].toFloat()))
                        for (i in 1..lastIdx) {
                            val x0 = sx(fracOf(i - 1)); val y0 = sy(values[i - 1].toFloat())
                            val x1 = sx(fracOf(i)); val y1 = sy(values[i].toFloat())
                            val mx = (x0 + x1) / 2f
                            cubicTo(mx, y0, mx, y1, x1, y1)      // waagerechte Tangenten: glatt, ohne Ueberschwingen
                        }
                    }
                    val area = Path().apply {
                        addPath(curve)
                        lineTo(sx(fracOf(lastIdx)), plotBottom)
                        lineTo(sx(fracOf(0)), plotBottom)
                        close()
                    }
                    drawPath(
                        area,
                        brush = Brush.verticalGradient(
                            colors = listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0f)),
                            startY = plotTop,
                            endY = plotBottom
                        )
                    )
                    // Linie dreimal mit Beschnitt: ueber dem Ziel, im Ziel, darunter.
                    val stroke = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val topEdge = bandTop.coerceIn(plotTop, plotBottom)
                    val bottomEdge = bandBottom.coerceIn(plotTop, plotBottom)
                    clipRect(plotLeft, plotTop, plotRight, topEdge) { drawPath(curve, highZoneColor, style = stroke) }
                    clipRect(plotLeft, topEdge, plotRight, bottomEdge) { drawPath(curve, accent, style = stroke) }
                    clipRect(plotLeft, bottomEdge, plotRight, plotBottom) { drawPath(curve, lowZoneColor, style = stroke) }

                    fun colorOf(v: Int): Color = when (target.zoneFor(v)) {
                        Zone.HIGH -> highZoneColor
                        Zone.LOW -> lowZoneColor
                        Zone.IN_RANGE -> accent
                    }
                    val markPaint = Paint().apply {
                        isAntiAlias = true; color = lineColor.toArgb(); textSize = 11.sp.toPx()
                        textAlign = Paint.Align.CENTER
                    }
                    fun mark(i: Int, above: Boolean) {
                        val c = Offset(sx(fracOf(i)), sy(values[i].toFloat()))
                        drawCircle(surfaceColor, 8f, c)                       // heller/dunkler Rand hebt den Punkt ab
                        drawCircle(colorOf(values[i]), 5.5f, c)
                        val text = formatGlucose(values[i], unit)
                        val half = markPaint.measureText(text) / 2f
                        val tx = c.x.coerceIn(plotLeft + half + 2f, plotRight - half - 2f)
                        val ty = if (above) c.y - 12f else c.y + 12f + markPaint.textSize * 0.8f
                        drawContext.canvas.nativeCanvas.drawText(text, tx, ty, markPaint)
                    }
                    // Hoechst- und Tiefstwert des SICHTBAREN Ausschnitts (beim Zoomen wandern sie mit).
                    var iMax = -1
                    var iMin = -1
                    for (i in pts.indices) {
                        val px = sx(fracOf(i))
                        if (px < plotLeft || px > plotRight) continue
                        if (iMax < 0 || values[i] > values[iMax]) iMax = i
                        if (iMin < 0 || values[i] < values[iMin]) iMin = i
                    }
                    if (iMax >= 0 && iMin >= 0 && values[iMax] != values[iMin]) {
                        // Der aktuelle Wert steht gross ueber dem Diagramm -> dort keine zweite Zahl.
                        if (iMax != lastIdx) mark(iMax, above = true)
                        if (iMin != lastIdx) mark(iMin, above = false)
                    }
                    // Vorschau: ueblicher Bereich als Flaeche, wahrscheinlicher Verlauf gestrichelt mit Punkten
                    // ueber die gewaehlten Zeitschritte, Extremlinie gepunktet in der Tief-Farbe.
                    if (fc != null && tAxis1 > t0) {
                        fun fx(minutes: Int): Float =
                            sx((fc.anchorTs + minutes * 60_000L - t0).toFloat() / (tAxis1 - t0).toFloat())
                        val ax = fx(0)
                        val ay = sy(fc.anchorValue.toFloat())
                        val mins = fc.stepMinutes
                        val sMid = fc.stepMid
                        val sLo = fc.stepLo
                        val sHi = fc.stepHi
                        val fan = Path().apply {
                            moveTo(ax, ay)
                            for (k in mins.indices) lineTo(fx(mins[k]), sy(sHi[k].toFloat()))
                            for (k in mins.indices.reversed()) lineTo(fx(mins[k]), sy(sLo[k].toFloat()))
                            close()
                        }
                        drawPath(fan, accent.copy(alpha = 0.16f))
                        val midPath = Path().apply {
                            moveTo(ax, ay)
                            for (k in mins.indices) lineTo(fx(mins[k]), sy(sMid[k].toFloat()))
                        }
                        drawPath(
                            midPath, accent,
                            style = Stroke(
                                width = 3f, cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                            )
                        )
                        for (k in mins.indices) {
                            val c = Offset(fx(mins[k]), sy(sMid[k].toFloat()))
                            drawCircle(surfaceColor, 5.5f, c)
                            drawCircle(accent, 3.8f, c)
                        }
                        val sEx = fc.stepExtreme
                        if (sEx != null && sEx.size == mins.size) {
                            val exPath = Path().apply {
                                moveTo(ax, ay)
                                for (k in mins.indices) lineTo(fx(mins[k]), sy(sEx[k].toFloat()))
                            }
                            drawPath(
                                exPath, lowZoneColor,
                                style = Stroke(
                                    width = 2.5f, cap = StrokeCap.Round,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 7f), 0f)
                                )
                            )
                        }
                    }
                    // Aktueller Wert: Punkt mit Hof (nur in Live-Ansicht).
                    if (isLive) {
                        val lc = Offset(sx(fracOf(lastIdx)), sy(values[lastIdx].toFloat()))
                        drawCircle(colorOf(values[lastIdx]).copy(alpha = 0.25f), 16f, lc)
                        drawCircle(surfaceColor, 9f, lc)
                        drawCircle(colorOf(values[lastIdx]), 6.5f, lc)
                    }
                }
            }

            // Peak-Maxima direkt auf den Insulin-Kurven zeichnen (IE bzw. IE/h).
            if (hasAnyCurve && insulin.peaks.isNotEmpty()) {
                val peakPaint = Paint().apply {
                    isAntiAlias = true
                    textSize = 10.sp.toPx()
                    textAlign = Paint.Align.CENTER
                    isFakeBoldText = true
                }
                val placed = ArrayList<Rect>()
                clipRect(plotLeft, plotTop, plotRight, plotBottom) {
                    for (pk in insulin.peaks) {
                        val px = sxTime(pk.time)
                        if (px < plotLeft || px > plotRight) continue
                        val py = when {
                            pk.kind == InsulinKind.BASAL && pk.isRatePerHour -> syBasalRate(pk.value)
                            pk.kind == InsulinKind.BASAL -> syBasal(pk.value)
                            else -> syBolus(pk.value)
                        }
                        if (py < plotTop || py > plotBottom) continue
                        val c = if (pk.kind == InsulinKind.BASAL) basalColor else bolusColor
                        drawCircle(surfaceColor, 5.5f, Offset(px, py))
                        drawCircle(c, 3.8f, Offset(px, py))
                        val label = if (pk.isRatePerHour) fmtRateShort(pk.value) + " IE/h" else fmtUnitsShort(pk.value) + " IE"
                        val tw = peakPaint.measureText(label)
                        val th = peakPaint.textSize
                        val tx = px.coerceIn(plotLeft + tw / 2f + 4f, maxOf(plotLeft + tw / 2f + 4f, plotRight - tw / 2f - 4f))
                        val ty = (py - 8f).coerceIn(plotTop + th + 4f, plotBottom - 6f)
                        val rect = Rect(tx - tw / 2f - 4f, ty - th, tx + tw / 2f + 4f, ty + 3f)
                        if (placed.none { it.overlaps(rect) }) {
                            placed.add(rect)
                            drawRoundRect(
                                color = surfaceColor.copy(alpha = 0.82f),
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height),
                                cornerRadius = CornerRadius(5f, 5f)
                            )
                            peakPaint.color = c.toArgb()
                            drawContext.canvas.nativeCanvas.drawText(label, tx, ty, peakPaint)
                        }
                    }
                }
            }

            // Bewegung aus dem Tagebuch (Training, Gehen; Schlaf blasser): Balken direkt ueber der Zeitachse.
            if (spans.isNotEmpty() && tAxis1 > t0) {
                clipRect(plotLeft, plotTop, plotRight, plotBottom) {
                    for (sp in spans) {
                        val a = maxOf(sp.start, t0)
                        val b = minOf(sp.end, tAxis1)
                        if (b <= a) continue
                        val xa = sxTime(a)
                        val xb = sxTime(b)
                        drawLine(
                            journalColor.copy(alpha = if (sp.sleep) 0.28f else 0.8f),
                            Offset(xa, plotBottom - 3f), Offset(maxOf(xb, xa + 3f), plotBottom - 3f), 6f
                        )
                    }
                }
            }

            // Basal-Spritzmarker als dezente Ticks am unteren Rand (fuer alle aktiven Basal-Modi ausser Aus).
            if (insulin.basalMarkers.isNotEmpty() && tAxis1 > t0) {
                clipRect(plotLeft, plotTop, plotRight, plotBottom) {
                    for (bm in insulin.basalMarkers) {
                        if (bm.time < t0 || bm.time > tAxis1) continue
                        val x = sxTime(bm.time)
                        if (x < plotLeft - 4f || x > plotRight + 4f) continue
                        drawRect(basalColor, Offset(x - 3f, plotBottom - 8f), Size(6f, 8f))
                    }
                }
            }

            // Mahlzeiten aus dem Tagebuch: dezente Marke unten + Punkt auf der Kurve (Grammzahl steht im Cursor-Tooltip).
            if (marks.isNotEmpty() && tAxis1 > t0) {
                val maxGapMs = maxOf(45L * 60_000L, (t1 - t0) / 40L)
                fun valueAt(t: Long): Float? {
                    if (pts.isEmpty() || t < pts.first().timestampEpochMillis) return null
                    if (t >= pts.last().timestampEpochMillis) return values.last().toFloat()
                    var lo = 0
                    var hi = pts.size - 1
                    while (hi - lo > 1) {
                        val mid = (lo + hi) ushr 1
                        if (pts[mid].timestampEpochMillis <= t) lo = mid else hi = mid
                    }
                    val ta = pts[lo].timestampEpochMillis
                    val gap = pts[hi].timestampEpochMillis - ta
                    if (gap <= 0L) return values[lo].toFloat()
                    if (gap > maxGapMs) return null
                    return values[lo] + (values[hi] - values[lo]) * ((t - ta).toFloat() / gap.toFloat())
                }
                val dotted = PathEffect.dashPathEffect(floatArrayOf(3f, 6f), 0f)
                clipRect(plotLeft, plotTop, plotRight, plotBottom) {
                    for (m in marks) {
                        if (m.carbs <= 0.0) continue
                        val tm = if (m.time > tAxis1 && m.time - t1 <= 20L * 60_000L) tAxis1 else m.time
                        if (tm < t0 || tm > tAxis1) continue
                        val x = sxTime(tm)
                        if (x < plotLeft - 4f || x > plotRight + 4f) continue
                        drawLine(journalColor, Offset(x, plotBottom), Offset(x, plotBottom - 7f), 3f)
                        val yCurve = valueAt(tm)?.let { sy(it) }
                        if (yCurve != null) {
                            val lineEnd = plotBottom - 9f
                            if (yCurve + 8f < lineEnd) {
                                drawLine(journalColor.copy(alpha = 0.45f), Offset(x, yCurve + 8f), Offset(x, lineEnd), 1.5f, pathEffect = dotted)
                            }
                            drawCircle(surfaceColor, 6.5f, Offset(x, yCurve))
                            drawCircle(journalColor, 4.5f, Offset(x, yCurve))
                        }
                    }
                }
            }

            // Achsenrahmen (links & unten)
            drawLine(gridColor, Offset(plotLeft, plotTop), Offset(plotLeft, plotBottom), 1.5f)
            drawLine(gridColor, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), 1.5f)

            // Crosshair: an einen Messpunkt gebunden - oder an einen Punkt der Vorschau.
            val ci = cursorIndex
            var cursorX = Float.NaN
            var cursorY = 0f
            var cursorColor = lineColor
            var line1 = ""
            var line2 = ""
            var line3 = ""
            if (ci != null && ci in pts.indices) {
                val p = pts[ci]
                cursorX = sx(fracOf(ci))
                cursorY = sy(p.valueMgDl.toFloat())
                cursorColor = zoneCol(target.zoneFor(p.valueMgDl))
                line1 = "${formatGlucose(p.valueMgDl, unit)} ${unitLabel(unit)}"
                line2 = if (multiDay) "${fmtDate(p.timestampEpochMillis)} ${fmtTime(p.timestampEpochMillis)}"
                else fmtTime(p.timestampEpochMillis)
                val extras = ArrayList<String>(3)
                if (insulin.points.isNotEmpty()) {
                    val (bIob, lIob) = JournalMarks.insulinAt(insulin.points, p.timestampEpochMillis)
                    if (bIob >= 0.1) extras.add("Bolus ${fmtUnitsShort(bIob)} IE")
                    when (insulin.basalMode) {
                        BasalChartMode.ACTIVITY_RATE, BasalChartMode.MARKER_ONLY -> {
                            val r = JournalMarks.basalRateAt(insulin.points, p.timestampEpochMillis)
                            if (r >= 0.02) extras.add("Basal ${fmtRateShort(r)} IE/h")
                        }
                        BasalChartMode.REMAINING_DEPOT -> {
                            if (lIob >= 0.1) extras.add("Basal ${fmtUnitsShort(lIob)} IE")
                        }
                        BasalChartMode.OFF -> Unit
                    }
                }
                val near = maxOf(10L * 60_000L, (t1 - t0) / pts.size.coerceAtLeast(1))
                if (insulin.basalMarkers.isNotEmpty()) {
                    val bm = insulin.basalMarkers.minByOrNull { abs(it.time - p.timestampEpochMillis) }
                        ?.takeIf { abs(it.time - p.timestampEpochMillis) <= near }
                    if (bm != null) extras.add("Basal-Gabe ${fmtUnitsShort(bm.units)} IE")
                }
                if (marks.isNotEmpty()) {
                    val hit = marks.filter { it.carbs > 0.0 && abs(it.time - p.timestampEpochMillis) <= near }
                        .minByOrNull { abs(it.time - p.timestampEpochMillis) }
                    if (hit != null) extras.add("${fmtTime(hit.time)}: ${hit.carbs.roundToInt()} g KH")
                }
                if (extras.isNotEmpty()) line3 = extras.joinToString(" · ")
            } else if (ci != null && fc != null && tAxis1 > t0 && ci - pts.size in fc.stepMinutes.indices) {
                val k = ci - pts.size
                val minutes = fc.stepMinutes[k]
                val tk = fc.anchorTs + minutes * 60_000L
                val mv = fc.stepMid[k]
                val lv = fc.stepLo[k]
                val hv = fc.stepHi[k]
                cursorX = sxTime(tk)
                cursorY = sy(mv.toFloat())
                cursorColor = zoneCol(target.zoneFor(mv))
                line1 = "${formatGlucose(mv, unit)} (${formatGlucose(lv, unit)}–${formatGlucose(hv, unit)})"
                line2 = "in $minutes min · ${fmtTime(tk)}"
            }
            if (!cursorX.isNaN() && cursorX in plotLeft..plotRight) {
                val pxp = cursorX
                val pyp = cursorY
                drawLine(lineColor.copy(alpha = 0.5f), Offset(pxp, plotTop), Offset(pxp, plotBottom), 1.5f)
                drawLine(lineColor.copy(alpha = 0.5f), Offset(plotLeft, pyp), Offset(plotRight, pyp), 1.5f)
                drawCircle(cursorColor, 7f, Offset(pxp, pyp))
                drawCircle(Color.White, 3f, Offset(pxp, pyp))

                val boxPaint = Paint().apply {
                    isAntiAlias = true; color = boxTextArgb; textSize = 12.sp.toPx()
                }
                val tw = maxOf(boxPaint.measureText(line1), boxPaint.measureText(line2), boxPaint.measureText(line3))
                val padH = 8f; val padV = 6f; val lineGap = 4f
                val lineH = boxPaint.textSize
                val boxW = tw + padH * 2
                val boxH = lineH * 2 + lineGap + padV * 2 + (if (line3.isEmpty()) 0f else lineH + lineGap)
                var boxX = pxp + 10f
                if (boxX + boxW > plotRight) boxX = pxp - 10f - boxW
                if (boxX < plotLeft) boxX = plotLeft + 2f
                val boxY = plotTop + 2f
                drawRoundRect(
                    color = boxBg.copy(alpha = 0.92f),
                    topLeft = Offset(boxX, boxY),
                    size = Size(boxW, boxH),
                    cornerRadius = CornerRadius(8f, 8f)
                )
                drawContext.canvas.nativeCanvas.drawText(line1, boxX + padH, boxY + padV + lineH - 2f, boxPaint)
                drawContext.canvas.nativeCanvas.drawText(line2, boxX + padH, boxY + padV + lineH * 2 + lineGap - 2f, boxPaint)
                if (line3.isNotEmpty()) {
                    drawContext.canvas.nativeCanvas.drawText(line3, boxX + padH, boxY + padV + lineH * 3 + lineGap * 2 - 2f, boxPaint)
                }
            }
        }

        // Bedienleiste
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = {
                val old = scale
                val nw = (old / 1.5f).coerceIn(1f, 10f)
                val mid = plotWpx / 2f
                offsetX = (mid - (mid - offsetX) * (nw / old)).coerceIn(plotWpx - plotWpx * nw, 0f)
                scale = nw
            }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("−") }
            OutlinedButton(onClick = {
                val old = scale
                val nw = (old * 1.5f).coerceIn(1f, 10f)
                val mid = plotWpx / 2f
                offsetX = (mid - (mid - offsetX) * (nw / old)).coerceIn(plotWpx - plotWpx * nw, 0f)
                scale = nw
            }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("+") }
            OutlinedButton(onClick = {
                scale = 1f; offsetX = 0f; cursorIndex = null
                yLocked = false
                onJumpToLive()
            }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                Text(if (isLive) "Reset" else "Jetzt")
            }
            Text(
                "${"%.1f".format(scale)}× · Wischen = Zeit · Tipp/Halten = Cursor",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                modifier = Modifier.weight(1f)
            )
            // Kompakter Y-Skala-Fixier-Button rechts unter dem Graphen
            Surface(
                onClick = {
                    if (!yLocked) snapshotYScale()
                    yLocked = !yLocked
                },
                shape = RoundedCornerShape(10.dp),
                color = if (yLocked) accent.copy(alpha = 0.18f) else Color.Transparent,
                contentColor = if (yLocked) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                border = BorderStroke(1.dp, if (yLocked) accent else MaterialTheme.colorScheme.outline),
                modifier = Modifier.semantics {
                    contentDescription =
                        if (yLocked) "Y-Achse entsperren" else "Y-Achse sperren"
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    PadlockIcon(locked = yLocked, modifier = Modifier.size(13.dp))
                    Text("Y", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun PadlockIcon(locked: Boolean, modifier: Modifier = Modifier) {
    val color = androidx.compose.material3.LocalContentColor.current
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.13f).coerceAtLeast(1.4f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.16f, h * 0.46f),
            size = Size(w * 0.68f, h * 0.46f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f)
        )
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = if (locked) 180f else 150f,
            useCenter = false,
            topLeft = Offset(w * 0.27f, h * 0.08f),
            size = Size(w * 0.46f, h * 0.56f),
            style = stroke
        )
        drawLine(color, Offset(w * 0.27f, h * 0.36f), Offset(w * 0.27f, h * 0.48f), strokeWidth = sw)
        if (locked) {
            drawLine(color, Offset(w * 0.73f, h * 0.36f), Offset(w * 0.73f, h * 0.48f), strokeWidth = sw)
        }
    }
}

private fun fmtUnitsShort(v: Double): String =
    if (abs(v - Math.rint(v)) < 0.05) v.roundToInt().toString() else String.format(java.util.Locale.GERMANY, "%.1f", v)

private fun fmtRateShort(v: Double): String =
    String.format(java.util.Locale.GERMANY, "%.2f", v)

@Composable
internal fun zoneColor(zone: Zone): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (zone) {
        Zone.LOW -> if (dark) Color(0xFFEF5350) else Color(0xFFC62828)
        Zone.HIGH -> if (dark) Color(0xFFFFCA28) else Color(0xFFC67C00)
        Zone.IN_RANGE -> if (dark) Color(0xFF66BB6A) else Color(0xFF2E7D32)
    }
}

private fun trendGlyph(t: Trend): String = when (t) {
    Trend.RISING_QUICK -> "↑"
    Trend.RISING -> "↗"
    Trend.STABLE -> "→"
    Trend.FALLING -> "↘"
    Trend.FALLING_QUICK -> "↓"
    Trend.UNKNOWN -> "–"
}

private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val DM: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.")
private fun fmtDate(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DM)

internal fun fmtTime(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(HM)

private fun ageLabel(timestampEpochMillis: Long, nowMillis: Long): String {
    val diffMin = (nowMillis - timestampEpochMillis) / 60_000L
    return when {
        diffMin < 1 -> "gerade eben"
        diffMin == 1L -> "vor 1 min"
        diffMin < 60 -> "vor $diffMin min"
        else -> "vor ${diffMin / 60} h ${diffMin % 60} min"
    }
}

private fun niceTicks(minV: Float, maxV: Float, count: Int): List<Int> {
    val range = (maxV - minV).coerceAtLeast(1f)
    val rawStep = range / count
    val step = listOf(10, 20, 25, 50, 100).firstOrNull { it >= rawStep } ?: 100
    val start = ceil(minV / step).toInt() * step
    val out = ArrayList<Int>()
    var v = start
    while (v <= maxV) { out.add(v); v += step }
    return out
}
