// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import de.darksoon.radiowave.core.model.RewindSong
import de.darksoon.radiowave.core.model.SongHistoryEntry
import de.darksoon.radiowave.core.model.TitleStabilizer
import de.darksoon.radiowave.core.model.TrackInfo

/** One row of "Recently played"; [rewindSongId] is set while the song can still be replayed. */
internal data class RecentSong(
    val title: String,
    val track: TrackInfo?,
    val atMs: Long,
    val rewindSongId: Long? = null,
)

/**
 * The songs inside the rewind window plus the older history, newest first. A song that is in
 * both appears once, with its broadcast time.
 */
internal fun mergeRecentSongs(history: List<SongHistoryEntry>, rewindSongs: List<RewindSong>): List<RecentSong> {
    val replayable = rewindSongs.map { song ->
        RecentSong(
            title = song.title,
            track = TrackInfo.fromMetadata(song.artist, song.title, stationName = null),
            atMs = song.startedAtMs,
            rewindSongId = song.id,
        )
    }
    val oldestMs = rewindSongs.minOfOrNull { it.startedAtMs } ?: Long.MAX_VALUE
    val older = history
        .filterNot { entry ->
            // The history notes when a song was heard, which may be a little earlier than the
            // window or (after a pause) later than the broadcast.
            entry.playedAt >= oldestMs - SAME_SONG_TOLERANCE_MS &&
                rewindSongs.any { TitleStabilizer.isSameTitle(titleOf(it.artist, it.title), titleOf(entry.artist, entry.title)) }
        }
        .map { RecentSong(title = it.title, track = it.trackInfo, atMs = it.playedAt) }
    return (replayable + older).sortedByDescending { it.atMs }
}

private fun titleOf(artist: String?, title: String): String =
    if (artist.isNullOrBlank()) title else "$artist - $title"

/** A song running when the window begins may have started a while before it. */
private const val SAME_SONG_TOLERANCE_MS = 15 * 60_000L
