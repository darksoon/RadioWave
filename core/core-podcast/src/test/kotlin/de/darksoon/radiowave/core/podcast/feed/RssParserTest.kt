// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import de.darksoon.radiowave.core.podcast.TestResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

// android.util.Xml (the platform XmlPullParser) needs the Android runtime.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RssParserTest {

    private val parser = RssParser()
    private fun utc(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun `standard itunes feed`() {
        val feed = parser.parse(TestResources.bytes("feeds/standard.xml"), baseUrl = "https://example.com/feed.xml")

        assertEquals("Test & Friends", feed.title)
        assertEquals("Jane Doe", feed.author)
        assertEquals("A weekly show about tests.", feed.description)
        assertEquals("https://example.com/cover.jpg", feed.artworkUrl)
        assertEquals("https://example.com/show", feed.websiteUrl)
        assertNull(feed.newFeedUrl)
        assertEquals(listOf("ep-3", "ep-2", "ep-1"), feed.episodes.map { it.guid })

        val ep3 = feed.episodes[0]
        assertEquals("Episode 3: Seconds", ep3.title)
        assertEquals("https://cdn.example.com/ep3.mp3", ep3.audioUrl)
        assertEquals("audio/mpeg", ep3.mimeType)
        assertEquals(3_600_000L, ep3.durationMs)
        assertEquals(utc("2024-10-02T13:00:00Z"), ep3.publishedAtMs)
        assertEquals("https://example.com/ep3.jpg", ep3.artworkUrl)
        assertEquals("Plain description", ep3.description)

        val ep2 = feed.episodes[1]
        assertEquals("audio/mp4", ep2.mimeType)
        assertEquals(3_723_000L, ep2.durationMs)
        assertEquals(utc("2024-10-01T06:30:00Z"), ep2.publishedAtMs)
        assertEquals("Show notes with a link.", ep2.description)

        val ep1 = feed.episodes[2]
        assertEquals(2_730_000L, ep1.durationMs)
        assertEquals(utc("2024-09-30T13:00:00Z"), ep1.publishedAtMs)
        assertNull(ep1.description)
    }

    @Test fun `messy feed is parsed leniently`() {
        val feed = parser.parse(TestResources.bytes("feeds/messy.xml"), baseUrl = "https://old.example.com/feed.xml")

        assertEquals("Messy Feed", feed.title)
        assertEquals("editor@example.com (Edi Tor)", feed.author)
        assertEquals("https://new.example.com/feed.rss", feed.newFeedUrl)
        // file:// enclosure, missing enclosure, missing title and the duplicate guid are dropped
        assertEquals(4, feed.episodes.size)

        val noGuid = feed.episodes[0]
        assertEquals("https://cdn.example.com/a.mp3?x=1", noGuid.guid)
        assertEquals("audio/mpeg", noGuid.mimeType)
        assertEquals(utc("2024-10-02T12:00:00Z"), noGuid.publishedAtMs)
        assertNull(noGuid.durationMs)

        val dup = feed.episodes[1]
        assertEquals("dup", dup.guid)
        assertEquals("Duplicate guid first", dup.title)
        assertEquals("https://cdn.example.com/dup1.mp3", dup.audioUrl)
        assertEquals(utc("2024-10-03T08:00:00Z"), dup.publishedAtMs)

        val relative = feed.episodes[2]
        assertEquals("Relative enclosure & bad date", relative.title)
        assertEquals("https://old.example.com/media/rel.ogg", relative.audioUrl)
        assertEquals("audio/ogg", relative.mimeType)
        assertNull(relative.publishedAtMs)
        assertNull(relative.durationMs)

        val media = feed.episodes[3]
        assertEquals("Media content only – HLS", media.title)
        assertEquals("https://cdn.example.com/stream/master.m3u8", media.audioUrl)
        assertEquals("application/x-mpegURL", media.mimeType)
        assertEquals(utc("2024-10-05T04:00:00Z"), media.publishedAtMs)
        assertEquals(3_900_000L, media.durationMs)

        assertTrue(feed.episodes.none { it.audioUrl.startsWith("file:") })
    }

    @Test fun `html page is not a feed`() {
        try {
            parser.parse(TestResources.bytes("feeds/not_a_feed.html"))
            fail("expected FeedParseException")
        } catch (expected: FeedParseException) {
            // ok
        }
    }

    @Test fun `truncated xml is reported as parse error`() {
        val broken = "<rss><channel><title>x</title><item><title>a".toByteArray()
        try {
            val feed = parser.parse(broken)
            // A lenient parser may return what it got; it must not return junk episodes.
            assertTrue(feed.episodes.isEmpty())
        } catch (expected: FeedParseException) {
            // ok
        }
    }

    @Test fun `resolveUrl accepts only http and https`() {
        assertEquals("https://a.example/x.mp3", RssParser.resolveUrl(" https://a.example/x.mp3 ", null))
        assertEquals("https://a.example/media/x.mp3", RssParser.resolveUrl("/media/x.mp3", "https://a.example/feed"))
        assertEquals("https://a.example/my%20file.mp3", RssParser.resolveUrl("https://a.example/my file.mp3", null))
        assertNull(RssParser.resolveUrl("file:///etc/passwd", null))
        assertNull(RssParser.resolveUrl("content://x/y", null))
        assertNull(RssParser.resolveUrl("javascript:alert(1)", null))
        assertNull(RssParser.resolveUrl("/relative/without/base", null))
        assertNull(RssParser.resolveUrl("", null))
    }

    @Test fun `resolveUrl escapes what real feeds leave unescaped`() {
        assertEquals("https://a.example/x.mp3?t=a%7Cb%7Bc%7D", RssParser.resolveUrl("https://a.example/x.mp3?t=a|b{c}", null))
        assertEquals("https://a.example/100%25.mp3", RssParser.resolveUrl("https://a.example/100%.mp3", null))
        assertEquals("already escaped", "https://a.example/a%20b%7C.mp3", RssParser.resolveUrl("https://a.example/a%20b%7C.mp3", null))
        assertNull("not in the host", RssParser.resolveUrl("https://a.example|b.example/x.mp3", null))
    }

    @Test fun `a huge feed keeps its newest episodes, whichever way it is sorted`() {
        val extra = 5
        val count = RssParser.MAX_EPISODES + extra
        fun feed(days: Iterable<Int>) = buildString {
            append("<rss><channel><title>Huge</title>")
            days.forEach { day ->
                val date = Instant.EPOCH.plusSeconds(day * 86_400L)
                append("<item><title>$day</title><guid>$day</guid><pubDate>$date</pubDate><enclosure url=\"https://a.example/$day.mp3\"/></item>")
            }
            append("</channel></rss>")
        }.toByteArray()

        val oldestFirst = RssParser().parse(feed(1..count)).episodes
        assertEquals(RssParser.MAX_EPISODES, oldestFirst.size)
        assertEquals((extra + 1).toString(), oldestFirst.first().guid)
        assertEquals(count.toString(), oldestFirst.last().guid)

        val newestFirst = RssParser().parse(feed(count downTo 1)).episodes
        assertEquals(count.toString(), newestFirst.first().guid)
        assertEquals((extra + 1).toString(), newestFirst.last().guid)
    }

    @Test fun `entity declarations are rejected`() {
        val bomb = """<?xml version="1.0"?>
            <!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <rss><channel><title>&x;</title></channel></rss>""".toByteArray()
        try {
            parser.parse(bomb)
            fail("expected FeedParseException")
        } catch (expected: FeedParseException) {
            // ok
        }
    }

    @Test fun `entity text inside the document body is not a declaration`() {
        val feed = parser.parse(
            "<rss><channel><title>Show</title><description><![CDATA[About <!ENTITY in XML]]></description></channel></rss>".toByteArray(),
        )
        assertEquals("Show", feed.title)
    }

    @Test fun `podlove chapters are parsed, sorted, deduplicated and sanitised`() {
        val feed = parser.parse(TestResources.bytes("feeds/chapters.xml"), baseUrl = "https://example.com/feed.xml")
        val psc = feed.episodes.first { it.guid == "psc-1" }
        assertEquals(listOf(0L, 300_000L, 750_000L, 3_723_500L), psc.chapters.map { it.startMs })
        assertEquals(listOf("Intro", "Out of order", "News", "Late topic"), psc.chapters.map { it.title })
        assertEquals("https://example.com/news", psc.chapters[2].url)
        // Non-http links from the feed are dropped.
        assertNull(psc.chapters[3].url)
        assertNull(psc.chaptersUrl)
    }

    @Test fun `podcast chapters link is kept for later and an empty psc block means no chapters`() {
        val feed = parser.parse(TestResources.bytes("feeds/chapters.xml"), baseUrl = "https://example.com/feed.xml")
        val p20 = feed.episodes.first { it.guid == "p20-1" }
        assertEquals("https://example.com/chapters/p20.json", p20.chaptersUrl)
        assertTrue(p20.chapters.isEmpty())
        val none = feed.episodes.first { it.guid == "none-1" }
        assertTrue(none.chapters.isEmpty())
        assertNull(none.chaptersUrl)
    }
}
