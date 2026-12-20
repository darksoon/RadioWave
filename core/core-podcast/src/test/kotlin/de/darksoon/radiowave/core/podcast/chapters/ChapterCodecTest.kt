// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.chapters

import de.darksoon.radiowave.core.podcast.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterCodecTest {

    @Test fun `round trip`() {
        val chapters = listOf(Chapter(0, "Intro"), Chapter(62_500, "Über \"Quotes\"", "https://example.com/a?b=c"))
        assertEquals(chapters, ChapterCodec.decode(ChapterCodec.encode(chapters)))
    }

    @Test fun `no chapters is stored as null`() {
        assertNull(ChapterCodec.encode(emptyList()))
        assertTrue(ChapterCodec.decode(null).isEmpty())
        assertTrue(ChapterCodec.decode("").isEmpty())
    }

    @Test fun `unreadable stored data means no chapters`() {
        assertTrue(ChapterCodec.decode("{broken").isEmpty())
        assertTrue(ChapterCodec.decode("{\"s\":1}").isEmpty())
    }
}
