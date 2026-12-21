// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoRootLayoutTest {

    @Test
    fun `root has three tabs without podcasts`() {
        assertEquals(
            listOf(AutoRootLayout.Tab.FAVORITES, AutoRootLayout.Tab.QUICK_ACCESS, AutoRootLayout.Tab.DISCOVER),
            AutoRootLayout.tabs(showPodcasts = false),
        )
    }

    @Test
    fun `podcasts are the fourth tab and the root never exceeds Android Auto's limit`() {
        val tabs = AutoRootLayout.tabs(showPodcasts = true)
        assertEquals(AutoRootLayout.Tab.PODCASTS, tabs.last())
        assertTrue(tabs.size <= AutoRootLayout.MAX_TABS)
    }
}
