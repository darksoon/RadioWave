// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import android.util.Xml
import de.darksoon.radiowave.core.podcast.chapters.ChapterParser
import de.darksoon.radiowave.core.podcast.chapters.RawChapter
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale

/**
 * Streaming RSS 2.0 podcast parser on the platform XmlPullParser (no extra dependency).
 *
 * Robust against what real feeds do: HTML in CDATA, nested elements with the same local
 * name (`image/title`), missing guid (falls back to the enclosure URL), duplicate guids
 * (first wins), relative or non-HTTP URLs (dropped), enclosures without a type (MIME derived
 * from the file extension), `media:content` instead of `enclosure`, lenient dates and
 * durations, a UTF-8 BOM or whitespace before the XML declaration.
 *
 * Items without a playable http(s) audio URL are skipped. The parser is relaxed where the
 * platform parser supports it (unknown HTML entities in otherwise valid feeds).
 */
class RssParser {

    fun parse(bytes: ByteArray, baseUrl: String? = null): ParsedFeed {
        XmlSafety.requireNoEntityDeclarations(bytes)
        return parse(ByteArrayInputStream(stripLeadingJunk(bytes)), baseUrl, headerOnly = false)
    }

    /**
     * Channel metadata only (title, author, artwork, categories …): stops at the first
     * `<item>`, so [bytes] may be just the beginning of a large feed. Episodes stay empty.
     */
    fun parseHeader(bytes: ByteArray, baseUrl: String? = null): ParsedFeed {
        XmlSafety.requireNoEntityDeclarations(bytes)
        return parse(ByteArrayInputStream(stripLeadingJunk(bytes)), baseUrl, headerOnly = true)
    }

    private fun parse(input: InputStream, baseUrl: String?, headerOnly: Boolean): ParsedFeed {
        val parser = Xml.newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            // Never read a DOCTYPE's declarations or external DTDs (XmlSafety already rejects
            // internal subsets and entities; a bare PUBLIC/SYSTEM DOCTYPE is only skipped).
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            runCatching { parser.setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
            runCatching { parser.setFeature(FEATURE_RELAXED, true) }
            parser.setInput(input, null)
            // HTML entities that feeds use without declaring them (invalid XML, but common).
            HTML_ENTITIES.forEach { (name, value) ->
                runCatching { parser.defineEntityReplacementText(name, value) }
            }
            return readDocument(parser, baseUrl, headerOnly)
        } catch (e: XmlPullParserException) {
            throw FeedParseException("Malformed feed: ${e.message}", e)
        } catch (e: IOException) {
            throw FeedParseException("Could not read feed: ${e.message}", e)
        } catch (e: FeedParseException) {
            throw e
        } catch (e: RuntimeException) {
            // The platform parser can throw unchecked exceptions on hostile input.
            throw FeedParseException("Malformed feed: ${e.message}", e)
        }
    }

    private fun readDocument(parser: XmlPullParser, baseUrl: String?, headerOnly: Boolean): ParsedFeed {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name.lowercase(Locale.ROOT)) {
                    "rss", "rdf" -> Unit // descend
                    "channel" -> return readChannel(parser, baseUrl, headerOnly)
                    "feed" -> throw FeedParseException("Atom feeds are not supported")
                    else -> if (parser.depth == 1) throw FeedParseException("Not an RSS feed: <${parser.name}>")
                }
            }
            event = parser.next()
        }
        throw FeedParseException("No <channel> found")
    }

    private fun readChannel(parser: XmlPullParser, baseUrl: String?, headerOnly: Boolean): ParsedFeed {
        val channelDepth = parser.depth
        var title: String? = null
        var itunesAuthor: String? = null
        var managingEditor: String? = null
        var description: String? = null
        var itunesSummary: String? = null
        var itunesImage: String? = null
        var rssImage: String? = null
        var link: String? = null
        var newFeedUrl: String? = null
        val episodes = LinkedHashMap<String, ParsedEpisode>()
        val categories = ArrayList<String>()
        var podroll: List<PodrollItem> = emptyList()

        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == channelDepth) break
            if (event != XmlPullParser.START_TAG) continue
            val name = parser.name.lowercase(Locale.ROOT)
            val ns = parser.namespace.orEmpty()
            if (headerOnly && name == "item") break
            when {
                name == "item" -> readItem(parser, baseUrl)?.let { episode ->
                    // Duplicate guid inside one feed (seen with re-published items): first wins.
                    episodes.putIfAbsent(episode.guid, episode)
                    // Trimmed in batches, so the sorting stays rare.
                    if (episodes.size >= 2 * MAX_EPISODES) keepNewest(episodes)
                }
                isItunes(ns) && name == "image" -> {
                    itunesImage = itunesImage ?: resolveUrl(parser.getAttributeValue(null, "href"), baseUrl)
                    skip(parser)
                }
                isItunes(ns) && name == "author" -> itunesAuthor = readText(parser)
                isItunes(ns) && name == "summary" -> itunesSummary = readText(parser)
                isItunes(ns) && name == "new-feed-url" -> newFeedUrl = resolveUrl(readText(parser), baseUrl)
                isItunes(ns) && name == "category" -> {
                    // Nested <itunes:category> elements are subcategories; skip() drops them.
                    TextSanitizer.singleLine(parser.getAttributeValue(null, "text"), maxLength = 80)
                        ?.takeIf { categories.size < MAX_CATEGORIES && it !in categories }
                        ?.let(categories::add)
                    skip(parser)
                }
                isPodcastIndex(ns) && name == "podroll" -> {
                    if (podroll.isEmpty()) podroll = readPodroll(parser, baseUrl) else skip(parser)
                }
                ns.isEmpty() && name == "image" -> readRssImage(parser, baseUrl).let { if (rssImage == null) rssImage = it }
                ns.isEmpty() && name == "title" -> title = readText(parser)
                ns.isEmpty() && name == "description" -> description = readText(parser)
                ns.isEmpty() && name == "link" -> readText(parser).let { if (link == null) link = it }
                ns.isEmpty() && name == "managingeditor" -> managingEditor = readText(parser)
                else -> skip(parser)
            }
        }

        keepNewest(episodes)
        val cleanTitle = TextSanitizer.singleLine(title)
            ?: throw FeedParseException("Feed has no title")
        return ParsedFeed(
            title = cleanTitle,
            author = TextSanitizer.singleLine(itunesAuthor ?: managingEditor, maxLength = 200),
            description = TextSanitizer.plainText(description ?: itunesSummary),
            artworkUrl = itunesImage ?: rssImage,
            websiteUrl = resolveUrl(link, baseUrl),
            newFeedUrl = newFeedUrl,
            episodes = episodes.values.toList(),
            categories = categories,
            podroll = podroll,
        )
    }

    /**
     * Limits [episodes] to the newest [MAX_EPISODES] by date, whichever way the feed is sorted;
     * the feed's order is kept. Undated episodes are dropped first, from the end of the feed.
     */
    private fun keepNewest(episodes: LinkedHashMap<String, ParsedEpisode>) {
        if (episodes.size <= MAX_EPISODES) return
        val newest = episodes.values
            .sortedByDescending { it.publishedAtMs ?: Long.MIN_VALUE }
            .take(MAX_EPISODES)
            .mapTo(HashSet()) { it.guid }
        episodes.keys.retainAll(newest)
    }

    /** `<podcast:remoteItem feedGuid="…" feedUrl="…"/>` children; entries without a usable URL are dropped. */
    private fun readPodroll(parser: XmlPullParser, baseUrl: String?): List<PodrollItem> {
        val depth = parser.depth
        val items = LinkedHashMap<String, PodrollItem>()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == depth) break
            if (event != XmlPullParser.START_TAG) continue
            if (parser.name.equals("remoteItem", ignoreCase = true) && items.size < MAX_PODROLL_ITEMS) {
                val medium = parser.getAttributeValue(null, "medium")?.trim()?.lowercase(Locale.ROOT)
                val url = resolveUrl(parser.getAttributeValue(null, "feedUrl"), baseUrl)
                // A remoteItem pointing at a single episode (itemGuid) is no show recommendation.
                val itemGuid = parser.getAttributeValue(null, "itemGuid")
                if (url != null && itemGuid.isNullOrBlank() && (medium.isNullOrEmpty() || medium == "podcast")) {
                    val guid = parser.getAttributeValue(null, "feedGuid")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }
                    items.putIfAbsent(url, PodrollItem(feedUrl = url, feedGuid = guid))
                }
            }
            skip(parser)
        }
        return items.values.toList()
    }

    private fun readRssImage(parser: XmlPullParser, baseUrl: String?): String? {
        val depth = parser.depth
        var url: String? = null
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == depth) break
            if (event == XmlPullParser.START_TAG) {
                if (parser.name.equals("url", ignoreCase = true)) url = readText(parser) else skip(parser)
            }
        }
        return resolveUrl(url, baseUrl)
    }

    private fun readItem(parser: XmlPullParser, baseUrl: String?): ParsedEpisode? {
        val itemDepth = parser.depth
        var title: String? = null
        var guid: String? = null
        var enclosureUrl: String? = null
        var enclosureType: String? = null
        var mediaUrl: String? = null
        var mediaType: String? = null
        var pubDate: String? = null
        var duration: String? = null
        var image: String? = null
        var description: String? = null
        var contentEncoded: String? = null
        var itunesSummary: String? = null
        var itunesTitle: String? = null
        var pscChapters: List<RawChapter> = emptyList()
        var chaptersUrl: String? = null

        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == itemDepth) break
            if (event != XmlPullParser.START_TAG) continue
            val name = parser.name.lowercase(Locale.ROOT)
            val ns = parser.namespace.orEmpty()
            when {
                ns.isEmpty() && name == "enclosure" -> {
                    val url = parser.getAttributeValue(null, "url")
                    val type = parser.getAttributeValue(null, "type")
                    // Several enclosures: keep the first audio one.
                    if (enclosureUrl == null || (!isAudioType(enclosureType) && isAudioType(type))) {
                        enclosureUrl = url
                        enclosureType = type
                    }
                    skip(parser)
                }
                isMedia(ns) && name == "content" -> {
                    val type = parser.getAttributeValue(null, "type")
                    val medium = parser.getAttributeValue(null, "medium")
                    if (mediaUrl == null && (isAudioType(type) || medium == "audio" || type == null)) {
                        mediaUrl = parser.getAttributeValue(null, "url")
                        mediaType = type
                    }
                    skip(parser)
                }
                ns.isEmpty() && name == "title" -> title = readText(parser)
                ns.isEmpty() && name == "guid" -> guid = readText(parser)
                ns.isEmpty() && name == "pubdate" -> pubDate = readText(parser)
                ns.isEmpty() && name == "description" -> description = readText(parser)
                isDc(ns) && name == "date" -> readText(parser).let { if (pubDate == null) pubDate = it }
                isContent(ns) && name == "encoded" -> contentEncoded = readText(parser)
                isItunes(ns) && name == "duration" -> duration = readText(parser)
                isItunes(ns) && name == "summary" -> itunesSummary = readText(parser)
                isItunes(ns) && name == "title" -> itunesTitle = readText(parser)
                isItunes(ns) && name == "image" -> {
                    image = resolveUrl(parser.getAttributeValue(null, "href"), baseUrl)
                    skip(parser)
                }
                isPsc(ns) && name == "chapters" -> {
                    if (pscChapters.isEmpty()) pscChapters = readPscChapters(parser) else skip(parser)
                }
                isPodcastIndex(ns) && name == "chapters" -> {
                    if (chaptersUrl == null) chaptersUrl = resolveUrl(parser.getAttributeValue(null, "url"), baseUrl)
                    skip(parser)
                }
                else -> skip(parser)
            }
        }

        val audioUrl = resolveUrl(enclosureUrl, baseUrl) ?: resolveUrl(mediaUrl, baseUrl) ?: return null
        val type = if (audioUrl == resolveUrl(enclosureUrl, baseUrl)) enclosureType else mediaType
        val cleanTitle = TextSanitizer.singleLine(title ?: itunesTitle) ?: return null
        val key = guid?.trim()?.takeIf { it.isNotEmpty() } ?: audioUrl
        return ParsedEpisode(
            guid = key,
            title = cleanTitle,
            description = TextSanitizer.plainText(description ?: contentEncoded ?: itunesSummary),
            audioUrl = audioUrl,
            mimeType = MimeTypes.resolve(type, audioUrl),
            publishedAtMs = FeedDateParser.parseMillis(pubDate),
            durationMs = DurationParser.parseMillis(duration),
            artworkUrl = image,
            chapters = ChapterParser.normalize(pscChapters, baseUrl),
            chaptersUrl = chaptersUrl,
        )
    }

    /** `<psc:chapter start="…" title="…" href="…"/>` children; unreadable marks are dropped. */
    private fun readPscChapters(parser: XmlPullParser): List<RawChapter> {
        val depth = parser.depth
        val chapters = ArrayList<RawChapter>()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == depth) break
            if (event != XmlPullParser.START_TAG) continue
            if (parser.name.equals("chapter", ignoreCase = true) && chapters.size < MAX_RAW_CHAPTERS) {
                val start = ChapterParser.parseNpt(parser.getAttributeValue(null, "start"))
                if (start != null) {
                    chapters += RawChapter(
                        startMs = start,
                        title = parser.getAttributeValue(null, "title"),
                        url = parser.getAttributeValue(null, "href"),
                    )
                }
            }
            skip(parser)
        }
        return chapters
    }

    /** Text content of the current element, including CDATA; nested markup is flattened. */
    private fun readText(parser: XmlPullParser): String? {
        val depth = parser.depth
        val builder = StringBuilder()
        while (true) {
            val event = parser.next()
            when (event) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF ->
                    parser.text?.let(builder::append)
                XmlPullParser.END_TAG -> if (parser.depth == depth) break
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return builder.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun skip(parser: XmlPullParser) {
        if (parser.eventType != XmlPullParser.START_TAG) return
        var depth = 1
        while (depth != 0) {
            when (parser.next()) {
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun isItunes(ns: String) = ns.contains("itunes.com", ignoreCase = true)
    private fun isMedia(ns: String) = ns.contains("search.yahoo.com/mrss", ignoreCase = true)
    private fun isContent(ns: String) = ns.contains("purl.org/rss/1.0/modules/content", ignoreCase = true)
    private fun isDc(ns: String) = ns.contains("purl.org/dc/elements", ignoreCase = true)
    private fun isPsc(ns: String) = ns.contains("podlove.org/simple-chapters", ignoreCase = true)
    private fun isPodcastIndex(ns: String) = ns.contains("podcastindex.org/namespace", ignoreCase = true)

    private fun isAudioType(type: String?) = type?.startsWith("audio/", ignoreCase = true) == true

    companion object {
        private const val MAX_RAW_CHAPTERS = ChapterParser.MAX_CHAPTERS * 2
        private const val MAX_CATEGORIES = 8

        /** Far above any real archive; a hostile feed of tiny items must not fill the memory. */
        internal const val MAX_EPISODES = 10_000
        private const val MAX_PODROLL_ITEMS = 30
        private const val FEATURE_RELAXED = "http://xmlpull.org/v1/doc/features.html#relaxed"

        private val HTML_ENTITIES = mapOf(
            "nbsp" to "\u00A0", "ndash" to "–", "mdash" to "—", "hellip" to "…", "laquo" to "«",
            "raquo" to "»", "bdquo" to "„", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘",
            "rsquo" to "’", "auml" to "ä", "ouml" to "ö", "uuml" to "ü", "Auml" to "Ä",
            "Ouml" to "Ö", "Uuml" to "Ü", "szlig" to "ß", "euro" to "€", "copy" to "©",
        )

        /** Seen unescaped in real addresses, but refused by [URI]; a valid address has none. */
        private val UNESCAPED = Regex("""[ |\{\}]|%(?![0-9A-Fa-f]{2})""")

        private fun escape(value: String): String =
            UNESCAPED.replace(value) { match -> "%%%02X".format(Locale.ROOT, match.value.single().code) }

        /**
         * Resolves [raw] against [baseUrl] and accepts only http(s). Everything else
         * (`file:`, `content:`, `javascript:` …) from an untrusted feed is dropped.
         */
        fun resolveUrl(raw: String?, baseUrl: String?): String? {
            val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val resolved = try {
                val uri = URI(escape(value))
                if (uri.isAbsolute || baseUrl == null) uri else URI(baseUrl).resolve(uri)
            } catch (ignored: Exception) {
                return null
            }
            val scheme = resolved.scheme?.lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") return null
            if (resolved.host.isNullOrEmpty()) return null
            return resolved.toString()
        }

        /** Drops a UTF-8 BOM and whitespace before the first '<' (breaks strict parsers). */
        internal fun stripLeadingJunk(bytes: ByteArray): ByteArray {
            var start = 0
            if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                start = 3
            }
            // UTF-16 input starts with its own BOM; leave it to the parser.
            if (start == 0 && bytes.size >= 2 && (bytes[0] == 0xFE.toByte() || bytes[0] == 0xFF.toByte())) return bytes
            while (start < bytes.size && bytes[start].toInt().toChar().isWhitespace()) start++
            return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
        }
    }
}
