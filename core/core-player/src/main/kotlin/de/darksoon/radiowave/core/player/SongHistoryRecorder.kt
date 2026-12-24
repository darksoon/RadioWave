// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.util.Log
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.TitleStabilizer
import de.darksoon.radiowave.core.model.TrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Writes the song history: every stable title change of the playing station (after
 * [TitleStabilizer] in the player, so flicker never reaches it) becomes one entry.
 * Started once from the Application; the repository checks the "Save song history" setting.
 */
@Singleton
class SongHistoryRecorder @Inject constructor(
    private val playerController: PlayerController,
    private val repository: SongHistoryRepository,
) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            songChanges(playerController.playerState).collect { song ->
                try {
                    repository.record(
                        stationUuid = song.stationUuid,
                        stationName = song.stationName,
                        rawTitle = song.rawTitle,
                        artist = song.artist,
                        title = song.title,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // History is a convenience; a full disk must never disturb playback.
                    Log.w(TAG, "Song history entry skipped", e)
                }
            }
        }
    }

    /** One song the station is playing, as handed to the repository. */
    data class SongChange(
        val stationUuid: String,
        val stationName: String,
        val rawTitle: String?,
        val artist: String?,
        val title: String,
    )

    companion object {
        private const val TAG = "SongHistory"

        /**
         * The songs worth recording, one per change: only while playing, only real songs
         * ([TrackInfo] drops bare station names), no slogans naming the station, consecutive
         * repeats collapsed (pause/resume of the same song is caught by the repository's
         * duplicate check).
         */
        fun songChanges(states: Flow<PlayerState>): Flow<SongChange> =
            states
                // Rewound: what was heard before is in the history already.
                .map { state -> if (state.isReplay) null else songOf(state) }
                .distinctUntilChanged { old, new ->
                    old?.stationUuid == new?.stationUuid &&
                        old?.artist == new?.artist &&
                        old?.title == new?.title
                }
                .filterNotNull()

        internal fun songOf(state: PlayerState): SongChange? {
            // Only what the user actually heard: nothing while paused, buffering or stopped.
            if (!state.isPlaying) return null
            val station = state.currentStation ?: return null
            val meta = state.metadata ?: return null
            val track = TrackInfo.fromMetadata(meta, station.name) ?: return null
            // Slogans: "Radio XY - die besten Hits" (station as artist) or a bare text naming
            // the station. A song title that merely contains the name ("Queen - Radio Ga Ga"
            // on "Radio") still counts because it has a real artist.
            val artistIsStation = meta.artist?.let { TitleStabilizer.mentionsStationName(it, station.name) } == true
            val bareSlogan = track.artist == null && TitleStabilizer.mentionsStationName(track.title, station.name)
            if (artistIsStation || bareSlogan) return null
            return SongChange(
                stationUuid = station.uuid,
                stationName = station.name,
                rawTitle = meta.rawTitle,
                artist = track.artist,
                title = track.title,
            )
        }
    }
}
