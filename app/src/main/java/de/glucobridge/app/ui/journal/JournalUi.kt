package de.glucobridge.app.ui.journal

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.domain.CookFactorSource
import de.glucobridge.domain.CookingEstimator
import de.glucobridge.domain.DoseSuggestion
import de.glucobridge.domain.Food
import de.glucobridge.domain.FoodMatch
import de.glucobridge.domain.FoodMatcher
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.Prep
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/* Gemeinsame Bausteine des Tagebuch-Bereichs. */

/** Vorzeichenbehaftetes Glukose-Delta in der gewaehlten Einheit (+24, −18, ±0 mg/dL bzw. +1,3 mmol/L). */
internal fun formatDelta(mgdl: Int, unit: GlucoseUnit): String {
    if (mgdl == 0) return "±0"
    val magnitude = if (unit == GlucoseUnit.MG_DL) {
        kotlin.math.abs(mgdl).toString()
    } else {
        String.format(Locale.GERMANY, "%.1f", kotlin.math.abs(mgdl) / 18.0182)
    }
    return if (mgdl > 0) "+$magnitude" else "−$magnitude"
}

/**
 * Kopffarbe des Tagebuch-Bereichs: die normale Flaechenfarbe, leicht in den Tertiaer-Ton getoent. So bleibt
 * der Kopf im hellen wie im dunklen Design passend hell bzw. dunkel - Titel, Reiter und die Symbole der
 * Statusleiste bleiben lesbar.
 */
@Composable
internal fun journalHeaderColor(): Color =
    lerp(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.tertiary, 0.22f)

/** Zahl knapp und mit Komma: 9,3 - 12 - 0,5. */
internal fun num(v: Double): String {
    val s = String.format(Locale.GERMANY, "%.1f", v)
    return if (s.endsWith(",0")) s.dropLast(2) else s
}

internal fun parseNum(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

internal fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

internal fun dayLabel(ms: Long, now: Long = System.currentTimeMillis()): String {
    val day = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    if (same(day, today)) return "Heute"
    today.add(Calendar.DAY_OF_YEAR, -1)
    if (same(day, today)) return "Gestern"
    return SimpleDateFormat("EEEE, dd.MM.", Locale.GERMANY).format(Date(ms))
}

/** Zeitspanne knapp: "25 min", "1 h 40". */
internal fun ago(ms: Long): String {
    val m = (ms / 60_000L).coerceAtLeast(0L)
    return if (m < 60) "$m min" else "${m / 60} h ${"%02d".format(m % 60)}"
}

/** Zahlenfeld. Der Text bleibt beim Tippen stehen (auch "1," mittendrin); gemeldet wird die Zahl oder null. */
@Composable
internal fun NumberField(
    label: String, value: Double?, onChange: (Double?) -> Unit, modifier: Modifier = Modifier, suffix: String = ""
) {
    var text by remember { mutableStateOf(value?.let { num(it) } ?: "") }
    LaunchedEffect(value) {
        val parsed = parseNum(text)
        val diverged = when {
            value == null && parsed == null -> false
            value == null || parsed == null -> true
            else -> kotlin.math.abs(value - parsed) > 1e-9
        }
        if (diverged) {
            text = value?.let { num(it) } ?: ""
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onChange(parseNum(it)) },
        label = { Text(if (suffix.isEmpty()) label else "$label ($suffix)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
    )
}

/** Zeit eines Eintrags: klare Schnellwahl-Chips + beschriftete Felder fuer Datum und Uhrzeit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimeRow(
    time: Long,
    isNow: Boolean = false,
    onSelectNow: (() -> Unit)? = null,
    onChange: (Long) -> Unit
) {
    val context = LocalContext.current
    val cal = Calendar.getInstance().apply { timeInMillis = time }
    val nowMs = System.currentTimeMillis()
    val diffMin = ((nowMs - time) / 60_000L).toInt()
    val nowSelected = isNow || kotlin.math.abs(nowMs - time) < 90_000L
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.labelSmall

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = nowSelected,
                    onClick = { if (onSelectNow != null) onSelectNow() else onChange(System.currentTimeMillis()) },
                    label = { Text("Jetzt") }
                )
                FilterChip(
                    selected = !nowSelected && diffMin in 12..18,
                    onClick = { onChange(System.currentTimeMillis() - 15 * 60_000L) },
                    label = { Text("vor 15 min") }
                )
                FilterChip(
                    selected = !nowSelected && diffMin in 27..33,
                    onClick = { onChange(System.currentTimeMillis() - 30 * 60_000L) },
                    label = { Text("vor 30 min") }
                )
                FilterChip(
                    selected = !nowSelected && diffMin in 55..65,
                    onClick = { onChange(System.currentTimeMillis() - 60 * 60_000L) },
                    label = { Text("vor 1 h") }
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = {
                        DatePickerDialog(context, { _, y, m, d ->
                            onChange(Calendar.getInstance().apply { timeInMillis = time; set(y, m, d) }.timeInMillis)
                        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("Datum", style = small, color = muted)
                        Text(dayLabel(time), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                Surface(
                    onClick = {
                        TimePickerDialog(context, { _, h, min ->
                            onChange(Calendar.getInstance().apply {
                                timeInMillis = time; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0)
                            }.timeInMillis)
                        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("Uhrzeit", style = small, color = muted)
                        Text("${clock(time)} Uhr", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * Sichtbare Rechnung des Dosis-Moduls. Das Ergebnis bleibt ungerundet; darunter die beiden Nachbarwerte im
 * Schritt des Pens zum Uebernehmen - die Entscheidung trifft der Nutzer.
 */
@Composable
internal fun SuggestionBlock(s: DoseSuggestion, penStep: Double, onPick: (Double) -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        Text("Rechnung", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        s.lines.forEach { line ->
            Row(Modifier.fillMaxWidth()) {
                Text("${line.label}: ${line.detail}", style = small, modifier = Modifier.weight(1f))
                val u = line.units
                if (u != null) Text((if (u >= 0) "+" else "−") + num(kotlin.math.abs(u)) + " IE", style = small, fontWeight = FontWeight.Bold)
            }
        }
        val total = s.total
        if (total != null) {
            Spacer(Modifier.height(2.dp))
            Text("Ergebnis: ${num(total)} IE (ungerundet)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            val step = if (penStep > 0.0) penStep else 1.0
            val lower = floor(total / step) * step
            val upper = ceil(total / step) * step
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = false, onClick = { onPick(lower) }, label = { Text("${num(lower)} IE übernehmen") })
                if (upper != lower) FilterChip(selected = false, onClick = { onPick(upper) }, label = { Text("${num(upper)} IE übernehmen") })
            }
        }
        s.notes.forEach { Text(it, style = small, color = MaterialTheme.colorScheme.error) }
        Text("Eigene Faktoren, offene Rechnung – keine Empfehlung.", style = small, color = muted)
    }
}

/** Eine Position bearbeiten: Name, Menge, KH je 100 g - oder beim Schnelleintrag nur die KH. */
@Composable
internal fun ItemDialog(
    initial: MealItem, portionName: String, portionGrams: Double,
    vm: JournalViewModel? = null, onDelete: (() -> Unit)? = null,
    onReassign: ((Food) -> Unit)? = null,
    initialFood: Food? = null,
    isNewFood: Boolean = false,
    quickSaveLabel: String? = null,
    onQuickSave: ((MealItem) -> Unit)? = null,
    onSave: (MealItem) -> Unit, onDismiss: () -> Unit
) {
    val plain = initial.isPlainCarbs
    // Benannte Position, von der nur die KH bekannt sind (aus einem Import): Name und KH, kein Gewicht.
    val named = initial.isNamedCarbs
    val potPortion = initial.isPotPortion
    val journalState = vm?.journal?.collectAsStateWithLifecycle()?.value
    var name by remember(initial) { mutableStateOf(initial.name) }
    var grams by remember(initial) { mutableStateOf<Double?>(initial.grams.takeIf { it > 0.0 }) }
    var c100 by remember(initial) { mutableStateOf<Double?>(if (isNewFood) null else initial.carbsPer100g) }
    var isCooked by remember(initial) { mutableStateOf(initial.cooked) }
    var rawBaseCarbs by remember(initial, initialFood) {
        mutableStateOf(
            if (initialFood != null && !isNewFood) initialFood.carbsPer100g
            else if (initial.cooked) initialFood?.carbsPer100g ?: initial.carbsPer100g
            else initial.carbsPer100g
        )
    }
    var pName by remember(initial) { mutableStateOf(portionName) }
    var pGrams by remember(initial) { mutableStateOf(portionGrams) }
    var gramsKey by remember(initial) { mutableStateOf(0) }
    var c100Key by remember(initial) { mutableStateOf(0) }
    // Erst beim Bestaetigen ("Fertig" / "Zur Mahlzeit") wird pickedFood wirklich uebernommen.
    var pickedFood by remember(initial) { mutableStateOf<Food?>(null) }
    var pickedId by remember(initial) { mutableStateOf<String?>(null) }
    var confirmedEstimate by remember(initial) { mutableStateOf(false) }
    var freshnessStatus by remember(initial) { mutableStateOf<String?>(null) }
    var freshnessOldCarbs by remember(initial) { mutableStateOf<Double?>(null) }
    var userEditedCarbs by remember(initial) { mutableStateOf(false) }
    var committing by remember(initial) { mutableStateOf(false) }
    var showWeighDialog by remember(initial) { mutableStateOf(false) }
    var templateScanNotice by remember(initial) { mutableStateOf<String?>(null) }
    val scanUiState = vm?.scanUi?.collectAsStateWithLifecycle()?.value
    val scope = rememberCoroutineScope()
    val g = grams
    val c = c100
    val valid = when {
        g == null -> false
        plain -> g > 0.0
        named -> g >= 0.0 && name.isNotBlank()
        else -> g > 0.0 && c != null && c >= 0.0 && name.isNotBlank()
    }

    val currentFoodId = pickedId ?: initial.foodId
    val resolvedSavedFood = currentFoodId.takeIf { it.isNotEmpty() }?.let { fid ->
        journalState?.foods?.firstOrNull { it.id == fid }
    }
    val activeFood: Food? = when {
        pickedFood != null && (pickedFood!!.id.isEmpty() || resolvedSavedFood == null) -> pickedFood
        resolvedSavedFood != null -> resolvedSavedFood
        else -> initialFood
    }

    fun applyFood(food: Food) {
        val nextCooked = food.hasCookConversion() && food.defaultCooked
        name = food.name
        rawBaseCarbs = food.carbsPer100g
        isCooked = nextCooked
        c100 = food.effectiveCarbsPer100g(nextCooked)
        pName = food.portionName
        pGrams = food.portionGrams
        pickedFood = food
        pickedId = food.id
        confirmedEstimate = true
        userEditedCarbs = false
        freshnessStatus = null
        freshnessOldCarbs = null
        c100Key++
    }

    val checkFoodId = pickedId ?: initial.foodId
    if (vm != null && scanUiState != null) {
        LaunchedEffect(scanUiState.seq) {
            if (scanUiState.target == "item_dialog") {
                val tpl = scanUiState.template
                if (tpl != null) {
                    vm.consumeScanResult()
                    val firstItem = tpl.items.firstOrNull { !it.isPlainCarbs } ?: tpl.items.firstOrNull()
                    if (firstItem != null) {
                        val matched = journalState?.foods?.firstOrNull { it.id == firstItem.foodId }
                        if (matched != null) {
                            applyFood(matched)
                        } else {
                            name = firstItem.name
                            c100 = firstItem.carbsPer100g
                            rawBaseCarbs = firstItem.carbsPer100g
                            pGrams = firstItem.grams
                            c100Key++
                        }
                        templateScanNotice = "Gericht „${tpl.name}“ erkannt – Hauptzutat übernommen."
                    }
                }
            }
        }
    }
    if (vm != null && checkFoodId.isNotEmpty() && !plain && !named && !potPortion) {
        LaunchedEffect(checkFoodId) {
            val saved = vm.journal.value?.foods?.firstOrNull { it.id == checkFoodId } ?: return@LaunchedEffect
            if (!vm.isFoodStale(saved)) return@LaunchedEffect
            freshnessStatus = "Prüfe Aktualität (älter als 3 Monate) …"
            freshnessOldCarbs = null
            when (val res = vm.refreshFoodIfStale(saved)) {
                is JournalViewModel.FreshnessResult.Updated -> {
                    freshnessOldCarbs = res.old.carbsPer100g
                    rawBaseCarbs = res.updated.carbsPer100g
                    if (!userEditedCarbs) {
                        c100 = res.updated.effectiveCarbsPer100g(isCooked)
                        c100Key++
                    }
                    freshnessStatus = "Online aktualisiert (über 3 Monate alt): ${num(res.old.carbsPer100g)} → ${num(res.updated.carbsPer100g)} g KH/100 g."
                }
                is JournalViewModel.FreshnessResult.Unchanged -> {
                    freshnessStatus = "✓ Nährwerte online bestätigt."
                }
                is JournalViewModel.FreshnessResult.Offline -> {
                    freshnessStatus = "Offline – gespeicherte Werte werden verwendet."
                }
                JournalViewModel.FreshnessResult.Fresh -> {
                    freshnessStatus = null
                }
            }
        }
    }

    fun commitItem(action: (MealItem) -> Unit) {
        val amount = g ?: return
        if (plain) {
            action(MealItem.plainCarbs(amount))
            return
        }
        if (named) {
            action(initial.copy(name = name.trim(), grams = amount, carbsPer100g = 100.0, cooked = false))
            return
        }
        val targetName = name.trim()
        val targetCarbs = c ?: 0.0
        val chosen = pickedFood
        val foodRawCarbs = rawBaseCarbs.takeIf { it > 0.0 } ?: targetCarbs
        val hasConversion = activeFood?.hasCookConversion() == true
        if (chosen != null && chosen.id.isEmpty() && vm != null) {
            if (committing) return
            committing = true
            scope.launch {
                val baseForSave = chosen.copy(
                    name = targetName,
                    carbsPer100g = if (isCooked && chosen.hasCookConversion()) chosen.carbsPer100g else targetCarbs,
                    defaultCooked = if (chosen.hasCookConversion()) isCooked else chosen.defaultCooked
                )
                val adopted = vm.adoptFood(baseForSave)
                onReassign?.invoke(adopted)
                committing = false
                action(initial.copy(name = targetName, grams = amount, carbsPer100g = targetCarbs, foodId = adopted.id, cooked = isCooked))
            }
        } else {
            chosen?.let { onReassign?.invoke(it) }
            val nextId = pickedId?.takeIf { it.isNotEmpty() }
                ?: if (initial.isEstimated && (confirmedEstimate || c != initial.carbsPer100g)) "" else initial.foodId
            if (vm != null && nextId.isNotEmpty() && hasConversion && activeFood?.defaultCooked != isCooked) {
                vm.setFoodDefaultCooked(nextId, isCooked)
            }
            val finalItem = initial.copy(
                name = targetName,
                grams = amount,
                carbsPer100g = targetCarbs.takeIf { it >= 0.0 } ?: foodRawCarbs,
                foodId = nextId,
                cooked = isCooked
            )
            action(finalItem)
        }
    }

    // Eigenes Dialog-Fenster statt verschachteltem BottomSheet (vermeidet Fokus-/Tastaturkonflikte im MealSheet).
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp).imePadding()
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(
                    when {
                        plain -> "Kohlenhydrate"
                        potPortion -> "Topf-Portion ändern"
                        initial.name.isBlank() || isNewFood -> "Neues Lebensmittel"
                        else -> "Zutat ändern"
                    },
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(Modifier.height(8.dp))
                if (plain) {
                    NumberField("Kohlenhydrate", grams, { grams = it }, Modifier.fillMaxWidth(), "g")
                } else if (named) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    NumberField("Kohlenhydrate", grams, { grams = it }, Modifier.fillMaxWidth(), "g")
                    Text(
                        "Übernommener Eintrag: bekannt sind nur die Kohlenhydrate, kein Gewicht.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    // Schluessel: nach "+ Portion" das Feld mit dem neuen Wert neu aufbauen.
                    androidx.compose.runtime.key(gramsKey) {
                        NumberField("Menge", grams, { grams = it }, Modifier.fillMaxWidth(), "g")
                    }
                    if (pGrams > 0.0) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1, 2, 3).forEach { n ->
                                FilterChip(selected = false, onClick = { grams = pGrams * n; gramsKey++ }, label = {
                                    Text("$n × ${pName.ifBlank { "Portion" }}")
                                })
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    // Schluessel: nach einer anderen Zuordnung das Feld mit dem neuen Wert neu aufbauen.
                    androidx.compose.runtime.key(c100Key) {
                        NumberField("KH je 100 g", c100, {
                            c100 = it
                            userEditedCarbs = true
                            if (!isCooked && it != null) rawBaseCarbs = it
                        }, Modifier.fillMaxWidth(), "g")
                    }
                    if (g != null && c != null) {
                        Text("= ${num(g * c / 100.0)} g KH", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    }
                    val blsSibling by produceState<Food?>(null, name, activeFood?.id) {
                        if (activeFood?.hasCookConversion() != true && vm != null && name.trim().length >= 3) {
                            delay(180)
                            value = vm.blsSibling(name)
                        } else {
                            value = null
                        }
                    }
                    val estimate = remember(name, rawBaseCarbs, activeFood?.cookFactor, activeFood?.preparedCarbsPer100g, blsSibling) {
                        val rawRef = activeFood?.carbsPer100g ?: rawBaseCarbs
                        val sib = blsSibling
                        when {
                            activeFood?.hasCookConversion() == true -> null
                            sib != null && FoodMatcher.prepOf(sib.name) == Prep.COOKED ->
                                CookingEstimator.estimateFromSibling(rawRef, sib)
                            else -> CookingEstimator.estimate(name, rawRef)
                        }
                    }
                    val savedCookedCarbs = activeFood?.cookedCarbsPer100g()
                    val estCookedCarbs = if (savedCookedCarbs == null && estimate != null) {
                        val rawRef = activeFood?.carbsPer100g ?: rawBaseCarbs
                        (rawRef / estimate.factor).coerceIn(0.0, 100.0)
                    } else null
                    val canUseRawCookedBar = !potPortion && name.isNotBlank() && ((activeFood?.carbsPer100g ?: rawBaseCarbs) > 0.0 || savedCookedCarbs != null || blsSibling != null)
                    if (potPortion) {
                        Text(
                            "Aus fertigem Topf-Rezept – Menge (g) einfach anpassen (z. B. für Nachschlag).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (canUseRawCookedBar) {
                        val rawRef = activeFood?.carbsPer100g ?: rawBaseCarbs
                        Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            when {
                                savedCookedCarbs != null -> {
                                    FilterChip(
                                        selected = !isCooked,
                                        onClick = {
                                            if (isCooked) {
                                                isCooked = false
                                                c100 = rawRef
                                                userEditedCarbs = true
                                                c100Key++
                                            }
                                        },
                                        label = { Text("Roh · ${num(rawRef)} g") }
                                    )
                                    FilterChip(
                                        selected = isCooked,
                                        onClick = {
                                            if (!isCooked) {
                                                isCooked = true
                                                c100 = savedCookedCarbs
                                                userEditedCarbs = true
                                                c100Key++
                                            }
                                        },
                                        label = { Text("Gekocht · ${num(savedCookedCarbs)} g") }
                                    )
                                    TextButton(onClick = { showWeighDialog = true }) { Text("⚖ Wiegen") }
                                }
                                blsSibling != null && FoodMatcher.prepOf(blsSibling!!.name) == Prep.COOKED && estCookedCarbs != null -> {
                                    FilterChip(
                                        selected = !isCooked,
                                        onClick = {
                                            if (isCooked) {
                                                isCooked = false
                                                c100 = rawRef
                                                userEditedCarbs = true
                                                c100Key++
                                            }
                                        },
                                        label = { Text("Roh · ${num(rawRef)} g") }
                                    )
                                    FilterChip(
                                        selected = isCooked,
                                        onClick = {
                                            if (!isCooked) {
                                                isCooked = true
                                                c100 = blsSibling!!.carbsPer100g
                                                userEditedCarbs = true
                                                c100Key++
                                            }
                                        },
                                        label = { Text("Gekocht · ${num(blsSibling!!.carbsPer100g)} g") }
                                    )
                                    TextButton(onClick = { showWeighDialog = true }) { Text("⚖ Wiegen") }
                                }
                                estCookedCarbs != null && estimate != null -> {
                                    FilterChip(
                                        selected = !isCooked,
                                        onClick = {
                                            if (isCooked) {
                                                isCooked = false
                                                c100 = rawRef
                                                userEditedCarbs = true
                                                c100Key++
                                            }
                                        },
                                        label = { Text("Roh · ${num(rawRef)} g") }
                                    )
                                    FilterChip(
                                        selected = isCooked,
                                        onClick = {
                                            if (!isCooked) {
                                                isCooked = true
                                                c100 = estCookedCarbs
                                                userEditedCarbs = true
                                                c100Key++
                                            }
                                        },
                                        label = { Text("Gekocht ≈ ${num(estCookedCarbs)} g*") }
                                    )
                                    TextButton(onClick = { showWeighDialog = true }) { Text("⚖ Wiegen") }
                                }
                                else -> {
                                    FilterChip(
                                        selected = false,
                                        onClick = { showWeighDialog = true },
                                        label = { Text("⚖ Roh ↔ Gekocht umrechnen") }
                                    )
                                }
                            }
                        }
                        if (savedCookedCarbs == null && estimate != null) {
                            Text(
                                "*Geschätzt (${estimate.category} ≈ ${String.format(java.util.Locale.GERMANY, "%.2f", estimate.factor)}×) – einmalig wiegen für exakten Wert.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (activeFood?.cookFactorSource != null && activeFood.hasCookConversion()) {
                            val refText = if (activeFood.cookRawGrams != null && activeFood.cookPreparedGrams != null) {
                                " (${num(activeFood.cookRawGrams!!)} g → ${num(activeFood.cookPreparedGrams!!)} g)"
                            } else ""
                            Text(
                                "Umrechnung: ${activeFood.cookFactorSource!!.label}$refText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    freshnessStatus?.let { msg ->
                        Spacer(Modifier.height(4.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            freshnessOldCarbs?.let { oldC ->
                                if (kotlin.math.abs((c100 ?: oldC) - oldC) >= 0.05) {
                                    TextButton(onClick = { c100 = oldC; userEditedCarbs = true; c100Key++ }) {
                                        Text("Alten Wert")
                                    }
                                }
                            }
                        }
                    }
                    if (initial.isEstimated && pickedId == null && c == initial.carbsPer100g) {
                        Text(
                            "Geschätzter Wert, nicht aus einer Datenbank – bitte prüfen: Wert ändern, bestätigen oder unten zuordnen.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                        )
                        FilterChip(
                            selected = confirmedEstimate,
                            onClick = { confirmedEstimate = !confirmedEstimate },
                            label = { Text(if (confirmedEstimate) "✓ Schätzwert geprüft" else "Schätzwert bestätigen") }
                        )
                    }
                    if (vm != null && !potPortion) {
                        ItemAssign(vm, name, showRawCooked = activeFood?.hasCookConversion() != true && !canUseRawCookedBar) { food -> applyFood(food) }
                    }
                }
                if (vm != null && !plain && !named && !potPortion) {
                    Spacer(Modifier.height(8.dp))
                    Text("Anders suchen:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FoodLookupBar(vm, name, showScan = true, showBls = false, scanTarget = "item_dialog") { food ->
                        templateScanNotice = null
                        applyFood(food)
                    }
                    templateScanNotice?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (onQuickSave != null && quickSaveLabel != null) {
                    Button(
                        enabled = valid && !committing,
                        onClick = { commitItem { onQuickSave(it) } },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(quickSaveLabel) }
                    Spacer(Modifier.height(4.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onDelete != null) TextButton(onClick = onDelete) { Text("Entfernen", color = MaterialTheme.colorScheme.error) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    if (onQuickSave != null) {
                        TextButton(enabled = valid && !committing, onClick = { commitItem { onSave(it) } }) { Text("+ Weitere Zutat") }
                    } else {
                        Button(enabled = valid && !committing, onClick = { commitItem { onSave(it) } }) { Text("Fertig") }
                    }
                }
            }
        }
    }
    if (showWeighDialog) {
        val rawForWeigh = (if (isCooked) activeFood?.carbsPer100g ?: rawBaseCarbs else c ?: rawBaseCarbs).coerceAtLeast(0.0)
        val foodForWeigh = activeFood ?: Food(id = "", name = name.trim().ifBlank { "Lebensmittel" }, carbsPer100g = rawForWeigh)
        val estForWeigh = remember(name, rawForWeigh) { CookingEstimator.estimate(name, rawForWeigh) }
        CookWeighDialog(
            foodName = foodForWeigh.name,
            rawCarbsPer100g = rawForWeigh,
            currentFactor = foodForWeigh.cookFactor,
            currentRawGrams = foodForWeigh.cookRawGrams,
            currentCookedGrams = foodForWeigh.cookPreparedGrams,
            pendingRawGrams = foodForWeigh.pendingRawGrams,
            estimate = estForWeigh,
            hasSavedConversion = foodForWeigh.hasCookConversion(),
            vm = vm,
            onSaveFactor = { factor, rawGrams, cookedGrams ->
                if (vm != null) {
                    scope.launch {
                        val saved = vm.saveFoodCookFactor(
                            food = foodForWeigh.copy(carbsPer100g = rawForWeigh),
                            factor = factor,
                            rawGrams = rawGrams,
                            cookedGrams = cookedGrams,
                            source = CookFactorSource.USER,
                            setDefaultCooked = true
                        )
                        applyFood(saved)
                        showWeighDialog = false
                    }
                } else {
                    val cooked = (rawForWeigh / factor).coerceIn(0.0, 100.0)
                    rawBaseCarbs = rawForWeigh
                    isCooked = true
                    c100 = cooked
                    userEditedCarbs = true
                    c100Key++
                    showWeighDialog = false
                }
            },
            onSavePendingRaw = if (vm != null) { rawGrams ->
                scope.launch {
                    vm.savePendingRawWeight(foodForWeigh.copy(carbsPer100g = rawForWeigh), rawGrams)
                    showWeighDialog = false
                    onDismiss()
                }
            } else null,
            onDeleteFactor = if (foodForWeigh.hasCookConversion() && vm != null) {
                {
                    scope.launch {
                        val cleared = vm.clearFoodCookFactor(foodForWeigh)
                        applyFood(cleared)
                        showWeighDialog = false
                    }
                }
            } else null,
            onDismiss = { showWeighDialog = false }
        )
    }
    val itemMissedCode = if (vm != null && scanUiState?.target == "item_dialog" && !scanUiState.busy) scanUiState.missedBarcode else null
    if (vm != null && itemMissedCode != null && journalState != null) {
        BarcodeMissSheet(
            vm = vm,
            journal = journalState,
            barcode = itemMissedCode,
            contextIsMeal = true,
            onFoodResolved = { resolved ->
                vm.consumeMissedBarcode()
                templateScanNotice = null
                applyFood(resolved)
            },
            onDismiss = { vm.consumeMissedBarcode() }
        )
    }
}

/**
 * Zuordnung einer Position aendern: roh/gegart umschalten (nur wo der Bundeslebensmittelschluessel beide Eintraege
 * hat) und aus den weiteren Treffern waehlen - eigene Lebensmittel und BLS, ohne neuen Suchlauf.
 */
@Composable
private fun ItemAssign(vm: JournalViewModel, name: String, showRawCooked: Boolean = true, onPick: (Food) -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val match by produceState<FoodMatch?>(null, name) {
        if (name.trim().length >= 3) {
            delay(200)
            value = vm.matchFood(name, null)
        } else {
            value = null
        }
    }
    val other by produceState<Food?>(null, name) {
        if (name.trim().length >= 3) {
            delay(200)
            value = vm.blsSibling(name)
        } else {
            value = null
        }
    }
    other?.takeIf { showRawCooked }?.let { sibling ->
        val cooked = FoodMatcher.prepOf(name) == Prep.COOKED
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !cooked, onClick = { if (cooked) onPick(sibling) }, label = { Text("roh") })
            FilterChip(selected = cooked, onClick = { if (!cooked) onPick(sibling) }, label = { Text("gegart") })
        }
        Text("Das Gewicht gilt für den gewählten Zustand.", style = small, color = muted)
    }
    val choices = match?.all.orEmpty().filter { !it.food.name.equals(name.trim(), ignoreCase = true) }.take(5)
    if (choices.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("Andere Zuordnung – antippen:", style = small, color = muted)
        choices.forEach { c ->
            ListRow(c.food.name, if (c.own) "eigenes Lebensmittel" else "Bundeslebensmittelschlüssel", "${num(c.food.carbsPer100g)} /100 g") { onPick(c.food) }
        }
    }
}

/** Marken waehlen: wozu ein Lebensmittel oder Gericht passt (mehrere moeglich). */
@Composable
internal fun TagChips(selected: Set<MealTag>, onToggle: (MealTag) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MealTag.entries.forEach { tag ->
            FilterChip(selected = tag in selected, onClick = { onToggle(tag) }, label = { Text(tag.label) })
        }
    }
}

internal fun Set<MealTag>.toggled(tag: MealTag): Set<MealTag> = if (tag in this) this - tag else this + tag

internal fun tagText(tags: Set<MealTag>): String = MealTag.entries.filter { it in tags }.joinToString(", ") { it.label }

/** Zeile einer Liste: Titel links, Wert rechts; nur antippbar wenn [onClick] gesetzt ist. */
@Composable
internal fun ListRow(title: String, detail: String, value: String, onClick: (() -> Unit)? = null) {
    val rowMod = Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(vertical = 8.dp)
    Row(rowMod) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
    }
}
