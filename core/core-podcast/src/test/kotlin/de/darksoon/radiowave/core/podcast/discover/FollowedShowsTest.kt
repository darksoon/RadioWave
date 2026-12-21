// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowedShowsTest {

    private val followed = FollowedShows.of(
        shows = listOf(
            FollowedShow(1, "Lage der Nation", "https://lage.example/feed/"),
            FollowedShow(2, "Mordlust", "http://www.mord.example/rss"),
        ),
        signals = mapOf(2L to PodcastSignals(appleId = 500)),
    )

    @Test fun `opening uses apple id and feed url only`() {
        assertEquals(2L, followed.podcastIdOf(ChartPodcast(500, "Anything")))
        // Same title but no id match: not treated as followed for opening.
        assertNull(followed.podcastIdOf(ChartPodcast(999, "Lage der Nation")))
        assertEquals(1L, followed.podcastIdOfFeed("http://www.lage.example/feed"))
        assertEquals(2L, followed.podcastIdOfFeed("https://mord.example/rss/"))
        assertNull(followed.podcastIdOfFeed("https://other.example/rss"))
    }

    @Test fun `suggestion rows hide followed shows by id, feed or title`() {
        val chart = listOf(
            ChartPodcast(500, "Mordlust"),
            ChartPodcast(999, "Lage der Nation!"),
            ChartPodcast(3, "Zeitsprung"),
        )
        assertEquals(listOf(3L), followed.filterChart(chart).map { it.collectionId })

        val previews = listOf(
            PodrollPreview("https://lage.example/feed", "Other title"),
            PodrollPreview("https://x.example/feed", "MORDLUST"),
            PodrollPreview("https://y.example/feed", "New show"),
        )
        assertEquals(listOf("https://y.example/feed"), followed.filterPreviews(previews).map { it.feedUrl })
    }
}
