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
    /** Top-level `itunes:category` names of the channel, in feed order (subcategories dropped). */
    val categories: List<String> = emptyList(),
    /** Podcasting 2.0 `podcast:podroll`: shows the publisher recommends (feed URL known). */
    val podroll: List<PodrollItem> = emptyList(),
)

/**
 * One `podcast:remoteItem` of a `podcast:podroll`. Only entries with an http(s) feed URL are
 * kept: a bare feedGuid could only be resolved through a third-party index.
 */
data class PodrollItem(
    val feedUrl: String,
    val feedGuid: String? = null,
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
