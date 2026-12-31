// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.reminder.ReminderNotices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handles the playback start intents of the home-screen widget ([PlaybackServiceIntents]).
 *
 * The widget starts the service through a foreground-service PendingIntent, i.e. as a
 * direct result of the user's tap. That gives the `mediaPlayback` service while-in-use
 * capabilities, which Android 17 requires for audio focus and playback from the
 * background. Two rules follow from it:
 *
 *  1. `startForegroundService()` obliges the service to call `startForeground()` within a
 *     few seconds, and audio focus is only granted once it runs in the foreground — so it
 *     goes foreground FIRST (reusing the Media3 notification when one is showing, otherwise
 *     a short "starting" notification under the same id that Media3 replaces).
 *  2. Playback goes through [RadioPlayerManager.playStation] exactly like a start inside the
 *     app, so the mobile-data lock and stream quality rules apply unchanged. If nothing ends
 *     up playing (e.g. the lock blocked it), the foreground state is dropped again.
 */
internal class WidgetPlaybackRequests(
    private val service: Service,
    private val scope: CoroutineScope,
    private val radioPlayerManager: RadioPlayerManager,
    private val playerController: PlayerController,
    private val favoriteRepository: FavoriteRepository,
    private val settingsRepository: SettingsRepository,
    private val lastStation: () -> Station?,
    private val isAutomotiveSession: () -> Boolean,
    private val notificationChannelId: String,
    private val notificationId: Int,
    /** This service has just entered the foreground for a start (see [ForegroundStartGuard]). */
    private val onForegroundEntered: (leaveIfUnused: Boolean) -> Unit,
) {
    private var activeRequest: Job? = null

    /** A request is being handled; it still decides about the foreground state. */
    val isActive: Boolean get() = activeRequest?.isActive == true

    fun isWidgetRequest(intent: Intent?): Boolean =
        intent?.action == PlaybackServiceIntents.ACTION_PLAY_FAVORITE ||
            intent?.action == PlaybackServiceIntents.ACTION_PLAY_STATION ||
            intent?.action == PlaybackServiceIntents.ACTION_RESUME

    fun handle(intent: Intent, startId: Int) {
        // "Listen now" of a programme reminder: a button does not remove its notification.
        intent.getStringExtra(PlaybackServiceIntents.EXTRA_REMINDER_ID)?.let { ReminderNotices.dismiss(service, it) }
        val fromBluetooth = intent.getStringExtra(PlaybackServiceIntents.EXTRA_ORIGIN) ==
            PlaybackServiceIntents.ORIGIN_BLUETOOTH
        if (!enterForeground()) {
            // Without the foreground state playback can't start (and the system would kill
            // the service for not calling startForeground in time) — drop the request.
            if (fromBluetooth) BluetoothAutoplayNotice.show(service, intent)
            service.stopSelf(startId)
            return
        }
        activeRequest?.cancel()
        activeRequest = scope.launch {
            val outcome = try {
                when (intent.action) {
                    PlaybackServiceIntents.ACTION_PLAY_FAVORITE -> playFavorite(
                        intent.getStringExtra(PlaybackServiceIntents.EXTRA_STATION_UUID),
                        fromBluetooth,
                    )
                    PlaybackServiceIntents.ACTION_PLAY_STATION -> playStation(intent, fromBluetooth)
                    else -> resume(fromBluetooth)
                }
            } catch (cancelled: CancellationException) {
                // A newer widget tap took over; it owns the foreground state now.
                throw cancelled
            } catch (error: Exception) {
                Log.w(LOG_TAG, "Widget playback request failed", error)
                Outcome.FAILED
            }
            finish(outcome, startId, intent.takeIf { fromBluetooth })
        }
    }

    /**
     * Audit 1.0.21: a start through startForegroundService() must reach startForeground()
     * even when the request is refused (stale token after clearing the app data, or a
     * foreign app calling the exported service) — otherwise Android kills the app after
     * a few seconds. Enter the foreground briefly and leave it again unless something plays.
     */
    fun reject(startId: Int) {
        if (!enterForeground()) {
            service.stopSelf(startId)
            return
        }
        val state = playerController.playerState.value
        if (state.isActive() || playerController.sessionPlayer()?.playWhenReady == true) return
        val stopMode = if (state.currentStation != null && state.error == null) {
            ServiceCompat.STOP_FOREGROUND_DETACH
        } else {
            ServiceCompat.STOP_FOREGROUND_REMOVE
        }
        ServiceCompat.stopForeground(service, stopMode)
        service.stopSelf(startId)
    }

    /** Connected headphones or speakers want the sound here, not on a television. */
    private suspend fun start(station: Station, fromBluetooth: Boolean) = radioPlayerManager.playStation(
        station,
        automotiveMode = isAutomotiveSession(),
        onPhoneOnly = fromBluetooth,
    )

    private suspend fun playFavorite(uuid: String?, fromBluetooth: Boolean): Outcome {
        if (uuid.isNullOrBlank()) return Outcome.NO_STATION
        val station = favoriteRepository.getFavorites().first().firstOrNull { it.uuid == uuid }
            // Bluetooth autoplay: the chosen favourite was deleted since; the last station then.
            ?: return if (fromBluetooth) resume(fromBluetooth = true) else Outcome.NO_STATION
        start(station, fromBluetooth)
        return Outcome.ATTEMPTED
    }

    /**
     * Home-screen shortcut: the favourite with that id (it may have a newer stream URL),
     * otherwise the station the shortcut was made for. Already playing → leave it running.
     */
    private suspend fun playStation(intent: Intent, fromBluetooth: Boolean): Outcome {
        val uuid = intent.getStringExtra(PlaybackServiceIntents.EXTRA_STATION_UUID)
        if (uuid.isNullOrBlank()) return Outcome.NO_STATION
        val state = playerController.playerState.value
        if (state.currentStation?.uuid == uuid && state.isActive()) return Outcome.ATTEMPTED
        val station = ShortcutStations.pick(
            uuid = uuid,
            favorites = favoriteRepository.getFavorites().first(),
            fromShortcut = ShortcutStations.fromIntent(intent, uuid),
        ) ?: return Outcome.NO_STATION
        start(station, fromBluetooth)
        return Outcome.ATTEMPTED
    }

    private suspend fun resume(fromBluetooth: Boolean): Outcome {
        val station = when (val target = ResumeTarget.of(playerController.playerState.value, lastStation)) {
            ResumeTarget.AlreadyActive -> return Outcome.ATTEMPTED
            ResumeTarget.Nothing -> return Outcome.NO_STATION
            is ResumeTarget.Start -> target.station
        }
        start(station, fromBluetooth)
        return Outcome.ATTEMPTED
    }

    /** [bluetoothIntent]: set for Bluetooth autoplay — no toasts, a "tap to play" notice instead. */
    private suspend fun finish(outcome: Outcome, startId: Int, bluetoothIntent: Intent? = null) {
        // Heard on the television: nothing starts here, and nothing went wrong.
        val onRemote = bluetoothIntent == null && radioPlayerManager.remotePlaying.value != null
        if (outcome == Outcome.ATTEMPTED && !onRemote && awaitPlaybackActive()) return
        currentCoroutineContext().ensureActive()
        val state = playerController.playerState.value
        // Something else is still playing (e.g. the tapped favourite was stale): the
        // playback service must stay in the foreground, otherwise the running stream
        // loses its notification and, on Android 17, its audio.
        if (state.isActive() || playerController.sessionPlayer()?.playWhenReady == true) return
        // Nothing plays: leave the foreground again so no empty notification lingers. A
        // paused session keeps its media notification (same id), so only detach then; after
        // an error (e.g. the data lock) only our placeholder may be showing, so remove it.
        val stopMode = if (state.currentStation != null && state.error == null) {
            ServiceCompat.STOP_FOREGROUND_DETACH
        } else {
            ServiceCompat.STOP_FOREGROUND_REMOVE
        }
        ServiceCompat.stopForeground(service, stopMode)
        // The mobile-data lock is the only failure worth a hint here; stream errors show
        // up in the app as usual.
        val blockedByDataPolicy = outcome == Outcome.ATTEMPTED &&
            (state.error is PlayerError.MobileDataBlocked ||
                (state.currentStation == null && !settingsRepository.data.first().allowMobileData))
        val message = when {
            outcome == Outcome.NO_STATION -> R.string.auto_widget_no_station
            blockedByDataPolicy -> R.string.auto_widget_wifi_only
            // E.g. Android refused the sound: say so instead of doing nothing.
            outcome == Outcome.FAILED || state.error != null -> R.string.auto_widget_failed
            else -> null
        }
        if (bluetoothIntent != null) {
            // Nothing to play or the Wi-Fi-only lock: stay silent. Otherwise Android most
            // likely refused background audio (Android 17): let the user start it with a tap.
            if (outcome == Outcome.ATTEMPTED && !blockedByDataPolicy) {
                BluetoothAutoplayNotice.show(service, bluetoothIntent)
            }
        } else {
            message?.let { Toast.makeText(service, it, Toast.LENGTH_LONG).show() }
        }
        service.stopSelf(startId)
    }

    /**
     * A resume only flips playWhenReady, so "playing" can lag a moment behind the call.
     * A start the data policy blocked resets the state (no station) or reports an error —
     * that ends the wait immediately instead of after the timeout.
     */
    private suspend fun awaitPlaybackActive(): Boolean {
        val result = withTimeoutOrNull(ACTIVE_WAIT_MS) {
            playerController.playerState.first { state ->
                state.isActive() || state.currentStation == null || state.error != null
            }
        }
        return result?.isActive() == true
    }

    private fun PlayerState.isActive(): Boolean = isPlaying || isLoading || isBuffering

    /**
     * Also used by [RadioWaveAutoService] for media-button cold starts (playback resumption),
     * which carry the same startForeground() obligation as a widget tap.
     *
     * [justInCase]: only to keep the promise to Android, playback may or may not follow. Nothing
     * flashes up then (Android 12+ shows the notification only if it stays), and the foreground
     * is left again without further ado if nothing plays.
     */
    fun enterForeground(justInCase: Boolean = false): Boolean {
        val notification = currentMediaNotification() ?: startingNotification(deferred = justInCase)
        return try {
            ServiceCompat.startForeground(
                service,
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            CrashRecorder.step(CrashStep.RADIO_FOREGROUND)
            onForegroundEntered(justInCase)
            true
        } catch (error: RuntimeException) {
            // ForegroundServiceStartNotAllowedException and friends.
            CrashRecorder.step(CrashStep.RADIO_FOREGROUND_REFUSED)
            Log.w(LOG_TAG, "Could not enter foreground for widget request", error)
            false
        }
    }

    private fun currentMediaNotification(): Notification? =
        service.getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.firstOrNull { it.id == notificationId }
            ?.notification

    private fun startingNotification(deferred: Boolean): Notification {
        NotificationManagerCompat.from(service).createNotificationChannel(
            NotificationChannelCompat.Builder(
                notificationChannelId,
                NotificationManagerCompat.IMPORTANCE_LOW,
            ).setName(service.getString(de.darksoon.radiowave.core.player.R.string.notification_channel_name))
                .build(),
        )
        return NotificationCompat.Builder(service, notificationChannelId)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(service.getString(R.string.auto_widget_starting))
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .apply {
                if (deferred) setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            }
            .build()
    }

    private enum class Outcome { ATTEMPTED, NO_STATION, FAILED }

    private companion object {
        const val LOG_TAG = "RadioWaveWidget"
        const val ACTIVE_WAIT_MS = 3_000L
    }
}

/** Station of a home-screen shortcut start ([PlaybackServiceIntents.ACTION_PLAY_STATION]). */
internal object ShortcutStations {
    fun fromIntent(intent: Intent, uuid: String): Station? {
        val name = intent.getStringExtra(PlaybackServiceIntents.EXTRA_STATION_NAME)?.takeIf { it.isNotBlank() }
            ?: return null
        val streamUrl = intent.getStringExtra(PlaybackServiceIntents.EXTRA_STREAM_URL)?.trim()
            ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
            ?: return null
        return Station(
            uuid = uuid,
            name = name,
            streamUrl = streamUrl,
            faviconUrl = intent.getStringExtra(PlaybackServiceIntents.EXTRA_FAVICON_URL),
            homepageUrl = intent.getStringExtra(PlaybackServiceIntents.EXTRA_HOMEPAGE_URL),
            country = intent.getStringExtra(PlaybackServiceIntents.EXTRA_COUNTRY),
        )
    }

    /**
     * The favourite with that id (it may have a newer stream URL), otherwise the shortcut's
     * own copy. Shortcuts bypass the directory read paths, so the content-policy blocklist
     * is checked here in full — on both copies.
     */
    fun pick(uuid: String, favorites: List<Station>, fromShortcut: Station?): Station? {
        if (fromShortcut != null && StationDirectoryBlocklist.isBlocked(fromShortcut)) return null
        val station = favorites.firstOrNull { it.uuid == uuid } ?: fromShortcut ?: return null
        return station.takeUnless { StationDirectoryBlocklist.isBlocked(it) }
    }
}

/**
 * What a resume request (widget play button, quick-settings tile, Bluetooth autoplay)
 * starts.
 *
 * Always a fresh start of the station, never a toggle of the paused player: after a pause
 * the playback service may have stopped and come back with a new session, and flipping
 * playWhenReady on the old player then left the session idle ("NONE") — nothing played and
 * the request gave up after a moment (emulator, API 37). A live stream also belongs at the
 * live edge after a pause, which is what a fresh start gives (same path as the media key).
 */
internal sealed interface ResumeTarget {
    data object AlreadyActive : ResumeTarget
    data object Nothing : ResumeTarget
    data class Start(val station: Station) : ResumeTarget

    companion object {
        fun of(state: PlayerState, lastStation: () -> Station?): ResumeTarget {
            if (state.isPlaying || state.isLoading || state.isBuffering) return AlreadyActive
            val station = state.currentStation ?: lastStation() ?: return Nothing
            return Start(station)
        }
    }
}
