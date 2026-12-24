// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import android.util.Log
import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Turns typing and filters into a calm list: waits for a pause before searching, keeps the old
 * results until there are new ones, and shows stations from the device first only when the
 * directory takes noticeably longer. Runs on [scope]'s (main) thread; ranking on [worker].
 */
internal class SearchController(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val showInsecure: StateFlow<Boolean>,
    private val rankingContext: suspend () -> RankingContext,
    private val findSimilar: suspend (Station) -> List<Station>,
    initialSort: SortOption = SortOption.POPULARITY,
    private val search: (request: SearchRequest, forceRefresh: Boolean) -> Flow<SearchCandidates>,
) {
    private data class Command(val request: SearchRequest, val immediate: Boolean = true, val refreshes: Int = 0)
    private class Answer(
        val request: SearchRequest,
        val candidates: SearchCandidates,
        val similar: List<Station> = emptyList(),
    )

    private val commands = MutableStateFlow(Command(SearchRequest()))
    private val _state = MutableStateFlow(SearchState(sortOption = initialSort))
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private var lastAnswer: Answer? = null
    private var handledRefreshes = 0
    private var generation = 0

    init {
        scope.launch {
            commands
                .debounce { if (it.immediate) 0L else TYPING_PAUSE_MS }
                .distinctUntilChanged { old, new -> old.request == new.request && old.refreshes == new.refreshes }
                .collectLatest { execute(it) }
        }
        scope.launch { showInsecure.drop(1).collect { rebuild(keepOrder = true) } }
    }

    /** [immediate] = a deliberate step (filter, search key), no more letters to wait for. */
    fun request(request: SearchRequest, immediate: Boolean) {
        val normalized = request.copy(
            query = request.query.trim().takeIf { it.length >= MIN_QUERY_LENGTH }.orEmpty(),
        )
        commands.update { it.copy(request = normalized, immediate = immediate || normalized.isEmpty) }
    }

    fun refresh() {
        if (commands.value.request.isEmpty) return
        _state.update { it.copy(isRefreshing = true) }
        commands.update { it.copy(immediate = true, refreshes = it.refreshes + 1) }
    }

    /** The search key: also asks again for the same text when the last answer was incomplete. */
    fun submit(request: SearchRequest, retry: Boolean) {
        request(request, immediate = true)
        if (retry) refresh()
    }

    /** The country names changed their language. */
    fun onLocaleChanged() {
        if (_state.value.sortOption == SortOption.COUNTRY) scope.launch { rebuild(keepOrder = false) }
    }

    fun sortBy(option: SortOption) {
        if (option == _state.value.sortOption) return
        _state.update { it.copy(sortOption = option) }
        scope.launch { rebuild(keepOrder = false) }
    }

    private suspend fun execute(command: Command) {
        val request = command.request
        val forceRefresh = command.refreshes != handledRefreshes
        handledRefreshes = command.refreshes
        if (request.isEmpty) {
            lastAnswer = null
            _state.update { it.copy(results = null, isLoading = false, isRefreshing = false) }
            return
        }
        _state.update { it.copy(isLoading = true, isRefreshing = forceRefresh) }
        if (_state.value.results?.request != request) generation++
        // Suggestions of a refreshed search stay until there are new ones.
        val similar = lastAnswer?.takeIf { it.request == request }?.similar.orEmpty()
        try {
            search(request, forceRefresh).collectLatest { candidates ->
                // Usually the directory answers within this time and the list is built only once.
                if (!candidates.isFinal) delay(DIRECTORY_GRACE_MS)
                publish(Answer(request, candidates, similar), keepOrder = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("RadioWave", "Station search failed: ${error.message}")
        }
        _state.update { it.copy(isLoading = false, isRefreshing = false) }
        addSimilar(request)
    }

    /** Extends a short, finished result list at its end once the text has not changed for a while. */
    private suspend fun addSimilar(request: SearchRequest) {
        if (lastAnswer?.takeIf { it.request == request && it.candidates.isFinal } == null) return
        if (_state.value.results?.similarTo == null) return
        // Typing goes on before [commands] is debounced, so watch the text itself.
        commands
            .map { it.request }
            .distinctUntilChanged()
            .mapLatest { current ->
                delay(SIMILAR_REST_MS)
                current
            }
            .first { it == request }
        val station = _state.value.results?.similarTo ?: return
        val similar = try {
            findSimilar(station)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("RadioWave", "Similar stations failed: ${error.message}")
            return
        }
        val answer = lastAnswer?.takeIf { it.request == request } ?: return
        publish(Answer(request, answer.candidates, similar), keepOrder = true)
    }

    private suspend fun publish(answer: Answer, keepOrder: Boolean) {
        val results = build(answer, keepOrder)
        // Nothing yet is no result: the directory is still being asked.
        if (results.rows.isEmpty() && !answer.candidates.isFinal) return
        lastAnswer = answer
        _state.update { it.copy(results = results) }
        // The sort order was changed while this list was being built.
        if (results.sortOption != _state.value.sortOption) rebuild(keepOrder = false)
    }

    private suspend fun rebuild(keepOrder: Boolean) {
        val answer = lastAnswer ?: return
        if (!keepOrder) generation++
        val results = build(answer, keepOrder)
        if (lastAnswer === answer) _state.update { it.copy(results = results) }
    }

    private suspend fun build(answer: Answer, keepOrder: Boolean): SearchResults {
        val context = rankingContext()
        val sortOption = _state.value.sortOption
        val previous = _state.value.results?.takeIf {
            keepOrder && it.request == answer.request && it.sortOption == sortOption
        }
        val insecureAllowed = showInsecure.value
        val currentGeneration = generation
        return withContext(worker) {
            val building = this
            buildSearchResults(
                request = answer.request,
                candidates = answer.candidates,
                sortOption = sortOption,
                showInsecure = insecureAllowed,
                context = context,
                generation = currentGeneration,
                previous = previous,
                similar = answer.similar,
                checkCancelled = { building.ensureActive() },
            )
        }
    }

    companion object {
        const val TYPING_PAUSE_MS = 300L
        const val DIRECTORY_GRACE_MS = 500L

        /** How long the text must rest before similar stations are looked up. */
        const val SIMILAR_REST_MS = 1_000L

        /** Shorter texts match thousands of stations; they are not searched at all. */
        const val MIN_QUERY_LENGTH = 2
    }
}
