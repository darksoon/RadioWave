// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class PodcastOpmlImporterTest {

    @Test fun `readBounded reads small streams and refuses large ones`() {
        val small = ByteArray(1000) { 1 }
        assertEquals(1000, PodcastOpmlImporter.readBounded(ByteArrayInputStream(small), 1000).size)
        try {
            PodcastOpmlImporter.readBounded(ByteArrayInputStream(ByteArray(1001)), 1000)
            fail("expected IOException")
        } catch (expected: IOException) {
            // ok
        }
    }
}
