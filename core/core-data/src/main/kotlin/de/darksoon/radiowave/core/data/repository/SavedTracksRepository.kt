// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.model.SavedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

// Separate file from "settings" so clearing settings never touches the bookmarks.
internal val Context.savedTracksStore by preferencesDataStore(
    name = "saved_tracks",
    corruptionHandler = BrokenDataStores.markUnreadable("saved_tracks", SavedTracksRepository.KEY),
)

/** What became of a song the user wanted to save. */
enum class SaveSongResult {
    SAVED,

    /** The list holds [SavedTracksRepository.MAX_TRACKS] songs; nothing was changed. */
    LIST_FULL,

    /** Blank title, nothing to save. */
    NO_TITLE,
}

/** The saved songs as part of the favorites backup, see [FavoriteRepository.exportFavorites]. */
interface SavedTracksBackup {
    /** All saved songs, newest first. Throws if they can't be read. */
    suspend fun allTracks(): List<SavedTrack>

    /** Adds the songs of a backup to the list; songs that are already saved stay as they are. */
    suspend fun merge(tracks: List<SavedTrack>): MergeResult

    /** [notAdded]: valid songs that no longer fit into the list. */
    data class MergeResult(val added: Int, val notAdded: Int)
}

/**
 * Local song bookmarks ("Gemerkte Titel"): at most [MAX_TRACKS] entries, newest first,
 * stored as one JSON array in a Preferences DataStore. Nothing leaves the device.
 *
 * Every change rewrites the whole array (about 200 bytes per song), so decoding and encoding
 * never run on the caller's (main) thread.
 */
@Singleton
class SavedTracksRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : SavedTracksBackup {
    private val key = KEY
    private val json = Json { ignoreUnknownKeys = true }

    private val serializer = ListSerializer(SavedTrack.serializer())

    // Fair: changes are applied in the order they were asked for, although they leave the thread.
    private val changes = Mutex()

    /**
     * Newest first; a failure when the stored JSON can't be decoded. The flow goes on after a
     * failure, so everyone sees the list again after [clear].
     */
    val results: Flow<Result<List<SavedTrack>>> = context.savedTracksStore.data
        .map { prefs -> runCatching { decode(prefs[key]) } }
        .flowOn(Dispatchers.Default)

    /** Newest first. Throws (through the flow) when the stored JSON can't be decoded. */
    val tracks: Flow<List<SavedTrack>> = results.map { it.getOrThrow() }

    /**
     * Bookmarks the given ICY title/artist. A blank title is ignored. Saving a song that is
     * already bookmarked moves it to the top (with the new station and timestamp). A full list
     * never loses an older song: the new one is refused with [SaveSongResult.LIST_FULL].
     */
    suspend fun save(title: String, artist: String?, stationName: String): SaveSongResult {
        val now = System.currentTimeMillis()
        val track = buildTrack(title, artist, stationName, now) ?: return SaveSongResult.NO_TITLE
        var result = SaveSongResult.SAVED
        change { existing ->
            val others = existing.filterNot { it.id == track.id }
            if (others.size >= MAX_TRACKS) {
                result = SaveSongResult.LIST_FULL
                null
            } else {
                result = SaveSongResult.SAVED
                listOf(track) + others
            }
        }
        return result
    }

    suspend fun remove(id: String) {
        change { existing -> existing.filterNot { it.id == id } }
    }

    /** Deletes all songs, also a list that can't be read any more. */
    suspend fun clear() {
        changes.withLock { context.savedTracksStore.edit { prefs -> prefs.remove(key) } }
    }

    override suspend fun allTracks(): List<SavedTrack> = tracks.first()

    override suspend fun merge(tracks: List<SavedTrack>): SavedTracksBackup.MergeResult {
        val now = System.currentTimeMillis()
        var result = SavedTracksBackup.MergeResult(added = 0, notAdded = 0)
        change { existing ->
            val merged = mergeTracks(existing, tracks, now)
            result = merged.result
            merged.tracks.takeIf { merged.result.added > 0 }
        }
        return result
    }

    /** Replaces the whole list with the songs of a backup; [SavedTracksBackup.MergeResult.notAdded] did not fit. */
    suspend fun replaceAll(tracks: List<SavedTrack>): SavedTracksBackup.MergeResult {
        val merged = mergeTracks(emptyList(), tracks, System.currentTimeMillis())
        change { merged.tracks }
        return merged.result
    }

    /** Turns the list into what [transform] makes of it, in one step. Returns what was there and what is now. */
    suspend fun update(transform: (List<SavedTrack>) -> List<SavedTrack>): Pair<List<SavedTrack>, List<SavedTrack>> {
        var result = emptyList<SavedTrack>() to emptyList<SavedTrack>()
        change { existing ->
            val updated = mergeTracks(emptyList(), transform(existing), System.currentTimeMillis()).tracks
            result = existing to updated
            updated
        }
        return result
    }

    /**
     * A number that stays the same as long as this file exists. A damaged one that was started
     * anew is empty, which must not look as if the user had deleted everything.
     */
    suspend fun syncMark(): Int = BrokenDataStores.mark(context.savedTracksStore)

    /** [transform] returns the new list, or null to leave everything as it is. */
    private suspend fun change(transform: (List<SavedTrack>) -> List<SavedTrack>?) {
        changes.withLock {
            withContext(Dispatchers.Default) {
                context.savedTracksStore.edit { prefs ->
                    transform(decode(prefs[key]))?.let { prefs[key] = json.encodeToString(serializer, it) }
                }
            }
        }
    }

    private fun decode(raw: String?): List<SavedTrack> =
        raw?.let { json.decodeFromString(serializer, it) } ?: emptyList()

    companion object {
        const val MAX_TRACKS = 2_000
        internal val KEY = stringPreferencesKey("bookmarks_v1")
        private const val MAX_TITLE_LENGTH = 240
        private const val MAX_TEXT_LENGTH = 160

        internal class Merged(val tracks: List<SavedTrack>, val result: SavedTracksBackup.MergeResult)

        /**
         * [existing] stays complete; new songs of [incoming] fill the free places, newest first.
         * A backup is a foreign file: texts are cleaned and ids computed like for a new song.
         */
        internal fun mergeTracks(existing: List<SavedTrack>, incoming: List<SavedTrack>, now: Long): Merged {
            val known = existing.mapTo(HashSet()) { it.id }
            val fresh = incoming
                .mapNotNull { buildTrack(it.title, it.artist, it.stationName, it.savedAt.coerceIn(0L, now)) }
                .sortedByDescending { it.savedAt }
                .distinctBy { it.id }
                .filterNot { it.id in known }
            val added = fresh.take((MAX_TRACKS - existing.size).coerceAtLeast(0))
            return Merged(
                tracks = (existing + added).sortedByDescending { it.savedAt },
                result = SavedTracksBackup.MergeResult(added = added.size, notAdded = fresh.size - added.size),
            )
        }

        /** The [SavedTrack.id] this song has (or would get) in the list; null when [title] is blank. */
        fun idOf(title: String, artist: String?): String? =
            buildTrack(title, artist, stationName = "", savedAt = 0L)?.id

        /** Null when [title] is blank after cleaning. */
        internal fun buildTrack(title: String, artist: String?, stationName: String, savedAt: Long): SavedTrack? {
            val cleanTitle = clean(title, MAX_TITLE_LENGTH).takeUnless { it.isBlank() } ?: return null
            val cleanArtist = clean(artist ?: "", MAX_TEXT_LENGTH).takeUnless { it.isBlank() }
            val idSource = clean(cleanArtist ?: "", MAX_TEXT_LENGTH).lowercase(Locale.ROOT) +
                "\u0000" + clean(cleanTitle, MAX_TITLE_LENGTH).lowercase(Locale.ROOT)
            val digest = MessageDigest.getInstance("SHA-256").digest(idSource.toByteArray(Charsets.UTF_8))
            return SavedTrack(
                id = digest.joinToString("") { "%02x".format(it) },
                title = cleanTitle,
                artist = cleanArtist,
                stationName = clean(stationName, MAX_TEXT_LENGTH),
                savedAt = savedAt,
            )
        }

        /** Drops control characters (ICY garbage), trims and caps the length. */
        private fun clean(value: String, maxLength: Int): String =
            value.filterNot { Character.isISOControl(it) }.trim().take(maxLength)
    }
}
