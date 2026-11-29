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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.glucobridge.app.data.FoodLookup
import de.glucobridge.domain.Food
import de.glucobridge.domain.label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Einheitliche Suche ueber alle aktivierten Datenbanken zum Suchtext [query]:
 *  - lokale Referenztabellen (BLS 4.0 + Schweizer DB), sofort ohne Internet;
 *  - Strichcode-Scan (Open Food Facts, eigener Bestand) lifecycle-sicher im ViewModel;
 *  - Smart-Hybrid Online-Suche (Cache sofort; automatisch bei < 3 Offline-Treffern, sonst auf Tippen/Suchen);
 *  - im Browser bei Google nachsehen.
 * Gewaehlte Treffer werden erst beim Speichern uebernommen; die Online-Trefferliste bleibt beim Abbrechen erhalten.
 */
@Composable
internal fun FoodLookupBar(
    vm: JournalViewModel,
    query: String,
    showScan: Boolean = true,
    showBls: Boolean = true,
    autoOnline: Boolean = false,
    ownMatchCount: Int = 0,
    searchTriggerSeq: Int = 0,
    scanTarget: String = "lookup_bar",
    onFood: (Food) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val journal by vm.journal.collectAsStateWithLifecycle()
    val blsUi by vm.blsUi.collectAsStateWithLifecycle()
    val swissUi by vm.swissUi.collectAsStateWithLifecycle()
    val scanUi by vm.scanUi.collectAsStateWithLifecycle()
    val usdaEnabled = journal?.therapy?.usdaEnabled ?: true
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<Food>?>(null) }
    var fromCache by remember { mutableStateOf(false) }
    val q = query.trim()
    val latestQuery by rememberUpdatedState(q)

    fun launchOnlineSearch(forceRefresh: Boolean) {
        val targetQuery = q
        if (targetQuery.length < 3) return
        searchJob?.cancel()
        busy = true
        message = null
        fromCache = false
        searchJob = scope.launch {
            try {
                val wasCached = !forceRefresh && vm.cachedOnlineSearch(targetQuery) != null
                val found = vm.searchOnline(targetQuery, forceRefresh = forceRefresh)
                if (latestQuery == targetQuery) {
                    results = found
                    fromCache = wasCached
                    if (found.isEmpty()) message = "Online nichts zu „$targetQuery“ gefunden."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (latestQuery == targetQuery) {
                    message = "Suche fehlgeschlagen: ${e.message ?: "keine Verbindung"}"
                }
            } finally {
                if (latestQuery == targetQuery) busy = false
            }
        }
    }

    LaunchedEffect(q, usdaEnabled) {
        searchJob?.cancel()
        searchJob = null
        busy = false
        message = null
        if (scanUi.target == scanTarget && !scanUi.busy) vm.clearScanMessage()
        if (q.length >= 3) {
            val cached = vm.cachedOnlineSearch(q)
            if (cached != null) {
                results = cached
                fromCache = true
                if (cached.isEmpty()) message = "Online nichts zu „$q“ gefunden."
            } else {
                results = null
                fromCache = false
            }
        } else {
            results = null
            fromCache = false
        }
    }
    LaunchedEffect(scanUi.seq) {
        val food = scanUi.food
        if (food != null && scanUi.target == scanTarget) {
            vm.consumeScanResult()
            onFood(food)
        }
    }

    // Lokale Referenztabellen (BLS + Schweizer DB): ohne Internet, ohne Knopf.
    val refHits by produceState<List<Food>?>(null, q, blsUi.count, swissUi.count) {
        if (q.length >= 3) {
            value = null
            delay(200)
            value = vm.searchBls(q)
        } else {
            value = emptyList()
        }
    }
    val refCount by produceState(-1, blsUi.count, swissUi.count) { value = vm.blsCount() }
    val offlineTotal = ownMatchCount + (if (showBls) refHits?.size ?: 0 else 0)

    // Smart-Hybrid: bei weniger als 3 Offline-Treffern nach kurzer Tipp-Pause automatisch online suchen.
    LaunchedEffect(q, autoOnline, refHits, ownMatchCount, usdaEnabled) {
        if (!autoOnline || q.length < 3 || results != null || busy || message != null) return@LaunchedEffect
        if (showBls && refHits == null) return@LaunchedEffect
        if (offlineTotal >= 3) return@LaunchedEffect
        delay(450)
        if (q.length >= 3 && results == null && !busy && message == null) {
            launchOnlineSearch(forceRefresh = false)
        }
    }
    LaunchedEffect(searchTriggerSeq) {
        if (searchTriggerSeq > 0 && q.length >= 3) {
            launchOnlineSearch(forceRefresh = false)
        }
    }

    if (showBls && q.length >= 3) {
        val hits = refHits
        when {
            refCount == 0 -> Text(
                "Tipp: Unter Tagebuch → Einstellungen lassen sich BLS 4.0 (DE) und Schweizer Nährwertdatenbank (BLV) offline laden.",
                style = small, color = muted
            )
            hits != null && hits.isNotEmpty() -> {
                Text("Offline-Referenz (BLS / Schweizer DB):", style = small, color = muted)
                hits.forEach { food ->
                    ListRow(food.name, food.source.label(), "${num(food.carbsPer100g)} /100 g") { onFood(food) }
                    HorizontalDivider()
                }
            }
            hits != null && refCount > 0 -> Text("In BLS / Schweizer DB steht nichts zu „$q“.", style = small, color = muted)
        }
    }

    val scanBusy = scanUi.busy
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showScan) {
            OutlinedButton(enabled = !busy && !scanBusy, onClick = {
                message = null
                results = null
                fromCache = false
                scanFood(context, vm, scanTarget)
            }) { Text("Strichcode scannen") }
        }
        if (q.length >= 3) {
            if (results == null) {
                val onlineLabel = when {
                    autoOnline && offlineTotal >= 3 -> "Auch online suchen"
                    usdaEnabled -> "Online suchen (OFF & USDA)"
                    else -> "Verpacktes online suchen"
                }
                OutlinedButton(enabled = !busy && !scanBusy, onClick = { launchOnlineSearch(forceRefresh = false) }) {
                    Text(onlineLabel)
                }
            } else {
                OutlinedButton(enabled = !busy && !scanBusy, onClick = { launchOnlineSearch(forceRefresh = true) }) {
                    Text("Neu laden")
                }
            }
            // Oeffnet nur den Browser mit der Suche; uebernommen wird nichts - der Wert wird von Hand eingetragen.
            OutlinedButton(onClick = {
                val url = "https://www.google.com/search?q=" + URLEncoder.encode("$q kohlenhydrate pro 100 g", "UTF-8")
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    .onFailure { message = "Kein Browser gefunden." }
            }) { Text("Bei Google nachsehen") }
        }
    }
    if (busy) Text("Frage Online-Datenbanken …", style = small, color = muted)
    if (scanUi.busy && scanUi.target == scanTarget) Text("Frage Strichcode ab …", style = small, color = muted)
    val err = message ?: if (scanUi.target == scanTarget && !scanUi.busy) scanUi.message else null
    err?.let { Text(it, style = small, color = MaterialTheme.colorScheme.error) }
    val scanInfo = if (scanUi.target == scanTarget && !scanUi.busy) scanUi.info else null
    scanInfo?.let { Text(it, style = small, color = muted) }
    results?.takeIf { it.isNotEmpty() }?.let { found ->
        val srcNote = if (usdaEnabled) "Online-Treffer (Open Food Facts & USDA) – Angaben bitte prüfen"
        else "Open Food Facts – Angaben pflegen Freiwillige, bitte mit der Packung vergleichen"
        Text(
            srcNote + (if (fromCache) " · aus Cache." else "."),
            style = small, color = muted
        )
        found.forEach { food ->
            val detail = listOfNotNull(
                food.source.label(),
                if (food.portionGrams > 0.0) "Portion ${num(food.portionGrams)} g" else null
            ).joinToString(" · ")
            ListRow(food.name, detail, "${num(food.carbsPer100g)} /100 g") {
                onFood(food)
            }
            HorizontalDivider()
        }
    }
}

/** Startet den Barcode-Scanner; die Abfrage selbst laeuft lifecycle-sicher im ViewModel. */
internal fun scanFood(context: Context, vm: JournalViewModel, target: String) {
    FoodLookup.scan(
        context,
        onCode = { code -> vm.lookupBarcodeAsync(code, target) },
        onError = { msg -> vm.setScanMessage(msg, target) }
    )
}
