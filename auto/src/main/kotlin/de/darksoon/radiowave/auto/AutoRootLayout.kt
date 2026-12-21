// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

/**
 * Tabs of the Android Auto browse root. Android Auto shows at most four tabs and asks for
 * browsable root children only, so the root never holds more than [MAX_TABS] folders and no
 * playable entries ("continue" and "surprise me" live in Quick Access, top stations and genres
 * together in Discover).
 */
internal object AutoRootLayout {
    const val MAX_TABS = 4

    enum class Tab { FAVORITES, QUICK_ACCESS, DISCOVER, PODCASTS }

    fun tabs(showPodcasts: Boolean): List<Tab> = buildList {
        add(Tab.FAVORITES)
        add(Tab.QUICK_ACCESS)
        add(Tab.DISCOVER)
        if (showPodcasts) add(Tab.PODCASTS)
    }.take(MAX_TABS)
}
