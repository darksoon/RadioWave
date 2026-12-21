// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import okhttp3.HttpUrl

/**
 * Finds logo candidates in a station homepage: `apple-touch-icon`, `<link rel="icon">` and
 * `og:image`/`twitter:image`, plus `/favicon.ico` as the last resort. Deliberately a small
 * tag scanner instead of an HTML parser dependency — only `<link>`, `<meta>` and `<base>`
 * attributes in the document head matter.
 *
 * Order = "largest sensible image first": declared sizes win, apple-touch icons (usually
 * 180 px) rank above og:image (often a photo or banner), which ranks above plain favicons
 * without a size (usually 16–32 px). SVG is skipped (Coil here has no SVG decoder), and so
 * are data: URIs and anything that is not http(s).
 */
object HomepageLogoParser {

    enum class Kind { APPLE_TOUCH_ICON, ICON, OPEN_GRAPH, FAVICON_FALLBACK }

    data class Candidate(val url: HttpUrl, val kind: Kind, val declaredSize: Int?) {
        /** Size used for ranking; undeclared sizes get the typical size of their kind. */
        internal val effectiveSize: Int
            get() = when {
                declaredSize != null -> declaredSize.coerceAtMost(MAX_USEFUL_SIZE)
                kind == Kind.APPLE_TOUCH_ICON -> 180
                kind == Kind.OPEN_GRAPH -> 150
                kind == Kind.ICON -> 32
                else -> 16
            }
    }

    private const val MAX_USEFUL_SIZE = 1024
    const val MAX_CANDIDATES = 6

    private val sizeRegex = Regex("(\\d{1,4})\\s{0,4}[xX×]\\s{0,4}(\\d{1,4})")

    /** Only the document head matters; pages put icons there. Bounds the work per page. */
    const val MAX_HEAD_CHARS = 64 * 1024

    /** A single tag longer than this is skipped (real link/meta tags are far shorter). */
    const val MAX_TAG_CHARS = 4096

    private val interestingTags = setOf("link", "meta", "base")

    /**
     * Linear scan (no regular expressions over the page): every `<` and `>` is looked at
     * at most a constant number of times, so hostile input like 512 KB of `<link<link…`
     * costs milliseconds, not minutes.
     */
    fun candidates(html: String, pageUrl: HttpUrl): List<Candidate> {
        val headEnd = html.indexOf("</head", ignoreCase = true).let { if (it < 0) html.length else it }
        val head = html.substring(0, minOf(headEnd, MAX_HEAD_CHARS))
        var base = pageUrl
        val found = ArrayList<Candidate>()
        var cursor = 0
        var nextGt = -1
        while (cursor < head.length) {
            val lt = head.indexOf('<', cursor)
            if (lt < 0) break
            // '>' positions only move forward: reuse the last one while it lies ahead.
            if (nextGt <= lt) {
                nextGt = head.indexOf('>', lt + 1)
                if (nextGt < 0) break
            }
            val name = tagName(head, lt + 1)
            if (name == null || nextGt - lt > MAX_TAG_CHARS) {
                cursor = lt + 1
                continue
            }
            val attrs = parseAttributes(head.substring(lt + 1 + name.length, nextGt))
            when (name) {
                "base" -> attrs["href"]?.let { href -> resolve(pageUrl, href)?.let { base = it } }
                "link" -> linkCandidate(attrs, base)?.let(found::add)
                "meta" -> metaCandidate(attrs, base)?.let(found::add)
            }
            cursor = nextGt + 1
        }
        val ranked = found
            .distinctBy { it.url }
            .sortedWith(
                compareByDescending<Candidate> { it.effectiveSize }
                    .thenBy { it.kind.ordinal },
            )
            .toMutableList()
        val fallback = pageUrl.resolve("/favicon.ico")
        if (fallback != null && ranked.none { it.url == fallback }) {
            ranked += Candidate(fallback, Kind.FAVICON_FALLBACK, null)
        }
        return ranked.take(MAX_CANDIDATES)
    }

    /** Only `/favicon.ico` of the given page, for pages that could not be read as HTML. */
    fun faviconOnly(pageUrl: HttpUrl): List<Candidate> =
        listOfNotNull(pageUrl.resolve("/favicon.ico")?.let { Candidate(it, Kind.FAVICON_FALLBACK, null) })

    private fun linkCandidate(attrs: Map<String, String>, base: HttpUrl): Candidate? {
        val rel = attrs["rel"]?.lowercase()?.split(Regex("\\s+"))?.toSet() ?: return null
        val kind = when {
            "apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel -> Kind.APPLE_TOUCH_ICON
            "icon" in rel -> Kind.ICON
            else -> return null // mask-icon (SVG), manifest, stylesheet, …
        }
        val type = attrs["type"]?.lowercase()
        if (type != null && (type.contains("svg") || !type.startsWith("image/"))) return null
        val href = attrs["href"] ?: return null
        val url = resolve(base, href) ?: return null
        if (looksLikeSvg(url)) return null
        return Candidate(url, kind, parseSize(attrs["sizes"]))
    }

    private fun metaCandidate(attrs: Map<String, String>, base: HttpUrl): Candidate? {
        val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"])?.lowercase() ?: return null
        val isImage = key == "og:image" || key == "og:image:url" || key == "og:image:secure_url" ||
            key == "twitter:image" || key == "twitter:image:src" || key == "image"
        if (!isImage) return null
        val content = attrs["content"] ?: return null
        val url = resolve(base, content) ?: return null
        if (looksLikeSvg(url)) return null
        return Candidate(url, Kind.OPEN_GRAPH, null)
    }

    /** `link`/`meta`/`base` when a tag of that name starts at [start], else null. */
    private fun tagName(text: String, start: Int): String? {
        var end = start
        while (end < text.length && end - start < 5 && text[end].isLetter()) end++
        if (end == start || end >= text.length) return null
        val next = text[end]
        if (!(next.isWhitespace() || next == '/' || next == '>')) return null
        return text.substring(start, end).lowercase().takeIf { it in interestingTags }
    }

    /** Attribute parser for one tag body; linear, first occurrence of a name wins. */
    internal fun parseAttributes(raw: String): Map<String, String> {
        val result = HashMap<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && (raw[i].isWhitespace() || raw[i] == '/')) i++
            val nameStart = i
            while (i < n && !raw[i].isWhitespace() && raw[i] != '=' && raw[i] != '/' && raw[i] != '>') i++
            if (i == nameStart) {
                i++
                continue
            }
            val name = raw.substring(nameStart, i).lowercase()
            while (i < n && raw[i].isWhitespace()) i++
            var value = ""
            if (i < n && raw[i] == '=') {
                i++
                while (i < n && raw[i].isWhitespace()) i++
                if (i < n && (raw[i] == '"' || raw[i] == '\'')) {
                    val quote = raw[i]
                    val close = raw.indexOf(quote, i + 1)
                    val end = if (close < 0) n else close
                    value = raw.substring(i + 1, end)
                    i = if (close < 0) n else close + 1
                } else {
                    val valueStart = i
                    while (i < n && !raw[i].isWhitespace() && raw[i] != '>') i++
                    value = raw.substring(valueStart, i)
                }
            }
            result.putIfAbsent(name, decodeEntities(value.trim()))
        }
        return result
    }

    /** Largest side of the largest declared size ("16x16 32x32" → 32); null for "any"/missing. */
    internal fun parseSize(sizes: String?): Int? {
        if (sizes.isNullOrBlank()) return null
        return sizeRegex.findAll(sizes)
            .mapNotNull { m ->
                val w = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                val h = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                maxOf(w, h)
            }
            .maxOrNull()
    }

    private fun resolve(base: HttpUrl, href: String): HttpUrl? {
        val trimmed = href.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("javascript:", ignoreCase = true)
        ) {
            return null
        }
        val url = base.resolve(trimmed) ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        return url.newBuilder().fragment(null).build()
    }

    private fun looksLikeSvg(url: HttpUrl): Boolean =
        url.encodedPath.lowercase().let { it.endsWith(".svg") || it.endsWith(".svgz") }

    private fun decodeEntities(value: String): String =
        if ('&' !in value) {
            value
        } else {
            value.replace("&amp;", "&", ignoreCase = true)
                .replace("&#38;", "&")
                .replace("&quot;", "\"", ignoreCase = true)
                .replace("&#39;", "'")
                .replace("&apos;", "'", ignoreCase = true)
        }
}
