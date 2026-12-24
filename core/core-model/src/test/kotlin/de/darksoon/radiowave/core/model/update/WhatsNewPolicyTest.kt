// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.model.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewPolicyTest {
    private fun v(raw: String) = requireNotNull(AppVersion.parse(raw))

    private fun from(
        last: String?,
        current: String = "1.0.25",
        updated: Boolean = true,
        introductionDone: Boolean = true,
        ran1024: Boolean = false,
    ) = WhatsNewPolicy.updatedFrom(last, current, updated, introductionDone, ran1024)

    @Test fun `nothing after a new installation`() {
        assertNull(from(last = null, updated = false, introductionDone = false))
        assertNull(from(last = null, updated = false))
        // Installed, never opened, updated by the store, opened for the first time.
        assertNull(from(last = null, introductionDone = false))
    }

    @Test fun `first start with a recorded version tells 1_0_24 from older ones`() {
        assertEquals(v("1.0.24"), from(last = null, ran1024 = true))
        assertTrue(requireNotNull(from(last = null)) < v("1.0.0"))
    }

    @Test fun `only when the version went up`() {
        assertNull(from(last = "1.0.25"))
        assertNull(from(last = "1.0.26"))
        assertEquals(v("1.0.9"), from(last = "1.0.9", current = "1.0.10"))
        assertNull(from(last = "1.0.10", current = "1.0.9"))
    }

    @Test fun `a test build and its release are the same version`() {
        assertNull(from(last = "1.0.25-test", current = "1.0.25"))
        assertEquals(v("1.0.24"), from(last = "1.0.24", current = "1.0.25-test"))
    }

    @Test fun `names that are no version show nothing`() {
        assertNull(from(last = "test"))
        assertNull(from(last = "1.0.24", current = "test"))
    }

    private val items = listOf("a" to "1.0.25", "b" to "1.0.25", "c" to "1.0.25", "d" to "1.0.25") +
        listOf("p" to "1.0.24", "q" to "1.0.24", "r" to "1.0.24", "s" to "1.0.24")

    private fun select(from: String?) =
        WhatsNewPolicy.select(items, from?.let(::v)) { v(it.second) }.joinToString("") { it.first }

    @Test fun `from 1_0_24 only the newest version`() = assertEquals("abcd", select("1.0.24"))

    @Test fun `from 1_0_23 also what came before, six at most`() {
        assertEquals("abcpqr", select("1.0.23"))
        assertEquals("abcpqr", select("0.0"))
    }

    @Test fun `nothing new for a later version`() {
        assertEquals("", select("1.0.25"))
        assertEquals("", select("1.0.26"))
    }

    @Test fun `opened from the settings without a known version`() = assertEquals("abcd", select(null))
}
