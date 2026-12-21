// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import java.text.Normalizer
import java.util.Locale

/** A podroll entry together with the followed podcast that recommends it. */
data class PodrollCandidate(val sourcePodcastId: Long, val feedUrl: String)

/**
 * "Suggested for you", worked out entirely on the device from [PodcastSignals]. Nothing here
 * talks to the network; callers load charts by genre id only, like a manual category pick.
 */
object PodcastRecommendations {

    /**
     * The [max] genres most of the followed podcasts belong to. Each podcast counts once per
     * genre; ties go to the genre listed first in [PodcastGenre] (the chip order).
     */
    fun topGenres(signals: Collection<PodcastSignals>, max: Int = 3): List<PodcastGenre> {
        val counts = HashMap<PodcastGenre, Int>()
        signals.forEach { podcast ->
            podcast.genreIds.mapNotNull { PodcastGenre.fromAppleId(it) }.toSet().forEach { genre ->
                counts[genre] = (counts[genre] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<PodcastGenre, Int>> { it.value }.thenBy { it.key.ordinal })
            .take(max)
            .map { it.key }
    }

    /**
     * Chart entries minus what is already followed: by Apple id when known, otherwise by a
     * loosely normalised title (shows added by RSS link have no Apple id).
     */
    fun withoutFollowed(
        items: List<ChartPodcast>,
        followedAppleIds: Set<Long>,
        followedTitles: Collection<String>,
    ): List<ChartPodcast> {
        val titles = followedTitles.map(::titleKeyOf).filter { it.isNotEmpty() }.toSet()
        return items.filterNot { it.collectionId in followedAppleIds || titleKeyOf(it.title) in titles }
    }

    /**
     * Podroll entries of all followed podcasts that are not followed themselves, each feed
     * once (first recommender wins), at most [max]. Podcasts are visited in [order].
     */
    fun podrollCandidates(
        signals: Map<Long, PodcastSignals>,
        order: List<Long>,
        followedFeedUrls: Collection<String>,
        max: Int = 12,
    ): List<PodrollCandidate> {
        val followed = followedFeedUrls.map(::feedKey).toSet()
        val seen = HashSet<String>()
        val result = ArrayList<PodrollCandidate>()
        for (podcastId in order) {
            val items = signals[podcastId]?.podroll ?: continue
            for (item in items) {
                val key = feedKey(item.feedUrl)
                if (key in followed || !seen.add(key)) continue
                result += PodrollCandidate(sourcePodcastId = podcastId, feedUrl = item.feedUrl)
                if (result.size >= max) return result
            }
        }
        return result
    }

    /** Same show despite http/https, "www." or a trailing slash. */
    internal fun feedKey(url: String): String =
        url.trim().lowercase(Locale.ROOT)
            .removePrefix("https://").removePrefix("http://").removePrefix("www.")
            .trimEnd('/')

    /** Lower-case letters and digits only, accents removed: "Die Lage!" and "die lage" match. */
    fun titleKeyOf(title: String): String {
        val decomposed = Normalizer.normalize(title.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        // NFD splits "ü" into "u" + a combining mark, which is no letter and gets dropped.
        return decomposed.filter { it.isLetterOrDigit() }
    }
}
