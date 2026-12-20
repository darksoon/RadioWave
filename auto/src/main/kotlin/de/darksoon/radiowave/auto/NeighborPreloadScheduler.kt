// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.preload.DeviceState
import de.darksoon.radiowave.core.player.preload.NeighborPreloadPolicy
import de.darksoon.radiowave.core.player.preload.NeighborWarmup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * "Preload neighbouring stations": while a station plays, prepares the stations that
 * previous/next would switch to (see [de.darksoon.radiowave.core.player.preload.StationPreloader]).
 *
 *  - Runs only while a station is playing or starting and the setting is on; a pause, stop
 *    or error ends it and drops what was prepared ([NeighborWarmup.clear]).
 *  - Waits [settleDelayMs] after a station change, so quick zapping prepares nothing.
 *  - Checks [NeighborPreloadPolicy] before every round (Wi-Fi only, battery saver, thermal)
 *    and repeats every [refreshIntervalMs] so the prepared data stays fresh.
 *  - A station change does NOT clear: the station switched to may be using its prepared
 *    redirect right now. Old entries expire on their own (one shot, time limit).
 */
internal class NeighborPreloadScheduler(
    private val scope: CoroutineScope,
    private val playerState: StateFlow<PlayerState>,
    private val settings: StateFlow<AppSettingsState>,
    private val deviceState: () -> DeviceState,
    private val queueFor: suspend (Station) -> List<Station>,
    private val warmup: NeighborWarmup,
    private val settleDelayMs: Long = SETTLE_DELAY_MS,
    private val refreshIntervalMs: Long = REFRESH_INTERVAL_MS,
    private val log: (String) -> Unit = {},
) {
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            combine(playerState, settings) { state, appSettings ->
                if (appSettings.preloadNeighbors) state.stationWantingPlayback() else null
            }
                .distinctUntilChanged { old, new -> old?.uuid == new?.uuid && old?.streamUrl == new?.streamUrl }
                .collectLatest { station ->
                    if (station == null) {
                        warmup.clear()
                        return@collectLatest
                    }
                    delay(settleDelayMs)
                    while (true) {
                        val decision = NeighborPreloadPolicy.decide(conditions())
                        if (decision == NeighborPreloadPolicy.Decision.ALLOWED) {
                            preloadNeighborsOf(station)
                            delay(refreshIntervalMs)
                        } else {
                            if (decision != NeighborPreloadPolicy.Decision.NOT_PLAYING) {
                                log("Preloading paused: $decision")
                            }
                            warmup.clear()
                            delay(settleDelayMs)
                        }
                    }
                }
        }
    }

    /** One round; a failure only costs this round, never the playback service. */
    private suspend fun preloadNeighborsOf(station: Station) {
        try {
            val neighbors = NeighborPreloadPolicy.neighbors(queueFor(station), station)
            if (neighbors.isEmpty()) return
            log("Preloading ${neighbors.joinToString { it.name }} next to '${station.name}'")
            warmup.warmUp(neighbors)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log("Preloading failed: ${error.javaClass.simpleName}")
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        warmup.clear()
    }

    private fun conditions(): NeighborPreloadPolicy.Conditions {
        val device = deviceState()
        val appSettings = settings.value
        return NeighborPreloadPolicy.Conditions(
            settingEnabled = appSettings.preloadNeighbors,
            isPlaying = playerState.value.isPlaying,
            onUnmeteredWifi = device.onUnmeteredWifi,
            powerSaveMode = device.powerSaveMode,
            thermalModeSetting = appSettings.thermalMode,
            deviceThrottling = device.deviceThrottling,
        )
    }

    private fun PlayerState.stationWantingPlayback(): Station? =
        currentStation?.takeIf { error == null && (isPlaying || isBuffering || isLoading) }

    companion object {
        const val SETTLE_DELAY_MS = 5_000L

        /** Below [de.darksoon.radiowave.core.player.preload.PreloadedRedirects.DEFAULT_TTL_MS]. */
        const val REFRESH_INTERVAL_MS = 3 * 60_000L
    }
}
