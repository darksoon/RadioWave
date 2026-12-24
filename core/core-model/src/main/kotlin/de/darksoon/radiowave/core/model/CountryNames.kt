// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.util.Locale

/** Radio Browser names countries in English only; the code gives the name in the app language. */
object CountryNames {
    private val REGION = Regex("[A-Za-z]{2}")

    /** Name of [code] in [locale]; [fallback] (the directory's name) for a missing or unknown code. */
    fun display(code: String?, fallback: String?, locale: Locale): String? {
        val region = code?.trim()?.takeIf { REGION.matches(it) }
        val name = region?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(locale) }
        return name?.takeIf { it.isNotBlank() && !it.equals(region, ignoreCase = true) }
            ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
            ?: region
    }
}
