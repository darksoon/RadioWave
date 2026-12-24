// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.feature.settings

import de.darksoon.radiowave.core.model.update.AppVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewItemsTest {
    private val earlier = setOf(
        R.string.whats_new_podcasts_title,
        R.string.whats_new_alarm_title,
        R.string.whats_new_voice_title,
    )

    private fun titles(from: String?) = whatsNewItems(AppVersion.parse(from)).map { it.titleRes }

    @Test fun `every selection has four to six different points`() {
        listOf(null, "0.0", "1.0.20", "1.0.23", "1.0.24", "1.0.25", "9.0.0").forEach { from ->
            val titles = titles(from)
            assertTrue("$from: ${titles.size}", titles.size in 4..6)
            assertEquals(titles.distinct(), titles)
        }
    }

    @Test fun `podcasts, alarm and voice search only for those coming from 1_0_23 or older`() {
        assertTrue(titles("0.0").containsAll(earlier))
        assertTrue(titles("1.0.23").containsAll(earlier))
        assertTrue(titles("1.0.24").none { it in earlier })
        assertTrue(titles(null).none { it in earlier })
    }

    @Test fun `appears by itself only when there is something new`() {
        assertTrue(hasWhatsNewSince(AppVersion.parse("1.0.24")))
        assertFalse(hasWhatsNewSince(AppVersion.parse("9.0.0")))
        assertFalse(hasWhatsNewSince(null))
    }
}
