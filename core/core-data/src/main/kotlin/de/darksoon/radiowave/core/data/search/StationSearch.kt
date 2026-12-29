// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.search

import de.darksoon.radiowave.core.data.repository.DirectoryAnswer
import de.darksoon.radiowave.core.data.repository.DirectoryQuery
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.search.SearchCategory
import de.darksoon.radiowave.core.model.search.StationSearchRanker
import de.darksoon.radiowave.core.model.search.StationSearchRanker.Tier
import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** What the search screen asks for: text and filters, freely combined. */
data class SearchRequest(
    val query: String = "",
    val countryCode: String? = null,
    val tag: String? = null,
) {
    val isEmpty: Boolean get() = query.isEmpty() && countryCode == null && tag == null
}

/** Unordered stations for a request; [StationSearchRanker] decides what fits and in which order. */
data class SearchCandidates(
    val stations: List<Station>,
    /** No further candidates follow. */
    val isFinal: Boolean,
    val limitReached: Boolean = false,
    /** Popular stations among those without a click count. */
    val popularIds: Set<String> = emptySet(),
)

/**
 * Collects the candidates for the typed search: first what the device knows, then the
 * directory. The directory only finds literal parts of a name, so other spellings
 * ("hard base", "eins live") and, if nothing fits at all, parts of a possibly mistyped word
 * are asked for as well — one after the other and only as long as nothing suitable came back.
 */
@Singleton
class StationSearch @Inject constructor(
    private val repository: StationRepository,
) {
    fun search(request: SearchRequest, forceRefresh: Boolean = false): Flow<SearchCandidates> = flow {
        val query = request.query.trim()
        val pool = LinkedHashMap<String, Station>()
        var limitReached = false
        var failed = false
        var popularIds = emptySet<String>()
        val context = currentCoroutineContext()

        fun add(answer: DirectoryAnswer) {
            answer.stations.forEach { pool[it.uuid] = it }
            popularIds = popularIds + answer.popularIds
            failed = failed || answer.failed
            limitReached = limitReached || answer.limitReached
        }

        // A filter that is already set decides; the text is then only a name.
        val category = SearchCategory.of(query)?.takeIf {
            (it.tag == null || request.tag == null) && (it.countryCode == null || request.countryCode == null)
        }
        fun named(name: String, limit: Int = DirectoryQuery.DEFAULT_LIMIT) =
            DirectoryQuery(name, request.countryCode, request.tag, limit)
        val categoryQuery = category?.let {
            DirectoryQuery(countryCode = it.countryCode ?: request.countryCode, tag = it.tag ?: request.tag)
        }

        val names = VoiceStationRanker.directoryQueries(query)
        // Similar names once are enough; the other spellings only differ in spaces and digits.
        val local = names.mapIndexed { index, name -> named(name).copy(typoTolerant = index == 0) }
            .ifEmpty { listOf(named("")) } + listOfNotNull(categoryQuery)
        local.forEach { add(repository.findCached(it)) }
        if (pool.isNotEmpty()) {
            emit(SearchCandidates(pool.values.toList(), isFinal = false, limitReached = limitReached, popularIds = popularIds))
        }

        coroutineScope {
            val byCategory = categoryQuery?.let { async { repository.findInDirectory(it, forceRefresh) } }
            add(repository.findInDirectory(named(names.firstOrNull().orEmpty()), forceRefresh))
            byCategory?.let { add(it.await()) }
        }

        fun best() = StationSearchRanker
            .rank(query, pool.values.toList(), category, checkCancelled = { context.ensureActive() })
            .firstOrNull()
        for (name in names.drop(1)) {
            if (failed) break
            val best = best()
            if (best != null && best.tier <= Tier.NAME_START) break
            add(repository.findInDirectory(named(name), forceRefresh))
        }

        fun foundSomething(): Boolean {
            val best = best() ?: return false
            return best.tier != Tier.SIMILAR || best.typos <= CLOSE_TYPOS
        }
        if (!failed && query.isNotEmpty() && !foundSomething()) {
            // Probably still typing — ask for word parts only once the user pauses.
            delay(TYPO_DELAY_MS)
            for (part in typoParts(query)) {
                add(repository.findInDirectory(named(part, TYPO_LIMIT)))
                if (failed || foundSomething()) break
            }
            // The limit concerned the word part, not the stations that fit.
            limitReached = false
        }
        emit(SearchCandidates(pool.values.toList(), isFinal = true, limitReached = limitReached, popularIds = popularIds))
    }

    companion object {
        const val TYPO_DELAY_MS = 400L
        const val TYPO_LIMIT = 200
        private const val MAX_TYPO_REQUESTS = 3
        private const val MIN_PART_LENGTH = 3
        private const val CLOSE_TYPOS = 2

        /**
         * Parts of [query] that are probably spelled right although the whole is not: with one
         * slip, one half of a word is intact ("harbase" → "base", "har"), and so are the other
         * words. The directory's answers are then compared with the whole query on the device.
         */
        internal fun typoParts(query: String): List<String> {
            val words = query.lowercase(Locale.ROOT)
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { StationNameNormalizer.analyze(it).coreTokens.isNotEmpty() || !it.isAscii() }
                .filter { it.length >= MIN_PART_LENGTH }
                .sortedByDescending { it.length }
            val longest = words.firstOrNull() ?: return emptyList()
            val withUmlauts = longest.replace("ae", "ä").replace("oe", "ö").replace("ue", "ü")
            val half = longest.length / 2
            return buildList {
                if (withUmlauts != longest) add(withUmlauts)
                if (words.size > 1) addAll(words)
                add(longest.substring(half))
                add(longest.substring(0, half))
            }
                .filter { it.length >= MIN_PART_LENGTH }
                .distinct()
                .take(MAX_TYPO_REQUESTS)
        }

        private fun String.isAscii() = all { it.code < 128 }
    }
}
