// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PodcastGenreTest {

    @Test fun `feed category names map to top-level genres`() {
        assertEquals(PodcastGenre.SOCIETY_CULTURE, PodcastGenre.fromCategoryName("Society & Culture"))
        assertEquals(PodcastGenre.SOCIETY_CULTURE, PodcastGenre.fromCategoryName(" society &amp; culture "))
        assertEquals(PodcastGenre.SOCIETY_CULTURE, PodcastGenre.fromCategoryName("Society and Culture"))
        assertEquals(PodcastGenre.TRUE_CRIME, PodcastGenre.fromCategoryName("True Crime"))
        // Subcategory and pre-2019 names.
        assertEquals(PodcastGenre.NEWS, PodcastGenre.fromCategoryName("Daily News"))
        assertEquals(PodcastGenre.HEALTH_FITNESS, PodcastGenre.fromCategoryName("Health"))
        assertEquals(PodcastGenre.LEISURE, PodcastGenre.fromCategoryName("Games & Hobbies"))
        assertNull(PodcastGenre.fromCategoryName("Podcasts"))
        assertNull(PodcastGenre.fromCategoryName(null))
    }

    @Test fun `apple ids`() {
        assertEquals(PodcastGenre.HEALTH_FITNESS, PodcastGenre.fromAppleId(1512))
        assertNull(PodcastGenre.fromAppleId(1527))
        assertNull(PodcastGenre.fromAppleId(null))
        assertEquals(PodcastGenre.entries.size, PodcastGenre.entries.map { it.appleId }.toSet().size)
    }
}
