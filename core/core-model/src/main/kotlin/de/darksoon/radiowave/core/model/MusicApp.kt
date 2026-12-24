// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.net.URLEncoder

/**
 * Music service that opens the search for a song ("Search in …" next to a title). Plain web
 * links: the service's app handles them when installed, otherwise the browser. Nothing is
 * contacted before the user taps.
 *
 * [id] is stored in the settings, never rename it.
 */
enum class MusicApp(
    val id: String,
    private val searchBase: String,
    /** The search text is a path segment; Amazon Music and Deezer answer "%2F" there with an error page. */
    private val slashBreaksLink: Boolean = false,
) {
    SPOTIFY("spotify", "https://open.spotify.com/search/"),
    YOUTUBE_MUSIC("youtube_music", "https://music.youtube.com/search?q="),
    DEEZER("deezer", "https://www.deezer.com/search/", slashBreaksLink = true),
    APPLE_MUSIC("apple_music", "https://music.apple.com/search?term="),
    AMAZON_MUSIC("amazon_music", "https://music.amazon.com/search/", slashBreaksLink = true),
    TIDAL("tidal", "https://tidal.com/search?q="),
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
