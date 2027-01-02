// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import android.database.sqlite.SQLiteConstraintException
import de.darksoon.radiowave.core.podcast.chapters.ChapterCodec
import de.darksoon.radiowave.core.podcast.db.EpisodeStateEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeWithState
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.db.PodcastWithUnplayed
import de.darksoon.radiowave.core.podcast.db.feedFields
import de.darksoon.radiowave.core.podcast.feed.FeedFetchResult
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import de.darksoon.radiowave.core.podcast.feed.FeedParseException
import de.darksoon.radiowave.core.podcast.feed.ParsedFeed
import de.darksoon.radiowave.core.podcast.feed.RssParser
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.EpisodeTeaser
import de.darksoon.radiowave.core.podcast.model.EpisodeDownload
import de.darksoon.radiowave.core.podcast.model.Podcast
import de.darksoon.radiowave.core.podcast.opml.Opml
import de.darksoon.radiowave.core.podcast.opml.OpmlEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Why adding or refreshing a feed failed (mapped to a message in the UI). */
enum class FeedError { INVALID_URL, NETWORK, HTTP, NOT_A_FEED, TOO_LARGE }

sealed interface SubscribeResult {
    data class Subscribed(val podcastId: Long) : SubscribeResult
    data class AlreadySubscribed(val podcastId: Long) : SubscribeResult
    data class Failed(val error: FeedError, val httpCode: Int? = null) : SubscribeResult
}

/** A feed loaded for a preview: kept in memory only, until followed or dismissed. */
class FeedPreview(
    /** The address as asked for (normalised). */
    val requestedUrl: String,
    internal val fetched: FeedFetchResult.Success,
    val feed: ParsedFeed,
)

sealed interface PreviewResult {
    class Loaded(val preview: FeedPreview) : PreviewResult
    data class Failed(val error: FeedError, val httpCode: Int? = null) : PreviewResult
}

data class RefreshSummary(val refreshed: Int, val failed: Int)

data class OpmlImportResult(val added: Int, val alreadySubscribed: Int, val failed: Int)

/** Told about episodes a refresh found for the first time (auto-download). */
fun interface NewEpisodesListener {
    suspend fun onNewEpisodes(podcastId: Long, episodeIds: List<Long>)
}

/**
 * Told about every feed the repository parsed for a followed podcast (follow and refresh),
 * and about unfollowing. Feeds the local "Suggested for you" (genres, podroll).
 */
interface FeedMetadataListener {
    /** [newSubscription]: just followed, so anything stored under this id before is stale. */
    suspend fun onFeedParsed(podcastId: Long, feed: ParsedFeed, newSubscription: Boolean)
    suspend fun onUnsubscribed(podcastId: Long)

    /**
     * False when nothing was recorded for the podcast yet (followed before this existed): the
     * next refresh on an unmetered connection loads the feed once without validators, since a
     * 304 has no body.
     */
    suspend fun hasMetadata(podcastId: Long): Boolean = true
}

/**
 * Subscriptions, episodes and listening progress. Everything is stored only on the device
 * (PodcastDatabase); feeds are fetched directly from their publishers.
 */
class PodcastRepository(
    private val dao: PodcastDao,
    private val fetcher: FeedFetcher,
    private val parser: RssParser = RssParser(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val newEpisodesListener: NewEpisodesListener? = null,
    private val metadataListener: FeedMetadataListener? = null,
    /** The one-time full reload for [FeedMetadataListener.hasMetadata] waits for Wi-Fi/Ethernet. */
    private val isUnmetered: () -> Boolean = { true },
) {
    // One refresh at a time per process: a pull-to-refresh during an OPML import must not
    // merge the same feed twice in parallel.
    private val refreshMutex = Mutex()

    fun observePodcasts(): Flow<List<Podcast>> = dao.observePodcasts().map { list -> list.map { it.toModel() } }

    fun observePodcast(id: Long): Flow<Podcast?> = dao.observePodcast(id).map { it?.toModel(unplayed = 0) }

    fun observeEpisodes(podcastId: Long): Flow<List<Episode>> =
        dao.observeEpisodes(podcastId).map { list -> list.map { it.toModel() } }

    fun observeEpisode(episodeId: Long): Flow<Episode?> = dao.observeEpisode(episodeId).map { it?.toModel() }

    suspend fun getEpisode(episodeId: Long): Episode? = dao.getEpisode(episodeId)?.toModel()

    suspend fun getPodcast(id: Long): Podcast? = dao.getPodcast(id)?.toModel(unplayed = 0)

    /** All subscriptions, alphabetically (Android Auto). */
    suspend fun getPodcasts(): List<Podcast> = dao.getPodcasts().map { it.toModel(unplayed = 0) }

    /** Newest [limit] episodes of a podcast (Android Auto). */
    suspend fun getLatestEpisodes(podcastId: Long, limit: Int): List<Episode> =
        dao.getLatestEpisodes(podcastId, limit).map { it.toModel() }

    /** Started, unfinished episodes of every podcast, most recent first ("Continue listening"). */
    suspend fun getInProgressEpisodes(limit: Int): List<Episode> =
        dao.getInProgressEpisodes(limit).map { it.toModel() }

    /** Started, unfinished episodes heard since [sinceMs]; only what is stored, no refresh. */
    fun observeStartedEpisodes(sinceMs: Long, limit: Int): Flow<List<EpisodeTeaser>> =
        dao.observeStartedEpisodes(sinceMs, limit)

    /** The latest unheard episode of each podcast since [sinceMs]; only what is stored, no refresh. */
    fun observeNewEpisodes(sinceMs: Long, limit: Int): Flow<List<EpisodeTeaser>> =
        dao.observeNewEpisodes(sinceMs, limit)

    /** Fetches and parses [input] (a feed link as typed/pasted) and subscribes to it. */
    suspend fun subscribe(input: String): SubscribeResult {
        val url = FeedUrls.normalize(input) ?: return SubscribeResult.Failed(FeedError.INVALID_URL)
        dao.getPodcastByFeedUrl(url)?.let { return SubscribeResult.AlreadySubscribed(it.id) }
        return subscribeUrl(url)
    }

    /** Network and parsing run unlocked (OPML imports fetch in parallel); storing is locked. */
    private suspend fun subscribeUrl(url: String): SubscribeResult {
        val fetched = when (val result = fetchForSubscribe(url)) {
            is FetchOutcome.Loaded -> result.fetched
            is FetchOutcome.Failed -> return result.failure
        }
        return subscribeFetched(url, fetched)
    }

    /**
     * Loads and parses [input] for a preview, in memory only — nothing is stored. Pass the
     * result to [subscribePreview] to follow without loading the feed again.
     */
    suspend fun loadPreview(input: String): PreviewResult {
        val url = FeedUrls.normalize(input) ?: return PreviewResult.Failed(FeedError.INVALID_URL)
        val fetched = when (val result = fetchForSubscribe(url)) {
            is FetchOutcome.Loaded -> result.fetched
            is FetchOutcome.Failed -> return PreviewResult.Failed(result.failure.error, result.failure.httpCode)
        }
        val feed = parse(fetched) ?: return PreviewResult.Failed(FeedError.NOT_A_FEED)
        return PreviewResult.Loaded(FeedPreview(url, fetched, feed))
    }

    /** Follows a previewed feed with the copy loaded for the preview. */
    suspend fun subscribePreview(preview: FeedPreview): SubscribeResult {
        dao.getPodcastByFeedUrl(preview.requestedUrl)?.let { return SubscribeResult.AlreadySubscribed(it.id) }
        return subscribeParsed(preview.requestedUrl, preview.fetched, preview.feed)
    }

    private suspend fun subscribeFetched(url: String, fetched: FeedFetchResult.Success): SubscribeResult {
        val feed = parse(fetched) ?: return SubscribeResult.Failed(FeedError.NOT_A_FEED)
        return subscribeParsed(url, fetched, feed)
    }

    private suspend fun subscribeParsed(url: String, fetched: FeedFetchResult.Success, feed: ParsedFeed): SubscribeResult {
        // Redirect targets: a feed reached through 301/308 is stored under its new address.
        val storedUrl = listOfNotNull(feed.newFeedUrl, fetched.finalUrl.takeIf { fetched.permanentlyMoved })
            .firstOrNull { !isSchemeDowngrade(url, it) } ?: url
        val result = refreshMutex.withLock { storeSubscription(storedUrl, feed, fetched) }
        if (result is SubscribeResult.Subscribed) {
            notifyMetadata { onFeedParsed(result.podcastId, feed, newSubscription = true) }
        }
        return result
    }

    private sealed interface FetchOutcome {
        class Loaded(val fetched: FeedFetchResult.Success) : FetchOutcome
        class Failed(val failure: SubscribeResult.Failed) : FetchOutcome
    }

    private suspend fun fetchForSubscribe(url: String): FetchOutcome = when (val result = fetcher.fetch(url)) {
        is FeedFetchResult.Success -> FetchOutcome.Loaded(result)
        is FeedFetchResult.HttpError -> FetchOutcome.Failed(SubscribeResult.Failed(FeedError.HTTP, result.code))
        is FeedFetchResult.NetworkError -> FetchOutcome.Failed(SubscribeResult.Failed(FeedError.NETWORK))
        FeedFetchResult.TooLarge -> FetchOutcome.Failed(SubscribeResult.Failed(FeedError.TOO_LARGE))
        // No validators were sent, so a 304 here is a broken server.
        is FeedFetchResult.NotModified -> FetchOutcome.Failed(SubscribeResult.Failed(FeedError.HTTP, 304))
    }

    private suspend fun storeSubscription(storedUrl: String, feed: ParsedFeed, fetched: FeedFetchResult.Success): SubscribeResult {
        dao.getPodcastByFeedUrl(storedUrl)?.let { return SubscribeResult.AlreadySubscribed(it.id) }
        val now = clock()
        val podcastId = try {
            dao.insertPodcastWithEpisodes(
                PodcastEntity(
                    feedUrl = storedUrl,
                    title = feed.title,
                    author = feed.author,
                    description = feed.description,
                    artworkUrl = feed.artworkUrl,
                    websiteUrl = feed.websiteUrl,
                    etag = fetched.etag,
                    lastModified = fetched.lastModified,
                    lastRefreshedAtMs = now,
                    subscribedAtMs = now,
                ),
                episodes = EpisodeMerger.merge(podcastId = 0L, existing = emptyList(), parsed = feed.episodes).inserts,
            )
        } catch (e: SQLiteConstraintException) {
            return dao.getPodcastByFeedUrl(storedUrl)?.let { SubscribeResult.AlreadySubscribed(it.id) }
                ?: SubscribeResult.Failed(FeedError.HTTP)
        }
        return SubscribeResult.Subscribed(podcastId)
    }

    suspend fun unsubscribe(podcastId: Long) {
        dao.deletePodcast(podcastId)
        notifyMetadata { onUnsubscribed(podcastId) }
    }

    /** Refreshes one podcast. Returns null on success, otherwise the reason. */
    suspend fun refresh(podcastId: Long): FeedError? = refreshMutex.withLock { refreshLocked(podcastId) }

    suspend fun refreshAll(): RefreshSummary = refreshMutex.withLock {
        var ok = 0
        var failed = 0
        dao.getPodcasts().forEach { podcast ->
            if (refreshLocked(podcast.id) == null) ok++ else failed++
        }
        RefreshSummary(refreshed = ok, failed = failed)
    }

    private suspend fun refreshLocked(podcastId: Long): FeedError? {
        val podcast = dao.getPodcast(podcastId) ?: return null
        val now = clock()
        // Feeds followed before suggestions existed: load once in full (a 304 has no body to read
        // categories from) — only on an unmetered connection, otherwise conditional as always.
        val conditional = metadataListener == null ||
            runCatchingNonCancel { metadataListener.hasMetadata(podcastId) } != false ||
            !runCatching(isUnmetered).getOrDefault(false)
        val result = if (conditional) {
            fetcher.fetch(podcast.feedUrl, podcast.etag, podcast.lastModified)
        } else {
            fetcher.fetch(podcast.feedUrl)
        }
        return when (result) {
            is FeedFetchResult.NotModified -> {
                dao.updateFeedFields(
                    podcast.feedFields().copy(
                        feedUrl = movedUrl(podcast, result.permanentlyMoved, result.finalUrl, null),
                        lastRefreshedAtMs = now,
                    ),
                )
                null
            }
            is FeedFetchResult.Success -> {
                val feed = parse(result) ?: return FeedError.NOT_A_FEED
                val merge = EpisodeMerger.merge(podcastId, dao.getEpisodeEntities(podcastId), feed.episodes)
                val newIds = dao.applyRefresh(
                    podcast.feedFields().copy(
                        feedUrl = movedUrl(podcast, result.permanentlyMoved, result.finalUrl, feed.newFeedUrl),
                        title = feed.title,
                        author = feed.author,
                        description = feed.description,
                        artworkUrl = feed.artworkUrl ?: podcast.artworkUrl,
                        websiteUrl = feed.websiteUrl ?: podcast.websiteUrl,
                        etag = result.etag,
                        lastModified = result.lastModified,
                        lastRefreshedAtMs = now,
                    ),
                    inserts = merge.inserts,
                    updates = merge.updates,
                )
                // Unfollowed while the feed was loading.
                if (dao.getPodcast(podcastId) == null) return null
                notifyNewEpisodes(podcastId, newIds)
                notifyMetadata { onFeedParsed(podcastId, feed, newSubscription = false) }
                null
            }
            is FeedFetchResult.HttpError -> FeedError.HTTP
            is FeedFetchResult.NetworkError -> FeedError.NETWORK
            FeedFetchResult.TooLarge -> FeedError.TOO_LARGE
        }
    }

    /** New feed URL after a permanent move — unless another subscription already uses it. */
    private suspend fun movedUrl(podcast: PodcastEntity, permanentlyMoved: Boolean, finalUrl: String, newFeedUrl: String?): String {
        // Another device noticed the move while this feed was loading.
        val current = dao.getPodcast(podcast.id)?.feedUrl ?: podcast.feedUrl
        if (current != podcast.feedUrl) return current
        val candidate = listOfNotNull(newFeedUrl, finalUrl.takeIf { permanentlyMoved })
            .firstOrNull { !isSchemeDowngrade(podcast.feedUrl, it) } ?: return podcast.feedUrl
        if (candidate == podcast.feedUrl) return podcast.feedUrl
        val clash = dao.getPodcastByFeedUrl(candidate)
        return if (clash == null || clash.id == podcast.id) candidate else podcast.feedUrl
    }

    private suspend fun parse(result: FeedFetchResult.Success): ParsedFeed? = withContext(Dispatchers.Default) {
        try {
            parser.parse(result.bytes, baseUrl = result.finalUrl)
        } catch (e: FeedParseException) {
            null
        }
    }

    private suspend fun notifyNewEpisodes(podcastId: Long, episodeIds: List<Long>) {
        val listener = newEpisodesListener ?: return
        if (episodeIds.isEmpty()) return
        try {
            listener.onNewEpisodes(podcastId, episodeIds)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Auto-download is a convenience; it must never fail a refresh.
            android.util.Log.w("PodcastRepository", "New-episode handling failed", e)
        }
    }

    private suspend fun <T> runCatchingNonCancel(block: suspend () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun notifyMetadata(block: suspend FeedMetadataListener.() -> Unit) {
        val listener = metadataListener ?: return
        try {
            listener.block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Suggestions are a convenience; they must never fail a follow or refresh.
            android.util.Log.w("PodcastRepository", "Feed metadata handling failed", e)
        }
    }

    // --- Listening progress ---

    suspend fun savePosition(episodeId: Long, positionMs: Long, durationMs: Long?) {
        val current = dao.getState(episodeId)
        // Within the last 30 s of a known duration the episode counts as played; in a short
        // one only in its second half, otherwise it would count from the first second on.
        val nearEnd = durationMs != null && durationMs > 0 &&
            positionMs >= durationMs - minOf(PLAYED_THRESHOLD_MS, durationMs / 2)
        val position = if (nearEnd) 0L else positionMs.coerceAtLeast(0L)
        val played = nearEnd || (current?.played == true && positionMs <= 0L)
        // A paused player saves its position again and again. That is no news, and must not look
        // later than what was heard on another device meanwhile.
        if (current != null && current.positionMs == position && current.played == played) return
        dao.upsertState(EpisodeStateEntity(episodeId = episodeId, positionMs = position, played = played, updatedAtMs = clock()))
    }

    suspend fun setPlayed(episodeId: Long, played: Boolean) {
        dao.upsertState(EpisodeStateEntity(episodeId = episodeId, positionMs = 0L, played = played, updatedAtMs = clock()))
    }

    // --- OPML ---

    suspend fun exportOpml(): String {
        val entries = dao.getPodcasts().map { OpmlEntry(feedUrl = it.feedUrl, title = it.title, websiteUrl = it.websiteUrl) }
        return Opml.write(entries)
    }

    /**
     * Subscribes to every feed of an OPML file, at most [OPML_PARALLEL_FETCHES] at a time.
     * Throws [FeedParseException] if it isn't OPML.
     */
    suspend fun importOpml(bytes: ByteArray): OpmlImportResult {
        val entries = withContext(Dispatchers.Default) { Opml.parse(bytes) }
        val gate = Semaphore(OPML_PARALLEL_FETCHES)
        val results = coroutineScope {
            entries.map { entry -> async { gate.withPermit { subscribe(entry.feedUrl) } } }.awaitAll()
        }
        return OpmlImportResult(
            added = results.count { it is SubscribeResult.Subscribed },
            alreadySubscribed = results.count { it is SubscribeResult.AlreadySubscribed },
            failed = results.count { it is SubscribeResult.Failed },
        )
    }

    companion object {
        const val PLAYED_THRESHOLD_MS = 30_000L
        const val OPML_PARALLEL_FETCHES = 4

        /** A feed reached over https is never moved to plain http (redirect or new-feed-url). */
        internal fun isSchemeDowngrade(from: String, to: String): Boolean =
            from.startsWith("https://", ignoreCase = true) && !to.startsWith("https://", ignoreCase = true)
    }
}

private fun PodcastWithUnplayed.toModel() = podcast.toModel(unplayed = unplayedCount)

private fun PodcastEntity.toModel(unplayed: Int) = Podcast(
    id = id,
    feedUrl = feedUrl,
    title = title,
    author = author,
    description = description,
    artworkUrl = artworkUrl,
    websiteUrl = websiteUrl,
    lastRefreshedAtMs = lastRefreshedAtMs,
    unplayedCount = unplayed,
    autoDownload = autoDownload,
)

internal fun EpisodeWithState.toModel() = Episode(
    id = episode.id,
    podcastId = episode.podcastId,
    guid = episode.guid,
    title = episode.title,
    description = episode.description,
    audioUrl = episode.audioUrl,
    mimeType = episode.mimeType,
    publishedAtMs = episode.publishedAtMs,
    durationMs = episode.durationMs,
    artworkUrl = episode.artworkUrl,
    positionMs = positionMs,
    played = played,
    chapters = ChapterCodec.decode(episode.chapters),
    chaptersUrl = episode.chaptersUrl,
    download = downloadStatus?.let { status ->
        EpisodeDownload(
            status = DownloadStatus.parse(status),
            downloadedBytes = downloadedBytes ?: 0L,
            totalBytes = downloadTotalBytes,
            fileName = downloadFileName,
            error = downloadError,
        )
    } ?: EpisodeDownload.NONE,
)
