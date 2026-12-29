// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.data.repository.ListeningStatsRepository
import de.darksoon.radiowave.core.model.ListeningPeriod
import de.darksoon.radiowave.core.model.ListeningStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class ListeningStatsUiState(
    val enabled: Boolean,
    /** Something is stored, in whatever period. */
    val hasData: Boolean,
    val period: ListeningPeriod,
    val stats: ListeningStats,
)

@HiltViewModel
class ListeningStatsViewModel @Inject constructor(
    private val repository: ListeningStatsRepository,
) : ViewModel() {

    private val period = MutableStateFlow(ListeningPeriod.WEEK)

    /** Null until the first read is done. */
    internal val uiState: StateFlow<ListeningStatsUiState?> = combine(
        repository.enabled,
        repository.hasData,
        period.flatMapLatest { period -> repository.observe(period).map { period to it } },
    ) { enabled, hasData, (period, stats) -> ListeningStatsUiState(enabled, hasData, period, stats) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectPeriod(value: ListeningPeriod) {
        period.value = value
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setEnabled(enabled) }
    }

    fun clear() {
        viewModelScope.launch { repository.clear() }
    }
}
