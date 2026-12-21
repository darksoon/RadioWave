// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.data.FeedMetadataListener
import de.darksoon.radiowave.core.podcast.feed.ParsedFeed
import de.darksoon.radiowave.core.podcast.feed.PodrollItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** What the feeds of one followed podcast say about related shows. Stored only on the device. */
@Serializable
data class PodcastSignals(
    /** Top-level Apple genre ids of the feed's `itunes:category` elements. */
    val feedGenreIds: List<Int> = emptyList(),
    /** The publisher's own recommendations (`podcast:podroll`). */
    val podroll: List<StoredPodrollItem> = emptyList(),
    /** Apple's id of the show, when it was followed from the search or the charts. */
    val appleId: Long? = null,
    /** Apple's top-level genre of the show, when it was followed from the search or the charts. */
    val appleGenreId: Int? = null,
) {
    /** Every known genre of the show, feed genres first. */
    val genreIds: List<Int> get() = (feedGenreIds + listOfNotNull(appleGenreId)).distinct()
}

@Serializable
data class StoredPodrollItem(val feedUrl: String, val feedGuid: String? = null)

/**
 * Genres and podroll entries of followed podcasts, taken from feeds the app loads anyway
 * (follow and refresh). This is the only input of "Suggested for you"; it never leaves the
 * device. A small JSON file instead of new database columns: the data is rebuilt by the next
 * refresh, so losing it costs nothing. Readers only look up ids of podcasts that are followed,
 * so an entry left behind (unfollowed while the app was killed) is harmless.
 */
class PodcastSignalsStore internal constructor(
    private val store: JsonFileStore<Map<Long, PodcastSignals>>,
) : FeedMetadataListener {

    constructor(file: File, json: Json) : this(
        JsonFileStore(file, MapSerializer(Long.serializer(), PodcastSignals.serializer()), json),
    )

    private val mutex = Mutex()
    private var cache: Map<Long, PodcastSignals>? = null
    private val _signals = MutableStateFlow<Map<Long, PodcastSignals>?>(null)

    /** null until the file was read the first time (call [load]). */
    val signals: StateFlow<Map<Long, PodcastSignals>?> = _signals.asStateFlow()

    suspend fun load(): Map<Long, PodcastSignals> = mutex.withLock { loadLocked() }

    override suspend fun onFeedParsed(podcastId: Long, feed: ParsedFeed, newSubscription: Boolean) {
        val genres = feed.categories.mapNotNull { PodcastGenre.fromCategoryName(it)?.appleId }.distinct()
        val podroll = feed.podroll.map { it.toStored() }
        // Database ids can be reused after an unfollow: a new subscription starts clean.
        edit(podcastId) { old -> (if (newSubscription) PodcastSignals() else old).copy(feedGenreIds = genres, podroll = podroll) }
    }

    override suspend fun hasMetadata(podcastId: Long): Boolean = mutex.withLock { podcastId in loadLocked() }

    override suspend fun onUnsubscribed(podcastId: Long) {
        mutex.withLock {
            val current = loadLocked()
            if (podcastId in current) save(current - podcastId)
        }
    }

    /** Followed from Apple's search or charts: remember its id (to hide it from charts) and genre. */
    suspend fun rememberAppleEntry(podcastId: Long, appleId: Long, genreId: Int?) {
        edit(podcastId) { signals ->
            signals.copy(
                appleId = appleId.takeIf { it > 0 } ?: signals.appleId,
                appleGenreId = PodcastGenre.fromAppleId(genreId)?.appleId ?: signals.appleGenreId,
            )
        }
    }

    private suspend fun edit(podcastId: Long, change: (PodcastSignals) -> PodcastSignals) {
        mutex.withLock {
            val current = loadLocked()
            val before = current[podcastId] ?: PodcastSignals()
            val after = change(before)
            // Also store an empty entry: it marks the feed as read (see hasMetadata).
            if (after != before || podcastId !in current) save(current + (podcastId to after))
        }
    }

    private suspend fun loadLocked(): Map<Long, PodcastSignals> {
        cache?.let { return it }
        val loaded = withContext(Dispatchers.IO) { store.read() }.orEmpty()
        cache = loaded
        _signals.value = loaded
        return loaded
    }

    private suspend fun save(value: Map<Long, PodcastSignals>) {
        cache = value
        _signals.value = value
        withContext(Dispatchers.IO) { store.write(value) }
    }

    private fun PodrollItem.toStored() = StoredPodrollItem(feedUrl = feedUrl, feedGuid = feedGuid)
}
