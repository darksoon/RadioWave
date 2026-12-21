// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import de.darksoon.radiowave.core.cast.CastManager
import de.darksoon.radiowave.core.data.policy.BlockedStationPurger
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.data.repository.StationMirrorRepository
import de.darksoon.radiowave.core.data.update.LocalIssueReporter
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.SongHistoryRecorder
import de.darksoon.radiowave.core.ui.logo.HomepageLogos
import de.darksoon.radiowave.core.ui.shortcut.StationShortcuts
import dagger.hilt.android.HiltAndroidApp
import de.darksoon.radiowave.feature.widget.FavoritesWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import okhttp3.OkHttpClient

@HiltAndroidApp
class RadioWaveApp : Application(), SingletonImageLoader.Factory {
    @Inject
    lateinit var castManager: CastManager

    @Inject
    lateinit var appLanguageManager: AppLanguageManager

    @Inject
    lateinit var stationMirrorRepository: StationMirrorRepository

    @Inject
    lateinit var blockedStationPurger: BlockedStationPurger

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var favoritesWidgetUpdater: FavoritesWidgetUpdater

    @Inject
    lateinit var songHistoryRecorder: SongHistoryRecorder

    @Inject
    lateinit var songHistoryRepository: SongHistoryRepository

    @Inject
    lateinit var okHttpClient: OkHttpClient

    @Inject
    lateinit var recentRepository: RecentRepository

    @Inject
    lateinit var radioPlayerManager: RadioPlayerManager

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Read by the homepage-logo fallback on Coil's threads; kept current from the settings flow.
    @Volatile
    private var homepageLogoLookup = true

    @Volatile
    private var allowMobileData = false

    /** App-wide Coil loader: Coil defaults plus the station-homepage logo fallback. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        HomepageLogos.newImageLoader(
            context = context,
            okHttpClient = okHttpClient,
            isEnabled = { homepageLogoLookup },
            isNetworkAllowed = { allowMobileData || !isOnMobileData() },
        )

    /** Same rule as the playback data lock: only Wi-Fi/Ethernet count as "not mobile". */
    private fun isOnMobileData(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return true
        val capabilities = manager.getNetworkCapabilities(network) ?: return true
        return !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }

    override fun onCreate() {
        super.onCreate()
        LocalIssueReporter.install(this)
        appLanguageManager.applyPersistedLanguage()
        AppShortcuts.sync(this)
        castManager.initialize()
        // Start the first DataStore read now, off the main thread, so the first
        // initialSnapshotBlocking() (HomeViewModel, PlayerController) usually hits the
        // cache. Must stay after applyPersistedLanguage(): the first DataStore access
        // runs the SharedPreferences migration, which deletes the legacy file it reads.
        applicationScope.launch { settingsRepository.warmUpInitialSnapshot() }
        applicationScope.launch {
            settingsRepository.data.collect { settings ->
                homepageLogoLookup = settings.homepageLogoLookup
                allowMobileData = settings.allowMobileData
            }
        }
        // Home-screen widget follows favorites and playback (event-driven, no-op without widget).
        favoritesWidgetUpdater.start(applicationScope)
        // Quick-settings tile follows playback (label = station, active while playing).
        applicationScope.launch {
            radioPlayerManager.playerState
                .map { state ->
                    (state.isPlaying || state.isLoading || state.isBuffering) to state.currentStation?.name
                }
                .distinctUntilChanged()
                .collect { PlaybackTileService.requestUpdate(this@RadioWaveApp) }
        }
        // Launcher shortcuts for the last played stations (long-press on the app icon).
        applicationScope.launch {
            recentRepository.getRecentStations(limit = StationShortcuts.MAX_RECENT)
                .distinctUntilChanged { old, new ->
                    old.map { listOf(it.uuid, it.name, it.faviconUrl, it.streamUrl) } ==
                        new.map { listOf(it.uuid, it.name, it.faviconUrl, it.streamUrl) }
                }
                .collect { stations -> StationShortcuts.publishRecent(this@RadioWaveApp, stations) }
        }
        // Local song history ("Zuletzt gespielt"): records stable title changes of the playing
        // station; entries older than 30 days are removed at every start as well.
        songHistoryRecorder.start(applicationScope)
        applicationScope.launch { runCatching { songHistoryRepository.pruneExpired() } }
        // Radio alarm follows its settings (time, days, on/off); also re-registers it on every
        // process start, e.g. when the alarm itself started the process.
        applicationScope.launch {
            settingsRepository.data
                .map { listOf(it.alarmEnabled, it.alarmHour, it.alarmMinute, it.alarmDays) }
                .distinctUntilChanged()
                .collect { AlarmScheduler.update(this@RadioWaveApp, settingsRepository.data.first()) }
        }
        // Refresh the local station-directory mirror when it's enabled and due
        // (interval + Wi-Fi-only constraints checked inside; cheap no-op otherwise).
        applicationScope.launch {
            // Content-policy purge first (removes known blocked stations from cache,
            // favorites, and history on devices that stored them pre-blocklist),
            // then the regular mirror refresh.
            blockedStationPurger.purge()
            stationMirrorRepository.syncIfDue()
        }
    }
}

