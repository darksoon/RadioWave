// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

/**
 * Feeds and OPML files are untrusted. Entity declarations enable "billion laughs" and external
 * entities, so a DOCTYPE with an internal subset (`[ … ]`) and any other markup declaration
 * such as `<!ENTITY` before the root element are rejected. A DOCTYPE with only a PUBLIC/SYSTEM
 * identifier — as in old RSS 0.91 feeds (Netscape DTD) — is allowed: the parser neither
 * processes it nor loads external DTDs. The prolog is walked token by token (XML declaration,
 * processing instructions, comments, DOCTYPE, whitespace) without a size limit, so a long
 * comment cannot push a declaration out of sight.
 */
internal object XmlSafety {

    fun requireNoEntityDeclarations(bytes: ByteArray) {
        val text = PrologText.of(bytes)
        // A UTF-8 byte order mark, read byte-wise.
        var i = if (text.startsWith(0, "\u00EF\u00BB\u00BF")) 3 else 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() || c == '\uFEFF' -> i++
                text.startsWith(i, "<?") -> i = text.indexOf("?>", i + 2).let { if (it < 0) return else it + 2 }
                text.startsWith(i, "<!--") -> i = text.indexOf("-->", i + 4).let { if (it < 0) return else it + 3 }
                text.startsWith(i, "<!DOCTYPE") -> i = skipDoctype(text, i + "<!DOCTYPE".length)
                text.startsWith(i, "<!") -> throw FeedParseException("XML markup declarations are not allowed")
                // Root element (or text before it, which the parser rejects on its own).
                else -> return
            }
        }
    }

    /** Index after the DOCTYPE's closing `>`; an internal subset `[` (outside quotes) is rejected. */
    private fun skipDoctype(text: PrologText, from: Int): Int {
        var i = from
        var quote: Char? = null
        while (i < text.length) {
            val c = text[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '[' -> throw FeedParseException("XML internal DTD subsets are not allowed")
                c == '<' -> throw FeedParseException("Malformed DOCTYPE")
                c == '>' -> return i + 1
            }
            i++
        }
        throw FeedParseException("Unterminated DOCTYPE")
    }

    /** Characters of the document without decoding all of it (UTF-16 is decoded, the rest read byte-wise). */
    private class PrologText private constructor(
        private val bytes: ByteArray?,
        private val decoded: String?,
    ) {
        val length: Int get() = decoded?.length ?: bytes!!.size

        operator fun get(index: Int): Char = decoded?.get(index) ?: (bytes!![index].toInt() and 0xFF).toChar()

        fun startsWith(index: Int, prefix: String): Boolean {
            if (index + prefix.length > length) return false
            for (k in prefix.indices) if (!this[index + k].equals(prefix[k], ignoreCase = true)) return false
            return true
        }

        fun indexOf(needle: String, from: Int): Int {
            var i = from
            while (i + needle.length <= length) {
                if (startsWith(i, needle)) return i
                i++
            }
            return -1
        }

        companion object {
            fun of(bytes: ByteArray): PrologText = when {
                bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                    PrologText(null, String(bytes, Charsets.UTF_16BE))
                bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                    PrologText(null, String(bytes, Charsets.UTF_16LE))
                // UTF-8 and ISO-8859-x: the markup looked for is ASCII, so bytes can be read as chars.
                else -> PrologText(bytes, null)
            }
        }
    }
}
