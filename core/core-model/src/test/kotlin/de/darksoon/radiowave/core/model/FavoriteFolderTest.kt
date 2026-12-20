// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavoriteFolderTest {
    @Test fun `normalizes whitespace and rejects blank names`() {
        assertEquals("Morning commute", FavoriteFolder.normalizeName("  Morning \n commute "))
        assertNull(FavoriteFolder.normalizeName(" \t "))
    }

    @Test fun `truncation never splits an emoji`() {
        val name = "a".repeat(FavoriteFolder.MAX_NAME_LENGTH - 1) + "\uD83D\uDE97" // 🚗 at the limit
        val cut = FavoriteFolder.truncate(name)
        assertEquals(FavoriteFolder.MAX_NAME_LENGTH - 1, cut.length)
        assertEquals(false, Character.isHighSurrogate(cut.last()))
    }

    @Test fun `name key ignores case independent of the device locale`() {
        assertEquals(FavoriteFolder.nameKey("AUTO"), FavoriteFolder.nameKey("auto"))
        assertEquals(FavoriteFolder.nameKey("İstanbul"), FavoriteFolder.nameKey("İSTANBUL"))
    }
}
