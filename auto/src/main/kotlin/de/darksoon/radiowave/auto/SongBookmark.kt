// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.TrackInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** A song the bookmark button can save. [id] is the [SavedTrack.id] it has in the saved songs. */
internal data class BookmarkSong(
    val id: String,
    val title: String,
    val artist: String?,
    val stationName: String,
)

/** The bookmark button's state: the song it belongs to and whether that song is already saved. */
internal data class SongBookmark(val song: BookmarkSong, val saved: Boolean) {

    companion object {
        /**
         * The song that is on, or null: no title, only the station name or a slogan naming the
         * station (the same rule as the song history, see [TrackInfo.fromMetadata]).
         */
        fun songOf(state: PlayerState): BookmarkSong? {
            val station = state.currentStation ?: return null
            val meta = state.metadata ?: return null
            // A song the phone recognized itself is a real song here.
            if (!RecognizedTitlePolicy.hasStationTitle(meta.copy(isRecognized = false), station.name)) return null
            // The same raw fields as the player's "Save song" button, so both agree on the id.
            val title = meta.title ?: return null
            val id = SavedTracksRepository.idOf(title, meta.artist) ?: return null
            return BookmarkSong(id = id, title = title, artist = meta.artist, stationName = station.name)
        }

        /**
         * One value per real change: buffering, play time and cover updates of the player and
         * other saved songs cause none. Null while no song is on or the saved songs can't be read
         * ([savedTracks] is null then).
         */
        fun changes(states: Flow<PlayerState>, savedTracks: Flow<List<SavedTrack>?>): Flow<SongBookmark?> {
            val songs = states
                .distinctUntilChanged { old, new ->
                    old.currentStation?.name == new.currentStation?.name &&
                        old.metadata?.title == new.metadata?.title &&
                        old.metadata?.artist == new.metadata?.artist
                }
                .map { songOf(it) }
            val savedIds = savedTracks
                .map<List<SavedTrack>?, Set<String>?> { tracks -> tracks?.mapTo(HashSet()) { it.id } }
                .catch { emit(null) }
            return combine(songs, savedIds) { song, ids ->
                if (song == null || ids == null) null else SongBookmark(song, saved = song.id in ids)
            }.distinctUntilChanged()
        }
    }
}

/**
 * What a tap on the bookmark means. The button carries its song and the wanted result, so a title
 * change right at the tap still hits the song the button was shown for, and the same tap
 * delivered twice does not undo itself.
 */
internal data class SongBookmarkTap(val song: BookmarkSong, val save: Boolean) {

    fun toBundle(): Bundle = Bundle().apply {
        putString(KEY_TITLE, song.title)
        putString(KEY_ARTIST, song.artist)
        putString(KEY_STATION, song.stationName)
        putBoolean(KEY_SAVE, save)
    }

    companion object {
        private const val KEY_TITLE = "de.darksoon.radiowave.auto.song.TITLE"
        private const val KEY_ARTIST = "de.darksoon.radiowave.auto.song.ARTIST"
        private const val KEY_STATION = "de.darksoon.radiowave.auto.song.STATION"
        private const val KEY_SAVE = "de.darksoon.radiowave.auto.song.SAVE"

        fun on(bookmark: SongBookmark) = SongBookmarkTap(bookmark.song, save = !bookmark.saved)

        /** Null when the controller sent the command without the button's extras. */
        fun from(extras: Bundle): SongBookmarkTap? {
            if (!extras.containsKey(KEY_SAVE)) return null
            val title = extras.getString(KEY_TITLE) ?: return null
            val artist = extras.getString(KEY_ARTIST)
            val id = SavedTracksRepository.idOf(title, artist) ?: return null
            return SongBookmarkTap(
                song = BookmarkSong(id, title, artist, extras.getString(KEY_STATION).orEmpty()),
                save = extras.getBoolean(KEY_SAVE),
            )
        }
    }
}

/**
 * Accidental double tap: the button may already have changed when the second tap arrives, which
 * would then undo the first. The opposite wish for the same song counts only after [windowMs].
 */
internal class SongBookmarkDoubleTapGuard(
    private val nowMs: () -> Long,
    private val windowMs: Long = 700L,
) {
    private var last: SongBookmarkTap? = null
    private var lastAtMs = 0L

    fun accept(tap: SongBookmarkTap): Boolean {
        val now = nowMs()
        val previous = last
        if (previous != null && previous.song.id == tap.song.id && previous.save != tap.save &&
            now - lastAtMs < windowMs
        ) {
            return false
        }
        last = tap
        lastAtMs = now
        return true
    }
}

@UnstableApi
internal object SongBookmarkButton {
    const val ACTION = "de.darksoon.radiowave.auto.action.TOGGLE_SAVED_SONG"

    /** For the permitted commands on connect; Media3 compares only the action, not the extras. */
    val COMMAND = SessionCommand(ACTION, Bundle.EMPTY)

    /**
     * Overflow slot: previous and next keep their places. The song is part of the name for screen
     * readers and because Media3 ignores changed extras when it compares buttons: with the same
     * name an older notification would keep the previous song's tap.
     */
    fun build(context: Context, bookmark: SongBookmark): CommandButton {
        val line = TrackInfo.fromMetadata(bookmark.song.artist, bookmark.song.title, stationName = null)?.displayLine
            ?: bookmark.song.title
        return CommandButton.Builder(
            if (bookmark.saved) CommandButton.ICON_BOOKMARK_FILLED else CommandButton.ICON_BOOKMARK_UNFILLED,
        )
            .setSessionCommand(SessionCommand(ACTION, SongBookmarkTap.on(bookmark).toBundle()))
            .setDisplayName(context.getString(if (bookmark.saved) R.string.auto_song_remove else R.string.auto_song_save, line))
            .setEnabled(true)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
    }
}
