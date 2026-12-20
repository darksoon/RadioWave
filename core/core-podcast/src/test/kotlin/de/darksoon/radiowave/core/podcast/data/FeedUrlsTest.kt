// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedUrlsTest {
    @Test fun `normalizes pasted feed links`() {
        assertEquals("https://feeds.example.com/show", FeedUrls.normalize(" feeds.example.com/show "))
        assertEquals("http://example.com/rss", FeedUrls.normalize("http://example.com/rss"))
        assertEquals("https://example.com/rss", FeedUrls.normalize("feed://example.com/rss"))
        assertEquals("https://example.com/rss", FeedUrls.normalize("itpc://example.com/rss"))
        assertEquals("https://example.com/rss", FeedUrls.normalize("pcast://example.com/rss"))
        assertEquals("https://example.com/rss", FeedUrls.normalize("feed:https://example.com/rss"))
        assertNull(FeedUrls.normalize(""))
        assertNull(FeedUrls.normalize("two words"))
        assertNull(FeedUrls.normalize("ftp://example.com/rss"))
        assertNull(FeedUrls.normalize("javascript:alert(1)"))
    }
}
