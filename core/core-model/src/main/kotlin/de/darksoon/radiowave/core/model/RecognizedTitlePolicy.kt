// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/** A song the phone recognised on its own (Pixel "Now Playing"), held in memory only. */
data class RecognizedTrack(
    val title: String,
    val artist: String,
    /** `SystemClock.elapsedRealtime()` of the (latest) notification for this song. */
    val recognizedAtMs: Long,
)

/**
 * Decides when a recognised song may stand in for the station's own title.
 *
 * The station always wins: a recognised song is only shown while a station is playing, the
 * station has sent no usable title for [STREAM_QUIET_MS], and the song was recognised after
 * this station started (so a song heard before tuning in never lands on it). A recognised
 * song is dropped again after [MAX_AGE_MS] without a new notification, or when the source
 * goes away (opt-in turned off). The station's next own title replaces it at once — the
 * player's normal title path does that; this policy only takes the "recognised" mark off.
 */
object RecognizedTitlePolicy {

    /** No usable station title for this long before a recognised one may be shown. */
    const val STREAM_QUIET_MS = 60_000L

    /** A recognised song older than this is considered over (longer than most songs). */
    const val MAX_AGE_MS = 6 * 60_000L

    sealed interface Decision {
        /** Nothing to do until the player state or the recognised song changes. */
        data object None : Decision

        /** Nothing now; ask again at [atMs]. */
        data class RecheckAt(val atMs: Long) : Decision

        /** Show [track] as the current song (marked as recognised). */
        data class Show(val track: RecognizedTrack) : Decision

        /** Remove the recognised song that is showing. */
        data object Clear : Decision

        /** The station's own title replaced the recognised one: drop the mark only. */
        data object Unmark : Decision
    }

    /**
     * @param shown the recognised song this policy showed last, null if none.
     * @param stationSinceMs when the current station started (or playback resumed after a pause).
     * @param lastStreamTitleAtMs the last moment the station's own usable title was showing.
     */
    fun decide(
        state: PlayerState,
        track: RecognizedTrack?,
        shown: RecognizedTrack?,
        stationSinceMs: Long?,
        lastStreamTitleAtMs: Long?,
        nowMs: Long,
    ): Decision {
        val station = state.currentStation ?: return Decision.None
        val meta = state.metadata
        val showingRecognized = meta?.isRecognized == true
        if (showingRecognized) {
            // The station's title path writes over our fields but keeps the flag (it copies the
            // previous metadata): an ICY raw title or other song means the station took over.
            val stillOurs = meta!!.rawTitle == null && shown != null &&
                meta.title == shown.title && meta.artist == shown.artist
            if (!stillOurs) return Decision.Unmark
        } else if (hasStationTitle(meta, station.name)) {
            return Decision.None
        }

        if (track == null) return if (showingRecognized) Decision.Clear else Decision.None
        val age = nowMs - track.recognizedAtMs
        if (age > MAX_AGE_MS) return if (showingRecognized) Decision.Clear else Decision.None
        val expiresAt = track.recognizedAtMs + MAX_AGE_MS + 1

        if (showingRecognized && meta!!.title == track.title && meta.artist == track.artist) {
            return Decision.RecheckAt(expiresAt)
        }
        if (!state.isPlaying) return Decision.None
        if (stationSinceMs == null || track.recognizedAtMs < stationSinceMs) {
            return if (showingRecognized) Decision.RecheckAt(expiresAt) else Decision.None
        }
        if (lastStreamTitleAtMs != null && nowMs - lastStreamTitleAtMs < STREAM_QUIET_MS) {
            return Decision.RecheckAt(lastStreamTitleAtMs + STREAM_QUIET_MS)
        }
        return Decision.Show(track)
    }

    /**
     * True when [meta] carries a real song title the station sent (not recognised). Bare
     * station names and slogans naming the station ("Radio XY - die besten Hits") don't
     * count, the same rule the song history uses.
     */
    fun hasStationTitle(meta: StreamMetadata?, stationName: String): Boolean {
        if (meta == null || meta.isRecognized) return false
        val track = TrackInfo.fromMetadata(meta, stationName) ?: return false
        if (meta.artist?.let { TitleStabilizer.mentionsStationName(it, stationName) } == true) return false
        if (track.artist == null && TitleStabilizer.mentionsStationName(track.title, stationName)) return false
        return true
    }

    /** The metadata after [decision]; unchanged for [Decision.None]/[Decision.RecheckAt]. */
    fun applyTo(meta: StreamMetadata?, decision: Decision): StreamMetadata? = when (decision) {
        is Decision.Show -> (meta ?: StreamMetadata()).copy(
            title = decision.track.title,
            artist = decision.track.artist,
            rawTitle = null,
            // The previous song's cover is stale; the cover lookup may find the new one.
            albumArtUrl = null,
            isRecognized = true,
        )
        Decision.Clear -> meta?.copy(title = null, artist = null, rawTitle = null, albumArtUrl = null, isRecognized = false)
        Decision.Unmark -> meta?.copy(isRecognized = false)
        Decision.None, is Decision.RecheckAt -> meta
    }
}
