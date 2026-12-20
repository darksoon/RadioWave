// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

/**
 * A "play … on RadioWave" request from Google Assistant or Android Auto, from either
 * `MEDIA_PLAY_FROM_SEARCH` (intent extras) or a media session's play-from-search call
 * (Media3 hands its extras over in `MediaItem.requestMetadata`).
 */
data class VoiceSearchRequest(
    /** What to look for, already stripped of "spiele …" / "… auf RadioWave". May be blank. */
    val query: String,
    val focus: Focus,
    /** `android.intent.extra.genre`, when the assistant recognised a genre. */
    val genre: String? = null,
    /** `android.intent.extra.artist`. */
    val artist: String? = null,
) {
    enum class Focus {
        /** No focus given — free text. */
        UNSTRUCTURED,

        /** "Play some music": anything goes, i.e. the last station. */
        ANY,

        /** A radio station was asked for. */
        STATION,

        GENRE,
        ARTIST,

        /** Album, song or playlist — a radio can't play those; treated as free text. */
        OTHER_MEDIA,
    }

    /** "Spiele Radio auf RadioWave", "Play RadioWave" — continue with the last station. */
    val wantsLastStation: Boolean
        get() = when (focus) {
            Focus.ANY -> true
            Focus.GENRE -> genreText.isBlank()
            Focus.ARTIST -> searchText.isBlank()
            else -> searchText.isBlank()
        }

    /** The text to match station names against. */
    val searchText: String
        get() = when (focus) {
            Focus.ARTIST -> query.ifBlank { cleanQuery(artist.orEmpty()) }
            else -> query
        }

    /** The genre to search tags for. */
    val genreText: String
        get() = cleanQuery(genre.orEmpty()).ifBlank { query }

    companion object {
        const val EXTRA_QUERY = "query" // SearchManager.QUERY
        const val EXTRA_FOCUS = "android.intent.extra.focus" // MediaStore.EXTRA_MEDIA_FOCUS
        const val EXTRA_GENRE = "android.intent.extra.genre" // MediaStore.EXTRA_MEDIA_GENRE
        const val EXTRA_ARTIST = "android.intent.extra.artist" // MediaStore.EXTRA_MEDIA_ARTIST

        // MediaStore content types used as EXTRA_MEDIA_FOCUS values.
        const val FOCUS_ANY = "vnd.android.cursor.item/*"
        const val FOCUS_GENRE = "vnd.android.cursor.item/audio_genre"
        const val FOCUS_ARTIST = "vnd.android.cursor.item/artist"
        const val FOCUS_RADIO = "vnd.android.cursor.item/radio"
        const val FOCUS_ALBUM = "vnd.android.cursor.item/album"
        const val FOCUS_AUDIO = "vnd.android.cursor.item/audio"
        const val FOCUS_PLAYLIST = "vnd.android.cursor.item/playlist"

        /**
         * @param query the search query (`SearchManager.QUERY`, or the session's search string)
         * @param extra reads one string extra from the intent / request bundle
         */
        fun parse(query: String?, extra: (String) -> String?): VoiceSearchRequest {
            val rawQuery = query ?: extra(EXTRA_QUERY)
            val focus = when (extra(EXTRA_FOCUS)?.trim()) {
                null, "" -> Focus.UNSTRUCTURED
                FOCUS_ANY -> Focus.ANY
                FOCUS_GENRE -> Focus.GENRE
                FOCUS_ARTIST -> Focus.ARTIST
                FOCUS_RADIO -> Focus.STATION
                FOCUS_ALBUM, FOCUS_AUDIO, FOCUS_PLAYLIST -> Focus.OTHER_MEDIA
                else -> Focus.UNSTRUCTURED
            }
            return VoiceSearchRequest(
                query = cleanQuery(rawQuery.orEmpty()),
                focus = focus,
                genre = extra(EXTRA_GENRE)?.takeIf { it.isNotBlank() },
                artist = extra(EXTRA_ARTIST)?.takeIf { it.isNotBlank() },
            )
        }

        private val QUOTES = charArrayOf('"', '\'', '\u201E', '\u201C', '\u201D', '\u201A', '\u2018', '\u2019', '\u00AB', '\u00BB')

        private val LEADING_VERBS = Regex(
            "^(bitte\\s+)?(spiele|spiel|spielt|abspielen|hoere|höre|hör|hoer|starte|start|öffne|oeffne|play|listen\\s+to|put\\s+on)\\s+",
            RegexOption.IGNORE_CASE,
        )
        private val TRAILING_APP = Regex(
            "\\s+(auf|in|mit|über|ueber|bei|on|with|using|via)\\s+(der\\s+|the\\s+)?radio\\s?wave(\\s+app)?$",
            RegexOption.IGNORE_CASE,
        )
        private val ARTICLE_STATION = Regex(
            "^(den\\s+sender|den\\s+radiosender|sender|radiosender|the\\s+station|station)\\s+",
            RegexOption.IGNORE_CASE,
        )
        private val ONLY_APP_NAME = Regex("^radio\\s?wave$", RegexOption.IGNORE_CASE)
        private val GENERIC_RADIO = Regex(
            "^(etwas\\s+|irgendwas\\s+|ein\\s+bisschen\\s+|some\\s+)?(radio|musik|music|irgendwas|something|anything|irgendetwas)$",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Strips what is not part of the station name: quotes, "spiele …", "… auf RadioWave",
         * "den Sender …". A query that only says "Radio" / "Musik" becomes blank (= last station).
         */
        fun cleanQuery(raw: String): String {
            var text = raw.trim().trim(*QUOTES).replace(Regex("\\s+"), " ").trim()
            text = text.replace(LEADING_VERBS, "")
            text = text.replace(TRAILING_APP, "")
            text = text.replace(ARTICLE_STATION, "")
            text = text.trim().trim(*QUOTES).trim()
            if (ONLY_APP_NAME.matches(text) || GENERIC_RADIO.matches(text)) return ""
            return text
        }
    }
}
