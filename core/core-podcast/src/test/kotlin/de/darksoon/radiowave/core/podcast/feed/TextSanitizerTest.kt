// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextSanitizerTest {

    @Test fun `html is reduced to plain text`() {
        assertEquals(
            "Hello world\nSecond & last",
            TextSanitizer.plainText("<p>Hello <b>world</b></p><p>Second &amp; last</p>"),
        )
        assertEquals("No script", TextSanitizer.plainText("No <script>alert(1)</script>script"))
        assertEquals("a < b", TextSanitizer.plainText("a &lt; b"))
        assertEquals("&lt;", TextSanitizer.plainText("&amp;lt;"))
        assertEquals("Café", TextSanitizer.plainText("Caf&#233;"))
        assertEquals("€", TextSanitizer.plainText("&#x20AC;"))
        assertNull(TextSanitizer.plainText("  <br/> "))
    }

    @Test fun `long text is capped`() {
        val text = TextSanitizer.plainText("x".repeat(5000), maxLength = 100)!!
        assertEquals(101, text.length)
    }
}
