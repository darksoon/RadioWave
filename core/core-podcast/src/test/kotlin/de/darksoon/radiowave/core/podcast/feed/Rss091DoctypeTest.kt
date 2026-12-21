// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import de.darksoon.radiowave.core.podcast.TestResources
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Rss091DoctypeTest {

    private val parser = RssParser()

    @Test fun `rss 0_91 with the netscape doctype still parses`() {
        val feed = parser.parse(TestResources.bytes("feeds/rss091.xml"), baseUrl = "https://old.example.com/rss")
        assertEquals("Old School Radio", feed.title)
        assertEquals(listOf("https://old.example.com/1.mp3"), feed.episodes.map { it.audioUrl })
        // The header parse (podroll previews) accepts it as well.
        assertEquals("Old School Radio", parser.parseHeader(TestResources.bytes("feeds/rss091.xml")).title)
    }

    @Test fun `internal subset behind a 70 KB comment is rejected by the parser`() {
        val xml = "<?xml version=\"1.0\"?><!-- " + "x".repeat(70 * 1024) + " -->" +
            "<!DOCTYPE rss [<!ENTITY a \"aaaa\">]><rss><channel><title>&a;</title></channel></rss>"
        try {
            parser.parse(xml.toByteArray())
            fail("expected FeedParseException")
        } catch (expected: FeedParseException) {
        }
    }
}
