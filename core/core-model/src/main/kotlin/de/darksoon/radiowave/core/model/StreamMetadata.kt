// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * Represents metadata from the audio stream (e.g., ICY metadata).
 */
data class StreamMetadata(
    val title: String? = null,
    val artist: String? = null,
    val albumArtUrl: String? = null,
    /**
     * The ICY StreamTitle as the station sent it (before splitting into artist/title), or null
     * when the title came from another source. Used to compare re-sent titles and for the song
     * history.
     */
    val rawTitle: String? = null,
    /**
     * True when title/artist were not sent by the station but recognised by the phone
     * (Pixel "Now Playing", see [RecognizedTitlePolicy]). The station's own titles always
     * replace a recognised one.
     */
    val isRecognized: Boolean = false,
)

