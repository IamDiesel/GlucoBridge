package de.glucobridge.app.ui.journal

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.domain.Food
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Lebensmittel von aussen holen, zum Suchtext [query]:
 *  - Bundeslebensmittelschluessel (falls eingelesen): sofort, ohne Internet, ohne Knopf;
 *  - Strichcode scannen oder verpackte Produkte online suchen (Open Food Facts);
 *  - im Browser bei Google nachsehen (der Wert wird dann von Hand eingetragen).
 * Ein gewaehlter Treffer landet in der eigenen Datenbank und wird ueber [onFood] gemeldet. Ein Strichcode,
 * der schon in der eigenen Datenbank steht, wird ohne Abfrage beantwortet.
 */
@Composable
internal fun FoodLookupBar(vm: JournalViewModel, query: String, showScan: Boolean = true, showBls: Boolean = true, onFood: (Food) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<Food>?>(null) }
    val q = query.trim()

    // Bundeslebensmittelschluessel zuerst: Unverpacktes und Gerichte, auch gekocht/gebraten - ohne Internet.
    val blsHits by produceState<List<Food>?>(null, q) { value = if (q.length >= 3) vm.searchBls(q) else emptyList() }
    val blsCount by produceState(-1) { value = vm.blsCount() }
    if (showBls && q.length >= 3) {
        val hits = blsHits
        when {
            blsCount == 0 -> Text(
                "Unverpacktes wie Obst, Brot oder Gerichte steht im Bundeslebensmittelschlüssel – einmal einlesen unter " +
                    "Einstellungen, dann erscheint es hier ohne Internet. Die Online-Suche kennt nur verpackte Produkte.",
                style = small, color = muted
            )
            hits != null && hits.isNotEmpty() -> {
                Text("Bundeslebensmittelschlüssel – Durchschnittswerte, ohne Internet:", style = small, color = muted)
                hits.forEach { food ->
                    ListRow(food.name, "", "${num(food.carbsPer100g)} /100 g") { scope.launch { onFood(vm.adoptFood(food)) } }
                    HorizontalDivider()
                }
            }
            hits != null && blsCount > 0 -> Text("Im Bundeslebensmittelschlüssel steht nichts zu „$q“.", style = small, color = muted)
        }
    }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showScan) {
            OutlinedButton(enabled = !busy, onClick = {
                message = null
                results = null
                scanFood(context, scope, vm, onFood, onMessage = { message = it })
            }) { Text("Strichcode scannen") }
        }
        if (q.length >= 3) {
            OutlinedButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    message = null
                    runCatching { vm.searchOnline(q) }
                        .onSuccess { found ->
                            results = found
                            if (found.isEmpty()) message = "Bei den verpackten Produkten nichts zu „$q“ gefunden."
                        }
                        .onFailure { message = "Suche fehlgeschlagen: ${it.message ?: "keine Verbindung"}" }
                    busy = false
                }
            }) { Text("Verpacktes online suchen") }
            // Oeffnet nur den Browser mit der Suche; uebernommen wird nichts - der Wert wird von Hand eingetragen.
            OutlinedButton(onClick = {
                val url = "https://www.google.com/search?q=" + URLEncoder.encode("$q kohlenhydrate pro 100 g", "UTF-8")
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    .onFailure { message = "Kein Browser gefunden." }
            }) { Text("Bei Google nachsehen") }
        }
    }
    if (busy) Text("Frage Open Food Facts …", style = small, color = muted)
    message?.let { Text(it, style = small, color = MaterialTheme.colorScheme.error) }
    results?.takeIf { it.isNotEmpty() }?.let { found ->
        Text(
            "Verpackte Produkte von Open Food Facts – die Angaben pflegen Freiwillige, bitte mit der Packung vergleichen.",
            style = small, color = muted
        )
        found.forEach { food ->
            ListRow(
                food.name,
                if (food.portionGrams > 0.0) "Portion ${num(food.portionGrams)} g" else "",
                "${num(food.carbsPer100g)} /100 g"
            ) {
                scope.launch {
                    val adopted = vm.adoptFood(food)
                    results = null
                    onFood(adopted)
                }
            }
            HorizontalDivider()
        }
    }
}

/**
 * Strichcode mit der Kamera lesen und das Lebensmittel dazu melden (aus der eigenen Datenbank oder von
 * Open Food Facts); [onMessage] bekommt, was nicht geklappt hat.
 */
internal fun scanFood(context: Context, scope: CoroutineScope, vm: JournalViewModel, onFood: (Food) -> Unit, onMessage: (String) -> Unit) {
    FoodLookup.scan(
        context,
        onCode = { code ->
            scope.launch {
                runCatching { vm.foodByBarcode(code) }
                    .onSuccess { food ->
                        if (food != null) onFood(food)
                        else onMessage("Zum Strichcode $code steht bei Open Food Facts nichts oder die Kohlenhydrate fehlen dort. Bitte von Hand anlegen.")
                    }
                    .onFailure { onMessage("Abfrage fehlgeschlagen: ${it.message ?: "keine Verbindung"}") }
            }
        },
        onError = onMessage
    )
}
