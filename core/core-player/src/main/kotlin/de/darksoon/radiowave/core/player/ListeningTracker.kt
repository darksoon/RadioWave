// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.model.ListeningBatch
import de.darksoon.radiowave.core.model.ListeningCalendar
import de.darksoon.radiowave.core.model.TitleStabilizer
import java.time.Instant
import java.time.ZoneId

/** What is audible right now. */
internal data class Heard(
    val stationUuid: String,
    val stationName: String,
    val song: Song? = null,
) {
    data class Song(val artist: String, val title: String)
}

/**
 * Adds up listening time per station and local day, and song plays. Durations come from the
 * monotonic [elapsedMs]; [wallMs] and [zone] are only asked for the day. [update] is called at
 * least once a minute while listening, so a clock or time-zone change can misplace at most
 * that minute, never add or lose time. Not thread-safe.
 */
internal class ListeningTracker(
    private val elapsedMs: () -> Long,
    private val wallMs: () -> Long,
    private val zone: () -> ZoneId,
) {
    private class SongRun(val key: String, var heardMs: Long, var lastHeardAt: Long, var counted: Boolean)

    private var current: Heard? = null
    private var countedUntil = 0L
    private var songRun: SongRun? = null
    private val times = LinkedHashMap<Pair<Long, String>, ListeningBatch.StationDay>()
    private val songs = mutableListOf<ListeningBatch.SongDay>()

    /** Counts the time since the last call for what was audible until now, then switches to [heard]. */
    fun update(heard: Heard?) {
        val now = elapsedMs()
        val duration = now - countedUntil
        current?.takeIf { duration > 0 }?.let { previous ->
            val wall = wallMs()
            val zoneNow = zone()
            ListeningCalendar.splitByDay(wall, duration, zoneNow).forEach { (day, share) ->
                val key = day to previous.stationUuid
                val soFar = times[key]?.listenedMs ?: 0L
                times[key] = ListeningBatch.StationDay(day, previous.stationUuid, previous.stationName, soFar + share)
            }
            previous.song?.let { song ->
                countSong(song, now, duration) { Instant.ofEpochMilli(wall).atZone(zoneNow).toLocalDate().toEpochDay() }
            }
        }
        current = heard
        countedUntil = now
    }

    /** A play counts once, after [MIN_SONG_MS]; a short pause or dropped title does not start a new one. */
    private fun countSong(song: Heard.Song, now: Long, duration: Long, today: () -> Long) {
        val key = TitleStabilizer.comparisonKey(song.artist) + "\n" + TitleStabilizer.comparisonKey(song.title)
        val startedAt = now - duration
        val run = songRun?.takeIf { it.key == key && startedAt - it.lastHeardAt < SAME_PLAY_GAP_MS }
            ?: SongRun(key, heardMs = 0L, lastHeardAt = startedAt, counted = false).also { songRun = it }
        run.heardMs += duration
        run.lastHeardAt = now
        if (!run.counted && run.heardMs >= MIN_SONG_MS) {
            run.counted = true
            songs += ListeningBatch.SongDay(today(), song.artist, song.title, plays = 1)
        }
    }

    /** Everything counted since the last [markSaved]. */
    fun unsaved(): ListeningBatch = ListeningBatch(times.values.toList(), songs.toList())

    fun markSaved() {
        times.clear()
        songs.clear()
    }

    /** Forgets everything counted so far; what is playing counts from now on. */
    fun reset() {
        markSaved()
        songRun = null
        countedUntil = elapsedMs()
    }

    internal companion object {
        const val MIN_SONG_MS = 30_000L
        const val SAME_PLAY_GAP_MS = 15 * 60_000L
    }
}
