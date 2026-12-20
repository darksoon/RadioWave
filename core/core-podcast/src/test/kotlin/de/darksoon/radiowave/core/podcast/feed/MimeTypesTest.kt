// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MimeTypesTest {

    @Test fun `declared type wins and is normalized`() {
        assertEquals("audio/mpeg", MimeTypes.resolve("audio/mpeg", "https://x/a.m4a"))
        assertEquals("audio/mpeg", MimeTypes.resolve("audio/mp3", "https://x/a"))
        assertEquals("audio/mp4", MimeTypes.resolve("AUDIO/X-M4A; charset=binary", "https://x/a"))
    }

    @Test fun `falls back to the file extension`() {
        assertEquals("audio/mpeg", MimeTypes.resolve(null, "https://x/a.mp3?token=1#t=5"))
        assertEquals("audio/mpeg", MimeTypes.resolve("application/octet-stream", "https://x/a.MP3"))
        assertEquals("audio/ogg", MimeTypes.resolve("", "https://x/a.ogg"))
        assertEquals("application/x-mpegURL", MimeTypes.resolve(null, "https://x/master.m3u8"))
        assertNull(MimeTypes.resolve(null, "https://x/download"))
    }
}
