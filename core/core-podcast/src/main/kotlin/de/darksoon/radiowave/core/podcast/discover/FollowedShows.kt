// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

/** A followed podcast as far as discovery cares. */
data class FollowedShow(val id: Long, val title: String, val feedUrl: String)

/**
 * What is followed, for opening and filtering suggestions. Opening an existing subscription
 * relies only on reliable keys (Apple id, feed URL); the loose title match only hides
 * entries from suggestion rows, it never decides what opens.
 */
class FollowedShows private constructor(
    private val byAppleId: Map<Long, Long>,
    private val byFeedKey: Map<String, Long>,
    private val titleKeys: Set<String>,
) {
    /** Podcast id of a chart entry that is followed (by Apple id), else null. */
    fun podcastIdOf(item: ChartPodcast): Long? = byAppleId[item.collectionId]

    fun podcastIdOfApple(appleId: Long): Long? = byAppleId[appleId]

    /** Podcast id of a followed feed, tolerant of http/https, "www." and a trailing slash. */
    fun podcastIdOfFeed(feedUrl: String): Long? = byFeedKey[PodcastRecommendations.feedKey(feedUrl)]

    /** Chart entries minus followed shows (by Apple id or, loosely, by title). */
    fun filterChart(items: List<ChartPodcast>): List<ChartPodcast> =
        items.filterNot { it.collectionId in byAppleId || PodcastRecommendations.titleKeyOf(it.title) in titleKeys }

    /** Podroll previews minus followed shows (by feed URL or title). */
    fun filterPreviews(items: List<PodrollPreview>): List<PodrollPreview> =
        items.filterNot { podcastIdOfFeed(it.feedUrl) != null || PodcastRecommendations.titleKeyOf(it.title) in titleKeys }

    companion object {
        val NONE = FollowedShows(emptyMap(), emptyMap(), emptySet())

        fun of(shows: List<FollowedShow>, signals: Map<Long, PodcastSignals>): FollowedShows = FollowedShows(
            byAppleId = shows.mapNotNull { show -> signals[show.id]?.appleId?.let { it to show.id } }.toMap(),
            byFeedKey = shows.associate { PodcastRecommendations.feedKey(it.feedUrl) to it.id },
            titleKeys = shows.map { PodcastRecommendations.titleKeyOf(it.title) }.filter { it.isNotEmpty() }.toSet(),
        )
    }
}
