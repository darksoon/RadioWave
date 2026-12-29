// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import de.darksoon.radiowave.core.model.Station
import kotlin.math.log10

/**
 * Picks the station a voice request means. Pure: the caller loads the lists.
 *
 * Order for a station name — an exact name always beats a merely similar one, wherever it is:
 *  1. exact names ([StationNameMatcher.EXACT_WITHOUT_FILLER]) in the user's own lists:
 *     favourites, then recently played, then own (custom) stations ([pickLocalExact]);
 *  2. an exact name in the Radio Browser results ([pickRemote] with [EXACT_MIN_SCORE]) —
 *     "Deutschlandfunk" is the station of that name even when only "Deutschlandfunk Kultur"
 *     is a favourite, "WDR" is not the favourite "WDR 2";
 *  3. close names in the own lists ([pickLocal], [LOCAL_MIN_SCORE]), favourites first;
 *     within a list the best score wins, ties keep the list order (= the user's sort order);
 *  4. other Radio Browser results, ranked by name similarity first, then popularity
 *     (click count), the user's country and language ([pickRemote]).
 *
 * A genre ("Spiele Jazz") prefers a favourite or recent station carrying that tag, then
 * the most popular directory station with the tag in the user's country.
 */
object VoiceStationRanker {

    /** Minimum name score for a favourite / recent / own station. */
    const val LOCAL_MIN_SCORE = 0.80

    /** Minimum name score for a directory result. */
    const val REMOTE_MIN_SCORE = 0.60

    /** Same name, at most without filler words ("Radio Bob" = "BOB"). */
    const val EXACT_MIN_SCORE = StationNameMatcher.EXACT_WITHOUT_FILLER

    enum class Source { LAST_STATION, FAVORITE, RECENT, CUSTOM, DIRECTORY, GENRE_LOCAL, GENRE_DIRECTORY }

    data class Match(val station: Station, val source: Source, val score: Double)

    /** User context for the directory ranking. */
    data class UserContext(
        /** ISO 3166 country code, e.g. "DE". */
        val countryCode: String?,
        /** Language names as Radio Browser writes them, e.g. "german", "deutsch". */
        val languageNames: Set<String>,
    ) {
        companion object {
            val NONE = UserContext(countryCode = null, languageNames = emptySet())
        }
    }

    /** Step 1: a station with exactly the spoken name in favourites, recents or own stations. */
    fun pickLocalExact(
        query: String,
        favorites: List<Station>,
        recents: List<Station>,
        custom: List<Station>,
    ): Match? = pickLocalTiered(query, favorites, recents, custom, EXACT_MIN_SCORE)

    /** Step 3: a close name in favourites, recents or own stations (also finds exact ones). */
    fun pickLocal(
        query: String,
        favorites: List<Station>,
        recents: List<Station>,
        custom: List<Station>,
    ): Match? = pickLocalTiered(query, favorites, recents, custom, LOCAL_MIN_SCORE)

    /**
     * Steps 1–4 for callers that already have the directory results (tests, previews).
     * The resolver in core-data skips the directory search when step 1 already decides.
     */
    fun pickStation(
        query: String,
        favorites: List<Station>,
        recents: List<Station>,
        custom: List<Station>,
        directory: List<Station>,
        user: UserContext,
    ): Match? =
        pickLocalExact(query, favorites, recents, custom)
            ?: pickRemote(query, directory, user, minNameScore = EXACT_MIN_SCORE)
            ?: pickLocal(query, favorites, recents, custom)
            ?: pickRemote(query, directory, user)

    private fun pickLocalTiered(
        query: String,
        favorites: List<Station>,
        recents: List<Station>,
        custom: List<Station>,
        minScore: Double,
    ): Match? {
        val analyzedQuery = StationNameNormalizer.analyze(query)
        if (analyzedQuery.compact.isEmpty()) return null
        val tiers = listOf(
            Source.FAVORITE to favorites,
            Source.RECENT to recents,
            Source.CUSTOM to custom,
        )
        for ((source, stations) in tiers) {
            var best: Match? = null
            for (station in stations) {
                if (station.streamUrl.isBlank()) continue
                val score = StationNameMatcher.score(analyzedQuery, StationNameNormalizer.analyze(station.name))
                if (score < minScore) continue
                if (best == null || score > best.score) best = Match(station, source, score)
            }
            if (best != null) return best
        }
        return null
    }

    /**
     * Ranks directory results. The name decides (70 %); popularity, country and language
     * only separate stations with similar names, e.g. the German "Antenne Bayern" before an
     * unrelated "Antenne" abroad. [minNameScore] = [EXACT_MIN_SCORE] keeps only exact names.
     */
    fun pickRemote(
        query: String,
        results: List<Station>,
        user: UserContext,
        minNameScore: Double = REMOTE_MIN_SCORE,
    ): Match? {
        val analyzedQuery = StationNameNormalizer.analyze(query)
        if (analyzedQuery.compact.isEmpty()) return null
        return results
            .asSequence()
            .filter { it.streamUrl.isNotBlank() }
            .distinctBy { it.uuid }
            .mapNotNull { station ->
                val nameScore = StationNameMatcher.score(analyzedQuery, StationNameNormalizer.analyze(station.name))
                if (nameScore < minNameScore) return@mapNotNull null
                val total = NAME_WEIGHT * nameScore +
                    POPULARITY_WEIGHT * popularity(station) +
                    COUNTRY_WEIGHT * countryMatch(station, user) +
                    LANGUAGE_WEIGHT * languageMatch(station, user)
                Match(station, Source.DIRECTORY, total)
            }
            .maxByOrNull { it.score }
    }

    /** Favourites first, then recents, carrying [genre] as a tag ("rock" also matches "classic rock"). */
    fun pickLocalGenre(genre: String, favorites: List<Station>, recents: List<Station>): Match? {
        val wanted = StationNameNormalizer.analyze(genre).compact
        if (wanted.isEmpty()) return null
        for ((source, stations) in listOf(Source.FAVORITE to favorites, Source.RECENT to recents)) {
            val hit = stations.firstOrNull { station ->
                station.streamUrl.isNotBlank() && hasGenre(station, wanted)
            }
            if (hit != null) return Match(hit, Source.GENRE_LOCAL, if (source == Source.FAVORITE) 1.0 else 0.9)
        }
        return null
    }

    /** Most popular directory station for a tag, preferring the user's country and language. */
    fun pickGenre(results: List<Station>, user: UserContext): Match? =
        results
            .asSequence()
            .filter { it.streamUrl.isNotBlank() }
            .map { station ->
                val score = 0.6 * popularity(station) +
                    0.3 * countryMatch(station, user) +
                    0.1 * languageMatch(station, user)
                Match(station, Source.GENRE_DIRECTORY, score)
            }
            .maxByOrNull { it.score }

    /**
     * "Spiele Radio" without a name: the last played station. The settings copy of it is
     * only a reduced record, so a matching recent/favourite entry (full metadata) is
     * preferred; without any last station the newest recent, then the first favourite.
     */
    fun pickLast(lastStation: Station?, recents: List<Station>, favorites: List<Station>): Match? {
        if (lastStation != null && lastStation.streamUrl.isNotBlank()) {
            val full = (recents + favorites).firstOrNull { candidate ->
                candidate.uuid == lastStation.uuid || candidate.streamUrl == lastStation.streamUrl
            }
            return Match(full ?: lastStation, Source.LAST_STATION, 1.0)
        }
        recents.firstOrNull { it.streamUrl.isNotBlank() }?.let { return Match(it, Source.RECENT, 1.0) }
        favorites.firstOrNull { it.streamUrl.isNotBlank() }?.let { return Match(it, Source.FAVORITE, 1.0) }
        return null
    }

    /**
     * Search terms for the directory: what was said, plus the digit form ("eins live" →
     * "1 live") and the joined form ("1live"), because Radio Browser only matches substrings
     * of the stored name. At most three, no duplicates.
     */
    fun directoryQueries(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val analyzed = StationNameNormalizer.analyze(trimmed)
        val spaced = analyzed.tokens.joinToString(" ")
        val compact = analyzed.compact
        val coreSpaced = analyzed.coreTokens.joinToString(" ")
        return listOf(trimmed, spaced, compact, coreSpaced)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinctBy { it.lowercase() }
            .take(3)
    }

    /** 0..1 on a log scale: 10 clicks ≈ 0.2, 1 000 ≈ 0.6, 100 000+ = 1. */
    internal fun popularity(station: Station): Double =
        (log10(1.0 + station.clickCount.coerceAtLeast(0)) / 5.0).coerceIn(0.0, 1.0)

    internal fun countryMatch(station: Station, user: UserContext): Double {
        val wanted = user.countryCode?.trim()?.takeIf { it.isNotEmpty() } ?: return 0.0
        return if (station.countryCode.equals(wanted, ignoreCase = true)) 1.0 else 0.0
    }

    internal fun languageMatch(station: Station, user: UserContext): Double {
        if (user.languageNames.isEmpty()) return 0.0
        val languages = station.language.orEmpty()
            .lowercase()
            .split(',', ';', '/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (languages.any { it in user.languageNames }) 1.0 else 0.0
    }

    private fun hasGenre(station: Station, wanted: String): Boolean =
        station.tags.any { tag ->
            val analyzed = StationNameNormalizer.analyze(tag)
            analyzed.compact == wanted || wanted in analyzed.tokens
        }

    private const val NAME_WEIGHT = 0.70
    private const val POPULARITY_WEIGHT = 0.15
    private const val COUNTRY_WEIGHT = 0.10
    private const val LANGUAGE_WEIGHT = 0.05
}
