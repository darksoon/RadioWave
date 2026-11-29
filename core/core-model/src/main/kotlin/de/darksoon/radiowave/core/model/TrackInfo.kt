// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.net.URLEncoder
import java.util.Locale

/**
 * A song as broadcast by the station (ICY artist/title), cleaned up for display and search.
 *
 * Built only via [TrackInfo.fromMetadata], which drops what is not a real song: empty
 * fields, a "title" that just repeats the station name (many stations send their name or
 * slogan while no song is known) and an artist field holding the station name.
 */
data class TrackInfo(
    val artist: String?,
    val title: String,
) {
    /** "Artist – Title" or just the title. */
    val displayLine: String
        get() = if (artist != null) "$artist – $title" else title

    /**
     * Search page on open.spotify.com for this song (the Spotify app claims the link if
     * installed, otherwise it opens in the browser). Only used when the user taps the
     * button — nothing is sent anywhere before that.
     */
    val spotifySearchUrl: String
        get() {
            val query = listOfNotNull(artist, title).joinToString(" ")
            // URLEncoder is a form encoder ("+" for spaces); a path segment needs %20.
            // The String overload: encode(String, Charset) only exists from API 33 on.
            val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
            return "$SPOTIFY_SEARCH_BASE$encoded"
        }

    companion object {
        const val SPOTIFY_SEARCH_BASE = "https://open.spotify.com/search/"

        fun fromMetadata(artist: String?, title: String?, stationName: String?): TrackInfo? {
            val cleanTitle = title.clean() ?: return null
            if (cleanTitle.sameAs(stationName)) return null
            val cleanArtist = artist.clean()?.takeUnless { it.sameAs(stationName) || it.sameAs(cleanTitle) }
            return TrackInfo(artist = cleanArtist, title = cleanTitle)
        }

        fun fromMetadata(metadata: StreamMetadata?, stationName: String?): TrackInfo? =
            fromMetadata(metadata?.artist, metadata?.title, stationName)

        private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

        private fun String.sameAs(other: String?): Boolean {
            val o = other?.trim() ?: return false
            return o.isNotEmpty() && lowercase(Locale.ROOT) == o.lowercase(Locale.ROOT)
        }
    }
}
