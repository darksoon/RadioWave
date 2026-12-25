// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station

/**
 * What the app does not put in front of anybody by itself (popular, genre and country lists,
 * similar stations, Android Auto). Searching for a station by its name still finds everything.
 *
 * The directory has no age rating, so the station's own words decide. Only whole, unambiguous
 * ones: "adult" is a music format ("adult contemporary"), "Essex" a county, "RMF MAXXX" a
 * pop station, and "eroticos" on Greek stations means love songs.
 */
object SuggestionPolicy {
    private val ADULT_WORDS = setOf(
        "porn", "porno", "pornos", "xxx", "nsfw", "bdsm", "hentai",
        "erotic", "erotica", "erotico", "erotik", "erotique", "эротика", "порно", "секс",
    )

    /** As a complete tag only: "the sex pistols" is a band. */
    private val ADULT_TAGS = setOf("sex", "adults only", "adult only")
    private val SEX = Regex("\\bsex\\b(?! pistols)")
    private val OVER_18 = Regex("(?<![0-9])18\\s?\\+")

    fun isAdult(station: Station): Boolean {
        if (OVER_18.containsMatchIn(station.name)) return true
        val name = foldAccents(station.name)
        return hasAdultWord(name) || SEX.containsMatchIn(name) || station.tags.any(::isAdultTag)
    }

    /** Somebody who picks such a genre wants to see its stations. */
    fun isAdultTag(tag: String): Boolean {
        val folded = foldAccents(tag)
        // "18" alone may be a frequency or a channel, "18+" is not.
        if (folded == "18") return OVER_18.containsMatchIn(tag)
        return folded in ADULT_TAGS || hasAdultWord(folded)
    }

    private fun hasAdultWord(folded: String): Boolean = folded.split(' ').any { it in ADULT_WORDS }

    /**
     * Sites of ordinary stations whose logo is a suggestive picture. No tag gives that away, so
     * they are listed one by one; the station stays and shows the neutral placeholder.
     */
    private val HIDDEN_LOGO_HOSTS = setOf("101smoothjazz.com")

    /** [url]: address of a logo or of the homepage a logo would be taken from. */
    fun isHiddenLogo(url: String): Boolean {
        val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?')
            .substringAfterLast('@').substringBefore(':').lowercase()
        return HIDDEN_LOGO_HOSTS.any { host == it || host.endsWith(".$it") }
    }
}
