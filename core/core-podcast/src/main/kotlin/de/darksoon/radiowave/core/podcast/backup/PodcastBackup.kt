// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.backup

import kotlinx.serialization.Serializable

/**
 * Followed podcasts in a full backup. Class and field names are part of the file format.
 *
 * Podcasts are known by their feed address and episodes by their guid: database ids only mean
 * something on one device.
 */
@Serializable
data class BackupPodcasts(
    val podcasts: List<BackupPodcast> = emptyList(),
    /** "Up next" in order; each episode is also listed with its podcast. */
    val upNext: List<BackupEpisodeRef> = emptyList(),
)

@Serializable
data class BackupPodcast(
    val feedUrl: String,
    val title: String,
    val author: String? = null,
    val artworkUrl: String? = null,
    val websiteUrl: String? = null,
    val autoDownload: Boolean = false,
    val subscribedAtMs: Long = 0L,
    /** Only episodes with listening progress or in "Up next"; the feed brings the others. */
    val episodes: List<BackupEpisode> = emptyList(),
)

/** Enough of an episode to show and play it before the feed was loaded again. */
@Serializable
data class BackupEpisode(
    val guid: String,
    val title: String,
    val audioUrl: String,
    val mimeType: String? = null,
    val publishedAtMs: Long? = null,
    val durationMs: Long? = null,
    val positionMs: Long = 0L,
    val played: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    val hasProgress: Boolean get() = played || positionMs > 0L
}

@Serializable
data class BackupEpisodeRef(val feedUrl: String, val guid: String)

/** Podcast settings, which are not part of the app settings store. */
@Serializable
data class BackupPodcastSettings(
    val speed: Float = 1f,
    val autoContinue: Boolean = true,
    val downloadOnMobileData: Boolean = false,
    val suggestions: Boolean = true,
    val cleanupPlayed: Boolean = false,
    val cleanupKeepPerPodcast: Int = 0,
    val cleanupMaxBytes: Long = 0L,
    val cleanupIncludeManual: Boolean = false,
)
