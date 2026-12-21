// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import org.junit.Assert.assertEquals
import org.junit.Test

class PodcastRecommendationsTest {

    private fun signals(vararg genres: PodcastGenre, apple: PodcastGenre? = null) =
        PodcastSignals(feedGenreIds = genres.map { it.appleId }, appleGenreId = apple?.appleId)

    @Test fun `top genres count each podcast once and break ties by chip order`() {
        val all = listOf(
            signals(PodcastGenre.COMEDY, PodcastGenre.COMEDY, PodcastGenre.SOCIETY_CULTURE),
            signals(PodcastGenre.COMEDY, apple = PodcastGenre.COMEDY),
            signals(PodcastGenre.HISTORY, PodcastGenre.SCIENCE),
            signals(PodcastGenre.SCIENCE),
            signals(apple = PodcastGenre.NEWS),
            PodcastSignals(feedGenreIds = listOf(9999)),
        )
        assertEquals(
            listOf(PodcastGenre.COMEDY, PodcastGenre.SCIENCE, PodcastGenre.NEWS),
            PodcastRecommendations.topGenres(all, max = 3),
        )
        assertEquals(emptyList<PodcastGenre>(), PodcastRecommendations.topGenres(emptyList()))
    }

    @Test fun `followed shows are removed by apple id or title`() {
        val chart = listOf(
            ChartPodcast(1, "Lage der Nation"),
            ChartPodcast(2, "Mordlust"),
            ChartPodcast(3, "Fest & Flauschig"),
            ChartPodcast(4, "Zeitsprung"),
        )
        val left = PodcastRecommendations.withoutFollowed(
            chart,
            followedAppleIds = setOf(2L),
            followedTitles = listOf("Fest und Flauschig", "fest & flauschig!", "Lage der Natiön", "?!"),
        )
        // 2 by id, 1 and 3 by title (accent and punctuation ignored); "?!" matches nothing.
        assertEquals(listOf(4L), left.map { it.collectionId })
    }

    @Test fun `title keys ignore case, punctuation and accents`() {
        assertEquals("diesendungmitdermaus", PodcastRecommendations.titleKeyOf("Die Sendung mit der Maus!"))
        assertEquals(PodcastRecommendations.titleKeyOf("Café Über"), PodcastRecommendations.titleKeyOf("cafe uber"))
    }

    @Test fun `podroll candidates skip followed feeds and duplicates`() {
        val signals = mapOf(
            1L to PodcastSignals(podroll = listOf(
                StoredPodrollItem("https://a.example/feed"),
                StoredPodrollItem("https://followed.example/rss/"),
                StoredPodrollItem("https://b.example/feed"),
            )),
            2L to PodcastSignals(podroll = listOf(
                StoredPodrollItem("http://www.a.example/feed/"),
                StoredPodrollItem("https://c.example/feed"),
            )),
            3L to PodcastSignals(podroll = listOf(StoredPodrollItem("https://d.example/feed"))),
        )
        val result = PodcastRecommendations.podrollCandidates(
            signals = signals,
            order = listOf(2L, 1L),
            followedFeedUrls = listOf("https://followed.example/rss"),
            max = 10,
        )
        assertEquals(
            listOf(
                PodrollCandidate(2L, "http://www.a.example/feed/"),
                PodrollCandidate(2L, "https://c.example/feed"),
                PodrollCandidate(1L, "https://b.example/feed"),
            ),
            result,
        )
        assertEquals(2, PodcastRecommendations.podrollCandidates(signals, listOf(1L, 2L, 3L), emptyList(), max = 2).size)
    }
}
