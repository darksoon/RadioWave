// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DurationParserTest {

    @Test fun `plain seconds`() {
        assertEquals(3_600_000L, DurationParser.parseMillis("3600"))
        assertEquals(90_500L, DurationParser.parseMillis("90.5"))
        assertEquals(90_500L, DurationParser.parseMillis(" 90,5 "))
    }

    @Test fun `clock notation`() {
        assertEquals(3_723_000L, DurationParser.parseMillis("1:02:03"))
        assertEquals(3_723_000L, DurationParser.parseMillis("01:02:03"))
        assertEquals(3_723_000L, DurationParser.parseMillis("62:03"))
        assertEquals(62_000L, DurationParser.parseMillis("1:02"))
        assertEquals(3_723_250L, DurationParser.parseMillis("01:02:03.250"))
        assertEquals(2_730_000L, DurationParser.parseMillis("00:45:30"))
    }

    @Test fun `unit notation`() {
        assertEquals(3_900_000L, DurationParser.parseMillis("1h 5m"))
        assertEquals(45 * 60_000L, DurationParser.parseMillis("45 min"))
        assertEquals(3_723_000L, DurationParser.parseMillis("1h2m3s"))
    }

    @Test fun `garbage is null`() {
        assertNull(DurationParser.parseMillis(null))
        assertNull(DurationParser.parseMillis(""))
        assertNull(DurationParser.parseMillis("   "))
        assertNull(DurationParser.parseMillis("abc"))
        assertNull(DurationParser.parseMillis("-5"))
        assertNull(DurationParser.parseMillis("0"))
        assertNull(DurationParser.parseMillis("1::2"))
        assertNull(DurationParser.parseMillis("1:2:3:4"))
        assertNull(DurationParser.parseMillis("a:b"))
        // 1000 hours: a broken value, not a real episode
        assertNull(DurationParser.parseMillis("3600000"))
    }
}
