// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.PrivFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment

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
 * that key/value form is understood in every text source.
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
        return combine(id3Title, id3Artist) ?: combine(vorbisTitle, vorbisArtist) ?: privTitle
    }

    /** Same rules as before the multi-source support (see PlayerControllerImpl history). */
    private fun fromIcy(entry: IcyInfo): String? {
        val title = entry.title?.trim()
        if (!title.isNullOrBlank()) return title
        // Some stations send raw ICY data that Media3 did not parse into .title.
        val fromRaw = STREAM_TITLE_REGEX.find(entry.toString())?.groupValues?.getOrNull(1)?.trim()
        if (!fromRaw.isNullOrBlank()) return fromRaw
        // StreamTitle='' (explicitly empty, not just absent).
        return if (entry.title != null) "" else null
    }

    private fun fromPrivFrame(entry: PrivFrame): String? {
        if (entry.owner.startsWith(APPLE_TIMESTAMP_OWNER_PREFIX)) return null
        val owner = entry.owner.trim()
        if (owner.startsWith("StreamTitle=", ignoreCase = true)) {
            return STREAM_TITLE_REGEX.find(owner)?.groupValues?.getOrNull(1)?.trim()
        }
        if (entry.privateData.size > MAX_PRIV_TEXT_BYTES) return null
        val text = runCatching { String(entry.privateData, Charsets.UTF_8) }.getOrNull() ?: return null
        return STREAM_TITLE_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()
    }

    /**
     * `#EXTINF:<duration>,<title>`. Many packagers leave the title empty or fill it with
     * "no desc", segment numbers or file names — those are ignored.
     */
    fun fromHlsSegmentTitle(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (KEY_VALUE_REGEX.containsMatchIn(text)) return fromKeyValue(text)
        if (text.equals("no desc", ignoreCase = true)) return null
        if (JUNK_SEGMENT_TITLE_REGEX.matches(text)) return null
        return text
    }

    private fun combine(title: String?, artist: String?): String? {
        if (title == null && artist == null) return null
        val keyValue = title?.takeIf { KEY_VALUE_REGEX.containsMatchIn(it) }?.let(::fromKeyValue)
        if (keyValue != null) return keyValue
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

    /** `title="Song",artist="Band",url="…"` → `Band - Song`. */
    private fun fromKeyValue(text: String): String? {
        val values = KEY_VALUE_REGEX.findAll(text)
            .associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        val title = values["title"] ?: values["streamtitle"] ?: values["song"]
        val artist = values["artist"]
        if (title == null) return null
        return combine(title.takeUnless { KEY_VALUE_REGEX.containsMatchIn(it) } ?: "", artist)
    }

    private val STREAM_TITLE_REGEX = Regex("(?i)StreamTitle='([^']*)'")
    private val KEY_VALUE_REGEX = Regex("""(?i)\b(title|streamtitle|song|artist)\s*=\s*"([^"]*)"""")
    private val JUNK_SEGMENT_TITLE_REGEX =
        Regex("""(?i)^[\d\s.:_-]*$|.*\.(ts|aac|m4s|mp4|mp3|ac3|ec3)$|^https?://.*""")
    private const val APPLE_TIMESTAMP_OWNER_PREFIX = "com.apple.streaming"
    private const val MAX_PRIV_TEXT_BYTES = 1_024
}
