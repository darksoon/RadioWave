// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class FavoritesWidgetLayoutTest {

    @Test
    fun `low widgets only show the now playing row`() {
        assertEquals(WidgetLayout.COMPACT, FavoritesWidgetLayout.layoutFor(110f, 48f))
        assertEquals(WidgetLayout.COMPACT, FavoritesWidgetLayout.layoutFor(400f, 100f))
    }

    @Test
    fun `narrow widgets list, wide widgets use tiles`() {
        assertEquals(WidgetLayout.LIST, FavoritesWidgetLayout.layoutFor(180f, 120f))
        assertEquals(WidgetLayout.LIST, FavoritesWidgetLayout.layoutFor(249f, 300f))
        assertEquals(WidgetLayout.GRID, FavoritesWidgetLayout.layoutFor(250f, 120f))
    }

    @Test
    fun `grid columns grow with width within bounds`() {
        assertEquals(3, FavoritesWidgetLayout.gridColumns(250f))
        assertEquals(4, FavoritesWidgetLayout.gridColumns(340f))
        assertEquals(5, FavoritesWidgetLayout.gridColumns(430f))
        assertEquals(5, FavoritesWidgetLayout.gridColumns(900f))
        assertEquals(3, FavoritesWidgetLayout.gridColumns(100f))
    }

    @Test
    fun `declared responsive sizes map onto distinct layouts`() {
        fun layout(size: androidx.compose.ui.unit.DpSize) =
            FavoritesWidgetLayout.layoutFor(size.width.value, size.height.value)
        assertEquals(WidgetLayout.COMPACT, layout(FavoritesWidget.COMPACT_SIZE))
        assertEquals(WidgetLayout.LIST, layout(FavoritesWidget.LIST_SIZE))
        assertEquals(WidgetLayout.GRID, layout(FavoritesWidget.GRID_3_SIZE))
        assertEquals(3, FavoritesWidgetLayout.gridColumns(FavoritesWidget.GRID_3_SIZE.width.value))
        assertEquals(4, FavoritesWidgetLayout.gridColumns(FavoritesWidget.GRID_4_SIZE.width.value))
        assertEquals(5, FavoritesWidgetLayout.gridColumns(FavoritesWidget.GRID_5_SIZE.width.value))
    }
}
