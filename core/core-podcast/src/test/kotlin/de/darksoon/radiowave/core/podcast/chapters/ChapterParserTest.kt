// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.chapters

import de.darksoon.radiowave.core.podcast.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterParserTest {

    private fun json(text: String) = ChapterParser.parseJson(text.toByteArray(), baseUrl = "https://example.com/c.json")

    @Test fun `normal play time variants`() {
        assertEquals(0L, ChapterParser.parseNpt("0"))
        assertEquals(0L, ChapterParser.parseNpt("00:00:00.000"))
        assertEquals(62_500L, ChapterParser.parseNpt("62.5"))
        assertEquals(750_000L, ChapterParser.parseNpt("12:30"))
        assertEquals(3_723_500L, ChapterParser.parseNpt("1:02:03.5"))
        assertEquals(3_723_000L, ChapterParser.parseNpt(" 01:02:03 "))
        assertEquals(36_000_000L, ChapterParser.parseNpt("10:00:00"))
    }

    @Test fun `broken normal play time is rejected`() {
        listOf(null, "", " ", "abc", "-5", "1:-2", "1:2:3:4", "12:60", "1:60:00", "1::2", "1:2x", "1e3", "NaN").forEach {
            assertNull("'$it' must not parse", ChapterParser.parseNpt(it))
        }
        // Above the 100 h sanity limit.
        assertNull(ChapterParser.parseNpt("101:00:00"))
    }

    @Test fun `podcasting 2_0 json chapters`() {
        val chapters = json(
            """
            {"version":"1.2.0","chapters":[
              {"startTime":0,"title":"Intro"},
              {"startTime":62.5,"title":"<i>Main</i> topic","url":"/notes#main","img":"https://x/y.jpg"},
              {"startTime":90,"title":"Artwork only","toc":false},
              {"startTime":"00:03:00","title":"String start"},
              {"startTime":240}
            ]}
            """,
        )
        assertEquals(listOf(0L, 62_500L, 180_000L, 240_000L), chapters.map { it.startMs })
        assertEquals(listOf("Intro", "Main topic", "String start", ""), chapters.map { it.title })
        // Relative links resolve against the chapters file.
        assertEquals("https://example.com/notes#main", chapters[1].url)
    }

    @Test fun `broken json yields no chapters instead of an exception`() {
        listOf(
            "",
            "not json",
            "[]",
            "{\"chapters\":{}}",
            "{\"chapters\":[1,2,\"x\"]}",
            "{\"chapters\":[{\"title\":\"no start\"}]}",
            "{\"chapters\":[{\"startTime\":-1,\"title\":\"negative\"}]}",
            "{\"chapters\":[{\"startTime\":\"soon\",\"title\":\"garbage\"}]}",
            "{\"chapters\":[{\"startTime\":1e400,\"title\":\"infinite\"}]}",
            "{\"chapters\":[{\"startTime\":0,\"title\":\"cut",
            "[".repeat(100_000),
        ).forEach { input ->
            assertTrue("'${input.take(40)}' must give no chapters", json(input).isEmpty())
        }
        assertTrue(ChapterParser.parseJson(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00), null).isEmpty())
    }

    @Test fun `normalize sorts, deduplicates, caps and drops unsafe links`() {
        val raw = (0 until ChapterParser.MAX_CHAPTERS + 50).map { RawChapter(it * 1000L, "C$it", null) }.reversed() +
            RawChapter(5_000L, "Duplicate", null) +
            RawChapter(-1L, "Negative", null) +
            RawChapter(1_000L, "x", "javascript:alert(1)")
        val chapters = ChapterParser.normalize(raw, baseUrl = null)
        assertEquals(ChapterParser.MAX_CHAPTERS, chapters.size)
        assertEquals(chapters.sortedBy { it.startMs }, chapters)
        assertEquals(chapters.size, chapters.map { it.startMs }.distinct().size)
        assertTrue(chapters.none { it.startMs < 0 })
        assertTrue(chapters.all { it.url == null })
    }

    @Test fun `long titles are cut and kept on one line`() {
        val chapters = ChapterParser.normalize(listOf(RawChapter(0, "a\nb " + "x".repeat(500), null)), null)
        assertTrue(chapters.single().title.length <= 201)
        assertTrue('\n' !in chapters.single().title)
    }

    @Test fun `current chapter index follows the position`() {
        val chapters = listOf(Chapter(10_000, "A"), Chapter(20_000, "B"), Chapter(30_000, "C"))
        assertEquals(-1, ChapterParser.indexAt(chapters, 0))
        assertEquals(0, ChapterParser.indexAt(chapters, 10_000))
        assertEquals(1, ChapterParser.indexAt(chapters, 29_999))
        assertEquals(2, ChapterParser.indexAt(chapters, 99_000))
        assertEquals(-1, ChapterParser.indexAt(emptyList(), 5_000))
    }

    @Test fun `chapters after the end of the episode are dropped`() {
        val chapters = listOf(Chapter(0, "A"), Chapter(59_000, "B"), Chapter(60_000, "C"), Chapter(90_000, "D"))
        assertEquals(listOf("A", "B"), ChapterParser.withinDuration(chapters, 60_000).map { it.title })
        // Unknown length: keep all.
        assertEquals(chapters, ChapterParser.withinDuration(chapters, null))
        assertEquals(chapters, ChapterParser.withinDuration(chapters, 0))
    }
}
