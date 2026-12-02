package de.glucobridge.app.ui.journal

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.glucobridge.domain.Favorites
import de.glucobridge.domain.Journal
import de.glucobridge.domain.MealItem
import de.glucobridge.domain.MealTag
import de.glucobridge.domain.MealTemplate
import de.glucobridge.domain.PotCalculator
import de.glucobridge.domain.PotPortion
import de.glucobridge.domain.PotYieldNutrition
import kotlin.math.roundToInt

/**
 * Topf-Teiler: rechnet einen ganzen Topf / eine Auflaufform auf das fertige Gesamtgewicht (optional abzueglich
 * Topf-Tara) um, entnimmt eine Tellerportion nach Gewicht (g) oder Portionszahl und speichert den Topf optional
 * als wiederverwendbares Rezept.
 */
@Composable
internal fun PotDividerDialog(
    items: List<MealItem>,
    journal: Journal,
    initialName: String,
    initialTemplate: MealTemplate?,
    defaultTag: MealTag,
    onApply: (portionItem: MealItem, yieldNutrition: PotYieldNutrition, saveTemplate: MealTemplate?) -> Unit,
    onDismiss: () -> Unit
) {
    val foodsById = remember(journal.foods) { journal.foods.associateBy { it.id } }
    val templatesById = remember(journal.templates) { journal.templates.associateBy { it.id } }
    val rawTotalGrams = remember(items) { Favorites.totalWeight(items) }
    val totalCarbs = remember(items) { items.sumOf { it.carbs } }

    var yieldGrams by remember {
        mutableStateOf<Double?>(initialTemplate?.yieldGrams ?: rawTotalGrams.takeIf { it > 0.0 })
    }
    var yieldKey by remember { mutableIntStateOf(0) }
    var showTare by remember { mutableStateOf(initialTemplate?.potTareGrams != null) }
    var fullGrams by remember {
        val t = initialTemplate?.potTareGrams
        val y = initialTemplate?.yieldGrams
        mutableStateOf<Double?>(if (t != null && y != null) y + t else null)
    }
    var tareGrams by remember { mutableStateOf<Double?>(initialTemplate?.potTareGrams) }

    var portionMode by remember { mutableIntStateOf(0) }
    var portionGrams by remember {
        mutableStateOf<Double?>(
            initialTemplate?.defaultPortionGrams
                ?: (initialTemplate?.yieldGrams ?: rawTotalGrams.takeIf { it > 0.0 })?.let { (it / 4.0).roundToInt().toDouble() }
        )
    }
    var portionKey by remember { mutableIntStateOf(0) }
    var portionsCount by remember { mutableStateOf<Double?>(4.0) }
    var portionsCountKey by remember { mutableIntStateOf(0) }

    var saveAsRecipe by remember { mutableStateOf(true) }
    var recipeName by remember {
        mutableStateOf(initialName.ifBlank { initialTemplate?.name ?: Favorites.autoName(items) })
    }
    var recipeTags by remember {
        mutableStateOf(initialTemplate?.tags?.takeIf { it.isNotEmpty() } ?: setOf(defaultTag))
    }
    val matchingDish = remember(recipeName, initialTemplate?.id, journal.templates) {
        val n = recipeName.trim()
        initialTemplate?.takeIf { it.id.isNotEmpty() && it.name.equals(n, ignoreCase = true) }
            ?: journal.templates.firstOrNull { n.isNotEmpty() && it.name.equals(n, ignoreCase = true) }
    }
    var updateExisting by remember(matchingDish?.id) { mutableStateOf(matchingDish != null) }

    val yVal = yieldGrams
    val yieldNut = remember(items, yVal, foodsById, templatesById) {
        if (yVal != null && yVal > 0.0) PotCalculator.yieldPer100g(items, yVal, foodsById, templatesById) else null
    }
    val activePortion = resolvePortion(yieldNut, portionMode, portionGrams, portionsCount)

    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val canConfirm = yieldNut != null && activePortion != null && (!saveAsRecipe || recipeName.trim().isNotEmpty())

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp).imePadding()
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text("Topf teilen", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Gesamter Topf: ${items.size} ${if (items.size == 1) "Zutat" else "Zutaten"} · ${num(rawTotalGrams)} g → ${num(totalCarbs)} g KH",
                    style = small, color = muted
                )
                Spacer(Modifier.height(10.dp))

                Text("1. Fertiges Gesamtgewicht", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                key(yieldKey) {
                    NumberField(
                        "Fertiges Gesamtgewicht",
                        yieldGrams,
                        { v ->
                            yieldGrams = v
                            if (showTare && v != null && tareGrams != null) fullGrams = v + tareGrams!!
                        },
                        Modifier.fillMaxWidth(),
                        "g"
                    )
                }
                TextButton(onClick = { showTare = !showTare }) {
                    Text(if (showTare) "Topf-Tara ausblenden" else "Topf-Tara abziehen (voll − leer)")
                }
                if (showTare) {
                    PotTareFields(
                        fullGrams = fullGrams,
                        tareGrams = tareGrams,
                        onFullChange = { full ->
                            fullGrams = full
                            val t = tareGrams
                            if (full != null && t != null) {
                                PotCalculator.netWeightFromTare(full, t)?.let { yieldGrams = it; yieldKey++ }
                            }
                        },
                        onTareChange = { tare ->
                            tareGrams = tare
                            val f = fullGrams
                            if (f != null && tare != null) {
                                PotCalculator.netWeightFromTare(f, tare)?.let { yieldGrams = it; yieldKey++ }
                            }
                        }
                    )
                }

                yieldNut?.let { yn -> PotYieldSummaryCard(yn) }

                Spacer(Modifier.height(12.dp))
                Text("2. Meine Portion abnehmen", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                PotPortionSelector(
                    mode = portionMode,
                    onModeChange = { portionMode = it },
                    portionGrams = portionGrams,
                    portionKey = portionKey,
                    onPortionGramsChange = { portionGrams = it },
                    onPortionChip = { portionGrams = it; portionKey++ },
                    defaultPortionGrams = initialTemplate?.defaultPortionGrams,
                    portionsCount = portionsCount,
                    portionsCountKey = portionsCountKey,
                    onPortionsCountChange = { portionsCount = it },
                    onCountChip = { portionsCount = it; portionsCountKey++ },
                    activePortion = activePortion
                )

                Spacer(Modifier.height(10.dp))
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saveAsRecipe, onCheckedChange = { saveAsRecipe = it })
                    Text("Als Topf-Rezept merken (für Reste & nächstes Mal)", style = MaterialTheme.typography.bodyMedium)
                }
                if (saveAsRecipe) {
                    OutlinedTextField(
                        value = recipeName,
                        onValueChange = { recipeName = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Name des Rezepts") }
                    )
                    Spacer(Modifier.height(6.dp))
                    TagChips(recipeTags) { recipeTags = recipeTags.toggled(it) }
                    if (matchingDish != null) {
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = updateExisting,
                                onClick = { updateExisting = true },
                                label = { Text("„${matchingDish.name}“ aktualisieren") }
                            )
                            FilterChip(
                                selected = !updateExisting,
                                onClick = { updateExisting = false },
                                label = { Text("Als neu") }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        enabled = canConfirm,
                        onClick = {
                            val yn = yieldNut ?: return@Button
                            val p = activePortion ?: return@Button
                            val finalName = if (saveAsRecipe) recipeName.trim() else recipeName.trim().ifBlank { Favorites.autoName(items) }
                            val tplToSave = if (saveAsRecipe) {
                                val target = if (updateExisting) matchingDish else null
                                MealTemplate(
                                    id = target?.id ?: "",
                                    name = finalName,
                                    items = items,
                                    uses = target?.uses ?: 0,
                                    lastUsed = target?.lastUsed ?: 0L,
                                    tags = recipeTags,
                                    favorite = target?.favorite ?: true,
                                    yieldGrams = yn.yieldGrams,
                                    defaultPortionGrams = p.portionGrams,
                                    potTareGrams = tareGrams?.takeIf { it >= 0.0 }
                                )
                            } else null
                            val portionItem = PotCalculator.toPortionItem(finalName, p.portionGrams, yn, tplToSave?.id)
                            onApply(portionItem, yn, tplToSave)
                        }
                    ) { Text("Portion übernehmen") }
                }
            }
        }
    }
}

/**
 * Kompakter Portions-Picker beim Auswaehlen eines gespeicherten Topf-Rezepts (z. B. fuer Reste am naechsten Tag).
 */
@Composable
internal fun PotPortionDialog(
    template: MealTemplate,
    journal: Journal,
    onPickPortion: (item: MealItem, portionGrams: Double) -> Unit,
    onPickRawItems: () -> Unit,
    onDismiss: () -> Unit
) {
    val yieldVal = template.yieldGrams ?: return
    val foodsById = remember(journal.foods) { journal.foods.associateBy { it.id } }
    val yieldNut = remember(template, foodsById) {
        PotCalculator.yieldPer100g(template.items, yieldVal, foodsById)
    } ?: return

    var mode by remember { mutableIntStateOf(0) }
    var portionGrams by remember(template.id) {
        mutableStateOf<Double?>(template.defaultPortionGrams ?: (yieldVal / 4.0).roundToInt().toDouble())
    }
    var portionKey by remember { mutableIntStateOf(0) }
    var count by remember { mutableStateOf<Double?>(4.0) }
    var countKey by remember { mutableIntStateOf(0) }
    val activePortion = resolvePortion(yieldNut, mode, portionGrams, count)

    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp).imePadding()
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(template.name, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Topf ${num(yieldVal)} g · ${num(yieldNut.carbsPer100g)} g KH je 100 g fertig",
                    style = small, color = muted
                )
                Spacer(Modifier.height(10.dp))
                PotPortionSelector(
                    mode = mode,
                    onModeChange = { mode = it },
                    portionGrams = portionGrams,
                    portionKey = portionKey,
                    onPortionGramsChange = { portionGrams = it },
                    onPortionChip = { portionGrams = it; portionKey++ },
                    defaultPortionGrams = template.defaultPortionGrams,
                    portionsCount = count,
                    portionsCountKey = countKey,
                    onPortionsCountChange = { count = it },
                    onCountChip = { count = it; countKey++ },
                    activePortion = activePortion
                )
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = onPickRawItems) { Text("Zutaten einzeln übernehmen") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        enabled = activePortion != null,
                        onClick = {
                            val p = activePortion ?: return@Button
                            val item = PotCalculator.toPortionItem(template.name, p.portionGrams, yieldNut, template.id)
                            onPickPortion(item, p.portionGrams)
                        }
                    ) { Text("Zur Mahlzeit") }
                }
            }
        }
    }
}

private fun resolvePortion(
    yieldNut: PotYieldNutrition?,
    mode: Int,
    portionGrams: Double?,
    portionsCount: Double?
): PotPortion? {
    if (yieldNut == null) return null
    return if (mode == 0) {
        portionGrams?.let { PotCalculator.portionFromYield(yieldNut, it) }
    } else {
        portionsCount?.takeIf { it > 0.0 }?.let { PotCalculator.portionFromYield(yieldNut, yieldNut.yieldGrams / it) }
    }
}

@Composable
internal fun PotTareFields(
    fullGrams: Double?,
    tareGrams: Double?,
    onFullChange: (Double?) -> Unit,
    onTareChange: (Double?) -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Topf voll", fullGrams, onFullChange, Modifier.weight(1f), "g")
        NumberField("Topf leer (Tara)", tareGrams, onTareChange, Modifier.weight(1f), "g")
    }
    if (fullGrams != null && tareGrams != null && PotCalculator.netWeightFromTare(fullGrams, tareGrams) == null) {
        Text(
            "„Topf voll“ muss größer als „Topf leer“ sein.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
internal fun PotYieldSummaryCard(yn: PotYieldNutrition) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Spacer(Modifier.height(6.dp))
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(
                "= ${num(yn.carbsPer100g)} g KH je 100 g fertig",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            val densityExtras = listOfNotNull(
                yn.sugarPer100g?.let { "Zucker ${num(it)} g" },
                yn.fiberPer100g?.let { "Ballastst. ${num(it)} g" },
                yn.fatPer100g?.let { "Fett ${num(it)} g" },
                yn.proteinPer100g?.let { "Eiweiß ${num(it)} g" },
                yn.kcalPer100g?.let { "${num(it)} kcal" }
            )
            if (densityExtras.isNotEmpty()) {
                Text("je 100 g: ${densityExtras.joinToString(" · ")}", style = small, color = muted)
            }
            if (yn.rawTotalGrams > 0.0) {
                val pctChange = (((yn.yieldGrams - yn.rawTotalGrams) / yn.rawTotalGrams) * 100.0).roundToInt()
                val diffTxt = when {
                    pctChange < -1 -> "eingekocht ($pctChange % vs. Rohgewicht)"
                    pctChange > 1 -> "aufgequollen (+$pctChange % vs. Rohgewicht)"
                    else -> "Gewicht nahezu unverändert"
                }
                Text(diffTxt, style = small, color = muted)
            }
        }
    }
}

@Composable
private fun PotPortionSelector(
    mode: Int,
    onModeChange: (Int) -> Unit,
    portionGrams: Double?,
    portionKey: Int,
    onPortionGramsChange: (Double?) -> Unit,
    onPortionChip: (Double) -> Unit,
    defaultPortionGrams: Double?,
    portionsCount: Double?,
    portionsCountKey: Int,
    onPortionsCountChange: (Double?) -> Unit,
    onCountChip: (Double) -> Unit,
    activePortion: PotPortion?
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = mode == 0, onClick = { onModeChange(0) }, label = { Text("Nach Gewicht (g)") })
        FilterChip(selected = mode == 1, onClick = { onModeChange(1) }, label = { Text("Nach Portionen") })
    }
    Spacer(Modifier.height(4.dp))
    if (mode == 0) {
        key(portionKey) {
            NumberField("Meine Portion", portionGrams, onPortionGramsChange, Modifier.fillMaxWidth(), "g")
        }
        val quickGrams = remember(defaultPortionGrams) {
            (listOfNotNull(defaultPortionGrams) + listOf(200.0, 300.0, 400.0, 500.0))
                .filter { it > 0.0 }
                .distinct()
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            quickGrams.forEach { gOpt ->
                FilterChip(
                    selected = portionGrams != null && kotlin.math.abs(portionGrams - gOpt) < 0.5,
                    onClick = { onPortionChip(gOpt) },
                    label = { Text("${num(gOpt)} g") }
                )
            }
        }
    } else {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(2.0 to "½", 3.0 to "⅓", 4.0 to "¼", 5.0 to "⅕", 6.0 to "⅙").forEach { (cnt, lbl) ->
                FilterChip(
                    selected = portionsCount != null && kotlin.math.abs(portionsCount - cnt) < 0.05,
                    onClick = { onCountChip(cnt) },
                    label = { Text("$lbl Topf") }
                )
            }
        }
        key(portionsCountKey) {
            NumberField("Anzahl Portionen im Topf", portionsCount, onPortionsCountChange, Modifier.fillMaxWidth(), "Portionen")
        }
    }
    activePortion?.let { p ->
        val pct = (p.fraction * 100.0).roundToInt().coerceAtLeast(1)
        Spacer(Modifier.height(6.dp))
        Text(
            "${num(p.portionGrams)} g ($pct % des Topfes) = ${num(p.carbs)} g KH",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        val pNut = p.nutrition
        val pExtras = listOfNotNull(
            pNut.sugar?.let { "Zucker ${num(it)} g" },
            pNut.fat?.let { "Fett ${num(it)} g" },
            pNut.protein?.let { "Eiweiß ${num(it)} g" },
            pNut.fpe?.takeIf { it >= 0.1 }?.let { "${num(it)} FPE" }
        )
        if (pExtras.isNotEmpty()) Text(pExtras.joinToString(" · "), style = small, color = muted)
    }
}
