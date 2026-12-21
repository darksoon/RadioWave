// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import android.content.Context
import android.net.ConnectivityManager

/** True on an unmetered connection (Wi-Fi, Ethernet); false on mobile data, a hotspot or offline. */
fun interface UnmeteredCheck {
    fun isUnmetered(): Boolean
}

class SystemUnmeteredCheck(private val context: Context) : UnmeteredCheck {
    override fun isUnmetered(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        // Data saver only restricts metered networks, so "metered" covers it as well.
        return cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }
}
