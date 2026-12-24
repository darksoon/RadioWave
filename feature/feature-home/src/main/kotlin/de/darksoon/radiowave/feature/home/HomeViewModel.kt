// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.HomeLayout
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.StationMirrorRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import java.util.Locale
import android.os.SystemClock

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val stationRepository: StationRepository,
    private val favoriteRepository: FavoriteRepository,
    private val recentRepository: RecentRepository,
    private val playerManager: RadioPlayerManager,
    private val settingsRepository: SettingsRepository,
    private val stationMirrorRepository: StationMirrorRepository,
) : ViewModel() {
    private val playbackHistory = ArrayDeque<Station>()
    private val maxPlaybackHistorySize = 40
    private var topLoadJob: Job? = null
    private var lastRefreshAtElapsedMs = 0L
    private val minRefreshIntervalMs = 5_000L
    private val isDebuggable: Boolean by lazy {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /**
     * Genre strip on Home. Starts with the remembered "home_start_genre" so a cold start shows
     * the last chosen genre without a visible switch.
     */
    private val genreController = HomeGenreController(
        stationRepository = stationRepository,
        scope = viewModelScope,
        initialGenre = settingsRepository.initialSnapshotBlocking().homeStartGenre,
    )
    val genreState: StateFlow<HomeGenreState> = genreController.state

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    val playerState: StateFlow<de.darksoon.radiowave.core.model.PlayerState> = playerManager.playerState

    val sleepTimerEndsAtElapsedMs: StateFlow<Long?> = playerManager.sleepTimerEndsAtElapsedMs

    val sleepTimerMode: StateFlow<de.darksoon.radiowave.core.player.SleepTimerMode?> = playerManager.sleepTimerMode

    /** Pass `null` to cancel an active timer. */
    fun setSleepTimer(minutes: Int?) {
        playerManager.setSleepTimer(minutes)
    }

    fun extendSleepTimer(minutes: Int) {
        playerManager.extendSleepTimer(minutes)
    }

    /**
     * Stop at the next title change of the station (see RadioPlayerManager). False when the
     * station sends no title (any more), so the UI can say why nothing happened.
     */
    fun setSleepTimerUntilTrackEnd(): Boolean = playerManager.setSleepTimerUntilTrackEnd()

    // Derive favorite IDs directly from the favorites repository.
    val favoriteStationIds: StateFlow<Set<String>> = favoriteRepository.getFavorites()
        .map { favs -> favs.mapTo(HashSet<String>(favs.size)) { it.uuid } as Set<String> }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val similarController = HomeSimilarController(stationRepository, viewModelScope)
    val similarStations: StateFlow<HomeSimilar> = similarController.state

    /**
     * Live snapshot of all app settings. Consumed by the shell composable in MainActivity
     * for theme/dynamicColors/miniplayer/keep-screen-on/onboarding decisions, replacing
     * the previous raw-SharedPreferences listeners.
     */
    val appSettings: StateFlow<AppSettingsState> = settingsRepository.data
        .stateIn(viewModelScope, SharingStarted.Eagerly, settingsRepository.initialSnapshotBlocking())

    /**
     * Persist the onboarding-completion flag — `true` from Skip/Finish, `false`
     * from "Restart Onboarding" in Settings so the dialog comes back even if the
     * user kills the app mid-restart before reaching the finish handler.
     */
    fun setFirstRunOnboardingDone(done: Boolean = true) {
        viewModelScope.launch { settingsRepository.setFirstRunOnboardingDone(done) }
    }

    /** Onboarding opt-in: enable the local directory mirror and start its first download. */
    fun enableStationMirror() {
        viewModelScope.launch {
            settingsRepository.setStationMirrorEnabled(true)
            stationMirrorRepository.syncNow()
        }
    }

    init {
        if (isDebuggable) Log.d("RadioWave", "HomeViewModel initialized - starting to load stations...")
        loadLocal()
        loadTopStations()
    }

    /** History and favorites: on the device, so they show at once, also offline. */
    private fun loadLocal() {
        combine(
            recentRepository.getRecentStations(limit = 10),
            favoriteRepository.getFavorites(),
        ) { recent, favorites -> recent to favorites.take(MAX_FAVORITES) }
            .onEach { (recent, favorites) ->
                _uiState.update {
                    it.copy(recentStations = recent, favoriteStations = favorites, isLocalReady = true)
                }
            }
            .catch { error ->
                Log.w("RadioWave", "Home could not read history and favorites", error)
                _uiState.update { it.copy(isLocalReady = true, hasError = true) }
            }
            .launchIn(viewModelScope)
    }

    /** [forceRefresh]: explicit user refresh — bypass the repository's TTL cache once. */
    private fun loadTopStations(forceRefresh: Boolean = false) {
        topLoadJob?.cancel()
        topLoadJob = stationRepository.getTopStations(forceRefresh = forceRefresh)
            .onStart { _uiState.update { it.copy(isLoading = true, isRefreshing = forceRefresh) } }
            .onEach { top ->
                _uiState.update {
                    it.copy(topStations = top.take(30), isLoading = false, isRefreshing = false, hasError = false)
                }
            }
            .catch { error ->
                Log.w("RadioWave", "Home could not load its stations", error)
                _uiState.update { it.copy(isLoading = false, isRefreshing = false, hasError = true) }
            }
            .launchIn(viewModelScope)
    }

    fun refresh() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRefreshAtElapsedMs < minRefreshIntervalMs) return
        lastRefreshAtElapsedMs = now
        loadTopStations(forceRefresh = true)
        // pull-to-refresh also reloads the genre strip.
        genreController.select(genreState.value.selectedGenre, forceRefresh = true)
    }

    /**
     * Genre tile tapped. Only genres the user enabled for Home are accepted; the choice is
     * remembered as the start genre for the next launch.
     */
    fun selectGenre(genre: String) {
        if (genre !in appSettings.value.homeGenres) return
        genreController.select(genre, forceRefresh = false)
        viewModelScope.launch { settingsRepository.setHomeStartGenre(genre) }
    }

    /** "Try again" under a failed/empty genre. */
    fun retryGenre() {
        genreController.select(genreState.value.selectedGenre, forceRefresh = true)
    }

    /**
     * Saves the "Customize Home" dialog. Removing the selected genre makes the repository fall
     * back to the first remaining one, which is then loaded.
     */
    fun updateHome(layout: HomeLayout) {
        viewModelScope.launch {
            settingsRepository.setHomeLayout(layout)
            val startGenre = settingsRepository.data.first().homeStartGenre
            genreController.select(startGenre, forceRefresh = false)
        }
    }

    fun playStation(station: Station) {
        playStationInternal(station, addCurrentToHistory = true)
    }

    /** Last tab/player state to reopen on a cold start, or null when the option is off. */
    suspend fun lastViewToRestore(): LastView? {
        val settings = settingsRepository.data.first()
        if (!settings.restoreLastView) return null
        val route = settings.lastViewRoute?.takeIf { it.isNotBlank() } ?: return null
        return LastView(route = route, playerOpen = settings.lastViewPlayerOpen)
    }

    fun rememberLastView(route: String, playerOpen: Boolean) {
        viewModelScope.launch {
            val settings = settingsRepository.data.first()
            if (settings.lastViewRoute == route && settings.lastViewPlayerOpen == playerOpen) return@launch
            settingsRepository.setLastView(route, playerOpen)
        }
    }

    /** Called once per cold app start; plays the last station if the user opted in. */
    fun autoPlayOnAppStart() {
        viewModelScope.launch {
            val station = stationForAppStartAutoPlay(
                settings = settingsRepository.data.first(),
                playerState = playerState.value,
                recentStations = recentRepository.getRecentStations(limit = 10).first(),
            ) ?: return@launch
            playStationInternal(station, addCurrentToHistory = false)
        }
    }

    /** Player skip buttons: step through the favorites list (see [adjacentFavorite]). */
    fun playAdjacentFavorite(step: Int) {
        viewModelScope.launch {
            // The full list — uiState.favoriteStations only holds the first ones.
            val station = adjacentFavorite(
                favorites = favoriteRepository.getFavorites().first(),
                currentUuid = playerState.value.currentStation?.uuid,
                step = step,
            ) ?: return@launch
            playStationInternal(station, addCurrentToHistory = true)
        }
    }

    fun playPreviousStation() {
        val previousStation = playbackHistory.removeLastOrNull() ?: return
        playStationInternal(previousStation, addCurrentToHistory = false)
    }

    fun playRandomStation() {
        val state = _uiState.value
        val currentUuid = playerState.value.currentStation?.uuid
        val pool = (state.favoriteStations + state.recentStations + state.topStations)
            .distinctBy { it.uuid }
            .filter { it.streamUrl.isNotBlank() }
        if (pool.isEmpty()) return

        val candidates = pool.filterNot { it.uuid == currentUuid }
        val station = if (candidates.isNotEmpty()) {
            candidates.random()
        } else {
            pool.random()
        }
        playStationInternal(station, addCurrentToHistory = true)
    }

    private fun playStationInternal(
        station: Station,
        addCurrentToHistory: Boolean,
    ) {
        viewModelScope.launch {
            if (addCurrentToHistory) {
                rememberCurrentStationForBackNavigation(nextStation = station)
            }
            recentRepository.addRecentStation(station)
            playerManager.playStation(station)
        }
    }

    private fun rememberCurrentStationForBackNavigation(nextStation: Station) {
        val currentStation = playerState.value.currentStation ?: return
        if (currentStation.uuid == nextStation.uuid) return
        if (playbackHistory.lastOrNull()?.uuid == currentStation.uuid) return

        playbackHistory.addLast(currentStation)
        while (playbackHistory.size > maxPlaybackHistorySize) {
            playbackHistory.removeFirst()
        }
    }

    fun toggleFavorite(station: Station) {
        viewModelScope.launch {
            favoriteRepository.toggleFavorite(station)
        }
    }

    fun togglePlayPause() {
        playerManager.togglePlayPause()
    }

    fun toggleMute() {
        playerManager.toggleMute()
    }

    fun stopPlayback() {
        // Dismissing the radio mini player stops only the radio, not a podcast.
        playerManager.stop(pauseOtherPlayers = false)
    }

    fun loadSimilarStationsFor(station: Station) = similarController.onStation(station)

    private companion object {
        /** Home's favorites row; car mode shows the first six of them. */
        const val MAX_FAVORITES = 12
    }
}

data class LastView(val route: String, val playerOpen: Boolean)
