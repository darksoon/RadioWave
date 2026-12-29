// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamQualityLabelTest {
    @Test
    fun `a format the directory does not know is left out`() {
        assertNull(codecLabel("UNKNOWN"))
        assertNull(codecLabel(" unknown "))
        assertNull(codecLabel(""))
        assertNull(codecLabel(null))
        assertEquals("320 kbps", formatStreamQualityLabel("UNKNOWN", 320))
        assertNull(formatStreamQualityLabel("UNKNOWN", 0))
    }

    @Test
    fun `known formats stay as they were`() {
        assertEquals("AAC+", codecLabel("aac+"))
        assertEquals("MP3 128 kbps", formatStreamQualityLabel("mp3", 128))
    }
}
