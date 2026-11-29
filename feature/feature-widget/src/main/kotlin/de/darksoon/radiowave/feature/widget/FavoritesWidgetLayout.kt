// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

/** Which arrangement the widget uses for the size the launcher gives it. */
enum class WidgetLayout { COMPACT, LIST, GRID }

/**
 * Size rules for the responsive widget (all values in dp). Kept free of Glance types so
 * they are unit-tested; [FavoritesWidget] maps the launcher sizes onto them.
 */
object FavoritesWidgetLayout {
    /** Below this height only the now-playing row with play/pause fits. */
    const val MIN_LIST_HEIGHT_DP = 110f

    /** From this width the favorites are shown as tiles instead of rows. */
    const val MIN_GRID_WIDTH_DP = 250f

    /** Width a logo tile needs including its label (48 dp touch target + padding). */
    const val GRID_CELL_WIDTH_DP = 84f

    const val MIN_GRID_COLUMNS = 3
    const val MAX_GRID_COLUMNS = 5

    fun layoutFor(widthDp: Float, heightDp: Float): WidgetLayout = when {
        heightDp < MIN_LIST_HEIGHT_DP -> WidgetLayout.COMPACT
        widthDp < MIN_GRID_WIDTH_DP -> WidgetLayout.LIST
        else -> WidgetLayout.GRID
    }

    fun gridColumns(widthDp: Float): Int =
        (widthDp / GRID_CELL_WIDTH_DP).toInt().coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS)
}
