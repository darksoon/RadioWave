// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.os.SystemClock
import android.util.Log
import de.darksoon.radiowave.core.data.repository.ListeningStatsRepository
import de.darksoon.radiowave.core.data.repository.ListeningStatsSink
import de.darksoon.radiowave.core.model.PlayerNotice
import de.darksoon.radiowave.core.model.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Feeds the opt-in listening statistics from the state of the one radio player that serves
 * the phone UI, the notification, Android Auto, the widget and the radio alarm — so every way
 * of listening is counted here, exactly once. Started once from the Application.
 *
 * Not counted: podcasts (they have a player of their own) and casting (the phone's player is
 * paused, and what the receiver plays cannot be measured once this process is gone).
 *
 * Saved every [SAVE_INTERVAL_MS] and as soon as listening stops, so a killed process loses a
 * few minutes at most.
 */
@Singleton
class ListeningStatsRecorder internal constructor(
    private val states: Flow<PlayerState>,
    private val sink: ListeningStatsSink,
    private val elapsedMs: () -> Long,
    wallMs: () -> Long,
    zone: () -> ZoneId,
) {
    @Inject
    constructor(playerController: PlayerController, repository: ListeningStatsRepository) : this(
        playerController.playerState,
        repository,
        SystemClock::elapsedRealtime,
        System::currentTimeMillis,
        ZoneId::systemDefault,
    )

    private data class Input(val heard: Heard?, val clearCount: Int)

    private val tracker = ListeningTracker(elapsedMs, wallMs, zone)
    private var clearCount = 0
    private var lastSaveAt = 0L
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            combine(
                states.map { heardOf(it) }.distinctUntilChanged(),
                sink.enabled,
                sink.clearCount,
            ) { heard, enabled, clearCount -> Input(heard.takeIf { enabled }, clearCount) }
                .distinctUntilChanged()
                .transformLatest { input ->
                    emit(input)
                    while (input.heard != null) {
                        delay(TICK_MS)
                        emit(input)
                    }
                }
                .collect { onInput(it) }
        }
    }

    private suspend fun onInput(input: Input) {
        if (input.clearCount != clearCount) {
            clearCount = input.clearCount
            tracker.reset()
        }
        tracker.update(input.heard)
        if (input.heard == null || elapsedMs() - lastSaveAt >= SAVE_INTERVAL_MS) save()
    }

    private suspend fun save() {
        lastSaveAt = elapsedMs()
        val batch = tracker.unsaved()
        if (batch.isEmpty) return
        try {
            sink.add(batch, clearCount)
            tracker.markSaved()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Kept and tried again next time; a full disk must never disturb playback.
            Log.w(TAG, "Listening statistics not saved", e)
        }
    }

    internal companion object {
        private const val TAG = "ListeningStats"
        const val TICK_MS = 60_000L
        const val SAVE_INTERVAL_MS = 3 * 60_000L

        /**
         * The audible station, or null while paused, buffering, failed, muted or while the
         * stream delivers only silence. Songs need an artist: a text without one is mostly the
         * name of a show or a slogan.
         */
        fun heardOf(state: PlayerState): Heard? {
            if (!state.isPlaying || state.isMuted || state.notice == PlayerNotice.SilentStream) return null
            val station = state.currentStation?.takeIf { it.uuid.isNotBlank() } ?: return null
            val song = SongHistoryRecorder.songOf(state)?.let { song ->
                song.artist?.let { artist -> Heard.Song(artist, song.title) }
            }
            return Heard(station.uuid, station.name, song)
        }
    }
}
