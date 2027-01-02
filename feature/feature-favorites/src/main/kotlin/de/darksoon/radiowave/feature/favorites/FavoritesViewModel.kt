// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.favorites

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.data.repository.CustomStationRepository
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.RadioPlayerManager
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class FavoritesUiState(
    val stations: List<Station> = emptyList(),
    val customStations: List<Station> = emptyList(),
    val isLoading: Boolean = false,
    val hasError: Boolean = false,
    /** Favorite folders in chip order. */
    val folders: List<FavoriteFolder> = emptyList(),
    /** Station uuid → folder id for every filed favorite. */
    val folderAssignments: Map<String, Long> = emptyMap(),
    /** Folder filter chosen in the chip row; null = "All". */
    val selectedFolderId: Long? = null,
) {
    /** The selected folder, or null for "All" (also when the selected folder was deleted). */
    val selectedFolder: FavoriteFolder?
        get() = selectedFolderId?.let { id -> folders.firstOrNull { it.id == id } }

    /** Favorites shown in the grid: all of them, or only those of [selectedFolder]. */
    val visibleStations: List<Station>
        get() {
            val folder = selectedFolder ?: return stations
            return stations.filter { folderAssignments[it.uuid] == folder.id }
        }

    fun folderOf(station: Station): FavoriteFolder? =
        folderAssignments[station.uuid]?.let { id -> folders.firstOrNull { it.id == id } }
}

@HiltViewModel
class FavoritesViewModel @Inject constructor(
    private val favoriteRepository: FavoriteRepository,
    private val customStationRepository: CustomStationRepository,
    private val playerManager: RadioPlayerManager,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FavoritesUiState())
    val uiState: StateFlow<FavoritesUiState> = _uiState.asStateFlow()

    val playerState = playerManager.playerState

    /** Live flag for "ask before removing favorite" — drives the confirm dialog. */
    val confirmRemove: StateFlow<Boolean> = settingsRepository.confirmRemoveFavorite
        .stateIn(viewModelScope, SharingStarted.Eagerly, settingsRepository.initialSnapshotBlocking().confirmRemoveFavorite)

    // Tracked so retry() can cancel the in-flight collector before starting a
    // new one — otherwise repeated retries stack live flow collectors and
    // produce duplicate UI updates + redundant DB work.
    private var favoritesJob: Job? = null
    private var customStationsJob: Job? = null
    private var foldersJob: Job? = null

    init {
        observeFavorites()
        observeCustomStations()
        observeFolders()
    }

    /** Re-subscribe to favorites + custom stations. Used as retry callback in the UI. */
    fun retry() {
        _uiState.update { it.copy(hasError = false, isLoading = true) }
        observeFavorites()
        observeCustomStations()
        observeFolders()
    }

    private fun observeFavorites() {
        favoritesJob?.cancel()
        favoritesJob = viewModelScope.launch {
            favoriteRepository.getFavorites()
                .onStart {
                    _uiState.update { it.copy(isLoading = true, hasError = false) }
                }
                .catch { throwable ->
                    Log.w("RadioWave", "Favorites could not be loaded", throwable)
                    _uiState.update { it.copy(isLoading = false, hasError = true) }
                }
                .collect { favorites ->
                    _uiState.update { it.copy(stations = favorites, isLoading = false, hasError = false) }
                }
        }
    }

    private fun observeCustomStations() {
        customStationsJob?.cancel()
        customStationsJob = viewModelScope.launch {
            customStationRepository.getCustomStations()
                .catch { }
                .collect { custom ->
                    _uiState.update { it.copy(customStations = custom) }
                }
        }
    }

    private fun observeFolders() {
        foldersJob?.cancel()
        foldersJob = viewModelScope.launch {
            // Folders are an add-on: if they fail to load, the favorites still show under "All".
            combine(
                favoriteRepository.getFolders(),
                favoriteRepository.getFolderAssignments(),
            ) { folders, assignments -> folders to assignments }
                .catch { }
                .collect { (folders, assignments) ->
                    _uiState.update { state ->
                        state.copy(
                            folders = folders,
                            folderAssignments = assignments,
                            // Drop a filter whose folder was deleted (here or on another screen).
                            selectedFolderId = state.selectedFolderId?.takeIf { id -> folders.any { it.id == id } },
                        )
                    }
                }
        }
    }

    /** Selects the folder filter; null shows all favorites. */
    fun selectFolder(folderId: Long?) {
        _uiState.update { it.copy(selectedFolderId = folderId) }
    }

    /**
     * Creates a folder. With [assignStation] the station is moved into it right away (the
     * "New folder" entry of the assign dialog); otherwise the new folder is selected.
     */
    fun createFolder(name: String, assignStation: Station? = null) {
        viewModelScope.launch {
            val folderId = favoriteRepository.createFolder(name) ?: return@launch
            if (assignStation != null) {
                favoriteRepository.setFavoriteFolder(assignStation.uuid, folderId)
            } else {
                _uiState.update { it.copy(selectedFolderId = folderId) }
            }
        }
    }

    fun renameFolder(folder: FavoriteFolder, name: String) {
        viewModelScope.launch { favoriteRepository.renameFolder(folder.id, name) }
    }

    fun deleteFolder(folder: FavoriteFolder) {
        _uiState.update { state ->
            state.copy(selectedFolderId = state.selectedFolderId?.takeUnless { it == folder.id })
        }
        viewModelScope.launch { favoriteRepository.deleteFolder(folder.id) }
    }

    // One move after the other, each starting from the stored order: a second quick tap comes
    // before the list on screen has followed the first one.
    private val reorderLock = Mutex()

    /** Moves [folder] one position left (`-1`) or right (`+1`) in the chip row. */
    fun moveFolder(folder: FavoriteFolder, offset: Int) {
        viewModelScope.launch {
            reorderLock.withLock {
                val ids = favoriteRepository.getFolders().first().map { it.id }.toMutableList()
                val index = ids.indexOf(folder.id)
                val target = index + offset
                if (index < 0 || target !in ids.indices) return@withLock
                ids.add(target, ids.removeAt(index))
                favoriteRepository.reorderFolders(ids)
            }
        }
    }

    /** Files [station] into [folderId], or takes it out of its folder (null). */
    fun setFavoriteFolder(station: Station, folderId: Long?) {
        viewModelScope.launch { favoriteRepository.setFavoriteFolder(station.uuid, folderId) }
    }

    fun playStation(station: Station) {
        viewModelScope.launch { playerManager.playStation(station) }
    }

    /** The pause symbol on the card of the running station. */
    fun pause() {
        if (playerManager.playerState.value.isPlaying) playerManager.togglePlayPause()
    }

    fun toggleFavorite(station: Station) {
        viewModelScope.launch { favoriteRepository.toggleFavorite(station) }
    }

    private val _removedFavorite = MutableStateFlow<RemovedFavorite?>(null)

    /** The favorite just removed, while "Undo" is offered. */
    val removedFavorite: StateFlow<RemovedFavorite?> = _removedFavorite.asStateFlow()

    /** Removes [station] and offers to bring it back to its place and folder. */
    fun removeFavorite(station: Station) {
        val state = _uiState.value
        val removed = RemovedFavorite(
            station = station,
            order = state.stations.map { it.uuid },
            folderId = state.folderAssignments[station.uuid],
        )
        viewModelScope.launch {
            favoriteRepository.removeFavorite(station.uuid)
            _removedFavorite.value = removed
        }
    }

    fun undoRemove(removed: RemovedFavorite) {
        forgetRemoved(removed)
        viewModelScope.launch { favoriteRepository.restore(removed) }
    }

    fun forgetRemoved(removed: RemovedFavorite) {
        _removedFavorite.update { current -> current.takeUnless { it == removed } }
    }

    /**
     * Moves [station] one place up among the favorites currently shown (all, or the selected
     * folder): it is put right before its visible predecessor in the overall order.
     */
    fun moveFavoriteUp(station: Station) = moveBefore(station) { visible, index -> visible[index - 1] }

    /** Moves [station] to the top of the favorites currently shown (all, or the selected folder). */
    fun moveFavoriteToTop(station: Station) = moveBefore(station) { visible, _ -> visible.first() }

    private fun moveBefore(station: Station, anchorOf: (visible: List<Station>, index: Int) -> Station) {
        val shown = _uiState.value
        viewModelScope.launch {
            reorderLock.withLock {
                val stored = shown.copy(
                    stations = favoriteRepository.getFavorites().first(),
                    folderAssignments = favoriteRepository.getFolderAssignments().first(),
                )
                val visible = stored.visibleStations
                val visibleIndex = visible.indexOfFirst { it.uuid == station.uuid }
                if (visibleIndex <= 0) return@withLock
                val anchor = anchorOf(visible, visibleIndex)
                val order = stored.stations.map { it.uuid }.toMutableList()
                order.remove(station.uuid)
                order.add(order.indexOf(anchor.uuid), station.uuid)
                favoriteRepository.reorderFavorites(order)
            }
        }
    }

    /**
     * Returns true if [streamUrl] is a valid http/https URL with a host — usable for UI
     * validation. Delegates to [StationInputValidator], the gate shared with the
     * playlist and favorites imports.
     */
    fun isValidStreamUrl(streamUrl: String): Boolean = StationInputValidator.isValidStreamUrl(streamUrl)

    fun addCustomStation(name: String, streamUrl: String) {
        if (name.isBlank()) return
        val candidate = Station(
            uuid = "custom-${UUID.randomUUID()}",
            name = name,
            streamUrl = streamUrl,
        )
        // Invalid or content-policy-blocked input is dropped; the dialog already
        // explains both cases before enabling "Add".
        val station = (StationInputValidator.validate(candidate) as? StationInputValidator.Result.Valid)
            ?.station
            ?: return
        viewModelScope.launch {
            customStationRepository.addCustomStation(station)
            favoriteRepository.toggleFavorite(station.copy(isFavorite = false))
        }
    }

    fun deleteCustomStation(station: Station) {
        viewModelScope.launch {
            customStationRepository.deleteCustomStation(station.uuid)
            // Not a toggle: that would add the deleted station again when it was no favorite.
            favoriteRepository.removeFavorite(station.uuid)
        }
    }
}
