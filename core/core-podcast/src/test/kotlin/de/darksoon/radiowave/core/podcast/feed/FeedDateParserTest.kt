// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class FeedDateParserTest {

    private fun utc(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun `rfc 822 standard`() {
        assertEquals(utc("2024-10-02T13:00:00Z"), FeedDateParser.parseMillis("Wed, 02 Oct 2024 13:00:00 GMT"))
        assertEquals(utc("2024-10-02T13:00:00Z"), FeedDateParser.parseMillis("Wed, 02 Oct 2024 13:00:00 +0000"))
        assertEquals(utc("2024-10-02T11:00:00Z"), FeedDateParser.parseMillis("Wed, 02 Oct 2024 13:00:00 +0200"))
        assertEquals(utc("2024-10-02T11:00:00Z"), FeedDateParser.parseMillis("Wed, 02 Oct 2024 13:00:00 +02:00"))
    }

    @Test fun `rfc 822 variants seen in the wild`() {
        // single-digit day, no weekday, no seconds
        assertEquals(utc("2024-10-01T08:30:00Z"), FeedDateParser.parseMillis("1 Oct 2024 08:30 GMT"))
        // wrong weekday is ignored
        assertEquals(utc("2024-10-02T13:00:00Z"), FeedDateParser.parseMillis("Fri, 02 Oct 2024 13:00:00 GMT"))
        // two-digit year
        assertEquals(utc("2024-10-02T12:00:00Z"), FeedDateParser.parseMillis("2 Oct 24 13:00 +0100"))
        // US zone names
        assertEquals(utc("2024-09-30T13:00:00Z"), FeedDateParser.parseMillis("Mon, 30 Sep 2024 08:00 EST"))
        assertEquals(utc("2024-07-01T15:00:00Z"), FeedDateParser.parseMillis("Mon, 01 Jul 2024 08:00:00 PDT"))
        // full names, dashes, European zone
        assertEquals(utc("2024-10-03T08:00:00Z"), FeedDateParser.parseMillis("Thursday, 03-Oct-2024 10:00:00 CEST"))
        assertEquals(utc("2024-10-03T10:00:00Z"), FeedDateParser.parseMillis("3 October 2024 10:00:00"))
        // German month names
        assertEquals(utc("2024-05-03T10:00:00Z"), FeedDateParser.parseMillis("Fr, 03 Mai 2024 12:00:00 MESZ"))
        assertEquals(utc("2024-12-24T18:00:00Z"), FeedDateParser.parseMillis("Di, 24 Dez 2024 18:00:00 GMT"))
        // "GMT+2"
        assertEquals(utc("2024-10-02T11:00:00Z"), FeedDateParser.parseMillis("Wed, 02 Oct 2024 13:00:00 GMT+2"))
        // date only
        assertEquals(utc("2024-10-02T00:00:00Z"), FeedDateParser.parseMillis("02 Oct 2024"))
        // extra whitespace
        assertEquals(utc("2024-10-02T13:00:00Z"), FeedDateParser.parseMillis("  Wed,  02 Oct   2024 13:00:00  GMT "))
        // unknown zone falls back to UTC
        assertEquals(utc("2024-10-02T13:00:00Z"), FeedDateParser.parseMillis("Wed, 02 Oct 2024 13:00:00 XYZ"))
    }

    @Test fun `iso 8601`() {
        assertEquals(utc("2024-10-05T04:00:00Z"), FeedDateParser.parseMillis("2024-10-05T06:00:00+02:00"))
        assertEquals(utc("2024-10-05T06:00:00Z"), FeedDateParser.parseMillis("2024-10-05T06:00:00Z"))
        assertEquals(utc("2024-10-05T06:00:00Z"), FeedDateParser.parseMillis("2024-10-05 06:00:00"))
        assertEquals(utc("2024-10-05T00:00:00Z"), FeedDateParser.parseMillis("2024-10-05"))
    }

    @Test fun `invalid values are null`() {
        assertNull(FeedDateParser.parseMillis(null))
        assertNull(FeedDateParser.parseMillis(""))
        assertNull(FeedDateParser.parseMillis("not a date"))
        assertNull(FeedDateParser.parseMillis("31 Feb 2024 10:00:00 GMT"))
        assertNull(FeedDateParser.parseMillis("02 Foo 2024 10:00:00 GMT"))
        assertNull(FeedDateParser.parseMillis("02 Oct 2024 25:00:00 GMT"))
    }
}
