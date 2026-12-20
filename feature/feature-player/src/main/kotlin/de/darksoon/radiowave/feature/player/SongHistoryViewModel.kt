// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.model.SongHistoryEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Backs the "Recently played" sheet in the player: the song history of one station. */
@HiltViewModel
class SongHistoryViewModel @Inject constructor(
    repository: SongHistoryRepository,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    private val stationUuid = MutableStateFlow<String?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val entries: StateFlow<List<SongHistoryEntry>> = stationUuid
        .flatMapLatest { uuid ->
            if (uuid == null) flowOf(emptyList()) else repository.observeStation(uuid)
        }
        // A database error leaves the sheet empty instead of crashing the player.
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val historyEnabled: StateFlow<Boolean> = settingsRepository.data
        .map { it.songHistoryEnabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun showStation(uuid: String) {
        stationUuid.value = uuid
    }
}
