// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

@Serializable
internal data class CachedChart(
    val fetchedAtMs: Long,
    val items: List<ChartPodcast>,
    /** Storefront the items came from (differs after a fallback); null in older files. */
    val country: String? = null,
)

/** One file per country and genre in [directory]; the last answer is kept for offline use. */
internal class ChartsCache(private val directory: File, private val json: Json) {

    fun get(country: String, genre: PodcastGenre?): CachedChart? = store(country, genre).read()

    fun put(country: String, genre: PodcastGenre?, chart: CachedChart) = store(country, genre).write(chart)

    private fun store(country: String, genre: PodcastGenre?): JsonFileStore<CachedChart> {
        val cc = country.lowercase(Locale.ROOT).filter { it in 'a'..'z' }.take(3).ifEmpty { "xx" }
        val name = "chart-$cc-${genre?.appleId ?: "all"}.json"
        return JsonFileStore(File(directory, name), CachedChart.serializer(), json)
    }
}
