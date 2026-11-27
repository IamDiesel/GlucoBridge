package de.glucobridge.app.data

import android.content.Context
import de.glucobridge.domain.LowDecision
import de.glucobridge.domain.LowDecisionStore
import de.glucobridge.domain.LowVerdict

/**
 * Entscheidungen des Nutzers zu Tief-Ereignissen (Fehlalarm / war echt). Wenige Eintraege -> eine Zeile
 * je Entscheidung in den SharedPreferences: "start,ende,URTEIL".
 */
class SharedPrefsLowDecisionStore(context: Context) : LowDecisionStore {
    private val prefs = context.getSharedPreferences("low_decisions", Context.MODE_PRIVATE)

    override suspend fun load(): List<LowDecision> =
        prefs.getString(KEY, "").orEmpty().split(';').mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size != 3) return@mapNotNull null
            val start = parts[0].toLongOrNull() ?: return@mapNotNull null
            val end = parts[1].toLongOrNull() ?: return@mapNotNull null
            val verdict = runCatching { LowVerdict.valueOf(parts[2]) }.getOrNull() ?: return@mapNotNull null
            LowDecision(start, end, verdict)
        }

    override suspend fun save(decisions: List<LowDecision>) {
        prefs.edit()
            .putString(KEY, decisions.joinToString(";") { "${it.startTs},${it.endTs},${it.verdict.name}" })
            .apply()
    }

    private companion object { const val KEY = "list" }
}
