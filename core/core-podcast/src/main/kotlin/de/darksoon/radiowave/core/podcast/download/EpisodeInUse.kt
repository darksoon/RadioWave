// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The episode loaded in the podcast player, playing or paused. The player claims it before it
 * looks for the downloaded file, and the cleanup deletes only while nobody can claim one: a file
 * never disappears between "it is there" and playing it.
 */
class EpisodeInUse {
    private val mutex = Mutex()
    private val _id = MutableStateFlow<Long?>(null)
    val id: StateFlow<Long?> = _id.asStateFlow()

    /** Returns once no cleanup is running any more; [episodeId] is safe from the next one. */
    suspend fun claim(episodeId: Long) = mutex.withLock { _id.value = episodeId }

    /** For an episode that plays already (started by a media button). */
    fun mark(episodeId: Long) {
        _id.value = episodeId
    }

    /** [episodeId] played to its end or was unloaded. */
    fun release(episodeId: Long) {
        _id.compareAndSet(episodeId, null)
    }

    suspend fun <T> whileNobodyClaims(block: suspend (inUse: Long?) -> T): T =
        mutex.withLock { block(_id.value) }
}
