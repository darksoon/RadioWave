// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * Small JSON files for discovery data (chart cache, feed signals, podroll previews). Kept
 * out of the podcast database on purpose: everything here can be rebuilt from the network
 * or the next feed refresh, so a broken or missing file is simply treated as empty.
 */
internal class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val json: Json,
) {
    fun read(): T? = try {
        if (file.isFile) json.decodeFromString(serializer, file.readText()) else null
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        // SerializationException is an IllegalArgumentException.
        null
    }

    fun write(value: T) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(serializer, value))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: IOException) {
            // A cache that can't be written only costs a later re-download.
        }
    }

    fun delete() {
        file.delete()
    }
}
