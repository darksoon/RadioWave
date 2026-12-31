// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * "Wake over the speaker" for the radio alarm: asks the ExoPlayer to prefer the built-in
 * speaker while the alarm's station plays, even when headphones or a Bluetooth device are
 * connected, and gives the choice back to Android afterwards.
 *
 * The preference lasts as long as the alarm's station keeps playing, also after the alarm
 * notification is gone (swiped away, 10 minutes over): it ends when the radio is paused or
 * stopped, another station starts, or the alarm is turned off / snoozed ([release]).
 * A player rebuilt meanwhile (e.g. for another buffer profile) gets it again through
 * [onPlayerCreated].
 *
 * Only a preference (AudioTrack.setPreferredDevice): most devices honour it, a few
 * manufacturers route media to the connected device anyway. Not used for Cast (no ExoPlayer).
 * The fallback alarm tone needs none of this: as an alarm sound (USAGE_ALARM) Android plays
 * it on the speaker as well when headphones are connected.
 */
object AlarmSpeakerRoute {
    private const val LOG_TAG = "RadioWaveAlarm"

    private class Route(val player: ExoPlayer, val listener: Player.Listener)

    @Volatile
    private var route: Route? = null

    /** The alarm's station (media id); another one ends the preference. */
    @Volatile
    private var mediaId: String? = null

    /** The same station by its id in the app; the radio's own media items carry no media id. */
    @Volatile
    private var stationUuid: String? = null

    @Volatile
    private var appContext: Context? = null

    /** Which output to ask for; kept for a rebuilt player. */
    private var pickOutput: (Context) -> AudioDeviceInfo? = ::builtInSpeaker

    /** True while [followMedia] is in effect (not the user's choice of the speaker). */
    private var followsMedia = false

    /** True while an output is preferred for the alarm. */
    val isActive: Boolean get() = appContext != null

    /** Returns true when the speaker preference was set on [player]. Main thread. */
    fun apply(context: Context, player: Player?, stationUuid: String? = null): Boolean {
        this.stationUuid = stationUuid
        followsMedia = false
        pickOutput = ::builtInSpeaker
        return prefer(context, player)
    }

    /**
     * For the station as an alarm sound ([AlarmSound]) without "Wake over the speaker": Android
     * would play it on the speaker as well as on the headphones. Asks for the headphones or
     * Bluetooth device alone, like the media sound before. False when none is connected.
     */
    fun followMedia(context: Context, player: Player?, stationUuid: String? = null): Boolean {
        this.stationUuid = stationUuid
        followsMedia = true
        pickOutput = ::externalMediaOutput
        return prefer(context, player)
    }

    /** The station is a media sound again and follows Android's routing by itself. */
    fun releaseMediaRoute() {
        if (followsMedia) release()
    }

    @OptIn(UnstableApi::class)
    private fun prefer(context: Context, player: Player?): Boolean {
        val exo = player as? ExoPlayer ?: return false
        val output = pickOutput(context) ?: return false
        return runCatching {
            exo.setPreferredAudioDevice(output)
            appContext = context.applicationContext
            exo.currentMediaItem?.mediaId?.takeIf { it.isNotEmpty() }?.let { mediaId = it }
            if (route?.player !== exo) {
                route?.let { detach(it) }
                val listener = endListener()
                exo.addListener(listener)
                route = Route(exo, listener)
            }
            true
        }.onFailure { Log.w(LOG_TAG, "Could not route the alarm", it) }
            .getOrDefault(false)
    }

    /** The radio starts [uuid]: another station than the alarm's ends the preference. */
    fun onStationStarting(uuid: String) {
        if (stationUuid != null && stationUuid != uuid) release()
    }

    /** A new player replaced the old one: keep the speaker preference while it is wanted. */
    fun onPlayerCreated(player: Player) {
        val context = appContext ?: return
        prefer(context, player)
    }

    /** The alarm's station ended (any way): the player follows Android's routing again. */
    @OptIn(UnstableApi::class)
    fun release() {
        appContext = null
        mediaId = null
        stationUuid = null
        followsMedia = false
        val current = route ?: return
        route = null
        val reset = Runnable {
            runCatching {
                current.player.removeListener(current.listener)
                current.player.setPreferredAudioDevice(null)
            }.onFailure { Log.w(LOG_TAG, "Could not reset the audio route", it) }
        }
        // ExoPlayer must be called on its application thread.
        val handler = Handler(current.player.applicationLooper)
        if (handler.looper.isCurrentThread) reset.run() else handler.post(reset)
    }

    private fun detach(old: Route) {
        runCatching { old.player.removeListener(old.listener) }
    }

    /**
     * Ends the preference when the radio is paused or another station starts. Not when the player
     * goes idle: reconnecting stops it for a moment as well, with the same station following.
     * A real stop calls [release].
     */
    private fun endListener() = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) release()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId?.takeIf { it.isNotEmpty() } ?: return
            val alarmId = mediaId
            if (alarmId == null) mediaId = id else if (id != alarmId) release()
        }
    }

    private fun externalMediaOutput(context: Context): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val media = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        return runCatching {
            context.getSystemService(AudioManager::class.java)?.getAudioDevicesForAttributes(media)
        }.getOrNull()?.firstOrNull { it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    private fun builtInSpeaker(context: Context): AudioDeviceInfo? =
        context.getSystemService(AudioManager::class.java)
            ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
}
