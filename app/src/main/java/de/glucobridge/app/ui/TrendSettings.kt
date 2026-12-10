package de.glucobridge.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.domain.ExtremeMode
import de.glucobridge.domain.TrendConfig
import de.glucobridge.domain.TrendModelStatus
import de.glucobridge.domain.TrendPreview
import de.glucobridge.domain.TrendSensitivity
import de.glucobridge.domain.TrendSource
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Reiter "Trend": eigener Pfeil (einfach/erweitert), Vorschau-Faecher und Extremlinie. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrendTab(vm: GlucoseViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val unit = settings.unit
    val th = TrendConfig.thresholds(settings)
    var advanced by rememberSaveable { mutableStateOf(settings.trendSensitivity == TrendSensitivity.CUSTOM) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall

    // Was haetten diese Grenzen im eigenen Verlauf bewirkt? (kurz warten, bis der Regler ruht)
    val preview by produceState<TrendPreview?>(null, th) {
        delay(400)
        value = vm.trendPreview(th)
    }
    // Stand des gelernten Modells, aktuelle Extremlinie und Selbstkontrolle des Faechers.
    val statusKey = listOf(
        settings.forecastAlgorithm, settings.forecastHorizonMinutes, settings.forecastCoverage,
        settings.extremeMode, settings.extremeRarityPermille, (settings.extremeManualRate * 10).roundToInt()
    )
    val status by produceState<TrendModelStatus?>(null, statusKey) {
        delay(500)
        value = vm.trendModelStatus()
    }

    fun setCustom(riseA: Double, riseB: Double, fallA: Double, fallB: Double) {
        val r = TrendConfig.sanitize(riseA, riseB)
        val f = TrendConfig.sanitize(fallA, fallB)
        vm.updateSettings {
            it.copy(
                trendSensitivity = TrendSensitivity.CUSTOM,
                trendRiseSlight = r.first.toFloat(), trendRiseStrong = r.second.toFloat(),
                trendFallSlight = f.first.toFloat(), trendFallStrong = f.second.toFloat()
            )
        }
    }

    Column(modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
        SectionTitle("Trendpfeil")
        ChipRow {
            FilterChip(
                selected = settings.trendSource == TrendSource.COMPUTED,
                onClick = { vm.updateSettings { it.copy(trendSource = TrendSource.COMPUTED) } },
                label = { Text("Berechnet") }
            )
            FilterChip(
                selected = settings.trendSource == TrendSource.SENSOR,
                onClick = { vm.updateSettings { it.copy(trendSource = TrendSource.SENSOR) } },
                label = { Text("Sensor") }
            )
        }
        Text(
            "Berechnet: Tempo aus den Live-Werten der letzten 20 Minuten, neuere Werte zählen stärker. " +
                "Nötig sind mindestens drei Werte über zehn Minuten, sonst gibt es keinen Pfeil; bei wenigen " +
                "Werten ist er blass. Sensor: der Pfeil, wie ihn die Datenquelle liefert.",
            style = small, color = muted
        )
        Spacer(Modifier.height(16.dp))

        if (settings.trendSource == TrendSource.COMPUTED) {
            Text("Empfindlichkeit", style = MaterialTheme.typography.bodyLarge)
            ChipRow {
                SENSITIVITY_LABELS.forEach { (level, label) ->
                    FilterChip(
                        selected = settings.trendSensitivity == level,
                        onClick = { vm.updateSettings { it.copy(trendSensitivity = level) } },
                        label = { Text(label) }
                    )
                }
                if (settings.trendSensitivity == TrendSensitivity.CUSTOM) {
                    FilterChip(selected = true, onClick = {}, label = { Text("Eigene") })
                }
            }
            if (settings.trendSensitivity != TrendSensitivity.CUSTOM) {
                Spacer(Modifier.height(8.dp))
                SwitchRow(
                    title = "Abfälle früher anzeigen",
                    description = "Die Grenzen für fallende Werte liegen 20 % niedriger. Abfälle sind meist " +
                        "langsamer als Anstiege und würden sonst seltener angezeigt.",
                    checked = settings.trendFallEarlier,
                    onChange = { on -> vm.updateSettings { it.copy(trendFallEarlier = on) } }
                )
            } else {
                Spacer(Modifier.height(8.dp))
            }
            Text(
                "Steigt: ↗ ab ${formatRate(th.riseSlight, unit)}, ↑ ab ${formatRate(th.riseStrong, unit)} ${unitLabel(unit)}/min " +
                    "(etwa ${per15(th.riseSlight, unit)} bzw. ${per15(th.riseStrong, unit)} ${unitLabel(unit)} in 15 min)",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "Fällt: ↘ ab ${formatRate(th.fallSlight, unit)}, ↓ ab ${formatRate(th.fallStrong, unit)} ${unitLabel(unit)}/min " +
                    "(etwa ${per15(th.fallSlight, unit)} bzw. ${per15(th.fallStrong, unit)} ${unitLabel(unit)} in 15 min)",
                style = MaterialTheme.typography.bodyMedium
            )
            TextButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "Erweitert ausblenden" else "Erweitert: Grenzen einzeln einstellen")
            }
            if (advanced) {
                Text("Anstieg: schräg ab ${num(th.riseSlight)}, senkrecht ab ${num(th.riseStrong)}", style = MaterialTheme.typography.bodyMedium)
                RangeSlider(
                    value = th.riseSlight.toFloat()..th.riseStrong.toFloat(),
                    onValueChange = { r ->
                        setCustom(round1(r.start), round1(r.endInclusive), th.fallSlight, th.fallStrong)
                    },
                    valueRange = TrendConfig.SLIGHT_MIN.toFloat()..TrendConfig.STRONG_MAX.toFloat(),
                    steps = THRESHOLD_STEPS
                )
                Text("Abfall: schräg ab ${num(th.fallSlight)}, senkrecht ab ${num(th.fallStrong)}", style = MaterialTheme.typography.bodyMedium)
                RangeSlider(
                    value = th.fallSlight.toFloat()..th.fallStrong.toFloat(),
                    onValueChange = { r ->
                        setCustom(th.riseSlight, th.riseStrong, round1(r.start), round1(r.endInclusive))
                    },
                    valueRange = TrendConfig.SLIGHT_MIN.toFloat()..TrendConfig.STRONG_MAX.toFloat(),
                    steps = THRESHOLD_STEPS
                )
                Text(
                    "Linker Griff: ab wann der Pfeil schräg wird (${num(TrendConfig.SLIGHT_MIN)} bis ${num(TrendConfig.SLIGHT_MAX)}). " +
                        "Rechter Griff: ab wann senkrecht (bis ${num(TrendConfig.STRONG_MAX)}), immer mindestens " +
                        "${num(TrendConfig.MIN_GAP)} darüber. Eine feste Stufe oben stellt die Vorgaben wieder her.",
                    style = small, color = muted
                )
                Spacer(Modifier.height(8.dp))
            }
            val p = preview
            Text(
                if (p == null) "Vorschau: noch zu wenig eigener Verlauf für eine Auswertung."
                else "Mit diesen Grenzen in den letzten ${p.days.roundToInt().coerceAtLeast(1)} Tagen: Pfeil nach oben in " +
                    "${p.upPct} % der Zeit, nach unten in ${p.downPct} %. Senkrecht nach oben etwa " +
                    "${perDay(p.strongUpPerDay)}, nach unten etwa ${perDay(p.strongDownPerDay)}.",
                style = small, color = muted
            )
            Text(
                "Für Abruf und Push gilt unabhängig davon ein festes Tempo von ${formatRate(TrendConfig.QUICK_RATE, unit)} ${unitLabel(unit)}/min als „schneller Trend“.",
                style = small, color = muted
            )
            Spacer(Modifier.height(24.dp))
        }

        SectionTitle("Vorschau")
        SwitchRow(
            title = "Glukose-Vorschau",
            description = "Fächer im Diagramm: gestrichelt der wahrscheinliche Verlauf, die Fläche der übliche " +
                "Bereich. Gelernt aus ähnlichen Situationen deines gespeicherten Verlaufs (letzte 90 Tage).",
            checked = settings.forecastEnabled,
            onChange = { on -> vm.updateSettings { it.copy(forecastEnabled = on) } }
        )
        if (settings.forecastEnabled) {
            Text(
                "Vorhersage-Modell",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
            )
            Column(
                modifier = Modifier.padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                de.glucobridge.domain.ForecastAlgorithm.entries.forEach { algo ->
                    val algoLabel = when (algo) {
                        de.glucobridge.domain.ForecastAlgorithm.HYBRID -> "Standard (bewährt)"
                        de.glucobridge.domain.ForecastAlgorithm.IMM_SLDS -> "Phasen-Modell (Zustand & Trendwechsel)"
                        de.glucobridge.domain.ForecastAlgorithm.ENSEMBLE -> "Kombiniert (Empfohlen)"
                    }
                    FilterChip(
                        selected = settings.forecastAlgorithm == algo,
                        onClick = { vm.updateSettings { it.copy(forecastAlgorithm = algo) } },
                        label = { Text(algoLabel) }
                    )
                }
                val algoDesc = when (settings.forecastAlgorithm) {
                    de.glucobridge.domain.ForecastAlgorithm.HYBRID ->
                        "Nutzt ähnliche Verläufe der letzten 90 Tage und Kontextwerte – besonders ruhig und verlässlich im Kurzbereich (5–15 min)."
                    de.glucobridge.domain.ForecastAlgorithm.IMM_SLDS ->
                        "Erkennt laufende Stoffwechselphasen (Mahlzeit, Insulinwirkung, Bewegung, ruhiger Verlauf) und liefert einen stabilen 60-min-Ausblick."
                    de.glucobridge.domain.ForecastAlgorithm.ENSEMBLE ->
                        "Verbindet die Lernwerte deiner letzten 90 Tage mit dem Phasen-Modell samt Regime-Anzeige und 60-min-Ausblick."
                }
                Text(
                    algoDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Text("Vorhersagedauer", style = MaterialTheme.typography.bodyLarge)
            ChipRow {
                de.glucobridge.domain.TrendConfig.FORECAST_HORIZONS.forEach { hMin ->
                    FilterChip(
                        selected = de.glucobridge.domain.TrendConfig.normalizeHorizon(settings.forecastHorizonMinutes) == hMin,
                        onClick = { vm.updateSettings { it.copy(forecastHorizonMinutes = hMin) } },
                        label = { Text("$hMin min") }
                    )
                }
            }
            SwitchRow(
                title = "Kontext einbeziehen (Insulin, KH, Bewegung)",
                description = "Berücksichtigt aktives Bolus-Insulin, Mahlzeiten sowie Training, Gehen und Live-Puls " +
                    "von der Uhr für Fächer, Extremlinie und Ausblick.",
                checked = settings.forecastContextEnabled,
                onChange = { on -> vm.updateSettings { it.copy(forecastContextEnabled = on) } }
            )
            SwitchRow(
                title = "Vorschau auch auf der Uhr",
                description = "Uhr-App und Kachel zeigen den Fächer zum zuletzt übertragenen Wert.",
                checked = settings.forecastOnWatch,
                onChange = { on -> vm.updateSettings { it.copy(forecastOnWatch = on) } }
            )
            Text("Breite des Fächers", style = MaterialTheme.typography.bodyLarge)
            ChipRow {
                FilterChip(
                    selected = settings.forecastCoverage < 90,
                    onClick = { vm.updateSettings { it.copy(forecastCoverage = 80) } },
                    label = { Text("8 von 10 Fällen") }
                )
                FilterChip(
                    selected = settings.forecastCoverage >= 90,
                    onClick = { vm.updateSettings { it.copy(forecastCoverage = 90) } },
                    label = { Text("9 von 10 Fällen") }
                )
            }
            val st = status
            Text(
                when {
                    st == null -> "Stand wird ermittelt …"
                    st.learned -> "Gelernt aus ${st.samples} Situationen deines Verlaufs."
                    else -> "Noch zu wenig eigene Daten (${st.samples} Situationen) – bis etwa eine Woche " +
                        "Verlauf vorliegt, gelten Startwerte."
                },
                style = small, color = muted
            )
            val fitNote = st?.autoFitNote
            if (fitNote != null) {
                Text("Auto-Fitting: $fitNote", style = small, color = muted)
            }
            val insidePct = st?.insidePct
            val hShown = de.glucobridge.domain.TrendConfig.normalizeHorizon(settings.forecastHorizonMinutes)
            if (st != null && insidePct != null) {
                Text(
                    "Selbstkontrolle: In den letzten 14 Tagen lag der Wert nach $hShown Minuten in $insidePct % " +
                        "der Fälle im Fächer (${st.checked} Stichproben).",
                    style = small, color = muted
                )
            }
            Text(
                "Bei echten schnellen Abfällen fällt der Wert oft unten aus dem Fächer. Dafür gibt es die Extremlinie.",
                style = small, color = muted
            )
            Spacer(Modifier.height(24.dp))

            SectionTitle("Extremlinie")
            SwitchRow(
                title = "Extremlinie bei fallendem Pfeil",
                description = "Gepunktete Linie für den schnellsten üblichen Abfall, dazu „frühestens in … min " +
                    "unter“ der Tief-Alarmgrenze (ohne Alarm: unter dem Zielbereich).",
                checked = settings.extremeEnabled,
                onChange = { on -> vm.updateSettings { it.copy(extremeEnabled = on) } }
            )
            if (settings.extremeEnabled) {
                ChipRow {
                    FilterChip(
                        selected = settings.extremeMode == ExtremeMode.LEARNED,
                        onClick = { vm.updateSettings { it.copy(extremeMode = ExtremeMode.LEARNED) } },
                        label = { Text("Gelernt") }
                    )
                    FilterChip(
                        selected = settings.extremeMode == ExtremeMode.MANUAL,
                        onClick = { vm.updateSettings { it.copy(extremeMode = ExtremeMode.MANUAL) } },
                        label = { Text("Festes Tempo") }
                    )
                }
                if (settings.extremeMode == ExtremeMode.LEARNED) {
                    Text("Wie selten darf es noch schneller fallen?", style = MaterialTheme.typography.bodyLarge)
                    ChipRow {
                        TrendConfig.EXTREME_RARITIES.forEach { pm ->
                            FilterChip(
                                selected = settings.extremeRarityPermille == pm,
                                onClick = { vm.updateSettings { it.copy(extremeRarityPermille = pm) } },
                                label = { Text("${num(pm / 10.0)} % der Zeit") }
                            )
                        }
                    }
                    Text(
                        "Die Linie orientiert sich direkt an den stärksten Abfällen in ähnlichen Situationen deines " +
                            "Verlaufs (sowie aktivem Sport + Rest-Bolus). Kleinerer Anteil = vorsichtigere, tiefere Linie.",
                        style = small, color = muted
                    )
                } else {
                    Text(
                        "Tempo: ${formatRate(settings.extremeManualRate.toDouble(), unit)} ${unitLabel(unit)}/min",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Slider(
                        value = settings.extremeManualRate,
                        onValueChange = { v ->
                            vm.updateSettings { it.copy(extremeManualRate = round1(v).toFloat()) }
                        },
                        valueRange = TrendConfig.EXTREME_RATE_MIN..TrendConfig.EXTREME_RATE_MAX,
                        steps = ((TrendConfig.EXTREME_RATE_MAX - TrendConfig.EXTREME_RATE_MIN) * 10).roundToInt() - 1
                    )
                }
                Spacer(Modifier.height(8.dp))
                val d = st?.extremeDeltas
                if (d != null && d.size == 3) {
                    val origin = when {
                        settings.extremeMode == ExtremeMode.MANUAL -> "festes Tempo"
                        st?.extremeLearned == true -> "aus deinem Verlauf gelernt"
                        else -> "Startwert, noch zu wenig eigene Daten"
                    }
                    Text(
                        "Aktuell: ${formatGlucose(d[0], unit)} / ${formatGlucose(d[1], unit)} / ${formatGlucose(d[2], unit)} ${unitLabel(unit)} nach 5 / 10 / 15 Minuten ($origin).",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(
                    "Die Extremlinie liegt nie über dem unteren Rand des Fächers.",
                    style = small, color = muted
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
            Text(if (showDiagnostics) "Erweitert / Sensor-Pfeil-Diagnose ausblenden ▴" else "Erweitert: Diagnose für Sensor-Pfeil anzeigen ▾")
        }
        if (showDiagnostics) {
            SensorTrendSection(vm)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

private val SENSITIVITY_LABELS = listOf(
    TrendSensitivity.CALM to "Ruhig",
    TrendSensitivity.LIBRE to "Wie Libre",
    TrendSensitivity.SENSITIVE to "Empfindlich",
    TrendSensitivity.VERY_SENSITIVE to "Sehr empfindlich"
)

// Raster 0,1 zwischen kleinster und groesster Grenze.
private val THRESHOLD_STEPS = ((TrendConfig.STRONG_MAX - TrendConfig.SLIGHT_MIN) * 10).roundToInt() - 1

private fun round1(x: Float): Double = (x * 10f).roundToInt() / 10.0

/** Zahl ohne ueberfluessige Nullen: 2 statt 2,00; 0,56 bleibt. */
private fun num(x: Double): String = String.format("%.2f", x).trimEnd('0').trimEnd(',', '.')

private fun formatRate(rateMgDlPerMin: Double, unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MMOL_L) num(rateMgDlPerMin / MG_DL_PER_MMOL_L) else num(rateMgDlPerMin)

private fun per15(ratePerMin: Double, unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MMOL_L) num(ratePerMin * 15.0 / MG_DL_PER_MMOL_L) else (ratePerMin * 15).roundToInt().toString()

private fun perDay(x: Double): String = when {
    x >= 1.5 -> "${x.roundToInt()}-mal am Tag"
    x >= 0.75 -> "einmal am Tag"
    x >= 0.2 -> "${(x * 7).roundToInt()}-mal pro Woche"
    else -> "seltener als einmal pro Woche"
}
