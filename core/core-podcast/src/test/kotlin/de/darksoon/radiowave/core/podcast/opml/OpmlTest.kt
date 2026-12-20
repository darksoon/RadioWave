// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.opml

import de.darksoon.radiowave.core.podcast.TestResources
import de.darksoon.radiowave.core.podcast.feed.FeedParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpmlTest {

    @Test fun `import finds nested feeds, drops duplicates and unsafe urls`() {
        val entries = Opml.parse(TestResources.bytes("opml/subscriptions.opml"))
        assertEquals(
            listOf(
                OpmlEntry("https://example.com/daily.xml", "Daily & News", "https://example.com/daily"),
                OpmlEntry("http://tech.example.org/rss", "Tech", null),
            ),
            entries,
        )
    }

    @Test fun `export round trips titles with special characters`() {
        val original = listOf(
            OpmlEntry("https://example.com/a.xml?x=1&y=2", "Tom & Jerry's <Show> \"live\"", "https://example.com"),
            OpmlEntry("https://example.org/b.rss", null),
        )
        val xml = Opml.write(original)
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(xml.contains("xmlUrl=\"https://example.com/a.xml?x=1&amp;y=2\""))

        val parsed = Opml.parse(xml.toByteArray(Charsets.UTF_8))
        assertEquals(
            listOf(
                original[0],
                // without a title the URL is used as text
                OpmlEntry("https://example.org/b.rss", "https://example.org/b.rss"),
            ),
            parsed,
        )
    }

    @Test fun `escape drops control characters`() {
        assertEquals("ab&#10;c", Opml.escape("a\u0001b\nc"))
    }

    @Test fun `non opml files are rejected`() {
        try {
            Opml.parse("<rss><channel><title>x</title></channel></rss>".toByteArray())
            fail("expected FeedParseException")
        } catch (expected: FeedParseException) {
            // ok
        }
    }

    @Test fun `entity declarations are rejected`() {
        val bomb = """<?xml version="1.0"?>
            <!DOCTYPE opml [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;">]>
            <opml version="2.0"><body><outline xmlUrl="https://x/&b;"/></body></opml>""".toByteArray()
        try {
            Opml.parse(bomb)
            fail("expected FeedParseException")
        } catch (expected: FeedParseException) {
            // ok
        }
    }

    @Test fun `import is capped`() {
        val outlines = (1..(Opml.MAX_ENTRIES + 20)).joinToString("") { "<outline xmlUrl=\"https://x.example/$it.xml\"/>" }
        val entries = Opml.parse("<opml version=\"2.0\"><body>$outlines</body></opml>".toByteArray())
        assertEquals(Opml.MAX_ENTRIES, entries.size)
    }
}
