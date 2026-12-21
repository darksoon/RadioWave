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

    private val tagRegex = Regex("<(link|meta|base)\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val attrRegex = Regex(
        "([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))",
    )
    private val sizeRegex = Regex("(\\d{1,4})\\s*[xX×]\\s*(\\d{1,4})")
    private val headEnd = Regex("</head\\s*>", RegexOption.IGNORE_CASE)

    fun candidates(html: String, pageUrl: HttpUrl): List<Candidate> {
        val head = headEnd.find(html)?.let { html.substring(0, it.range.first) } ?: html
        var base = pageUrl
        val found = ArrayList<Candidate>()
        for (tag in tagRegex.findAll(head)) {
            val name = tag.groupValues[1].lowercase()
            val attrs = parseAttributes(tag.groupValues[2])
            when (name) {
                "base" -> attrs["href"]?.let { href -> resolve(pageUrl, href)?.let { base = it } }
                "link" -> linkCandidate(attrs, base)?.let(found::add)
                "meta" -> metaCandidate(attrs, base)?.let(found::add)
            }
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

    internal fun parseAttributes(raw: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (match in attrRegex.findAll(raw)) {
            val name = match.groupValues[1].lowercase()
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }.ifEmpty { match.groupValues[4] }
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
