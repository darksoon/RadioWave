// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.feature.settings

import de.darksoon.radiowave.core.model.update.AppVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewItemsTest {
    private fun titles(from: String?) = whatsNewItems(AppVersion.parse(from)).map { it.titleRes }

    @Test fun `every selection has four to six different points`() {
        listOf(null, "0.0", "1.0.20", "1.0.23", "1.0.24", "1.0.25", "1.1.0", "9.0.0").forEach { from ->
            val titles = titles(from)
            assertTrue("$from: ${titles.size}", titles.size in 4..6)
            assertEquals(titles.distinct(), titles)
        }
    }

    private val newest = listOf(
        R.string.whats_new_home_title,
        R.string.whats_new_rewind_title,
        R.string.whats_new_up_next_title,
        R.string.whats_new_backup_title,
        R.string.whats_new_cleanup_title,
    )

    @Test fun `someone up to date sees everything of 1_1_0`() {
        assertEquals(newest, titles("1.0.25"))
        assertEquals(newest, titles(null))
        assertEquals(newest, titles("1.1.0"))
    }

    @Test fun `someone who skipped versions also sees the latest points of those`() {
        val skipped = listOf(R.string.whats_new_search_title, R.string.whats_new_reminders_title, R.string.whats_new_songs_title)
        assertEquals(newest.take(3) + skipped, titles("1.0.24"))
        assertEquals(newest.take(3) + skipped, titles("1.0.23"))
    }

    @Test fun `appears by itself only when there is something new`() {
        assertTrue(hasWhatsNewSince(AppVersion.parse("1.0.25")))
        assertFalse(hasWhatsNewSince(AppVersion.parse("1.1.0")))
        assertFalse(hasWhatsNewSince(AppVersion.parse("9.0.0")))
        assertFalse(hasWhatsNewSince(null))
    }
}
