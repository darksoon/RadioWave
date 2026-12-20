// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.chapters

import de.darksoon.radiowave.core.podcast.model.Chapter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Stores the chapters of a feed item in one text column (`episodes.chapters`). */
object ChapterCodec {

    @Serializable
    private data class Stored(
        @SerialName("s") val startMs: Long,
        @SerialName("t") val title: String,
        @SerialName("u") val url: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Stored.serializer())

    fun encode(chapters: List<Chapter>): String? {
        if (chapters.isEmpty()) return null
        return json.encodeToString(serializer, chapters.map { Stored(it.startMs, it.title, it.url) })
    }

    /** Unreadable data (should never happen) just means "no chapters". */
    fun decode(text: String?): List<Chapter> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString(serializer, text).map { Chapter(it.startMs, it.title, it.url) }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
