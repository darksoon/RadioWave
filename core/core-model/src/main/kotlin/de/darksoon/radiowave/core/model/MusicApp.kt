// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.net.URLEncoder

/**
 * Music service that opens the search for a song ("Search in …" next to a title). Plain web
 * links: the service's app handles them when installed, otherwise the browser. Nothing is
 * contacted before the user taps.
 *
 * A new service is one more line here; check its search link first (also with "AC/DC").
 * TIDAL is missing because its address could not be confirmed.
 *
 * [id] is stored in the settings, never rename it.
 */
enum class MusicApp(
    val id: String,
    /** Brand name, the same in every language. Plain text only, no logos. */
    val label: String,
    private val searchBase: String,
    /** The search text is a path segment; Amazon Music and Deezer answer "%2F" there with an error page. */
    private val slashBreaksLink: Boolean = false,
) {
    SPOTIFY("spotify", "Spotify", "https://open.spotify.com/search/"),
    YOUTUBE_MUSIC("youtube_music", "YouTube Music", "https://music.youtube.com/search?q="),
    DEEZER("deezer", "Deezer", "https://www.deezer.com/search/", slashBreaksLink = true),
    APPLE_MUSIC("apple_music", "Apple Music", "https://music.apple.com/search?term="),
    AMAZON_MUSIC("amazon_music", "Amazon Music", "https://music.amazon.com/search/", slashBreaksLink = true),
    ;

    /** Search page of this service for [track]. */
    fun searchUrl(track: TrackInfo): String {
        val text = listOfNotNull(track.artist, track.title).joinToString(" ")
        val query = if (slashBreaksLink) text.replace(SLASHES, " ").trim() else text
        // URLEncoder is a form encoder ("+" for spaces); a path segment needs %20.
        // The String overload: encode(String, Charset) only exists from API 33 on.
        return searchBase + URLEncoder.encode(query, "UTF-8").replace("+", "%20")
    }

    companion object {
        val DEFAULT = SPOTIFY

        private val SLASHES = Regex("\\s*[/\\\\]\\s*")

        /** Unknown or missing values (e.g. a service removed later) fall back to [DEFAULT]. */
        fun fromId(id: String?): MusicApp = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
