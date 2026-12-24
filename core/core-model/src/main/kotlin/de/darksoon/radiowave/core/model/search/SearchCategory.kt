// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import java.util.Locale

/** A genre ([tag], Radio Browser spelling) or a country ([countryCode], ISO 3166) a query names. */
data class SearchCategory(val tag: String? = null, val countryCode: String? = null) {

    fun matches(station: Station): Boolean = when {
        tag != null -> station.hasTag(tag)
        countryCode != null -> station.countryCode.equals(countryCode, ignoreCase = true)
        else -> false
    }

    companion object {
        /** The genre or country [query] stands for ("Hardstyle", "Klassik", "Österreich"), else null. */
        fun of(query: String): SearchCategory? {
            val keys = listOf(foldAccents(query).replace(" ", "")) + spellings(query).map { it.compact }
            for (key in keys) {
                GENRES[key]?.let { return SearchCategory(tag = it) }
            }
            for (key in keys) {
                countries[key]?.let { return SearchCategory(countryCode = it) }
            }
            return null
        }

        /** Radio Browser tags that are searched as they are … */
        private val TAGS = listOf(
            "60s", "70s", "80s", "90s", "2000s", "acoustic", "alternative", "ambient", "blues", "bollywood",
            "chill", "chillout", "christian", "christmas", "classical", "classic rock", "club", "comedy",
            "country", "dance", "dancehall", "deep house", "disco", "drum and bass", "dubstep", "easy listening",
            "edm", "electro", "electronic", "eurodance", "folk", "funk", "gospel", "hardcore", "hardstyle",
            "heavy metal", "hip hop", "hits", "house", "indie", "information", "instrumental", "jazz", "kids",
            "kpop", "latin", "lofi", "lounge", "metal", "minimal", "news", "oldies", "opera", "party", "pop",
            "progressive", "psytrance", "punk", "reggae", "reggaeton", "relax", "rnb", "rock", "salsa",
            "schlager", "ska", "smooth jazz", "soul", "soundtrack", "sport", "swing", "talk", "tango",
            "techno", "trance", "trap", "urban", "volksmusik", "world music",
        )

        /** … and other words for them. */
        private val ALIASES = mapOf(
            "60er" to "60s", "70er" to "70s", "80er" to "80s", "90er" to "90s", "2000er" to "2000s",
            "klassik" to "classical", "classic" to "classical", "nachrichten" to "news", "elektro" to "electro",
            "elektronisch" to "electronic", "weihnachten" to "christmas", "weihnachtsmusik" to "christmas",
            "kinder" to "kids", "sports" to "sport", "rap" to "hip hop", "dnb" to "drum and bass",
            "drum & bass" to "drum and bass", "r&b" to "rnb", "goa" to "psytrance", "entspannung" to "relax",
            "filmmusik" to "soundtrack", "weltmusik" to "world music", "oper" to "opera", "k-pop" to "kpop",
        )

        private val GENRES: Map<String, String> =
            (TAGS.associateWith { it } + ALIASES).mapKeys { (name, _) -> foldAccents(name).replace(" ", "") }

        private val COUNTRY_ALIASES = mapOf(
            "usa" to "US", "amerika" to "US", "america" to "US", "uk" to "GB", "england" to "GB",
            "grossbritannien" to "GB", "holland" to "NL", "tschechien" to "CZ", "czechrepublic" to "CZ",
            "tuerkei" to "TR", "turkey" to "TR",
        )

        /** German, English and device-language names of all countries. */
        private val countries: Map<String, String> by lazy {
            buildMap {
                for (code in Locale.getISOCountries()) {
                    val region = Locale.Builder().setRegion(code).build()
                    for (language in setOf(Locale.GERMAN, Locale.ENGLISH, Locale.getDefault())) {
                        spellings(region.getDisplayCountry(language)).forEach { putIfAbsent(it.compact, code) }
                    }
                }
                putAll(COUNTRY_ALIASES)
            }
        }
    }
}

/**
 * Whether the station carries [tag] in one of its spellings, also as whole words of a longer
 * one: "rock" in "classic rock", but not "ska" in "polska".
 */
fun Station.hasTag(tag: String): Boolean {
    val wanted = tagSpellings(tag).map(::foldAccents).filter { it.isNotEmpty() }
    return tags.any { own ->
        val words = " ${foldAccents(own)} "
        wanted.any { " $it " in words }
    }
}

/** The ways the directory writes [tag], itself first; at most [MAX_TAG_SPELLINGS]. */
fun tagSpellings(tag: String): List<String> {
    val name = tag.trim().lowercase(Locale.ROOT)
    return listOf(name) + TAG_SPELLINGS[name].orEmpty()
}

const val MAX_TAG_SPELLINGS = 3

private val TAG_SPELLINGS = mapOf(
    "60s" to listOf("1960s", "60er"),
    "70s" to listOf("1970s", "70er"),
    "80s" to listOf("1980s", "80er"),
    "90s" to listOf("1990s", "90er"),
    "chill" to listOf("chillout"),
    "chillout" to listOf("chill out", "chill"),
    "classical" to listOf("classic music", "klassik"),
    "drum and bass" to listOf("drum & bass", "dnb"),
    "hip hop" to listOf("hiphop"),
    "kpop" to listOf("k-pop"),
    "news" to listOf("nachrichten"),
    "rnb" to listOf("r&b", "r'n'b"),
)
