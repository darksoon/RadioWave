// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

/**
 * Feeds and OPML files are untrusted. Neither format needs a DTD with entity declarations,
 * but such declarations enable entity-expansion attacks ("billion laughs") and external
 * entities. Any `<!ENTITY` before the root element is rejected outright.
 */
internal object XmlSafety {

    private const val MAX_PROLOG_SCAN = 64 * 1024

    fun requireNoEntityDeclarations(bytes: ByteArray) {
        val charset = when {
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            else -> Charsets.ISO_8859_1 // byte-transparent; the markup we look for is ASCII
        }
        val head = String(bytes, 0, minOf(bytes.size, MAX_PROLOG_SCAN), charset)
        val entity = head.indexOf("<!ENTITY", ignoreCase = true)
        if (entity < 0) return
        val root = rootElementIndex(head)
        if (root < 0 || entity < root) throw FeedParseException("XML entity declarations are not allowed")
    }

    /** Index of the first start tag (`<` followed by a name character), or -1. */
    private fun rootElementIndex(text: String): Int {
        var i = text.indexOf('<')
        while (i >= 0 && i + 1 < text.length) {
            val next = text[i + 1]
            if (next.isLetter() || next == '_' || next == ':') return i
            i = text.indexOf('<', i + 1)
        }
        return -1
    }
}
