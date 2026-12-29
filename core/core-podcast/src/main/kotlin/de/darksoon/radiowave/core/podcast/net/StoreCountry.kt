// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import android.content.res.Resources
import java.util.Locale

/**
 * Apple storefront for search and charts: the region the user set in the *system* language
 * settings (the app may run with its own language such as plain "de", which has no region),
 * else `us`. Never the mobile network or SIM: that would tell Apple roughly where the user is.
 */
class StoreCountry {

    fun current(): String =
        pick(runCatching { Resources.getSystem().configuration.locales[0]?.country }.getOrNull())

    companion object {
        const val FALLBACK = "us"

        /** First valid two-letter code, lower-case; [FALLBACK] when none is. */
        fun pick(vararg candidates: String?): String =
            candidates.firstNotNullOfOrNull { raw ->
                raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
            } ?: FALLBACK
    }
}
