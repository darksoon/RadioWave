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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * "Preload neighbouring stations": while a station plays, prepares the stations that
 * previous/next would switch to (see [de.darksoon.radiowave.core.player.preload.StationPreloader]).
 *
 *  - Runs only while a station is playing or starting and the setting is on; a pause, stop
 *    or error ends it and drops what was prepared ([NeighborWarmup.clear]).
 *  - Watches the device ([deviceStates]: network callback, battery saver, thermal status)
 *    and the settings: leaving Wi-Fi, battery saver or a thermal mode cancels a running
 *    preparation at once and drops what was prepared ([NeighborPreloadPolicy]).
 *  - Waits [settleDelayMs] after a station change, so quick zapping prepares nothing, and
 *    repeats every [refreshIntervalMs] so the prepared data stays fresh.
 *  - A station change does NOT clear: the station switched to may be using its prepared
 *    redirect right now. Old entries expire on their own (one shot, time limit).
 */
internal class NeighborPreloadScheduler(
    private val scope: CoroutineScope,
    private val playerState: StateFlow<PlayerState>,
    private val settings: StateFlow<AppSettingsState>,
    private val deviceStates: Flow<DeviceState>,
    private val queueFor: suspend (Station) -> List<Station>,
    private val warmup: NeighborWarmup,
    private val settleDelayMs: Long = SETTLE_DELAY_MS,
    private val refreshIntervalMs: Long = REFRESH_INTERVAL_MS,
    private val log: (String) -> Unit = {},
) {
    private var job: Job? = null

    /** What the scheduler acts on; only a change of it restarts the work. */
    private data class Target(
        val stationKey: Pair<String, String>?,
        val station: Station?,
        /** Why preparing is not allowed right now, or null. Playback itself is checked per round. */
        val blockedBy: NeighborPreloadPolicy.Decision?,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        if (job?.isActive == true) return
        // The device listeners (network callback etc.) only run while the setting is on.
        val watchedDevice = settings
            .map { it.preloadNeighbors }
            .distinctUntilChanged()
            .flatMapLatest { enabled -> if (enabled) deviceStates else flowOf(UNWATCHED) }
        job = scope.launch {
            combine(playerState, settings, watchedDevice) { state, appSettings, device ->
                val station = if (appSettings.preloadNeighbors) state.stationWantingPlayback() else null
                val decision = NeighborPreloadPolicy.decide(conditions(appSettings, device, isPlaying = true))
                Target(
                    stationKey = station?.let { it.uuid to it.streamUrl },
                    station = station,
                    blockedBy = decision.takeUnless { it == NeighborPreloadPolicy.Decision.ALLOWED },
                )
            }
                .distinctUntilChanged { old, new -> old.stationKey == new.stationKey && old.blockedBy == new.blockedBy }
                .collectLatest { target ->
                    val station = target.station
                    if (station == null) {
                        warmup.clear()
                        return@collectLatest
                    }
                    if (target.blockedBy != null) {
                        // collectLatest has just cancelled a running round (and its requests).
                        log("Preloading paused: ${target.blockedBy}")
                        warmup.clear()
                        return@collectLatest
                    }
                    delay(settleDelayMs)
                    while (true) {
                        if (playerState.value.isPlaying) {
                            preloadNeighborsOf(station)
                            delay(refreshIntervalMs)
                        } else {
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

    private fun conditions(appSettings: AppSettingsState, device: DeviceState, isPlaying: Boolean) =
        NeighborPreloadPolicy.Conditions(
            settingEnabled = appSettings.preloadNeighbors,
            isPlaying = isPlaying,
            onUnmeteredWifi = device.onUnmeteredWifi,
            powerSaveMode = device.powerSaveMode,
            thermalModeSetting = appSettings.thermalMode,
            deviceThrottling = device.deviceThrottling,
        )

    private fun PlayerState.stationWantingPlayback(): Station? =
        currentStation?.takeIf { error == null && (isPlaying || isBuffering || isLoading) }

    companion object {
        /** Stand-in while the setting is off; never allows preloading. */
        private val UNWATCHED = DeviceState(onUnmeteredWifi = false, powerSaveMode = true, deviceThrottling = true)

        const val SETTLE_DELAY_MS = 5_000L

        /** Below [de.darksoon.radiowave.core.player.preload.PreloadedRedirects.DEFAULT_TTL_MS]. */
        const val REFRESH_INTERVAL_MS = 3 * 60_000L
    }
}
