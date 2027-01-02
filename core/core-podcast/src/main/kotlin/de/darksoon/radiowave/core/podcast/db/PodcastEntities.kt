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
    /** Download the newest episode automatically when a refresh finds it (off by default). */
    @ColumnInfo(defaultValue = "0") val autoDownload: Boolean = false,
)

/** The columns of [PodcastEntity] that a refresh writes. */
data class PodcastFeedFields(
    val id: Long,
    val feedUrl: String,
    val title: String,
    val author: String?,
    val description: String?,
    val artworkUrl: String?,
    val websiteUrl: String?,
    val etag: String?,
    val lastModified: String?,
    val lastRefreshedAtMs: Long?,
)

internal fun PodcastEntity.feedFields() = PodcastFeedFields(
    id = id,
    feedUrl = feedUrl,
    title = title,
    author = author,
    description = description,
    artworkUrl = artworkUrl,
    websiteUrl = websiteUrl,
    etag = etag,
    lastModified = lastModified,
    lastRefreshedAtMs = lastRefreshedAtMs,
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
    /** Podlove Simple Chapters from the feed, encoded by ChapterCodec (null: none). */
    val chapters: String? = null,
    /** Podcasting 2.0 `podcast:chapters` JSON link, loaded only when the episode is opened. */
    val chaptersUrl: String? = null,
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

/**
 * A downloaded (or downloading) episode file. Kept in its own table like [EpisodeStateEntity],
 * so a feed refresh never touches it; deleted together with the episode.
 */
@Entity(
    tableName = "episode_downloads",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class EpisodeDownloadEntity(
    @PrimaryKey val episodeId: Long,
    /** Name of a DownloadStatus constant. */
    val status: String,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    /** File name inside the download folder once complete, otherwise null. */
    val fileName: String? = null,
    /** Address the file is (being) loaded from; a changed enclosure restarts the download. */
    val sourceUrl: String,
    /** ETag or Last-Modified of the partial file, for a safe resume (If-Range). */
    val validator: String? = null,
    /** Short reason of the last failure (see DownloadError). */
    val error: String? = null,
    /** Started by "download the newest episode automatically". */
    val automatic: Boolean = false,
    val updatedAtMs: Long,
    /**
     * Which job owns the row and its `.part` file. A new download (or one restarted after a
     * delete) gets a new value; a job of an older generation still running then writes
     * nothing — neither the row nor the other job's file.
     */
    val generation: Long = 0L,
)

/** "Up next" (see EpisodeQueue). Goes with its episode when a podcast is unfollowed. */
@Entity(
    tableName = "episode_queue",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class QueuedEpisodeEntity(
    @PrimaryKey val episodeId: Long,
    val position: Int,
)

data class PodcastWithUnplayed(
    @Embedded val podcast: PodcastEntity,
    @ColumnInfo(name = "unplayedCount") val unplayedCount: Int,
)

data class EpisodeWithState(
    @Embedded val episode: EpisodeEntity,
    @ColumnInfo(name = "positionMs") val positionMs: Long,
    @ColumnInfo(name = "played") val played: Boolean,
    // From episode_downloads (LEFT JOIN): all null without a download.
    @ColumnInfo(name = "downloadStatus") val downloadStatus: String? = null,
    @ColumnInfo(name = "downloadedBytes") val downloadedBytes: Long? = null,
    @ColumnInfo(name = "downloadTotalBytes") val downloadTotalBytes: Long? = null,
    @ColumnInfo(name = "downloadFileName") val downloadFileName: String? = null,
    @ColumnInfo(name = "downloadError") val downloadError: String? = null,
)

data class QueuedEpisodeRow(
    @Embedded val item: EpisodeWithState,
    @ColumnInfo(name = "podcastTitle") val podcastTitle: String,
    @ColumnInfo(name = "podcastArtworkUrl") val podcastArtworkUrl: String?,
)
