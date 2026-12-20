// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.podcast.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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

    private var session: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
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
        val mediaSession = MediaSession.Builder(this, podcastPlayer.sessionPlayer())
            // Unique per process: the radio service has its own session.
            .setId(SESSION_ID)
            .setMediaButtonPreferences(listOf(skipBack, skipForward))
            .apply { sessionActivity?.let { setSessionActivity(it) } }
            .build()
        session = mediaSession
        addSession(mediaSession)
        serviceScope.launch {
            podcastPlayer.hostedExternally.first { it }
            handOver()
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        podcastPlayer.saveProgress()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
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
        const val SESSION_ID = "radiowave_podcast"
        const val NOTIFICATION_CHANNEL_ID = "radiowave_podcast_playback"
        // 42 = radio (Media3), 43 = radio alarm (AlarmToneService).
        const val NOTIFICATION_ID = 44
    }
}
