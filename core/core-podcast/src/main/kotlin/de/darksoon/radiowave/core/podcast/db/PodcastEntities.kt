// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "podcasts",
    indices = [Index(value = ["feedUrl"], unique = true)],
)
data class PodcastEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    /** Current feed URL; replaced after a permanent redirect or itunes:new-feed-url. */
    val feedUrl: String,
    val title: String,
    val author: String? = null,
    val description: String? = null,
    val artworkUrl: String? = null,
    val websiteUrl: String? = null,
    /** Validators for conditional refresh (If-None-Match / If-Modified-Since). */
    val etag: String? = null,
    val lastModified: String? = null,
    val lastRefreshedAtMs: Long? = null,
    val subscribedAtMs: Long,
)

@Entity(
    tableName = "episodes",
    foreignKeys = [
        ForeignKey(
            entity = PodcastEntity::class,
            parentColumns = ["id"],
            childColumns = ["podcastId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["podcastId", "guid"], unique = true),
        Index(value = ["podcastId", "publishedAtMs"]),
    ],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val podcastId: Long,
    /** guid from the feed, or the enclosure URL when the feed has none. */
    val guid: String,
    val title: String,
    val description: String? = null,
    val audioUrl: String,
    val mimeType: String? = null,
    val publishedAtMs: Long? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
)

/**
 * Listening progress, kept apart from [EpisodeEntity] so a feed refresh (which rewrites
 * episode metadata) can never reset it.
 */
@Entity(
    tableName = "episode_state",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class EpisodeStateEntity(
    @PrimaryKey val episodeId: Long,
    val positionMs: Long = 0L,
    val played: Boolean = false,
    val updatedAtMs: Long,
)

data class PodcastWithUnplayed(
    @Embedded val podcast: PodcastEntity,
    @ColumnInfo(name = "unplayedCount") val unplayedCount: Int,
)

data class EpisodeWithState(
    @Embedded val episode: EpisodeEntity,
    @ColumnInfo(name = "positionMs") val positionMs: Long,
    @ColumnInfo(name = "played") val played: Boolean,
)
