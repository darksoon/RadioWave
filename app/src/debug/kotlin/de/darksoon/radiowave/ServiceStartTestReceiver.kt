// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Taps on stations and buttons faster and more exactly than `adb` can (debug builds only, for
 * .github/scripts/service-start-test.sh). `steps` is a comma separated list:
 *
 *  - `play:<name>`: like tapping a station; its address is the string extra `<name>`
 *  - `wait:<ms>`
 *  - `pause`, `stop`: like the player's buttons
 *  - `toggle`: play/pause button
 *  - `rewind:off`, `rewind:on`, `rewind:paused`: the settings (`paused`: also buffer during a pause)
 *  - `back:<ms>`, `live`, `firstsong`: the rewind controls
 *  - `state:<name>`: logs what the player shows, for .github/scripts/rewind-test.sh
 *  - `watch:<ms>`: logs how long there was no sound during that time
 *  - `legacy`: the start of the playback service as up to 1.0.24, for the counter-check
 */
class ServiceStartTestReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun radioPlayerManager(): RadioPlayerManager
        fun settingsRepository(): SettingsRepository
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val dependencies = EntryPointAccessors.fromApplication(app, Dependencies::class.java)
        val player = dependencies.radioPlayerManager()
        val settings = dependencies.settingsRepository()
        val steps = intent.getStringExtra("steps").orEmpty().split(',').filter { it.isNotBlank() }
        scope.launch {
            for (step in steps) {
                val argument = step.substringAfter(':', "")
                when (step.substringBefore(':')) {
                    "play" -> player.playStation(
                        Station(
                            uuid = "service-start-$argument",
                            name = argument,
                            streamUrl = intent.getStringExtra(argument).orEmpty(),
                        ),
                    )
                    "wait" -> delay(argument.toLong())
                    "pause" -> player.pauseForExternalPlayback()
                    "stop" -> player.stop()
                    "toggle" -> player.togglePlayPause()
                    "rewind" -> {
                        settings.setRewindWhilePaused(argument == "paused")
                        settings.setRewindEnabled(argument != "off")
                    }
                    "back" -> player.rewindBy(-argument.toLong())
                    "live" -> player.returnToLive()
                    "firstsong" -> player.rewindState.value.songs.firstOrNull()?.let { player.rewindToSong(it.id) }
                    "state" -> logState(argument, player)
                    "watch" -> {
                        var silentMs = 0L
                        repeat((argument.toLong() / WATCH_STEP_MS).toInt()) {
                            delay(WATCH_STEP_MS)
                            if (!player.playerState.value.isPlaying) silentMs += WATCH_STEP_MS
                        }
                        Log.i(TAG, "watched silentMs=$silentMs")
                    }
                    "legacy" -> ContextCompat.startForegroundService(app, PlaybackServiceIntents.appStart(app))
                    else -> Log.w(TAG, "Unknown step $step")
                }
            }
            Log.i(TAG, "steps done")
        }
    }

    private fun logState(name: String, player: RadioPlayerManager) {
        val state = player.playerState.value
        val rewind = player.rewindState.value
        Log.i(
            TAG,
            "state $name playing=${state.isPlaying} status=${rewind.status} live=${rewind.isLive} " +
                "behindMs=${rewind.behindLiveMs} lengthMs=${rewind.liveMs - rewind.startMs} songs=${rewind.songs.size} " +
                "error=${state.error != null} title=${state.metadata?.rawTitle} ",
        )
    }

    private companion object {
        const val WATCH_STEP_MS = 100L
        const val TAG = "ServiceStartTest"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
