// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import android.content.Context
import androidx.core.content.edit
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.model.QueuedEpisode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * "Up next": the episodes that play after the current one, stored in the podcast database. The
 * episode in the player is not part of it: loading an episode takes it out of the list
 * (PodcastPlayer), whether it was its turn or the user picked it.
 */
class EpisodeQueue(context: Context, private val dao: PodcastDao) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _autoContinue = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CONTINUE, true))

    /** Start the next episode when one has played to its end. */
    val autoContinue: StateFlow<Boolean> = _autoContinue.asStateFlow()

    // Every change reads the list, changes it and writes it back.
    private val changes = Mutex()

    val episodes: Flow<List<QueuedEpisode>> = dao.observeQueue().map { rows ->
        rows.map { row ->
            val episode = row.item.toModel()
            QueuedEpisode(episode, row.podcastTitle, episode.artworkUrl ?: row.podcastArtworkUrl)
        }
    }

    val episodeIds: Flow<List<Long>> = dao.observeQueueIds().distinctUntilChanged()

    fun setAutoContinue(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_CONTINUE, enabled) }
        _autoContinue.value = enabled
    }

    suspend fun firstId(): Long? = dao.getQueueIds().firstOrNull()

    /** Puts [episodeId] first; moves it there if it is in the list already. False: the list is full. */
    suspend fun addFirst(episodeId: Long): Boolean = changes.withLock {
        val others = dao.getQueueIds() - episodeId
        if (others.size >= MAX_EPISODES) return@withLock false
        dao.replaceQueue(listOf(episodeId) + others)
        true
    }

    /** Puts [episodeId] last; one already in the list keeps its place. False: the list is full. */
    suspend fun addLast(episodeId: Long): Boolean = changes.withLock {
        val ids = dao.getQueueIds()
        when {
            episodeId in ids -> true
            ids.size >= MAX_EPISODES -> false
            else -> {
                dao.replaceQueue(ids + episodeId)
                true
            }
        }
    }

    suspend fun remove(episodeId: Long) = change { ids -> ids - episodeId }

    suspend fun moveUp(episodeId: Long) = move(episodeId, -1)

    suspend fun moveDown(episodeId: Long) = move(episodeId, +1)

    suspend fun clear() = change { emptyList() }

    private suspend fun move(episodeId: Long, by: Int) = change { ids ->
        val from = ids.indexOf(episodeId)
        val to = from + by
        if (from < 0 || to !in ids.indices) ids else ids.toMutableList().apply { add(to, removeAt(from)) }
    }

    private suspend fun change(transform: (List<Long>) -> List<Long>) = changes.withLock {
        val ids = dao.getQueueIds()
        val changed = transform(ids)
        if (changed != ids) dao.replaceQueue(changed)
    }

    companion object {
        /** Far more than anyone lines up; keeps the list and a backup file small. */
        const val MAX_EPISODES = 500
        private const val PREFS_NAME = "podcast_queue"
        private const val KEY_AUTO_CONTINUE = "auto_continue"
    }
}
