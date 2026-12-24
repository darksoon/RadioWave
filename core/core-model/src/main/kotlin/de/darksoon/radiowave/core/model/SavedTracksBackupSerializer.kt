// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder

/** Reads the songs of a backup one by one; an entry that can't be read becomes null. */
internal object SavedTracksBackupSerializer : KSerializer<List<SavedTrack?>> {
    private val list = ListSerializer(SavedTrack.serializer().nullable)

    override val descriptor = list.descriptor

    override fun serialize(encoder: Encoder, value: List<SavedTrack?>) = list.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<SavedTrack?> {
        if (decoder !is JsonDecoder) return list.deserialize(decoder)
        val entries = decoder.decodeJsonElement() as? JsonArray ?: return listOf(null)
        return entries.map { entry ->
            // SerializationException is an IllegalArgumentException.
            try {
                decoder.json.decodeFromJsonElement(SavedTrack.serializer(), entry)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
