// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.data.mapper.toDomain
import de.darksoon.radiowave.core.data.mapper.toEntity
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.database.dao.StationDao
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.SimilarStationRanker
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.network.RadioBrowserApi
import de.darksoon.radiowave.core.model.search.SuggestionPolicy
import de.darksoon.radiowave.core.model.search.hasTag
import de.darksoon.radiowave.core.model.search.streamsOfSameStation
import de.darksoon.radiowave.core.model.search.tagSpellings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineFirstStationRepository @Inject constructor(
    private val api: RadioBrowserApi,
    private val stationDao: StationDao,
    mirrorRepository: StationMirrorRepository,
    private val topStationsStore: TopStationsStore,
    private val settingsRepository: SettingsRepository,
) : StationRepository {

    // ─── Directory availability (drives the "Senderverzeichnis nicht erreichbar"
    // banner in Browse). Flips false when a directory API call fails, back to true
    // on the next success. Starts optimistic.
    private val _directoryAvailable = MutableStateFlow(true)
    val directoryAvailable: StateFlow<Boolean> = _directoryAvailable.asStateFlow()

    /** Wall clock of the search/list TTL caches; replaceable in tests. */
    internal var nowMs: () -> Long = System::currentTimeMillis

    init {
        // Rebuild the fuzzy name index right after a mirror sync instead of waiting
        // for its TTL to lapse.
        mirrorRepository.onMirrorUpdated = { invalidateNameIndex() }
    }

    override fun searchStations(query: String): Flow<List<Station>> = searchStations(query, forceRefresh = false)

    override fun searchStations(query: String, forceRefresh: Boolean): Flow<List<Station>> = flow {
        val normalizedQuery = query.trim().lowercase()
        if (normalizedQuery.isBlank()) {
            emit(emptyList())
            return@flow
        }

        val now = nowMs()
        var hasEmitted = false

        val exactLocal = attempt {
            // suspend variant — no Flow subscription churn on every keystroke
            stationDao.searchStations(normalizedQuery, limit = searchResultLimit)
                .map { it.toDomain() }
                .scrubbed()
        }.getOrDefault(emptyList())
        // Fuzzy pass over the local name index — catches typos ("texhnobase" →
        // "TechnoBase") and diacritic variants the SQL LIKE above can't see. With the
        // full mirror enabled this covers the whole directory; without it, whatever
        // the station cache has accumulated.
        val fuzzyLocal = attempt { fuzzySearchLocal(normalizedQuery, fuzzyResultLimit) }.getOrDefault(emptyList())
        val local = mergeByUuid(primary = exactLocal, secondary = fuzzyLocal)
        if (local.isNotEmpty()) {
            emit(local)
            hasEmitted = true
        }

        val cached = searchCache[normalizedQuery]
        if (cached != null && isCacheFresh(cached, now, forceRefresh, searchCacheTtlMs)) {
            val merged = mergeByUuid(primary = cached.stations, secondary = local)
            if (merged.isNotEmpty() || !hasEmitted) {
                emit(merged)
            }
            return@flow
        }

        val fresh = attempt { api.searchByName(query).map { it.toDomain() }.scrubbed() }
            .onFailure {
                android.util.Log.w("RadioWave", "searchByName failed: ${it.message}")
                _directoryAvailable.value = false
            }
            .onSuccess { stations ->
                _directoryAvailable.value = true
                cacheStations(stations)
                // Refresh the in-memory search cache ONLY on success. Writing a failed
                // (empty or stale) result here with a fresh timestamp would make the entry
                // look valid for the whole TTL and suppress network retries — a transient
                // failure must not poison the cache.
                searchCache[normalizedQuery] = SearchCacheEntry(timestampMs = now, stations = stations)
            }
            .getOrDefault(cached?.stations.orEmpty())
        val merged = mergeByUuid(primary = fresh, secondary = local)
        if (merged.isNotEmpty() || !hasEmitted) {
            emit(merged)
        }
    }

    override suspend fun findCached(query: DirectoryQuery): DirectoryAnswer {
        val name = query.name.trim().lowercase()
        if (name.isEmpty() && query.countryCode == null && query.tag == null) return DirectoryAnswer(emptyList())
        val popularIds = attempt { topStationsStore.read().take(topStationsLimit) }.getOrDefault(emptyList())
        val tags = query.tag?.let(::tagSpellings).orEmpty().map { it.replace(tagSeparators, ",") }
        // One more than shown tells whether there are more.
        val rows = attempt {
            stationDao.findStations(
                name = name,
                countryCode = query.countryCode,
                tag = tags.getOrNull(0),
                secondTag = tags.getOrNull(1),
                thirdTag = tags.getOrNull(2),
                popularIds = popularIds,
                homeCountryCode = Locale.getDefault().country,
                limit = cachedSearchLimit + 1,
            )
        }.getOrDefault(emptyList())
        val similarNames = if (name.isEmpty() || !query.typoTolerant) {
            emptyList()
        } else {
            // Filters can only be checked afterwards here, so look at more names then.
            val limit = if (query.countryCode != null || query.tag != null) filteredFuzzyLimit else fuzzyResultLimit
            attempt { fuzzySearchLocal(name, limit) }.getOrDefault(emptyList())
        }
        return DirectoryAnswer(
            stations = (rows.take(cachedSearchLimit).map { it.toDomain() } + similarNames)
                .scrubbed()
                .filter { it.uuid.isNotBlank() && it.fits(query) }
                .distinctBy { it.uuid },
            limitReached = rows.size > cachedSearchLimit,
            popularIds = popularIds.toSet(),
        )
    }

    private fun Station.fits(query: DirectoryQuery): Boolean =
        (query.countryCode == null || countryCode.equals(query.countryCode, ignoreCase = true)) &&
            (query.tag == null || hasTag(query.tag)) &&
            // Nobody asked for this station by name: a genre or country list, see SuggestionPolicy.
            (query.name.isNotBlank() || wantsAdult(query.tag) || !SuggestionPolicy.isAdult(this))

    private fun wantsAdult(tag: String?): Boolean = tag != null && SuggestionPolicy.isAdultTag(tag)

    override suspend fun findInDirectory(query: DirectoryQuery, forceRefresh: Boolean): DirectoryAnswer {
        val name = query.name.trim()
        val now = nowMs()
        val cacheKey = "find:${name.lowercase()}|${query.countryCode?.uppercase()}|${query.tag?.lowercase()}|${query.limit}"
        val cached = searchCache[cacheKey]
        if (cached != null && isCacheFresh(cached, now, forceRefresh, searchCacheTtlMs)) {
            return DirectoryAnswer(cached.stations, limitReached = cached.limitReached)
        }
        return attempt {
            api.search(
                name = name.ifEmpty { null },
                countryCode = query.countryCode,
                tag = query.tag,
                // The directory looks for parts of words: "ska" would mostly bring "polska".
                tagExact = query.tag?.let { it.length <= shortTagLength },
                limit = query.limit,
            )
        }.fold(
            onSuccess = { answer ->
                _directoryAvailable.value = true
                val stations = answer.map { it.toDomain() }.scrubbed().filter { it.uuid.isNotBlank() && it.fits(query) }
                val limitReached = answer.size >= query.limit
                searchCache[cacheKey] = SearchCacheEntry(timestampMs = now, stations = stations, limitReached = limitReached)
                cacheStations(stations)
                DirectoryAnswer(stations, limitReached = limitReached)
            },
            onFailure = { error ->
                android.util.Log.w("RadioWave", "directory search failed: ${error.message}")
                _directoryAvailable.value = false
                DirectoryAnswer(cached?.stations.orEmpty(), failed = true)
            },
        )
    }

    override fun getTopStations(): Flow<List<Station>> = getTopStations(forceRefresh = false)

    override fun getTopStations(forceRefresh: Boolean): Flow<List<Station>> = listWithTtl(
        cacheKey = "top",
        forceRefresh = forceRefresh,
        loadLocal = { loadPersistedTopStations() },
        fetchRemote = { api.getTopStations(topStationsLimit).map { it.toDomain() } },
        onFetched = { stations -> topStationsStore.write(stations.map { it.uuid }) },
    )

    /**
     * Offline copy of the top list: the stations of the last successful fetch, in
     * their ranking order. Rows the cache no longer has (cleared, pruned upstream)
     * are skipped; with no stored list yet — first run offline, or a list stored
     * before this existed — the most recently cached stations stand in as before.
     */
    private suspend fun loadPersistedTopStations(): List<Station> {
        val uuids = topStationsStore.read().take(topStationsLimit)
        if (uuids.isNotEmpty()) {
            val byUuid = stationDao.getStationsByUuids(uuids).associateBy { it.uuid }
            val ranked = uuids.mapNotNull { byUuid[it]?.toDomain() }
            if (ranked.isNotEmpty()) return ranked
        }
        return stationDao.getLatestStations(limit = topStationsLimit).map { it.toDomain() }
    }

    override fun getStationsByCountry(countryCode: String): Flow<List<Station>> =
        getStationsByCountry(countryCode, forceRefresh = false)

    override fun getStationsByCountry(countryCode: String, forceRefresh: Boolean): Flow<List<Station>> = listWithTtl(
        cacheKey = "country:${countryCode.trim().uppercase()}",
        forceRefresh = forceRefresh,
        loadLocal = {
            stationDao.getStationsByCountryCode(
                countryCode = countryCode.trim().uppercase(),
                limit = countryStationsLimit,
            ).map { it.toDomain() }
        },
        fetchRemote = { api.searchByCountry(countryCode).map { it.toDomain() } },
    )

    override fun getStationsByTag(tag: String): Flow<List<Station>> = getStationsByTag(tag, forceRefresh = false)

    override fun getStationsByTag(tag: String, forceRefresh: Boolean): Flow<List<Station>> = listWithTtl(
        cacheKey = "tag:${tag.trim().lowercase()}",
        forceRefresh = forceRefresh,
        keepAdult = wantsAdult(tag),
        loadLocal = {
            stationDao.getStationsByTag(
                tag = tag.trim().lowercase(),
                limit = tagStationsLimit,
            ).map { it.toDomain() }
        },
        fetchRemote = { api.searchByTag(tag).map { it.toDomain() } },
    )

    /**
     * Shared shape of every browse list: emit the local Room copy immediately, then
     * either serve the in-memory TTL cache (no network on tab-hopping within
     * [listCacheTtlMs]) or fetch fresh. A fetch failure keeps whatever we have,
     * never poisons the cache, and flips [directoryAvailable] for the UI banner.
     * [forceRefresh] (explicit pull-to-refresh) skips the TTL once — see [isCacheFresh].
     */
    private fun listWithTtl(
        cacheKey: String,
        forceRefresh: Boolean,
        loadLocal: suspend () -> List<Station>,
        fetchRemote: suspend () -> List<Station>,
        keepAdult: Boolean = false,
        onFetched: suspend (List<Station>) -> Unit = {},
    ): Flow<List<Station>> = flow {
        fun List<Station>.presentable() = scrubbed().filter { keepAdult || !SuggestionPolicy.isAdult(it) }
        val now = nowMs()
        val local = attempt { loadLocal().presentable() }.getOrDefault(emptyList())
        if (local.isNotEmpty()) {
            emit(local)
        }

        val cached = listCache[cacheKey]
        if (cached != null && isCacheFresh(cached, now, forceRefresh, listCacheTtlMs)) {
            emit(mergeByUuid(primary = cached.stations, secondary = local))
            return@flow
        }

        val fresh = attempt { fetchRemote().presentable() }
            .onFailure {
                android.util.Log.w("RadioWave", "list fetch '$cacheKey' failed: ${it.message}")
                _directoryAvailable.value = false
            }
            .onSuccess { stations ->
                _directoryAvailable.value = true
                cacheStations(stations)
                listCache[cacheKey] = SearchCacheEntry(timestampMs = now, stations = stations)
                if (stations.isNotEmpty()) onFetched(stations)
            }
            .getOrDefault(cached?.stations ?: local)
        emit(mergeByUuid(primary = fresh, secondary = local))
    }

    override suspend fun getCachedStationVariants(station: Station): List<Station> {
        if (station.isCustom || station.uuid.startsWith("custom-")) return listOf(station)
        return withOtherStreams(station, stationDao.getStationsByExactName(station.name.trim()).map { it.toDomain() })
    }

    override suspend fun getStationVariants(station: Station): List<Station> =
        findStationVariants(station) ?: withOtherStreams(station, emptyList())

    override suspend fun findStationVariants(station: Station): List<Station>? {
        val stationName = station.name.trim()
        if (stationName.isBlank()) return listOf(station)

        val remoteCandidates = attempt {
            api.searchByNameExact(
                name = stationName,
                limit = 100,
            ).map { it.toDomain() }.scrubbed()
        }.getOrElse { return null }
        // Keeps the variants for the next start, which then needs no lookup.
        cacheStations(remoteCandidates)
        return withOtherStreams(station, remoteCandidates)
    }

    /**
     * [station] followed by the [candidates] that are streams of the same station — not of
     * another one with the same name, or a tap on one "KISS FM" would play the other.
     */
    private suspend fun withOtherStreams(station: Station, candidates: List<Station>): List<Station> =
        withContext(Dispatchers.Default) {
            // Older favourites may lack the country, which the comparison needs.
            val known = if (station.countryCode.isNullOrBlank()) {
                station.copy(countryCode = candidates.firstOrNull { it.uuid == station.uuid }?.countryCode)
            } else {
                station
            }
            (listOf(station) + streamsOfSameStation(known, candidates.scrubbed()))
                .filter { it.streamUrl.isNotBlank() }
                .distinctBy { it.streamUrl }
                .ifEmpty { listOf(station) }
        }

    /**
     * For Home, which asks without a tap of the user: as few requests as possible (usually
     * one). A list the player already loaded for the station is reused.
     */
    override suspend fun getSimilarStations(station: Station): List<Station> =
        (similarStations(station, SimilarScope.BRIEF) as? SimilarStationsResult.Found)
            ?.items.orEmpty()
            .map { it.station }

    // One lookup at a time: Home and the player asking for the same station share the result.
    private val similarMutex = Mutex()
    private val similarCache = object : java.util.LinkedHashMap<SimilarCacheKey, SimilarCacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<SimilarCacheKey, SimilarCacheEntry>?) = size > 16
    }

    private data class SimilarCacheKey(
        val uuid: String,
        val tags: List<String>,
        val insecureAllowed: Boolean,
        val localDirectory: Boolean,
        val scope: SimilarScope,
    )

    /** How much may be asked of Radio Browser, a community service. */
    private enum class SimilarScope { BRIEF, FULL }

    private data class SimilarCacheEntry(val timestampMs: Long, val result: SimilarStationsResult)

    /**
     * Ranked by [SimilarStationRanker] from the local directory if the user enabled it,
     * otherwise from Radio Browser. The blocklist and the "show insecure streams" setting
     * apply. Results are kept for [similarCacheTtlMs]; failures are not.
     */
    override suspend fun findSimilarStations(station: Station): SimilarStationsResult =
        similarStations(station, SimilarScope.FULL)

    private suspend fun similarStations(station: Station, scope: SimilarScope): SimilarStationsResult =
        withContext(Dispatchers.Default) {
            val settings = settingsRepository.data.first()
            val key = SimilarCacheKey(
                uuid = station.uuid,
                tags = station.tags,
                insecureAllowed = settings.showInsecureStreams,
                localDirectory = settings.stationMirrorEnabled && settings.stationMirrorStationCount > 0,
                scope = scope,
            )
            similarMutex.withLock {
                val now = nowMs()
                val cached = synchronized(similarCache) {
                    listOf(key.copy(scope = SimilarScope.FULL), key).firstNotNullOfOrNull { candidate ->
                        similarCache[candidate]?.takeIf { now - it.timestampMs in 0..similarCacheTtlMs }
                    }
                }
                if (cached != null) return@withLock cached.result
                val result = lookUpSimilarStations(station, key)
                if (result != SimilarStationsResult.Unavailable) {
                    synchronized(similarCache) { similarCache[key] = SimilarCacheEntry(now, result) }
                }
                result
            }
        }

    private suspend fun lookUpSimilarStations(
        station: Station,
        key: SimilarCacheKey,
    ): SimilarStationsResult {
        val source = withDirectoryDetails(station, askDirectory = key.scope == SimilarScope.FULL)
        val tags = SimilarStationRanker.queryTags(source)
        val countryCode = source.countryCode?.trim()?.takeIf { it.isNotEmpty() }
        if (tags.isEmpty() && countryCode == null) return SimilarStationsResult.NotEnoughInfo

        val local = if (key.localDirectory) similarFromLocalDirectory(tags, countryCode) else emptyList()
        val found = local.ifEmpty {
            when (key.scope) {
                SimilarScope.BRIEF -> similarBriefly(tags, countryCode)
                SimilarScope.FULL -> similarFromRadioBrowser(tags, countryCode)
            } ?: return SimilarStationsResult.Unavailable
        }
        val candidates = found
            .distinctBy { it.uuid }
            .scrubbed()
            .filterNot(SuggestionPolicy::isAdult)
            .filter { key.insecureAllowed || !it.streamUrl.startsWith("http://", ignoreCase = true) }
        val topStations = attemptOrNull { topStationsStore.read().toSet() }.orEmpty()

        val byTags = SimilarStationRanker.rankByTags(source, candidates, topStations)
        if (byTags.isNotEmpty()) {
            val used = byTags.flatMap { it.sharedTags }.toSet()
            return SimilarStationsResult.Found(
                items = byTags,
                matchedTags = SimilarStationRanker.meaningfulTags(source).filter { it in used },
            )
        }
        val byCountry = SimilarStationRanker.rankByCountry(source, candidates, topStations)
        if (byCountry.isEmpty()) return SimilarStationsResult.NoMatch
        return SimilarStationsResult.Found(
            items = byCountry,
            matchedCountry = source.country?.trim()?.takeIf { it.isNotEmpty() } ?: countryCode,
            matchedCountryCode = countryCode,
        )
    }

    /**
     * A station started from a shortcut or restored after a restart carries only name and
     * stream: take tags, country and language from its directory entry.
     */
    private suspend fun withDirectoryDetails(station: Station, askDirectory: Boolean): Station {
        if (station.isCustom || station.uuid.startsWith("custom-")) return station
        if (station.tags.isNotEmpty() && !station.countryCode.isNullOrBlank()) return station
        val entry = attemptOrNull { stationDao.getStationByUuid(station.uuid)?.toDomain() }
            ?: attemptOrNull {
                if (!askDirectory) return@attemptOrNull null
                api.searchByNameExact(station.name.trim()).map { it.toDomain() }
                    .firstOrNull { it.uuid == station.uuid }
            }
            ?: return station
        return station.copy(
            tags = station.tags.ifEmpty { entry.tags },
            country = station.country ?: entry.country,
            countryCode = station.countryCode?.takeIf { it.isNotBlank() } ?: entry.countryCode,
            language = station.language ?: entry.language,
        )
    }

    private suspend fun similarFromLocalDirectory(tags: List<String>, countryCode: String?): List<Station> =
        attemptOrNull {
            val rows = tags.flatMap { stationDao.getStationsByTag(it, similarLocalLimit) } +
                countryCode?.let { stationDao.getStationsByCountryCode(it, similarLocalLimit) }.orEmpty()
            rows.distinctBy { it.uuid }.map { it.toDomain() }
        }.orEmpty()

    /** One tag, a second only for a short list, the country only if there is nothing else. */
    private suspend fun similarBriefly(tags: List<String>, countryCode: String?): List<Station>? {
        val candidates = mutableListOf<Station>()
        var answered = false
        for (tag in tags.take(similarBriefTags)) {
            val answer = attemptOrNull { api.searchByTag(tag, limit = similarBriefLimit) } ?: continue
            answered = true
            candidates += answer.map { it.toDomain() }
            if (candidates.size >= similarBriefEnough) break
        }
        if (candidates.isEmpty() && countryCode != null) {
            val answer = attemptOrNull { api.searchByCountry(countryCode, limit = similarBriefLimit) }
            if (answer != null) {
                answered = true
                candidates += answer.map { it.toDomain() }
            }
        }
        return candidates.takeIf { answered }
    }

    /**
     * The most played stations per tag, plus those of the country: they add nearby stations
     * a worldwide tag list is too short for. Null when no request succeeded.
     */
    private suspend fun similarFromRadioBrowser(tags: List<String>, countryCode: String?): List<Station>? =
        coroutineScope {
            val requests = tags.map { tag -> async { attemptOrNull { api.searchByTag(tag, limit = similarRemoteLimit) } } } +
                listOfNotNull(
                    countryCode?.let { async { attemptOrNull { api.searchByCountry(it, limit = similarRemoteLimit) } } },
                )
            val answers = requests.awaitAll().filterNotNull()
            if (answers.isEmpty()) null else answers.flatten().map { it.toDomain() }
        }

    /** [attempt] for the similar stations: a failure is only logged and gives null. */
    private suspend inline fun <T> attemptOrNull(block: () -> T): T? =
        attempt(block)
            .onFailure { android.util.Log.w("RadioWave", "similar stations lookup failed: ${it.message}") }
            .getOrNull()

    // Tags and countries are quasi-static for hours — cache them in memory
    // with a 6h TTL to avoid re-fetching on every Browse navigation.
    @Volatile private var cachedTags: List<Genre>? = null
    @Volatile private var cachedTagsAtMs: Long = 0L
    @Volatile private var cachedCountries: List<Country>? = null
    @Volatile private var cachedCountriesAtMs: Long = 0L
    private val metadataTtlMs = 6 * 60 * 60 * 1000L

    override fun getTags(): Flow<List<Genre>> = flow {
        val now = System.currentTimeMillis()
        val cached = cachedTags
        if (cached != null && now - cachedTagsAtMs < metadataTtlMs) {
            emit(cached)
            return@flow
        }
        val fresh = attempt { api.getTags().map { it.toDomain() } }
            .onFailure {
                android.util.Log.w("RadioWave", "getTags failed: ${it.message}")
                _directoryAvailable.value = false
            }
            .onSuccess { _directoryAvailable.value = true }
            .getOrDefault(emptyList())
        if (fresh.isNotEmpty()) {
            cachedTags = fresh
            cachedTagsAtMs = now
        }
        emit(fresh.ifEmpty { cached.orEmpty() })
    }

    override fun getCountries(): Flow<List<Country>> = flow {
        val now = System.currentTimeMillis()
        val cached = cachedCountries
        if (cached != null && now - cachedCountriesAtMs < metadataTtlMs) {
            emit(cached)
            return@flow
        }
        val fresh = attempt { api.getCountries().map { it.toDomain() } }
            .onFailure {
                android.util.Log.w("RadioWave", "getCountries failed: ${it.message}")
                _directoryAvailable.value = false
            }
            .onSuccess { _directoryAvailable.value = true }
            .getOrDefault(emptyList())
        if (fresh.isNotEmpty()) {
            cachedCountries = fresh
            cachedCountriesAtMs = now
        }
        emit(fresh.ifEmpty { cached.orEmpty() })
    }

    override suspend fun registerClick(stationUuid: String) {
        // A failure is not critical and stays silent.
        attempt { api.registerClick(stationUuid) }
    }


    /**
     * A cache entry is served while its TTL runs. A forced refresh bypasses that,
     * except for an entry fetched within [forceRefreshMinIntervalMs] — repeated
     * pulls (or Home and Browse refreshing together) reuse the fresh result
     * instead of hammering the directory.
     */
    private fun isCacheFresh(entry: SearchCacheEntry, now: Long, forceRefresh: Boolean, ttlMs: Long): Boolean {
        val age = now - entry.timestampMs
        return if (forceRefresh) age < forceRefreshMinIntervalMs else age <= ttlMs
    }

    private data class SearchCacheEntry(
        val timestampMs: Long,
        val stations: List<Station>,
        val limitReached: Boolean = false,
    )

    /**
     * `runCatching` for suspending work: a cancelled caller (the user typed the next letter)
     * is no failure and must not end up as "directory unreachable".
     */
    private suspend inline fun <T> attempt(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(error)
        }

    private suspend fun cacheStations(stations: List<Station>) {
        if (stations.isEmpty()) return
        attempt { stationDao.insertStations(stations.map { it.toEntity() }) }
    }

    // Content-policy filter (see StationDirectoryBlocklist) — applied to every list
    // that reaches the UI, the caches, or Room, so blocked stations can't surface
    // through any directory path.
    private fun List<Station>.scrubbed(): List<Station> =
        filterNot(StationDirectoryBlocklist::isBlocked)

    private fun mergeByUuid(primary: List<Station>, secondary: List<Station>): List<Station> {
        return (primary + secondary)
            .filter { it.uuid.isNotBlank() }
            .distinctBy { it.uuid }
            .take(mergeResultLimit)
    }

    // Instance-level LRU cache (max 64 entries) so:
    // 1. "Clear station cache" in Settings actually clears in-memory search results.
    // 2. Memory use is bounded even after long sessions with many searches.
    // Synchronized: reading also reorders it, and searches run on several threads.
    private val searchCache: MutableMap<String, SearchCacheEntry> = java.util.Collections.synchronizedMap(
        object : java.util.LinkedHashMap<String, SearchCacheEntry>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, SearchCacheEntry>?) = size > 64
        },
    )

    // Browse lists (top / by-country / by-tag) — same entry shape as the search
    // cache, 30-min TTL, bounded LRU. Synchronized like it: the app and Android Auto read at
    // the same time.
    private val listCache: MutableMap<String, SearchCacheEntry> = java.util.Collections.synchronizedMap(
        object : java.util.LinkedHashMap<String, SearchCacheEntry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, SearchCacheEntry>?) = size > 32
        },
    )

    /** Clears the in-memory search cache. Called from SettingsViewModel on user request. */
    fun clearSearchCache() {
        searchCache.clear()
        listCache.clear()
        synchronized(similarCache) { similarCache.clear() }
        invalidateNameIndex()
    }

    // ─── Fuzzy search ────────────────────────────────────────────────────────────
    //
    // In-memory (uuid, normalizedName) index over the whole Room stations table —
    // with the full mirror enabled that's the complete directory (~50k rows, a few
    // MB). Built lazily off the query path's dispatcher, rebuilt after a mirror
    // sync or when its TTL lapses so freshly cached stations become findable.

    private class NameIndexEntry(val uuid: String, val normalizedName: String) {
        val compactName: String = normalizedName.replace(" ", "")
    }

    @Volatile private var nameIndex: List<NameIndexEntry>? = null
    @Volatile private var nameIndexBuiltAtMs = 0L

    private fun invalidateNameIndex() {
        nameIndex = null
    }

    private suspend fun ensureNameIndex(): List<NameIndexEntry> {
        val existing = nameIndex
        val now = System.currentTimeMillis()
        if (existing != null && now - nameIndexBuiltAtMs < nameIndexTtlMs) return existing
        val built = stationDao.getNameIndex()
            .mapNotNull { row ->
                val normalized = normalizeForFuzzy(row.name)
                if (normalized.isBlank()) null else NameIndexEntry(row.uuid, normalized)
            }
        nameIndex = built
        nameIndexBuiltAtMs = now
        return built
    }

    /**
     * Typo-tolerant match of [normalizedQuery] against the local name index.
     * Scoring: normalized-substring hit = 0 (catches diacritics/punctuation variants
     * SQL LIKE misses); otherwise the best token-wise Levenshtein distance, allowed
     * up to 1 edit for 4–5 letter queries and 2 edits from 6 letters. Queries under
     * 4 letters skip fuzzy entirely — too ambiguous.
     */
    private suspend fun fuzzySearchLocal(normalizedQuery: String, limit: Int): List<Station> = withContext(Dispatchers.Default) {
        val query = normalizeForFuzzy(normalizedQuery)
        if (query.length < fuzzyMinQueryLength) return@withContext emptyList()
        // Spaces don't matter: "hard base" finds "HardBase.FM".
        val compactQuery = query.replace(" ", "")
        val maxEdits = if (query.length >= 6) 2 else 1

        val scored = ArrayList<Pair<NameIndexEntry, Int>>()
        for (entry in ensureNameIndex()) {
            currentCoroutineContext().ensureActive()
            val name = entry.normalizedName
            val score = if (name.contains(query) || entry.compactName.contains(compactQuery)) {
                0
            } else {
                var best = Int.MAX_VALUE
                for (token in name.split(' ')) {
                    if (kotlin.math.abs(token.length - compactQuery.length) > maxEdits) continue
                    val d = boundedLevenshtein(token, compactQuery, maxEdits)
                    if (d < best) best = d
                    if (best == 0) break
                }
                best
            }
            if (score <= maxEdits) {
                scored += entry to score
            }
        }
        if (scored.isEmpty()) return@withContext emptyList()

        val topUuids = scored
            .sortedBy { it.second }
            .take(limit)
            .map { it.first.uuid }
        val byUuid = stationDao.getStationsByUuids(topUuids)
            .associateBy { it.uuid }
        // Preserve score order — Room's IN() gives no ordering guarantee.
        topUuids.mapNotNull { byUuid[it]?.toDomain() }.scrubbed()
    }

    /** lowercase, strip diacritics, collapse everything non-alphanumeric to single spaces. */
    private fun normalizeForFuzzy(value: String): String {
        val decomposed = java.text.Normalizer.normalize(value.lowercase(), java.text.Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        var lastWasSpace = true
        for (c in decomposed) {
            when {
                c.isLetterOrDigit() && c.code < 128 -> {
                    sb.append(c); lastWasSpace = false
                }
                c.isLetterOrDigit() -> {
                    // Non-ASCII letter that NFD didn't decompose (e.g. ø, ß) — keep as-is.
                    sb.append(c); lastWasSpace = false
                }
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit // dropped diacritic
                else -> {
                    if (!lastWasSpace) { sb.append(' '); lastWasSpace = true }
                }
            }
        }
        return sb.toString().trim()
    }

    /**
     * Levenshtein distance with early exit: returns a value > [max] as soon as the
     * distance provably exceeds it, so the 50k-row scan stays cheap.
     */
    private fun boundedLevenshtein(a: String, b: String, max: Int): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            var rowMin = current[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + cost,
                )
                if (current[j] < rowMin) rowMin = current[j]
            }
            if (rowMin > max) return max + 1
            val tmp = previous
            previous = current
            current = tmp
        }
        return previous[b.length]
    }

    private companion object {
        const val searchCacheTtlMs: Long = 15 * 60 * 1000L
        const val listCacheTtlMs: Long = 30 * 60 * 1000L
        const val forceRefreshMinIntervalMs: Long = 10 * 1000L
        const val nameIndexTtlMs: Long = 15 * 60 * 1000L
        const val searchResultLimit = 120
        const val cachedSearchLimit = 200
        const val topStationsLimit = 100
        const val countryStationsLimit = 160
        const val tagStationsLimit = 160
        const val mergeResultLimit = 180
        const val fuzzyMinQueryLength = 4
        const val fuzzyResultLimit = 30
        const val filteredFuzzyLimit = 500
        const val shortTagLength = 3
        val tagSeparators = Regex("[-/; ]+")
        const val similarCacheTtlMs: Long = 10 * 60 * 1000L
        const val similarRemoteLimit = 80
        const val similarBriefTags = 2
        const val similarBriefLimit = 30
        const val similarBriefEnough = 20
        // Common tags and large countries have several thousand entries in the full directory.
        const val similarLocalLimit = 6_000
    }
}
