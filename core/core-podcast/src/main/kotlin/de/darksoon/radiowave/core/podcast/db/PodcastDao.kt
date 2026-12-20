// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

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
        SELECT e.*, IFNULL(s.positionMs, 0) AS positionMs, IFNULL(s.played, 0) AS played
        FROM episodes e LEFT JOIN episode_state s ON s.episodeId = e.id
        WHERE e.podcastId = :podcastId
        ORDER BY e.publishedAtMs IS NULL, e.publishedAtMs DESC, e.id DESC
        """,
    )
    fun observeEpisodes(podcastId: Long): Flow<List<EpisodeWithState>>

    @Query(
        """
        SELECT e.*, IFNULL(s.positionMs, 0) AS positionMs, IFNULL(s.played, 0) AS played
        FROM episodes e LEFT JOIN episode_state s ON s.episodeId = e.id
        WHERE e.id = :episodeId
        """,
    )
    suspend fun getEpisode(episodeId: Long): EpisodeWithState?

    @Query(
        """
        SELECT e.*, IFNULL(s.positionMs, 0) AS positionMs, IFNULL(s.played, 0) AS played
        FROM episodes e LEFT JOIN episode_state s ON s.episodeId = e.id
        WHERE e.id = :episodeId
        """,
    )
    fun observeEpisode(episodeId: Long): Flow<EpisodeWithState?>

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId")
    suspend fun getEpisodeEntities(podcastId: Long): List<EpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEpisodes(episodes: List<EpisodeEntity>): List<Long>

    @Update
    suspend fun updateEpisodes(episodes: List<EpisodeEntity>)

    @Query("SELECT * FROM episode_state WHERE episodeId = :episodeId")
    suspend fun getState(episodeId: Long): EpisodeStateEntity?

    @Upsert
    suspend fun upsertState(state: EpisodeStateEntity)

    /** Applies the result of [EpisodeMerger] in one transaction. */
    @Transaction
    suspend fun applyEpisodeMerge(inserts: List<EpisodeEntity>, updates: List<EpisodeEntity>) {
        if (updates.isNotEmpty()) updateEpisodes(updates)
        if (inserts.isNotEmpty()) insertEpisodes(inserts)
    }
}
