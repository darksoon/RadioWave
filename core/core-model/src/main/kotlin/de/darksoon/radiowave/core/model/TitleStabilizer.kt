// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.text.Normalizer
import java.util.Locale

/**
 * Debounces the ICY `StreamTitle` of a station before it reaches the player, the notification,
 * Android Auto and the song history.
 *
 * Some stations make the title flicker: the same song re-sent with tiny differences (case,
 * whitespace, a typo fixed), a short empty value between two frames, or a slogan/ad text that
 * interrupts the song for a few seconds. The rules:
 *
 * - **Same title** (see [isSameTitle]): nothing changes, the shown text stays as it is.
 * - **Filler** (empty or just the station name): the song title is only cleared after
 *   [Config.clearHoldMs] — many stations send these between frames of a running song.
 * - **Weak value** (very short, a text naming the station, or a text without "Artist - Title"
 *   separator while the shown title has one): held for [Config.holdMs] and only shown when
 *   nothing else arrives meanwhile.
 * - If the previous song or a new title comes back during a hold, the interruption is dropped.
 * - **Real change**: shown immediately, no delay.
 *
 * Pure functions over immutable values: the caller keeps the [Pending] value, passes the text
 * currently shown and a monotonic clock, and runs [onHoldExpired] when the returned
 * [Action.HoldUntil] time is reached.
 */
object TitleStabilizer {

    data class Config(
        val holdMs: Long = DEFAULT_HOLD_MS,
        /** Hold for fillers (empty / station name) before the song title is cleared. */
        val clearHoldMs: Long = DEFAULT_CLEAR_HOLD_MS,
        val similarityThreshold: Double = DEFAULT_SIMILARITY_THRESHOLD,
        val minLettersOrDigits: Int = DEFAULT_MIN_LETTERS_OR_DIGITS,
    )

    /** A weak value waiting for its hold time. [text] is empty for "no title". */
    data class Pending(
        val stationKey: String?,
        val text: String,
        val sinceMs: Long,
    )

    sealed interface Action {
        /** Keep the shown title as it is. */
        data object Keep : Action

        /** Show [text] now; null clears the song title (station name is shown instead). */
        data class Show(val text: String?) : Action

        /** Nothing to show yet: call [onHoldExpired] at [atMs] (same clock as `nowMs`). */
        data class HoldUntil(val atMs: Long) : Action
    }

    data class Result(val pending: Pending?, val action: Action)

    /**
     * Decides what to do with a new raw StreamTitle.
     *
     * @param shown the title text currently displayed (raw "Artist - Title" form), null if none
     * @param pending the value returned by the previous call (dropped when [stationKey] differs)
     * @param candidate the new raw StreamTitle; an empty string means the station explicitly
     *   sent an empty title
     * @param stationKey identifies the station (UUID); pending values never cross stations
     */
    fun offer(
        shown: String?,
        pending: Pending?,
        candidate: String,
        nowMs: Long,
        stationKey: String?,
        stationName: String?,
        config: Config = Config(),
    ): Result {
        val activePending = pending?.takeIf { it.stationKey == stationKey }
        val text = cleanForDisplay(candidate)
        val shownText = shown?.let(::cleanForDisplay)?.takeIf { it.isNotEmpty() }

        // Same song re-sent (maybe with tiny differences): keep the shown text, drop any
        // pending interruption — the song simply continues.
        if (shownText != null && text.isNotEmpty() && isSameTitle(shownText, text, config)) {
            return Result(pending = null, action = Action.Keep)
        }

        val weak = isWeak(text, shownText, stationName, config)
        if (!weak) {
            return Result(pending = null, action = Action.Show(text))
        }

        // Nothing on screen yet: a slogan or short text can be shown right away (there is no
        // song it could interrupt); empty values and the bare station name show nothing.
        if (shownText == null) {
            return if (text.isEmpty() || isStationName(text, stationName)) {
                Result(pending = null, action = Action.Keep)
            } else {
                Result(pending = null, action = Action.Show(text))
            }
        }

        // The same weak value repeated keeps its original start time (no endless hold).
        val nextPending = activePending?.takeIf { isSamePendingText(it.text, text, stationName, config) }
            ?: Pending(stationKey, text, nowMs)
        return Result(pending = nextPending, action = Action.HoldUntil(dueAt(nextPending, stationName, config)))
    }

    /**
     * Called when a hold time from [offer] is reached. Shows the pending value if it has been
     * waiting long enough; a pending empty value or bare station name clears the title.
     */
    fun onHoldExpired(
        pending: Pending?,
        nowMs: Long,
        stationKey: String?,
        stationName: String?,
        config: Config = Config(),
    ): Result {
        val active = pending?.takeIf { it.stationKey == stationKey } ?: return Result(null, Action.Keep)
        val dueAt = dueAt(active, stationName, config)
        if (nowMs < dueAt) return Result(active, Action.HoldUntil(dueAt))
        val text = active.text.takeUnless { it.isEmpty() || isStationName(it, stationName) }
        return Result(pending = null, action = Action.Show(text))
    }

    /**
     * True when [a] and [b] name the same song. Equal after [comparisonKey] always counts.
     * Otherwise numbers must match ("Part 1" vs. "Part 2" is a real change) and:
     *
     * - with an "Artist - Title" separator in both, artist and title are compared separately:
     *   the artists within the normalized Levenshtein threshold, the titles equal or — only
     *   for titles of at least [MIN_FUZZY_TITLE_LENGTH] characters — one edit apart. So
     *   "Michael Jackson - Bad" → "Michael Jackson - Ben" is a change, a fixed typo in a long
     *   title is not;
     * - otherwise the whole text within the normalized Levenshtein threshold.
     */
    fun isSameTitle(a: String, b: String, config: Config = Config()): Boolean {
        val keyA = comparisonKey(a)
        val keyB = comparisonKey(b)
        if (keyA == keyB) return true
        if (keyA.isEmpty() || keyB.isEmpty()) return false
        if (numbersIn(keyA) != numbersIn(keyB)) return false
        val partsA = StreamTitleParser.split(keyA)
        val partsB = StreamTitleParser.split(keyB)
        val artistA = partsA?.artist
        val artistB = partsB?.artist
        if (partsA != null && partsB != null && artistA != null && artistB != null) {
            val titleA = partsA.title
            val titleB = partsB.title
            val titlesMatch = titleA == titleB || (
                minOf(titleA.length, titleB.length) >= MIN_FUZZY_TITLE_LENGTH &&
                    editDistance(titleA, titleB) <= 1
                )
            return titlesMatch &&
                (artistA == artistB || normalizedDistance(artistA, artistB) <= config.similarityThreshold)
        }
        return normalizedDistance(keyA, keyB) <= config.similarityThreshold
    }

    /**
     * Text used for comparisons only: Unicode NFKC (full-width letters, ligatures, non-breaking
     * spaces), lower case, all dash variants as "-", whitespace collapsed, control characters
     * removed. Never shown to the user.
     */
    fun comparisonKey(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return cleanForDisplay(nfkc)
            .replace(DASH_VARIANTS, "-")
            .lowercase(Locale.ROOT)
            // Turkish dotless/dotted i: "ŞIMARIK" and "Şımarık" are the same word.
            .replace('ı', 'i')
            .replace("\u0307", "")
    }

    /** Levenshtein distance in code points. */
    fun editDistance(a: String, b: String): Int =
        levenshtein(
            a.codePoints().limit(MAX_COMPARE_CODE_POINTS).toArray(),
            b.codePoints().limit(MAX_COMPARE_CODE_POINTS).toArray(),
        )

    /**
     * Display form: tabs and line breaks become spaces, other control characters and
     * zero-width characters are removed, whitespace is collapsed and trimmed.
     */
    fun cleanForDisplay(text: String): String =
        text.replace(WHITESPACE, " ")
            .filterNot { Character.isISOControl(it) || it in ZERO_WIDTH }
            .replace(WHITESPACE, " ")
            .trim()

    /** True when [text] has an "Artist - Title" style separator. */
    fun hasArtistSeparator(text: String): Boolean = StreamTitleParser.hasSeparator(text)

    /**
     * True when [text] is the station name or contains it as whole words — a slogan like
     * "Radio XY – die besten Hits" rather than a song. Inside other text only station names
     * of at least [MIN_STATION_NAME_IN_TEXT] characters count, and only at word boundaries
     * ("Radio" does not match "Radioactive").
     */
    fun mentionsStationName(text: String, stationName: String?): Boolean {
        val station = stationName?.let(::comparisonKey)?.takeIf { it.isNotEmpty() } ?: return false
        val key = comparisonKey(text)
        if (key == station) return true
        if (station.length < MIN_STATION_NAME_IN_TEXT) return false
        return Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(station) + "(?![\\p{L}\\p{N}])").containsMatchIn(key)
    }

    /** Levenshtein distance divided by the longer length (0.0 = equal, 1.0 = nothing alike). */
    fun normalizedDistance(a: String, b: String): Double {
        val left = a.codePoints().limit(MAX_COMPARE_CODE_POINTS).toArray()
        val right = b.codePoints().limit(MAX_COMPARE_CODE_POINTS).toArray()
        val longest = maxOf(left.size, right.size)
        if (longest == 0) return 0.0
        return levenshtein(left, right).toDouble() / longest
    }

    private fun isWeak(text: String, shownText: String?, stationName: String?, config: Config): Boolean {
        if (text.isEmpty()) return true
        if (text.count { it.isLetterOrDigit() } < config.minLettersOrDigits) return true
        if (mentionsStationName(text, stationName)) return true
        // A song with "Artist - Title" interrupted by a text without separator: typically a
        // slogan, ad or jingle. Held briefly; shown if it stays (e.g. a talk show name).
        return shownText != null && hasArtistSeparator(shownText) && !hasArtistSeparator(text)
    }

    private fun isSamePendingText(pendingText: String, text: String, stationName: String?, config: Config): Boolean {
        val pendingFiller = isFiller(pendingText, stationName)
        val filler = isFiller(text, stationName)
        return if (pendingFiller || filler) pendingFiller && filler else isSameTitle(pendingText, text, config)
    }

    /** Empty or just the station name: no song information at all. */
    private fun isFiller(text: String, stationName: String?): Boolean =
        text.isEmpty() || isStationName(text, stationName)

    private fun dueAt(pending: Pending, stationName: String?, config: Config): Long =
        pending.sinceMs + if (isFiller(pending.text, stationName)) config.clearHoldMs else config.holdMs

    private fun isStationName(text: String, stationName: String?): Boolean {
        val station = stationName?.let(::comparisonKey)?.takeIf { it.isNotEmpty() } ?: return false
        return comparisonKey(text) == station
    }

    private fun numbersIn(key: String): List<String> = DIGITS.findAll(key).map { it.value.trimStart('0') }.toList()

    private fun levenshtein(a: IntArray, b: IntArray): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var previous = IntArray(b.size + 1) { it }
        var current = IntArray(b.size + 1)
        for (i in 1..a.size) {
            current[0] = i
            for (j in 1..b.size) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.size]
    }

    const val DEFAULT_HOLD_MS = 5_000L
    const val DEFAULT_CLEAR_HOLD_MS = 45_000L
    const val DEFAULT_SIMILARITY_THRESHOLD = 0.15
    const val DEFAULT_MIN_LETTERS_OR_DIGITS = 3
    private const val MIN_STATION_NAME_IN_TEXT = 5
    private const val MIN_FUZZY_TITLE_LENGTH = 8
    private const val MAX_COMPARE_CODE_POINTS = 300L

    private val WHITESPACE = Regex("[\\s\\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]+")
    private val DASH_VARIANTS = Regex("[\\u2010-\\u2015\\u2212\\uFE58\\uFE63\\uFF0D]")
    private val DIGITS = Regex("\\d+")
    // Not ZWJ/ZWNJ: they carry meaning in emoji sequences and some scripts.
    private const val ZERO_WIDTH = "\u200B\u2060\uFEFF"
}
