// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import de.darksoon.radiowave.core.backup.BackupManager
import de.darksoon.radiowave.core.backup.BackupModule
import de.darksoon.radiowave.core.backup.sync.SyncScheduler
import de.darksoon.radiowave.core.cast.CastManager
import de.darksoon.radiowave.core.data.bluetooth.BluetoothAutoplayStore
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashReports
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.policy.BlockedStationPurger
import de.darksoon.radiowave.core.data.repository.ListeningStatsRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.data.repository.StationMirrorRepository
import de.darksoon.radiowave.core.data.update.InstalledApp
import de.darksoon.radiowave.core.data.update.WhatsNew
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.AlarmVolumeStore
import de.darksoon.radiowave.core.player.ListeningStatsRecorder
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.SongHistoryRecorder
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import de.darksoon.radiowave.core.podcast.download.DownloadCleaner
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import de.darksoon.radiowave.core.ui.logo.HomepageLogoLoader
import de.darksoon.radiowave.core.ui.logo.HomepageLogos
import de.darksoon.radiowave.core.ui.shortcut.StationShortcuts
import dagger.hilt.android.HiltAndroidApp
import de.darksoon.radiowave.feature.widget.FavoritesWidgetUpdater
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Long enough for the player to save the position, short enough to still be running. */
private const val SYNC_AFTER_LISTENING_MS = 5_000L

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
    lateinit var listeningStatsRecorder: ListeningStatsRecorder

    @Inject
    lateinit var listeningStatsRepository: ListeningStatsRepository

    @Inject
    lateinit var okHttpClient: OkHttpClient

    @Inject
    lateinit var recentRepository: RecentRepository

    @Inject
    lateinit var radioPlayerManager: RadioPlayerManager

    @Inject
    lateinit var programReminders: ProgramReminders

    @Inject
    lateinit var downloadCleaner: DownloadCleaner

    @Inject
    lateinit var podcastPlayer: dagger.Lazy<PodcastPlayer>

    /** Lazy: creating it reads the settings, which must not happen before applyPersistedLanguage(). */
    @Inject
    lateinit var backupManager: dagger.Lazy<BackupManager>

    @Inject
    lateinit var crashReports: CrashReports

    @Inject
    lateinit var whatsNew: WhatsNew

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Inject
    lateinit var bluetoothAutoplayStore: BluetoothAutoplayStore

    /**
     * Homepage-logo fallback. Reads the settings store on every decision (DataStore caches
     * after the first read), so a cold start never contacts a homepage before the privacy
     * switch is known.
     */
    private val homepageLogoLoader: HomepageLogoLoader by lazy {
        HomepageLogos.createLoader(
            context = this,
            okHttpClient = okHttpClient,
            isEnabled = { settingsRepository.data.first().homepageLogoLookup },
            isNetworkAllowed = { isHomepageNetworkAllowed(settingsRepository.data.first().allowMobileData) },
        )
    }

    /** App-wide Coil loader: Coil defaults plus the station-homepage logo fallback. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        HomepageLogos.newImageLoader(context, homepageLogoLoader)

    /**
     * Validated internet only (no captive portal, no offline network); with "Wi-Fi only"
     * only Wi-Fi/Ethernet — same rule as the playback data lock.
     */
    private fun isHomepageNetworkAllowed(allowMobileData: Boolean): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        ) {
            return false
        }
        return allowMobileData ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** Tells the player that the app is open; the alarm screen appears without the user. */
    private val appVisibleCallback = object : ActivityLifecycleCallbacks {
        private var startedActivities = 0

        override fun onActivityResumed(activity: Activity) {
            if (activity !is AlarmRingingActivity) radioPlayerManager.onAppVisible()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) {
            if (activity is AlarmRingingActivity) CrashRecorder.step(CrashStep.SCREEN_ALARM)
            if (startedActivities == 0 && activity is MainActivity) applicationScope.launch { SyncScheduler.onAppOpened(this@RadioWaveApp) }
            startedActivities++
            CrashRecorder.setForeground(true)
        }

        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) {
            startedActivities--
            // Rotation: the next instance starts right away.
            if (startedActivities == 0 && !activity.isChangingConfigurations) {
                CrashRecorder.setForeground(false)
                if (activity is MainActivity) applicationScope.launch { SyncScheduler.onAppLeft(this@RadioWaveApp) }
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /**
     * Before the content providers and before Hilt: whatever starts this process (app, widget,
     * alarm, media key, Android Auto), a crash on the way is already written down.
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CrashRecorder.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        // Read before anything below leaves its own traces on the device; used further down.
        val installedApp = InstalledApp.read(this)
        // Here and not later in the background: must be done before an alarm that started
        // this process sets its own volume.
        AlarmVolumeStore.restoreLeftover(this)
        registerActivityLifecycleCallbacks(appVisibleCallback)
        appLanguageManager.applyPersistedLanguage()
        castManager.initialize()
        // Normally a no-op: the injected player controller has read the snapshot already.
        // Fills the cache for the next initialSnapshotBlocking() if that ever changes.
        applicationScope.launch { settingsRepository.warmUpInitialSnapshot() }
        installedApp?.let { app -> applicationScope.launch { whatsNew.onAppStart(app) } }
        // What an earlier process left behind after a crash; the app asks before sending it.
        crashReports.start(applicationScope, edition = getString(R.string.edition))
        // Homepage logos switched off: forget the results and drop the cached logos.
        applicationScope.launch {
            settingsRepository.data.map { it.homepageLogoLookup }.distinctUntilChanged().collect { enabled ->
                if (!enabled) {
                    val imageLoader = SingletonImageLoader.get(this@RadioWaveApp)
                    homepageLogoLoader.clearAll(imageLoader.diskCache, imageLoader.memoryCache)
                }
            }
        }
        // Component state of the Bluetooth-autoplay receiver is not part of backups or
        // device transfer; re-apply it from the stored setting.
        applicationScope.launch { bluetoothAutoplayStore.syncReceiver() }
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
        // Launcher shortcuts (long-press on the app icon): last played stations, then
        // favourites/player/settings — published as one set whenever the recents change.
        applicationScope.launch {
            recentRepository.getRecentStations(limit = StationShortcuts.MAX_RECENT)
                .distinctUntilChanged { old, new ->
                    old.map { listOf(it.uuid, it.name, it.faviconUrl, it.streamUrl) } ==
                        new.map { listOf(it.uuid, it.name, it.faviconUrl, it.streamUrl) }
                }
                .catch { error -> Log.w("RadioWaveApp", "Recent stations unavailable for shortcuts", error); emit(emptyList()) }
                .collect { stations ->
                    val stationShortcuts = try {
                        StationShortcuts.recentShortcuts(this@RadioWaveApp, stations)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w("RadioWaveApp", "Building station shortcuts failed", error)
                        emptyList()
                    }
                    AppShortcuts.sync(this@RadioWaveApp, stationShortcuts)
                }
        }
        // Local song history ("Zuletzt gespielt"): records stable title changes of the playing
        // station; entries older than 30 days are removed at every start as well.
        songHistoryRecorder.start(applicationScope)
        applicationScope.launch { runCatching { songHistoryRepository.pruneExpired() } }
        // Listening statistics: counts only while the user has turned them on; old days are
        // merged or deleted at every start, also when they are off.
        listeningStatsRecorder.start(applicationScope)
        applicationScope.launch { runCatching { listeningStatsRepository.compactOld() } }
        // Radio alarm follows its settings (time, days, on/off); also re-registers it on every
        // process start, e.g. when the alarm itself started the process.
        applicationScope.launch {
            settingsRepository.data
                .map { listOf(it.alarmEnabled, it.alarmHour, it.alarmMinute, it.alarmDays) }
                .distinctUntilChanged()
                .collect { AlarmScheduler.update(this@RadioWaveApp, settingsRepository.data.first()) }
        }
        // Programme reminders: Android forgets alarms when an app is force-stopped.
        applicationScope.launch {
            runCatching { programReminders.sync() }
                .onFailure { error -> Log.w("RadioWaveApp", "Could not plan the programme reminders", error) }
        }
        // A restore the app did not survive is completed first thing at the next start.
        applicationScope.launch {
            if (BackupModule.hasInterruptedRestore(this@RadioWaveApp)) {
                withContext(Dispatchers.Main) { backupManager.get() }.finishInterrupted()
            }
        }
        // Sync between devices: plans nothing while it is off.
        applicationScope.launch {
            SyncScheduler.update(this@RadioWaveApp)
            // After listening, so another device continues at the right place. Not for a short
            // interruption: collectLatest drops the wait when playback goes on.
            withContext(Dispatchers.Main) { podcastPlayer.get() }.state.map { it.isPlaying }.distinctUntilChanged().drop(1).collectLatest { isPlaying ->
                if (!isPlaying) {
                    delay(SYNC_AFTER_LISTENING_MS)
                    SyncScheduler.onListened(this@RadioWaveApp)
                }
            }
        }
        // Podcast downloads the user wants to have tidied up; idle while those settings are off.
        downloadCleaner.start(applicationScope)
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

