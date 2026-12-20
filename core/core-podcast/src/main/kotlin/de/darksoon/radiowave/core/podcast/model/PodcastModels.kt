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

enum class EpisodeStatus { NEW, IN_PROGRESS, PLAYED }

/** One hit of the iTunes podcast directory search. */
data class PodcastSearchResult(
    val collectionId: Long,
    val title: String,
    val author: String?,
    val feedUrl: String,
    val artworkUrl: String?,
    val genre: String?,
)
