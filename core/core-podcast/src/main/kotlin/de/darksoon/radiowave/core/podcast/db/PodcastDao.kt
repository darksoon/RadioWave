// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import de.darksoon.radiowave.core.podcast.model.EpisodeTeaser
import kotlinx.coroutines.flow.Flow

/** Columns of [EpisodeWithState]; used with [EPISODE_JOINS]. */
internal const val EPISODE_COLUMNS = "e.*, IFNULL(s.positionMs, 0) AS positionMs, IFNULL(s.played, 0) AS played, " +
    "d.status AS downloadStatus, d.downloadedBytes AS downloadedBytes, " +
    "d.totalBytes AS downloadTotalBytes, d.fileName AS downloadFileName, d.error AS downloadError"

internal const val EPISODE_JOINS = "episodes e LEFT JOIN episode_state s ON s.episodeId = e.id " +
    "LEFT JOIN episode_downloads d ON d.episodeId = e.id"

/** Columns of EpisodeTeaser; used with [TEASER_JOINS]. */
internal const val TEASER_COLUMNS = "e.id AS id, e.podcastId AS podcastId, e.title AS title, " +
    "p.title AS podcastTitle, IFNULL(p.artworkUrl, e.artworkUrl) AS artworkUrl, " +
    "e.publishedAtMs AS publishedAtMs, e.durationMs AS durationMs, IFNULL(s.positionMs, 0) AS positionMs"

internal const val TEASER_JOINS = "episodes e JOIN podcasts p ON p.id = e.podcastId " +
    "LEFT JOIN episode_state s ON s.episodeId = e.id"

@Dao
interface PodcastDao {

    @Query(
        """
        SELECT p.*, (
            SELECT COUNT(*) FROM episodes e
            LEFT JOIN episode_state s ON s.episodeId = e.id
            WHERE e.podcastId = p.id AND IFNULL(s.played, 0) = 0
        ) AS unplayedCount
        FROM podcasts p
        ORDER BY p.title COLLATE NOCASE
        """,
    )
    fun observePodcasts(): Flow<List<PodcastWithUnplayed>>

    @Query("SELECT * FROM podcasts ORDER BY title COLLATE NOCASE")
    suspend fun getPodcasts(): List<PodcastEntity>

    @Query("SELECT * FROM podcasts WHERE id = :id")
    suspend fun getPodcast(id: Long): PodcastEntity?

    @Query("SELECT * FROM podcasts WHERE id = :id")
    fun observePodcast(id: Long): Flow<PodcastEntity?>

    @Query("SELECT * FROM podcasts WHERE feedUrl = :feedUrl LIMIT 1")
    suspend fun getPodcastByFeedUrl(feedUrl: String): PodcastEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPodcast(podcast: PodcastEntity): Long

    @Update
    suspend fun updatePodcast(podcast: PodcastEntity)

    @Query("DELETE FROM podcasts WHERE id = :id")
    suspend fun deletePodcast(id: Long)

    @Query(
        """
        SELECT $EPISODE_COLUMNS FROM $EPISODE_JOINS
        WHERE e.podcastId = :podcastId
        ORDER BY e.publishedAtMs IS NULL, e.publishedAtMs DESC, e.id DESC
        """,
    )
    fun observeEpisodes(podcastId: Long): Flow<List<EpisodeWithState>>

    @Query(
        """
        SELECT $EPISODE_COLUMNS FROM $EPISODE_JOINS
        WHERE e.id = :episodeId
        """,
    )
    suspend fun getEpisode(episodeId: Long): EpisodeWithState?

    @Query(
        """
        SELECT $EPISODE_COLUMNS FROM $EPISODE_JOINS
        WHERE e.id = :episodeId
        """,
    )
    fun observeEpisode(episodeId: Long): Flow<EpisodeWithState?>

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId")
    suspend fun getEpisodeEntities(podcastId: Long): List<EpisodeEntity>

    /** Newest first; [limit] episodes of one podcast. */
    @Query(
        """
        SELECT $EPISODE_COLUMNS FROM $EPISODE_JOINS
        WHERE e.podcastId = :podcastId
        ORDER BY e.publishedAtMs IS NULL, e.publishedAtMs DESC, e.id DESC
        LIMIT :limit
        """,
    )
    suspend fun getLatestEpisodes(podcastId: Long, limit: Int): List<EpisodeWithState>

    /** Started but not finished episodes of all podcasts, most recently listened first. */
    @Query(
        """
        SELECT $EPISODE_COLUMNS FROM $EPISODE_JOINS
        WHERE s.played = 0 AND s.positionMs > 0
        ORDER BY s.updatedAtMs DESC
        LIMIT :limit
        """,
    )
    suspend fun getInProgressEpisodes(limit: Int): List<EpisodeWithState>

    /** Started, unfinished episodes last heard since [sinceMs], most recent first. */
    @Query(
        """
        SELECT $TEASER_COLUMNS FROM $TEASER_JOINS
        WHERE s.played = 0 AND s.positionMs > 0 AND s.updatedAtMs >= :sinceMs
        ORDER BY s.updatedAtMs DESC
        LIMIT :limit
        """,
    )
    fun observeStartedEpisodes(sinceMs: Long, limit: Int): Flow<List<EpisodeTeaser>>

    /** The latest episode of each podcast, if it is out since [sinceMs] and not heard yet. */
    @Query(
        """
        SELECT $TEASER_COLUMNS FROM $TEASER_JOINS
        WHERE e.publishedAtMs >= :sinceMs AND IFNULL(s.played, 0) = 0 AND IFNULL(s.positionMs, 0) = 0
            AND e.id = (
                SELECT latest.id FROM episodes latest WHERE latest.podcastId = e.podcastId
                ORDER BY latest.publishedAtMs IS NULL, latest.publishedAtMs DESC, latest.id DESC LIMIT 1
            )
        ORDER BY e.publishedAtMs DESC
        LIMIT :limit
        """,
    )
    fun observeNewEpisodes(sinceMs: Long, limit: Int): Flow<List<EpisodeTeaser>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEpisodes(episodes: List<EpisodeEntity>): List<Long>

    @Update
    suspend fun updateEpisodes(episodes: List<EpisodeEntity>)

    @Query("SELECT * FROM episode_state WHERE episodeId = :episodeId")
    suspend fun getState(episodeId: Long): EpisodeStateEntity?

    @Upsert
    suspend fun upsertState(state: EpisodeStateEntity)

    /** Applies the result of [EpisodeMerger] in one transaction; returns the new row ids. */
    @Transaction
    suspend fun applyEpisodeMerge(inserts: List<EpisodeEntity>, updates: List<EpisodeEntity>): List<Long> {
        if (updates.isNotEmpty()) updateEpisodes(updates)
        if (inserts.isEmpty()) return emptyList()
        return insertEpisodes(inserts).filter { it > 0L }
    }

    @Query("UPDATE podcasts SET autoDownload = :enabled WHERE id = :podcastId")
    suspend fun setAutoDownload(podcastId: Long, enabled: Boolean)

    // --- Downloads ---

    @Query("SELECT * FROM episode_downloads WHERE episodeId = :episodeId")
    suspend fun getDownload(episodeId: Long): EpisodeDownloadEntity?

    @Query("SELECT * FROM episode_downloads")
    suspend fun getDownloads(): List<EpisodeDownloadEntity>

    @Query("SELECT * FROM episode_downloads")
    fun observeDownloads(): Flow<List<EpisodeDownloadEntity>>

    @Query(
        """
        SELECT d.* FROM episode_downloads d JOIN episodes e ON e.id = d.episodeId
        WHERE e.podcastId = :podcastId
        """,
    )
    suspend fun getDownloadsOfPodcast(podcastId: Long): List<EpisodeDownloadEntity>

    @Upsert
    suspend fun upsertDownload(download: EpisodeDownloadEntity)

    /** Progress of a running download; a no-op when the download was deleted meanwhile. */
    @Query(
        """
        UPDATE episode_downloads SET status = :status, downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes, validator = :validator, error = NULL, updatedAtMs = :now
        WHERE episodeId = :episodeId AND generation = :generation AND status != 'COMPLETED'
        """,
    )
    suspend fun updateDownloadProgress(
        episodeId: Long,
        generation: Long,
        status: String,
        downloadedBytes: Long,
        totalBytes: Long?,
        validator: String?,
        now: Long,
    ): Int

    @Query(
        """
        UPDATE episode_downloads SET status = 'COMPLETED', downloadedBytes = :size, totalBytes = :size,
            fileName = :fileName, error = NULL, updatedAtMs = :now
        WHERE episodeId = :episodeId AND generation = :generation
        """,
    )
    suspend fun markDownloadCompleted(episodeId: Long, generation: Long, fileName: String, size: Long, now: Long): Int

    @Query(
        """
        UPDATE episode_downloads SET status = :status, error = :error, updatedAtMs = :now
        WHERE episodeId = :episodeId AND generation = :generation AND status != 'COMPLETED'
        """,
    )
    suspend fun markDownloadStatus(episodeId: Long, generation: Long, status: String, error: String?, now: Long): Int

    @Query("DELETE FROM episode_downloads WHERE episodeId = :episodeId")
    suspend fun deleteDownload(episodeId: Long)

    @Query("DELETE FROM episode_downloads")
    suspend fun deleteAllDownloads()
}
