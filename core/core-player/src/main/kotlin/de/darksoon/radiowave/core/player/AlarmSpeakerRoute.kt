// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.lang.ref.WeakReference

/**
 * "Wake over the speaker" for the radio alarm: asks the ExoPlayer to prefer the built-in
 * speaker while the alarm plays, even when headphones or a Bluetooth device are connected,
 * and gives the choice back to Android when the alarm ends.
 *
 * Only a preference (AudioTrack.setPreferredDevice): most devices honour it, a few
 * manufacturers route media to the connected device anyway. Not used for Cast (no ExoPlayer).
 * The fallback alarm tone needs none of this: as an alarm sound (USAGE_ALARM) Android plays
 * it on the speaker as well when headphones are connected.
 */
object AlarmSpeakerRoute {
    private const val LOG_TAG = "RadioWaveAlarm"

    @Volatile
    private var routed: WeakReference<ExoPlayer>? = null

    /** Returns true when the speaker preference was set on [player]. */
    @OptIn(UnstableApi::class)
    fun apply(context: Context, player: Player?): Boolean {
        val exo = player as? ExoPlayer ?: return false
        val speaker = builtInSpeaker(context) ?: return false
        return runCatching {
            exo.setPreferredAudioDevice(speaker)
            routed = WeakReference(exo)
            true
        }.onFailure { Log.w(LOG_TAG, "Could not route the alarm to the speaker", it) }
            .getOrDefault(false)
    }

    /** The alarm ended (any way): the player follows Android's routing again. */
    @OptIn(UnstableApi::class)
    fun release() {
        val exo = routed?.get() ?: return
        routed = null
        val reset = Runnable {
            runCatching { exo.setPreferredAudioDevice(null) }
                .onFailure { Log.w(LOG_TAG, "Could not reset the audio route", it) }
        }
        // ExoPlayer must be called on its application thread.
        val handler = Handler(exo.applicationLooper)
        if (handler.looper.isCurrentThread) reset.run() else handler.post(reset)
    }

    private fun builtInSpeaker(context: Context): AudioDeviceInfo? =
        context.getSystemService(AudioManager::class.java)
            ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
}
