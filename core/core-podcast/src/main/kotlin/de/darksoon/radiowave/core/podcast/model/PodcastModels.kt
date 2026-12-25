// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.model

/** A subscribed podcast as shown in the library. */
data class Podcast(
    val id: Long,
    val feedUrl: String,
    val title: String,
    val author: String?,
    val description: String?,
    val artworkUrl: String?,
    val websiteUrl: String?,
    val lastRefreshedAtMs: Long?,
    val unplayedCount: Int = 0,
    val autoDownload: Boolean = false,
)

/** An episode together with the listener's local progress. */
data class Episode(
    val id: Long,
    val podcastId: Long,
    val guid: String,
    val title: String,
    val description: String?,
    val audioUrl: String,
    val mimeType: String?,
    val publishedAtMs: Long?,
    val durationMs: Long?,
    val artworkUrl: String?,
    val positionMs: Long = 0L,
    val played: Boolean = false,
    /** Podlove Simple Chapters from the feed (empty: none in the feed). */
    val chapters: List<Chapter> = emptyList(),
    /** Podcasting 2.0 chapters link (JSON), fetched only when the episode is opened. */
    val chaptersUrl: String? = null,
    val download: EpisodeDownload = EpisodeDownload.NONE,
) {
    val status: EpisodeStatus
        get() = when {
            played -> EpisodeStatus.PLAYED
            positionMs > 0L -> EpisodeStatus.IN_PROGRESS
            else -> EpisodeStatus.NEW
        }

    /** 0..1 when the duration is known and listening started, otherwise null. */
    val progress: Float?
        get() {
            val total = durationMs ?: return null
            if (total <= 0L || positionMs <= 0L) return null
            return (positionMs.toFloat() / total).coerceIn(0f, 1f)
        }
}

/** An episode in a list across all followed podcasts (Home), without description and chapters. */
data class EpisodeTeaser(
    val id: Long,
    val podcastId: Long,
    val title: String,
    val podcastTitle: String,
    /** The podcast's cover: the one the library shows, so it is usually stored already. */
    val artworkUrl: String?,
    val publishedAtMs: Long?,
    val durationMs: Long?,
    val positionMs: Long,
) {
    /** What is left to hear, or null without a known duration. */
    val remainingMs: Long? get() = durationMs?.let { (it - positionMs).coerceAtLeast(0L) }
}

enum class EpisodeStatus { NEW, IN_PROGRESS, PLAYED }

/** One chapter mark: where it starts, its title and an optional http(s) link. */
data class Chapter(
    val startMs: Long,
    val title: String,
    val url: String? = null,
)

enum class DownloadStatus {
    NONE,

    /** Waiting for a run (network, Wi-Fi-only rule, the system's job scheduling). */
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED,
    ;

    val isActive: Boolean get() = this == QUEUED || this == DOWNLOADING

    companion object {
        fun parse(raw: String?): DownloadStatus =
            entries.firstOrNull { it.name == raw && it != NONE } ?: NONE
    }
}

/** Download state of an episode as the UI shows it. */
data class EpisodeDownload(
    val status: DownloadStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    /** File name in the download folder; set only when [status] is COMPLETED. */
    val fileName: String? = null,
    /** Name of a DownloadError constant after a failure (or while retrying). */
    val error: String? = null,
) {
    /** 0..1 while the size is known, otherwise null (indeterminate). */
    val progress: Float?
        get() {
            val total = totalBytes ?: return null
            if (total <= 0L) return null
            return (downloadedBytes.toFloat() / total).coerceIn(0f, 1f)
        }

    val isDownloaded: Boolean get() = status == DownloadStatus.COMPLETED && fileName != null

    companion object {
        val NONE = EpisodeDownload(DownloadStatus.NONE)
    }
}

/** One hit of the iTunes podcast directory search. */
data class PodcastSearchResult(
    val collectionId: Long,
    val title: String,
    val author: String?,
    val feedUrl: String,
    val artworkUrl: String?,
    val genre: String?,
    /** Apple's top-level genre id, when the directory names one (see PodcastGenre). */
    val appleGenreId: Int? = null,
)
