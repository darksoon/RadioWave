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
 *  - `legacy`: the start of the playback service as up to 1.0.24, for the counter-check
 */
class ServiceStartTestReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun radioPlayerManager(): RadioPlayerManager
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val player = EntryPointAccessors.fromApplication(app, Dependencies::class.java).radioPlayerManager()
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
                    "legacy" -> ContextCompat.startForegroundService(app, PlaybackServiceIntents.appStart(app))
                    else -> Log.w(TAG, "Unknown step $step")
                }
            }
            Log.i(TAG, "steps done")
        }
    }

    private companion object {
        const val TAG = "ServiceStartTest"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
