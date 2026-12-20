// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import de.darksoon.radiowave.core.podcast.model.Chapter

/** Result of [RssParser]: channel metadata plus deduplicated, playable episodes. */
data class ParsedFeed(
    val title: String,
    val author: String?,
    val description: String?,
    val artworkUrl: String?,
    val websiteUrl: String?,
    /** `itunes:new-feed-url`: the publisher moved the feed. */
    val newFeedUrl: String?,
    val episodes: List<ParsedEpisode>,
)

data class ParsedEpisode(
    /** guid, or the enclosure URL when the item has no guid. Unique within a feed. */
    val guid: String,
    val title: String,
    val description: String?,
    val audioUrl: String,
    /** MIME type from the enclosure, or derived from the file extension. */
    val mimeType: String?,
    val publishedAtMs: Long?,
    val durationMs: Long?,
    val artworkUrl: String?,
    /** Podlove Simple Chapters, normalised; empty when the item has none. */
    val chapters: List<Chapter> = emptyList(),
    /** `podcast:chapters` link (http(s) only); loaded later, when the episode is opened. */
    val chaptersUrl: String? = null,
)

class FeedParseException(message: String, cause: Throwable? = null) : Exception(message, cause)
