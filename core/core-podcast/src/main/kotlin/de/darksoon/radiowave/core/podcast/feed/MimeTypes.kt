// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import java.util.Locale

/**
 * MIME type of an episode: the enclosure's `type` when it is usable, otherwise derived from
 * the URL's file extension. ExoPlayer sniffs the container anyway; the type only matters as a
 * hint (e.g. HLS) and for the UI.
 */
object MimeTypes {

    private val byExtension = mapOf(
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "mp4" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/opus",
        "flac" to "audio/flac",
        "wav" to "audio/wav",
        "m3u8" to "application/x-mpegURL",
    )

    fun resolve(declared: String?, url: String): String? {
        val type = declared?.trim()?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()
        val usable = type != null && type.contains('/') &&
            type != "application/octet-stream" && type != "binary/octet-stream"
        if (usable) return normalize(type!!)
        return fromUrl(url)
    }

    fun fromUrl(url: String): String? {
        val path = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return byExtension[extension]
    }

    private fun normalize(type: String): String = when (type) {
        "audio/mp3", "audio/x-mp3", "audio/mpeg3", "audio/x-mpeg" -> "audio/mpeg"
        "audio/x-m4a", "audio/m4a" -> "audio/mp4"
        else -> type
    }
}
