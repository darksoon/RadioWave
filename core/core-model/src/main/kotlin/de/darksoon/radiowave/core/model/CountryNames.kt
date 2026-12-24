// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.util.Locale

/**
 * Name of the country [code] (ISO 3166) in the language of [locale]. The directory only has
 * English names; that [fallback] is used when the code is missing or unknown.
 */
fun localizedCountryName(code: String?, fallback: String?, locale: Locale): String? {
    val region = code?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all { char -> char in 'A'..'Z' } }
    val name = region?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(locale) }
    // Unknown codes come back as the code itself.
    return name?.takeIf { it.isNotBlank() && it != region }
        ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
        ?: region
}
