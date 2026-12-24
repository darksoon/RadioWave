// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.core.app.ServiceCompat
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.player.ForegroundObligation
import de.darksoon.radiowave.core.podcast.R
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Media3 service for podcast playback: notification, lock screen, headset and Bluetooth
 * controls for [PodcastPlayer].
 *
 * Separate from RadioWaveAutoService on purpose (the radio service is built around live
 * streams, Android Auto browsing and stream recovery). It must NOT declare the
 * `android.intent.action.MEDIA_BUTTON` intent filter: Media3's MediaButtonReceiver looks for
 * exactly one service with that action first, and the radio's playback resumption relies on
 * finding RadioWaveAutoService there. While a podcast session is active, Android routes
 * media keys to it directly through the platform session.
 *
 * When the main session takes the player over ([PodcastPlayer.hostedExternally]: Android Auto,
 * resume with a media button), this service hands over: it drops its session and
 * notification and stops, without releasing the player.
 */
@AndroidEntryPoint
@UnstableApi
class PodcastPlaybackService : MediaSessionService() {

    @Inject lateinit var podcastPlayer: PodcastPlayer
    @Inject lateinit var episodeQueue: EpisodeQueue

    private var session: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The last thing Media3 wanted; only changes are a step in a crash report. */
    private var media3WantsForeground: Boolean? = null

    override fun onCreate() {
        CrashRecorder.step(CrashStep.PODCAST_SERVICE_CREATED)
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(NOTIFICATION_CHANNEL_ID)
                .setChannelName(R.string.podcast_notification_channel_name)
                // Must differ from the radio service's notification (42).
                .setNotificationId(NOTIFICATION_ID)
                .build(),
        )
        val sessionActivity = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            PendingIntent.getActivity(
                this,
                0,
                launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        val mediaSession = MediaSession.Builder(this, podcastPlayer.sessionPlayer())
            // Unique per process: the radio service has its own session.
            .setId(SESSION_ID)
            .setCallback(SessionCallback())
            .setMediaButtonPreferences(mediaButtons(hasNext = false))
            .apply { sessionActivity?.let { setSessionActivity(it) } }
            .build()
        session = mediaSession
        addSession(mediaSession)
        serviceScope.launch {
            episodeQueue.episodeIds.map { it.isNotEmpty() }.distinctUntilChanged().collect { hasNext ->
                session?.setMediaButtonPreferences(mediaButtons(hasNext))
            }
        }
        serviceScope.launch {
            podcastPlayer.hostedExternally.first { it }
            handOver()
        }
    }

    /** 15 s back and 30 s forward around play; "Next episode" only while there is one. */
    private fun mediaButtons(hasNext: Boolean): List<CommandButton> {
        val skipBack = CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15)
            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
            .setDisplayName(getString(R.string.podcast_skip_back))
            .setSlots(CommandButton.SLOT_BACK)
            .build()
        val skipForward = CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
            .setDisplayName(getString(R.string.podcast_skip_forward))
            .setSlots(CommandButton.SLOT_FORWARD)
            .build()
        if (!hasNext) return listOf(skipBack, skipForward)
        val nextEpisode = CommandButton.Builder(CommandButton.ICON_NEXT)
            .setSessionCommand(NEXT_EPISODE)
            .setDisplayName(getString(R.string.podcast_next_episode))
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        return listOf(skipBack, skipForward, nextEpisode)
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.ConnectionResult> = Futures.immediateFuture(
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(NEXT_EPISODE).build(),
                )
                .build(),
        )

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction != NEXT_EPISODE.customAction) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            podcastPlayer.playNextInQueue()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** One session per player: the main session shows it now, so this one goes away. */
    private fun handOver() {
        session?.let { mediaSession ->
            removeSession(mediaSession)
            mediaSession.release()
        }
        session = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * "Play" in the notification (up to Android 12) is a foreground start: Android wants
     * startForeground() even if playback is refused (audio focus, Wi-Fi only). Media3 only calls
     * it once the episode runs, so go to the foreground here and let Media3 decide a moment later.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CrashRecorder.step(
            if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
                CrashStep.PODCAST_SERVICE_START_MEDIA_BUTTON
            } else {
                CrashStep.PODCAST_SERVICE_START
            },
        )
        if (intent != null && ForegroundObligation.isPlayKey(intent) && !ForegroundObligation.isInForeground(this)) {
            enterForeground()
            serviceScope.launch {
                delay(MEDIA3_DECIDES_AFTER_MS)
                triggerNotificationUpdate()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun enterForeground() {
        // The paused episode's notification is there: the button is in it.
        val shown = getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.firstOrNull { it.id == NOTIFICATION_ID }
            ?.notification
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                shown ?: placeholderNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            CrashRecorder.step(CrashStep.PODCAST_FOREGROUND)
        } catch (error: RuntimeException) {
            CrashRecorder.step(CrashStep.PODCAST_FOREGROUND_REFUSED)
            // ForegroundServiceStartNotAllowedException and friends.
            Log.w(LOG_TAG, "Could not enter the foreground", error)
        }
    }

    private fun placeholderNotification(): Notification {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.podcast_notification_channel_name))
                .build(),
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    override fun onUpdateNotificationAsync(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ): ListenableFuture<Void?> {
        if (media3WantsForeground != startInForegroundRequired) {
            media3WantsForeground = startInForegroundRequired
            CrashRecorder.step(
                if (startInForegroundRequired) {
                    CrashStep.PODCAST_MEDIA3_WANTS_FOREGROUND
                } else {
                    CrashStep.PODCAST_MEDIA3_WANTS_BACKGROUND
                },
            )
        }
        return super.onUpdateNotificationAsync(session, startInForegroundRequired)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        CrashRecorder.step(CrashStep.APP_SWIPED_AWAY)
        podcastPlayer.saveProgress()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        CrashRecorder.step(CrashStep.PODCAST_SERVICE_DESTROYED)
        serviceScope.cancel()
        session?.let { mediaSession ->
            removeSession(mediaSession)
            mediaSession.release()
        }
        session = null
        podcastPlayer.onServiceDestroyed()
        super.onDestroy()
    }

    private companion object {
        const val LOG_TAG = "PodcastService"
        const val MEDIA3_DECIDES_AFTER_MS = 1_000L
        const val SESSION_ID = "radiowave_podcast"
        val NEXT_EPISODE = SessionCommand("de.darksoon.radiowave.podcast.action.NEXT_EPISODE", Bundle.EMPTY)
        const val NOTIFICATION_CHANNEL_ID = "radiowave_podcast_playback"
        // 42 = radio (Media3), 43 = radio alarm (AlarmToneService).
        const val NOTIFICATION_ID = 44
    }
}
