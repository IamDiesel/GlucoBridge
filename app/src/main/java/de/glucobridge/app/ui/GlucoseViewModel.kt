package de.glucobridge.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.glucobridge.domain.GlucoseRepository
import de.glucobridge.domain.LowEvent
import de.glucobridge.domain.LowVerdict
import de.glucobridge.domain.Settings
import de.glucobridge.domain.TrendThresholds
import kotlinx.coroutines.launch

class GlucoseViewModel(private val repo: GlucoseRepository) : ViewModel() {
    val state = repo.state
    val settings = repo.settings
    val aleAvailable: Boolean get() = repo.aleAvailable

    fun login(email: String, password: String) = viewModelScope.launch {
        repo.login(email.trim(), password)
    }
    fun refresh() = viewModelScope.launch { repo.refreshNow() }
    fun updateSettings(transform: (Settings) -> Settings) = repo.updateSettings(transform)
    fun logout() = viewModelScope.launch { repo.logout() }
    fun clearHistory() = viewModelScope.launch { repo.clearHistory() }
    suspend fun historySince(sinceEpochMillis: Long) = repo.historySince(sinceEpochMillis)
    suspend fun trendPreview(thresholds: TrendThresholds) = repo.trendPreview(thresholds)
    suspend fun trendModelStatus() = repo.trendModelStatus()
    suspend fun lowEvents(days: Int = 14) = repo.lowEvents(days)
    /** Entscheidung zu einem Tief speichern; der Zustand wird sofort neu berechnet. */
    fun setLowVerdict(event: LowEvent, verdict: LowVerdict) = viewModelScope.launch {
        repo.setLowVerdict(event.startTs, event.endTs, verdict)
    }
}
