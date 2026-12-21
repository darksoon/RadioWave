// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.opml

import android.util.Xml
import de.darksoon.radiowave.core.podcast.feed.FeedParseException
import de.darksoon.radiowave.core.podcast.feed.RssParser
import de.darksoon.radiowave.core.podcast.feed.XmlSafety
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.IOException

/** One feed of an OPML subscription list. */
data class OpmlEntry(
    val feedUrl: String,
    val title: String?,
    val websiteUrl: String? = null,
)

/**
 * OPML 1.0/2.0 import and export of podcast subscriptions — the format every podcast app
 * understands. Import walks all `<outline>` elements at any depth (apps nest them in
 * categories) and takes every `xmlUrl`; duplicates and non-http(s) URLs are dropped.
 */
object Opml {

    private const val FEATURE_RELAXED = "http://xmlpull.org/v1/doc/features.html#relaxed"

    /** Most entries an import accepts; real subscription lists are far smaller. */
    const val MAX_ENTRIES = 500

    fun parse(bytes: ByteArray): List<OpmlEntry> {
        XmlSafety.requireNoEntityDeclarations(bytes)
        val parser = Xml.newPullParser()
        val entries = LinkedHashMap<String, OpmlEntry>()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            // Never read a DOCTYPE's declarations or external DTDs (XmlSafety already rejects
            // internal subsets and entities; a bare PUBLIC/SYSTEM DOCTYPE is only skipped).
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            runCatching { parser.setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
            runCatching { parser.setFeature(FEATURE_RELAXED, true) }
            parser.setInput(ByteArrayInputStream(RssParser.stripLeadingJunk(bytes)), null)
            var sawOpml = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name.lowercase()) {
                        "opml" -> sawOpml = true
                        "outline" -> if (entries.size < MAX_ENTRIES) {
                            readOutline(parser)?.let { entries.putIfAbsent(it.feedUrl, it) }
                        }
                    }
                }
                event = parser.next()
            }
            if (!sawOpml) throw FeedParseException("Not an OPML file")
        } catch (e: XmlPullParserException) {
            throw FeedParseException("Malformed OPML: ${e.message}", e)
        } catch (e: IOException) {
            throw FeedParseException("Could not read OPML: ${e.message}", e)
        } catch (e: FeedParseException) {
            throw e
        } catch (e: RuntimeException) {
            throw FeedParseException("Malformed OPML: ${e.message}", e)
        }
        return entries.values.toList()
    }

    private fun readOutline(parser: XmlPullParser): OpmlEntry? {
        var xmlUrl: String? = null
        var text: String? = null
        var title: String? = null
        var htmlUrl: String? = null
        for (i in 0 until parser.attributeCount) {
            when (parser.getAttributeName(i).lowercase()) {
                "xmlurl" -> xmlUrl = parser.getAttributeValue(i)
                "text" -> text = parser.getAttributeValue(i)
                "title" -> title = parser.getAttributeValue(i)
                "htmlurl" -> htmlUrl = parser.getAttributeValue(i)
            }
        }
        val feedUrl = RssParser.resolveUrl(xmlUrl, null) ?: return null
        return OpmlEntry(
            feedUrl = feedUrl,
            title = (title ?: text)?.trim()?.takeIf { it.isNotEmpty() },
            websiteUrl = RssParser.resolveUrl(htmlUrl, null),
        )
    }

    fun write(entries: List<OpmlEntry>, documentTitle: String = "RadioWave podcasts"): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>").append('\n')
        append("<opml version=\"2.0\">").append('\n')
        append("  <head>\n")
        append("    <title>").append(escape(documentTitle)).append("</title>\n")
        append("  </head>\n")
        append("  <body>\n")
        entries.forEach { entry ->
            val name = escape(entry.title ?: entry.feedUrl)
            append("    <outline type=\"rss\" text=\"").append(name)
            append("\" title=\"").append(name)
            append("\" xmlUrl=\"").append(escape(entry.feedUrl)).append('"')
            entry.websiteUrl?.let { append(" htmlUrl=\"").append(escape(it)).append('"') }
            append(" />\n")
        }
        append("  </body>\n")
        append("</opml>\n")
    }

    /** XML attribute/text escaping; drops characters XML 1.0 cannot carry. */
    internal fun escape(value: String): String = buildString(value.length) {
        value.forEach { c ->
            when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '"' -> append("&quot;")
                c == '\'' -> append("&apos;")
                c == '\n' -> append("&#10;")
                c == '\t' -> append("&#9;")
                c < ' ' -> Unit
                else -> append(c)
            }
        }
    }
}
