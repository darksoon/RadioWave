// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import androidx.media3.common.MediaItem
import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest

/**
 * Media3 maps the legacy session's `onPlayFromSearch(query, extras)` — what Google Assistant
 * and Android Auto's voice command call — to a [MediaItem] without id or URI whose
 * `requestMetadata` holds the query and the assistant's extras (focus, genre, artist).
 */
internal object VoiceSearchItems {

    /** The voice request behind [item], or null for an ordinary (browsed) item. */
    fun requestOrNull(item: MediaItem): VoiceSearchRequest? {
        val request = item.requestMetadata
        val query = request.searchQuery ?: return null
        if (item.mediaId.isNotBlank()) return null
        if (item.localConfiguration != null || request.mediaUri != null) return null
        val extras = request.extras
        return VoiceSearchRequest.parse(query) { key ->
            extras?.getString(key)
        }
    }
}
