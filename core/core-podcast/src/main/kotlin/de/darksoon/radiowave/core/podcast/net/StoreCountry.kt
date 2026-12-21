// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import android.content.Context
import android.content.res.Resources
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Apple storefront for search and charts: the region of the *system* locale (the app may run
 * with its own language such as plain "de", which has no region), else the country of the
 * mobile network or SIM, else `us`.
 */
class StoreCountry(private val context: Context) {

    fun current(): String {
        val system = runCatching { Resources.getSystem().configuration.locales[0]?.country }.getOrNull()
        val telephony = runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull()
        return pick(
            system,
            runCatching { telephony?.networkCountryIso }.getOrNull(),
            runCatching { telephony?.simCountryIso }.getOrNull(),
        )
    }

    companion object {
        const val FALLBACK = "us"

        /** First valid two-letter code, lower-case; [FALLBACK] when none is. */
        fun pick(vararg candidates: String?): String =
            candidates.firstNotNullOfOrNull { raw ->
                raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
            } ?: FALLBACK
    }
}
