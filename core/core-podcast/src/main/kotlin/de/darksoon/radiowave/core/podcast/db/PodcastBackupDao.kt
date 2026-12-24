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

data class EpisodeKeyRow(val id: Long, val guid: String, val audioUrl: String)

/** Reads and restores subscriptions, progress and "Up next" for a full backup. */
@Dao
abstract class PodcastBackupDao {

    /** At most [maxEpisodes] episodes, the ones heard last. */
    @Transaction
    open suspend fun read(maxEpisodes: Int): BackupPodcasts {
        val podcasts = podcasts()
        val feedById = podcasts.associate { it.id to it.feedUrl }
        val episodes = episodesWithProgress(maxEpisodes)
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
