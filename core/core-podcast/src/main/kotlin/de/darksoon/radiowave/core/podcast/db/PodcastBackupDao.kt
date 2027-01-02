// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import de.darksoon.radiowave.core.podcast.backup.BackupEpisode
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef
import de.darksoon.radiowave.core.podcast.backup.BackupPodcast
import de.darksoon.radiowave.core.podcast.backup.BackupPodcasts
import de.darksoon.radiowave.core.podcast.backup.MovedFeeds

/** An episode as a backup needs it, without the description. */
data class BackupEpisodeRow(
    val id: Long,
    val podcastId: Long,
    val guid: String,
    val title: String,
    val audioUrl: String,
    val mimeType: String?,
    val publishedAtMs: Long?,
    val durationMs: Long?,
    val positionMs: Long,
    val played: Boolean,
    val updatedAtMs: Long,
    val queuePosition: Int?,
)

/** State before and after an update for the sync, and the [progress] that was written. */
class SyncUpdate(val before: BackupPodcasts, val after: BackupPodcasts, val progress: List<EpisodeStateEntity>)

data class EpisodeKeyRow(val id: Long, val guid: String, val audioUrl: String)

/** Reads and restores subscriptions, progress and "Up next" for a full backup. */
@Dao
abstract class PodcastBackupDao {

    /** At most [maxEpisodes] episodes, the ones heard last. */
    @Transaction
    open suspend fun read(maxEpisodes: Int): BackupPodcasts = read(episodesWithProgress(maxEpisodes))

    /** Like [read], but also with episodes that were marked as not played: other devices must learn of it. */
    @Transaction
    open suspend fun readForSync(maxEpisodes: Int): BackupPodcasts = read(episodesWithState(maxEpisodes))

    private suspend fun read(episodes: List<BackupEpisodeRow>): BackupPodcasts {
        val podcasts = podcasts()
        val feedById = podcasts.associate { it.id to it.feedUrl }
        val byPodcast = episodes.groupBy { it.podcastId }
        return BackupPodcasts(
            podcasts = podcasts.map { podcast ->
                BackupPodcast(
                    feedUrl = podcast.feedUrl,
                    title = podcast.title,
                    author = podcast.author,
                    artworkUrl = podcast.artworkUrl,
                    websiteUrl = podcast.websiteUrl,
                    autoDownload = podcast.autoDownload,
                    subscribedAtMs = podcast.subscribedAtMs,
                    episodes = byPodcast[podcast.id].orEmpty().map { it.toBackup() },
                )
            },
            upNext = episodes.filter { it.queuePosition != null }.sortedBy { it.queuePosition }
                .mapNotNull { row -> feedById[row.podcastId]?.let { BackupEpisodeRef(it, row.guid) } },
        )
    }

    /**
     * Restores [backup] in one transaction: all of it or nothing. With [replace] podcasts that are
     * not in it, progress and "Up next" are removed first; otherwise everything stays, the later
     * progress of an episode wins and "Up next" is appended. Doing the same again changes nothing.
     */
    @Transaction
    open suspend fun restore(backup: BackupPodcasts, replace: Boolean, maxQueue: Int) {
        val existing = podcasts().associateBy { it.feedUrl }
        if (replace) {
            val kept = backup.podcasts.mapTo(HashSet()) { it.feedUrl }
            existing.values.filter { it.feedUrl !in kept }.forEach { deletePodcast(it.id) }
            deleteProgress()
        }
        val queue = if (replace) mutableListOf() else queueIds().toMutableList()
        clearQueue()

        val episodeIds = HashMap<BackupEpisodeRef, Long>()
        for (podcast in backup.podcasts) {
            val current = existing[podcast.feedUrl]
            if (current != null && replace) setAutoDownload(current.id, podcast.autoDownload)
            val podcastId = current?.id ?: insertPodcast(
                PodcastEntity(
                    feedUrl = podcast.feedUrl,
                    title = podcast.title,
                    author = podcast.author,
                    artworkUrl = podcast.artworkUrl,
                    websiteUrl = podcast.websiteUrl,
                    subscribedAtMs = podcast.subscribedAtMs,
                    autoDownload = podcast.autoDownload,
                ),
            )
            val stored = episodeKeys(podcastId)
            val byGuid = stored.associateTo(HashMap()) { it.guid to it.id }
            val byAudioUrl = stored.associate { it.audioUrl to it.id }
            for (episode in podcast.episodes) {
                // Same second chance as a feed refresh: publishers change their guids.
                val id = byGuid[episode.guid] ?: byAudioUrl[episode.audioUrl]
                    ?: insertEpisode(episode.toEntity(podcastId)).also { byGuid[episode.guid] = it }
                episodeIds[BackupEpisodeRef(podcast.feedUrl, episode.guid)] = id
                if (episode.hasProgress && episode.updatedAtMs > (progressTime(id) ?: -1L)) {
                    upsertProgress(EpisodeStateEntity(id, episode.positionMs, episode.played, episode.updatedAtMs))
                }
            }
        }
        backup.upNext.mapNotNullTo(queue) { episodeIds[it] }
        queue.distinct().take(maxQueue).forEachIndexed { index, id -> insertIntoQueue(QueuedEpisodeEntity(id, index)) }
    }

    /**
     * Turns subscriptions, progress and "Up next" into what [transform] makes of them, in one
     * transaction. Progress is only ever replaced, never removed. See [SyncUpdate].
     */
    @Transaction
    open suspend fun update(maxEpisodes: Int, maxQueue: Int, transform: (BackupPodcasts) -> BackupPodcasts): SyncUpdate {
        val before = readForSync(maxEpisodes)
        val target = transform(before)
        val ids = podcasts().associateTo(HashMap()) { it.feedUrl to it.id }
        val followed = target.podcasts.mapTo(HashSet()) { it.feedUrl }
        // The feed has a new address, which another device noticed first: keep the podcast with
        // its downloads instead of deleting it and following it again.
        val moved = MovedFeeds.find(
            gone = before.podcasts.filter { it.feedUrl !in followed }.map { podcast ->
                val stored = episodeKeys(ids.getValue(podcast.feedUrl))
                podcast.toFeed(stored.mapTo(HashSet()) { it.guid }, stored.mapTo(HashSet()) { it.audioUrl })
            },
            new = target.podcasts.filter { it.feedUrl !in ids }.map { podcast ->
                podcast.toFeed(podcast.episodes.mapTo(HashSet()) { it.guid }, podcast.episodes.mapTo(HashSet()) { it.audioUrl })
            },
        )
        for ((from, to) in moved) ids[to] = ids.remove(from)!!.also { setFeedUrl(it, to) }
        for (podcast in target.podcasts) {
            if (podcast.feedUrl in ids) continue
            ids[podcast.feedUrl] = insertPodcast(
                PodcastEntity(
                    feedUrl = podcast.feedUrl,
                    title = podcast.title,
                    author = podcast.author,
                    artworkUrl = podcast.artworkUrl,
                    websiteUrl = podcast.websiteUrl,
                    subscribedAtMs = podcast.subscribedAtMs,
                ),
            )
        }
        (ids.keys - followed).forEach { url -> ids.remove(url)?.let { deletePodcast(it) } }

        val known = before.podcasts.flatMap { podcast -> podcast.episodes.map { BackupEpisodeRef(moved[podcast.feedUrl] ?: podcast.feedUrl, it.guid) to it } }.toMap()
        val episodeIds = HashMap<BackupEpisodeRef, Long>()
        val progress = ArrayList<EpisodeStateEntity>()
        for (podcast in target.podcasts) {
            if (podcast.episodes.isEmpty()) continue
            val podcastId = ids.getValue(podcast.feedUrl)
            val stored = episodeKeys(podcastId)
            val byGuid = stored.associateTo(HashMap()) { it.guid to it.id }
            val byAudioUrl = stored.associate { it.audioUrl to it.id }
            for (episode in podcast.episodes) {
                val id = byGuid[episode.guid] ?: byAudioUrl[episode.audioUrl]
                    ?: insertEpisode(episode.toEntity(podcastId)).also { byGuid[episode.guid] = it }
                val ref = BackupEpisodeRef(podcast.feedUrl, episode.guid)
                episodeIds[ref] = id
                val current = known[ref]
                val isSame = current != null && current.positionMs == episode.positionMs &&
                    current.played == episode.played && current.updatedAtMs == episode.updatedAtMs
                // Stored here under another guid, or not among the episodes [transform] got to see:
                // it could not take this progress into account.
                val isOlder = current == null && episode.updatedAtMs <= (progressTime(id) ?: -1L)
                if (!isSame && !isOlder && episode.updatedAtMs > 0L) {
                    val state = EpisodeStateEntity(id, episode.positionMs, episode.played, episode.updatedAtMs)
                    upsertProgress(state)
                    progress += state
                }
            }
        }
        val queue = target.upNext.mapNotNull { episodeIds[it] }.distinct().take(maxQueue)
        if (queue != queueIds()) {
            clearQueue()
            queue.forEachIndexed { index, id -> insertIntoQueue(QueuedEpisodeEntity(id, index)) }
        }
        return SyncUpdate(before, readForSync(maxEpisodes), progress)
    }

    @Query(
        """
        SELECT e.id AS id, e.podcastId AS podcastId, e.guid AS guid, e.title AS title, e.audioUrl AS audioUrl,
            e.mimeType AS mimeType, e.publishedAtMs AS publishedAtMs, e.durationMs AS durationMs,
            IFNULL(s.positionMs, 0) AS positionMs, IFNULL(s.played, 0) AS played,
            IFNULL(s.updatedAtMs, 0) AS updatedAtMs, q.position AS queuePosition
        FROM episodes e LEFT JOIN episode_state s ON s.episodeId = e.id LEFT JOIN episode_queue q ON q.episodeId = e.id
        WHERE s.episodeId IS NOT NULL OR q.position IS NOT NULL
        ORDER BY q.position IS NULL, s.updatedAtMs DESC
        LIMIT :limit
        """,
    )
    protected abstract suspend fun episodesWithState(limit: Int): List<BackupEpisodeRow>

    @Query("UPDATE podcasts SET feedUrl = :feedUrl, etag = NULL, lastModified = NULL WHERE id = :podcastId")
    protected abstract suspend fun setFeedUrl(podcastId: Long, feedUrl: String)

    @Query("SELECT * FROM podcasts ORDER BY id")
    protected abstract suspend fun podcasts(): List<PodcastEntity>

    @Query(
        """
        SELECT e.id AS id, e.podcastId AS podcastId, e.guid AS guid, e.title AS title, e.audioUrl AS audioUrl,
            e.mimeType AS mimeType, e.publishedAtMs AS publishedAtMs, e.durationMs AS durationMs,
            IFNULL(s.positionMs, 0) AS positionMs, IFNULL(s.played, 0) AS played,
            IFNULL(s.updatedAtMs, 0) AS updatedAtMs, q.position AS queuePosition
        FROM episodes e LEFT JOIN episode_state s ON s.episodeId = e.id LEFT JOIN episode_queue q ON q.episodeId = e.id
        WHERE s.played = 1 OR s.positionMs > 0 OR q.position IS NOT NULL
        ORDER BY q.position IS NULL, s.updatedAtMs DESC
        LIMIT :limit
        """,
    )
    protected abstract suspend fun episodesWithProgress(limit: Int): List<BackupEpisodeRow>

    @Query("SELECT id, guid, audioUrl FROM episodes WHERE podcastId = :podcastId")
    protected abstract suspend fun episodeKeys(podcastId: Long): List<EpisodeKeyRow>

    @Query("SELECT updatedAtMs FROM episode_state WHERE episodeId = :episodeId")
    protected abstract suspend fun progressTime(episodeId: Long): Long?

    @Query("SELECT episodeId FROM episode_queue ORDER BY position")
    protected abstract suspend fun queueIds(): List<Long>

    @Insert
    protected abstract suspend fun insertPodcast(podcast: PodcastEntity): Long

    @Insert
    protected abstract suspend fun insertEpisode(episode: EpisodeEntity): Long

    @Upsert
    protected abstract suspend fun upsertProgress(state: EpisodeStateEntity)

    @Insert
    protected abstract suspend fun insertIntoQueue(entry: QueuedEpisodeEntity)

    @Query("UPDATE podcasts SET autoDownload = :enabled WHERE id = :podcastId")
    protected abstract suspend fun setAutoDownload(podcastId: Long, enabled: Boolean)

    @Query("DELETE FROM podcasts WHERE id = :podcastId")
    protected abstract suspend fun deletePodcast(podcastId: Long)

    @Query("DELETE FROM episode_state")
    protected abstract suspend fun deleteProgress()

    @Query("DELETE FROM episode_queue")
    protected abstract suspend fun clearQueue()
}

private fun BackupPodcast.toFeed(guids: Set<String>, audioUrls: Set<String>) =
    MovedFeeds.Feed(feedUrl, title, artworkUrl, websiteUrl, guids, audioUrls)

private fun BackupEpisodeRow.toBackup() = BackupEpisode(
    guid = guid,
    title = title,
    audioUrl = audioUrl,
    mimeType = mimeType,
    publishedAtMs = publishedAtMs,
    durationMs = durationMs,
    positionMs = positionMs,
    played = played,
    updatedAtMs = updatedAtMs,
)

private fun BackupEpisode.toEntity(podcastId: Long) = EpisodeEntity(
    podcastId = podcastId,
    guid = guid,
    title = title,
    audioUrl = audioUrl,
    mimeType = mimeType,
    publishedAtMs = publishedAtMs,
    durationMs = durationMs,
)
