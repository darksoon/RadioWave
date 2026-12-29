// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.model.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    private fun v(raw: String) = requireNotNull(AppVersion.parse(raw)) { raw }

    @Test fun `numbers are compared as numbers`() {
        assertTrue(v("1.0.9") < v("1.0.10"))
        assertTrue(v("1.0.24") < v("1.0.25"))
        assertTrue(v("1.0.99") < v("1.1.0"))
        assertTrue(v("1.9.0") < v("1.10.0"))
        assertTrue(v("9.9.9") < v("10.0.0"))
    }

    @Test fun `missing numbers count as zero`() {
        assertEquals(v("1.1"), v("1.1.0"))
        assertEquals(v("1.1").hashCode(), v("1.1.0").hashCode())
        assertTrue(v("1.1") < v("1.1.0.1"))
    }

    @Test fun `a release tag is the same version`() {
        assertEquals(v("1.0.25"), v("v1.0.25"))
        assertEquals("1.0.25", v(" v1.0.25 ").toString())
    }

    @Test fun `a pre-release comes before its release`() {
        assertTrue(v("1.0.25-rc1") < v("1.0.25"))
        assertTrue(v("1.0.25-rc1") > v("1.0.24"))
        assertTrue(v("1.0.25-rc1").isPreRelease)
        assertFalse(v("1.0.25").isPreRelease)
        assertEquals(v("1.0.25"), v("1.0.25-rc1").release)
    }

    @Test fun `anything else is no version`() {
        listOf(null, "", "test", "1", "1.", "1..2", "1.0.x", "1.0.25 beta", "99999999999.1", "-1.0", "1.0.25-<b>")
            .forEach { assertNull(it, AppVersion.parse(it)) }
    }
}
