// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import de.darksoon.radiowave.core.model.StreamTitleParser
import de.darksoon.radiowave.core.model.TitleStabilizer
import de.darksoon.radiowave.core.player.SongHistoryRecorder

/**
 * The titles a station sent, each with the media time at which it arrived. Written by the
 * network thread, read by the main thread.
 */
internal class TitleTimeline {
    data class Entry(val us: Long, val raw: String) {
        /** What [songs] made of it, so it is worked out once and not every second. */
        internal var song: Result<SongHistoryRecorder.SongChange?>? = null
    }

    /** A song at [startUs]; [title]/[artist] split like in the player. */
    data class Song(val startUs: Long, val title: String, val artist: String?)

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun add(us: Long, raw: String) {
        val text = raw.trim().take(MAX_LENGTH)
        val last = entries.lastOrNull()
        if (last?.raw == text) return
        if (last?.us == us) entries.removeLast()
        entries.addLast(Entry(us, text))
        while (entries.size > MAX_ENTRIES) entries.removeFirst()
    }

    /** The title on air at [us]: "" when the station sent an empty one, null when it sent none yet. */
    @Synchronized
    fun at(us: Long): String? = entries.lastOrNull { it.us <= us }?.raw

    /** Forgets titles that ended before [startUs]. */
    @Synchronized
    fun dropBefore(startUs: Long) {
        while (entries.size > 1 && entries[1].us <= startUs) entries.removeFirst()
    }

    /**
     * The real songs between [startUs] and [endUs], oldest first. Slogans and the station name
     * are left out, and a song they interrupt counts once.
     */
    fun songs(station: Station, startUs: Long, endUs: Long): List<Song> {
        val snapshot = synchronized(this) { entries.toList() }
        val songs = mutableListOf<Song>()
        var lastRaw: String? = null
        snapshot.forEachIndexed { index, entry ->
            val until = snapshot.getOrNull(index + 1)?.us ?: Long.MAX_VALUE
            if (until <= startUs || entry.us > endUs || entry.raw.isEmpty()) return@forEachIndexed
            val known = entry.song ?: Result.success(songOf(station, entry.raw)).also { entry.song = it }
            val song = known.getOrNull() ?: return@forEachIndexed
            if (lastRaw?.let { TitleStabilizer.isSameTitle(it, entry.raw) } == true) return@forEachIndexed
            lastRaw = entry.raw
            songs += Song(maxOf(entry.us, startUs), song.title, song.artist)
        }
        return songs
    }

    /** Same rules as the song history. */
    private fun songOf(station: Station, raw: String): SongHistoryRecorder.SongChange? {
        val parts = StreamTitleParser.split(raw)
        val metadata = StreamMetadata(
            title = parts?.title?.takeUnless { it.isBlank() } ?: raw,
            artist = parts?.artist,
            rawTitle = raw,
        )
        return SongHistoryRecorder.songOf(PlayerState(currentStation = station, isPlaying = true, metadata = metadata))
    }

    private companion object {
        const val MAX_LENGTH = 500
        const val MAX_ENTRIES = 1_000
    }
}
