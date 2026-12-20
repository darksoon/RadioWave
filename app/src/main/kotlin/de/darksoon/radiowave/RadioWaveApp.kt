// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.app.Application
import de.darksoon.radiowave.core.cast.CastManager
import de.darksoon.radiowave.core.data.policy.BlockedStationPurger
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.data.repository.StationMirrorRepository
import de.darksoon.radiowave.core.data.update.LocalIssueReporter
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.SongHistoryRecorder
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

@HiltAndroidApp
class RadioWaveApp : Application() {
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

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        // Home-screen widget follows favorites and playback (event-driven, no-op without widget).
        favoritesWidgetUpdater.start(applicationScope)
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

