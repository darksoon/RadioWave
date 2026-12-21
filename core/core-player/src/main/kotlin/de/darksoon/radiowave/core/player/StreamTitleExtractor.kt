// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.PrivFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import de.darksoon.radiowave.core.model.StreamTitleParser

/**
 * Turns in-stream metadata into the one "now playing" text that the ICY pipeline expects
 * (`Artist - Title` or just `Title`), so every source runs through the same
 * TitleStabilizer → song history → cover lookup → sleep-timer path.
 *
 * Sources:
 *  - ICY (`StreamTitle`), the classic Shoutcast/Icecast way.
 *  - ID3 timed metadata from HLS (TS/ADTS/packed audio): TIT2/TPE1 (and their ID3v2.2 ids
 *    TT2/TP1), TXXX frames named like a title/artist, and a PRIV frame that carries a raw
 *    `StreamTitle='…'`. Apple's `com.apple.streaming.transportStreamTimestamp` PRIV is only
 *    a clock and is ignored.
 *  - Vorbis comments (TITLE/ARTIST) from Ogg Vorbis/Opus and FLAC streams.
 *  - The title of an HLS `#EXTINF` line ([fromHlsSegmentTitle]).
 *
 * Several stations pack everything into one value, e.g. `title="Song",artist="Band"` —
 * that key/value form is understood in every text source. iHeart-style `song_spot` values
 * other than `M` (music) mark ads, jingles and talk: those are no song.
 *
 * Returns null when the metadata carries no title at all, and "" for an explicitly empty
 * title (the stabilizer may then clear a stale song after its hold time).
 */
@UnstableApi
internal object StreamTitleExtractor {

    fun fromMetadata(metadata: Metadata): String? {
        var id3Title: String? = null
        var id3Artist: String? = null
        var vorbisTitle: String? = null
        var vorbisArtist: String? = null
        var privTitle: String? = null
        var notASong = false
        for (index in 0 until metadata.length()) {
            when (val entry = metadata[index]) {
                is IcyInfo -> fromIcy(entry)?.let { return it }
                is TextInformationFrame -> {
                    val value = entry.values.firstOrNull()?.trim() ?: continue
                    when (entry.id) {
                        "TIT2", "TT2" -> id3Title = value
                        "TPE1", "TP1" -> id3Artist = value
                        "TXXX" -> when (entry.description?.trim()?.lowercase()) {
                            "streamtitle", "title" -> if (id3Title == null) id3Title = value
                            "artist" -> if (id3Artist == null) id3Artist = value
                            "song_spot" -> if (!value.equals("M", ignoreCase = true)) notASong = true
                        }
                    }
                }
                is VorbisComment -> when (entry.key.uppercase()) {
                    "TITLE" -> if (vorbisTitle == null) vorbisTitle = entry.value.trim()
                    "ARTIST" -> if (vorbisArtist == null) vorbisArtist = entry.value.trim()
                }
                is PrivFrame -> if (privTitle == null) privTitle = fromPrivFrame(entry)
            }
        }
        if (notASong) return null
        return combine(id3Title, id3Artist) ?: combine(vorbisTitle, vorbisArtist) ?: privTitle
    }

    /** Same rules as before the multi-source support (see PlayerControllerImpl history). */
    private fun fromIcy(entry: IcyInfo): String? {
        val title = entry.title?.trim()
        if (!title.isNullOrBlank()) return title
        // Some stations send raw ICY data that Media3 did not parse into .title.
        val fromRaw = streamTitleFromRaw(entry.toString())
        if (!fromRaw.isNullOrBlank()) return fromRaw
        // StreamTitle='' (explicitly empty, not just absent).
        return if (entry.title != null) "" else null
    }

    private fun fromPrivFrame(entry: PrivFrame): String? {
        if (entry.owner.startsWith(APPLE_TIMESTAMP_OWNER_PREFIX)) return null
        val owner = entry.owner.trim()
        if (owner.startsWith("StreamTitle=", ignoreCase = true)) return streamTitleFromRaw(owner)
        if (entry.privateData.size > MAX_PRIV_TEXT_BYTES) return null
        val text = runCatching { String(entry.privateData, Charsets.UTF_8) }.getOrNull() ?: return null
        return streamTitleFromRaw(text)
    }

    /**
     * `StreamTitle='…';` — the value ends at `';` (the ICY field separator), or at the last
     * `'` when the separator is missing, so apostrophes inside ("Don't Stop") are kept.
     */
    internal fun streamTitleFromRaw(text: String): String? {
        val start = STREAM_TITLE_START_REGEX.find(text) ?: return null
        val rest = text.substring(start.range.last + 1)
        val end = rest.indexOf("';").takeIf { it >= 0 } ?: rest.lastIndexOf('\'').takeIf { it >= 0 } ?: return null
        return rest.substring(0, end).trim()
    }

    /**
     * `#EXTINF:<duration>,<title>`. Packagers fill that title with all sorts of things
     * ("no desc", segment numbers, file names, "Live", ad markers), so only two forms count:
     * the key/value form with a title, or plain `Artist - Title` with a separator and no
     * marker word from [EXTINF_STOP_WORDS_REGEX] and no stray `=`.
     */
    fun fromHlsSegmentTitle(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (KEY_VALUE_REGEX.containsMatchIn(text)) return fromKeyValue(text)?.takeIf { it.isNotEmpty() }
        if ('=' in text) return null
        if (JUNK_SEGMENT_TITLE_REGEX.matches(text)) return null
        if (EXTINF_STOP_WORDS_REGEX.containsMatchIn(text)) return null
        val parts = StreamTitleParser.split(text) ?: return null
        if (parts.artist.isNullOrBlank() || parts.title.isBlank()) return null
        return text
    }

    private fun combine(title: String?, artist: String?): String? {
        if (title == null && artist == null) return null
        // Packed key/value text: its own title (or none, e.g. an ad spot) is the answer.
        if (title != null && KEY_VALUE_REGEX.containsMatchIn(title)) return fromKeyValue(title)
        val cleanTitle = title?.trim().orEmpty()
        val cleanArtist = artist?.trim().orEmpty()
        return when {
            cleanTitle.isEmpty() && cleanArtist.isEmpty() -> ""
            // An artist without a title is not enough to show a song.
            cleanTitle.isEmpty() -> null
            cleanArtist.isEmpty() -> cleanTitle
            // Some stations repeat the artist in the title already.
            cleanTitle.startsWith("$cleanArtist - ", ignoreCase = true) -> cleanTitle
            else -> "$cleanArtist - $cleanTitle"
        }
    }

    /** `title="Song",artist="Band",url="…"` → `Band - Song`; `song_spot` other than M → null. */
    private fun fromKeyValue(text: String): String? {
        val spot = SONG_SPOT_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()
        if (spot != null && !spot.equals("M", ignoreCase = true)) return null
        val values = KEY_VALUE_REGEX.findAll(text)
            .associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        val title = values["title"] ?: values["streamtitle"] ?: values["song"]
        val artist = values["artist"]
        if (title == null) return null
        return combine(title.takeUnless { KEY_VALUE_REGEX.containsMatchIn(it) } ?: "", artist)
    }

    private val STREAM_TITLE_START_REGEX = Regex("(?i)StreamTitle='")
    private val SONG_SPOT_REGEX = Regex("""(?i)\bsong_spot\s*=\s*"([^"]*)"""")
    private val EXTINF_STOP_WORDS_REGEX = Regex(
        """(?i)\b(ad|ads|advert|advertisement|werbung|spot|segment|live|audio|stream|commercial)\b""",
    )
    private val KEY_VALUE_REGEX = Regex("""(?i)\b(title|streamtitle|song|artist)\s*=\s*"([^"]*)"""")
    private val JUNK_SEGMENT_TITLE_REGEX =
        Regex("""(?i)^[\d\s.:_-]*$|.*\.(ts|aac|m4s|mp4|mp3|ac3|ec3)$|^https?://.*""")
    private const val APPLE_TIMESTAMP_OWNER_PREFIX = "com.apple.streaming"
    private const val MAX_PRIV_TEXT_BYTES = 1_024
}
