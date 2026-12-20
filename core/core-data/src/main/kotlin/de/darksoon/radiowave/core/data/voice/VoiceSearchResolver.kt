// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.voice

import de.darksoon.radiowave.core.data.repository.CustomStationRepository
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.Match
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Finds the station for "Spiele <Sender> auf RadioWave" — used by the media session
 * (Android Auto, Assistant over the session) and by `MEDIA_PLAY_FROM_SEARCH` in the app.
 * The decisions live in [VoiceStationRanker]; this class only loads the lists.
 */
@Singleton
class VoiceSearchResolver internal constructor(
    private val sources: Sources,
    private val userContext: () -> UserContext,
    private val remoteTimeoutMs: Long = REMOTE_TIMEOUT_MS,
    private val totalBudgetMs: Long = TOTAL_BUDGET_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    /** Where the candidates come from; an interface so tests need no database or network. */
    interface Sources {
        suspend fun favorites(): List<Station>
        suspend fun recents(): List<Station>
        suspend fun custom(): List<Station>
        suspend fun lastStation(): Station?
        fun search(query: String): Flow<List<Station>>
        fun byTag(tag: String): Flow<List<Station>>
    }

    @Inject
    constructor(
        favoriteRepository: FavoriteRepository,
        recentRepository: RecentRepository,
        customStationRepository: CustomStationRepository,
        stationRepository: StationRepository,
        settingsRepository: SettingsRepository,
    ) : this(
        sources = RepositorySources(
            favoriteRepository,
            recentRepository,
            customStationRepository,
            stationRepository,
            settingsRepository,
        ),
        userContext = { defaultUserContext() },
    )

    /**
     * The whole call — local lists, directory search and the genre fallback together — keeps
     * to [totalBudgetMs]: each network step only gets what is left of it.
     */
    suspend fun resolve(request: VoiceSearchRequest): Match? {
        val deadline = nowMs() + totalBudgetMs
        val favorites = safely { sources.favorites() }
        val recents = safely { sources.recents() }

        if (request.wantsLastStation) {
            val last = try {
                sources.lastStation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            return VoiceStationRanker.pickLast(last, recents, favorites)
        }

        if (request.focus == VoiceSearchRequest.Focus.GENRE) {
            return resolveGenre(request.genreText, favorites, recents, deadline)
        }

        val text = request.searchText
        val custom = safely { sources.custom() }
        // 1. Exactly this name in the own lists: no need to ask the directory.
        VoiceStationRanker.pickLocalExact(text, favorites, recents, custom)?.let { return it }

        // 2.–4. An exact directory name beats a merely similar favourite
        // ("Deutschlandfunk" is not the favourite "Deutschlandfunk Kultur").
        val results = searchDirectory(VoiceStationRanker.directoryQueries(text), deadline)
        VoiceStationRanker.pickStation(text, favorites, recents, custom, results, userContext())
            ?.let { return it }

        // Free text that names no station may still be a genre ("Spiele Jazz").
        if (request.focus == VoiceSearchRequest.Focus.UNSTRUCTURED ||
            request.focus == VoiceSearchRequest.Focus.ARTIST
        ) {
            val genre = request.genre ?: text
            return resolveGenre(genre, favorites, recents, deadline)
        }
        return null
    }

    private suspend fun resolveGenre(
        genre: String,
        favorites: List<Station>,
        recents: List<Station>,
        deadline: Long,
    ): Match? {
        if (genre.isBlank()) return null
        VoiceStationRanker.pickLocalGenre(genre, favorites, recents)?.let { return it }
        val tag = genre.trim().lowercase(Locale.ROOT)
        val results = latest(sources.byTag(tag), deadline)
        return VoiceStationRanker.pickGenre(results, userContext())
    }

    /** All query variants in parallel, each bounded by [remoteTimeoutMs] and the [deadline]. */
    private suspend fun searchDirectory(queries: List<String>, deadline: Long): List<Station> = coroutineScope {
        queries
            .map { query -> async { latest(sources.search(query), deadline) } }
            .awaitAll()
            .flatten()
            .distinctBy { it.uuid }
    }

    /**
     * The repository flows emit the local cache first and the directory answer after it;
     * `first()` would stop at the (possibly incomplete) cache. Keeps the newest emission
     * until the flow completes or the time is up.
     */
    private suspend fun latest(flow: Flow<List<Station>>, deadline: Long): List<Station> {
        val timeoutMs = minOf(remoteTimeoutMs, deadline - nowMs())
        if (timeoutMs <= 0) return emptyList()
        var latest: List<Station> = emptyList()
        try {
            withTimeoutOrNull(timeoutMs) {
                flow.collect { latest = it }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Network errors: keep what arrived.
        }
        return latest
    }

    private suspend fun safely(block: suspend () -> List<Station>): List<Station> =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

    private class RepositorySources(
        private val favoriteRepository: FavoriteRepository,
        private val recentRepository: RecentRepository,
        private val customStationRepository: CustomStationRepository,
        private val stationRepository: StationRepository,
        private val settingsRepository: SettingsRepository,
    ) : Sources {
        override suspend fun favorites(): List<Station> = favoriteRepository.getFavorites().first()
        override suspend fun recents(): List<Station> = recentRepository.getRecentStations(limit = 50).first()
        override suspend fun custom(): List<Station> = customStationRepository.getCustomStations().first()
        override suspend fun lastStation(): Station? {
            val settings = settingsRepository.data.first()
            val streamUrl = settings.lastStationStreamUrl?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
            return Station(
                uuid = settings.lastStationUuid?.trim().takeUnless { it.isNullOrEmpty() } ?: streamUrl,
                name = settings.lastStationName?.trim().orEmpty().ifEmpty { streamUrl },
                streamUrl = streamUrl,
                faviconUrl = settings.lastStationFaviconUrl,
                country = settings.lastStationCountry,
                isCustom = true,
            )
        }
        override fun search(query: String): Flow<List<Station>> = stationRepository.searchStations(query)
        override fun byTag(tag: String): Flow<List<Station>> = stationRepository.getStationsByTag(tag)
    }

    companion object {
        /** A voice answer must come quickly; Android Auto gives up after a few seconds. */
        const val REMOTE_TIMEOUT_MS = 4_500L

        /** Upper limit for one [resolve] call, directory search and genre fallback together. */
        const val TOTAL_BUDGET_MS = 5_000L

        /** Country and language of the device locale, in Radio Browser's spelling. */
        fun defaultUserContext(): UserContext = userContextFor(Locale.getDefault())

        fun userContextFor(locale: Locale): UserContext {
            val names = buildSet {
                locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT).takeIf { it.isNotBlank() }?.let(::add)
                locale.getDisplayLanguage(locale).lowercase(locale).takeIf { it.isNotBlank() }?.let(::add)
                locale.language.lowercase(Locale.ROOT).takeIf { it.isNotBlank() }?.let(::add)
            }
            return UserContext(countryCode = locale.country.takeIf { it.isNotBlank() }, languageNames = names)
        }
    }
}
