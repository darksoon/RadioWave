// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import org.junit.Assert.fail
import org.junit.Test

class XmlSafetyTest {

    private fun rejected(xml: ByteArray) {
        try {
            XmlSafety.requireNoEntityDeclarations(xml)
            fail("expected FeedParseException")
        } catch (expected: FeedParseException) {
        }
    }

    private val bomb = """<!DOCTYPE rss [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;">]><rss><channel><title>&b;</title></channel></rss>"""

    @Test fun `doctype behind a 70 KB comment is rejected`() {
        val padding = "<!-- " + "x".repeat(70 * 1024) + " -->"
        rejected("""<?xml version="1.0" encoding="UTF-8"?>$padding$bomb""".toByteArray())
    }

    @Test fun `any doctype is rejected, also after a BOM or in UTF-16`() {
        rejected("<!DOCTYPE rss SYSTEM \"http://example.com/rss.dtd\"><rss/>".toByteArray())
        rejected(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bomb.toByteArray())
        rejected(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "\n<!doctype rss><rss/>".toByteArray(Charsets.UTF_16BE))
    }

    @Test fun `comments, processing instructions and later markup are fine`() {
        XmlSafety.requireNoEntityDeclarations(
            """<?xml version="1.0"?><?xml-stylesheet href="s.xsl"?><!-- <!DOCTYPE in a comment --><rss><channel><title>x</title><description><![CDATA[<!DOCTYPE text>]]></description></channel></rss>""".toByteArray(),
        )
        XmlSafety.requireNoEntityDeclarations(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<rss/>".toByteArray())
    }
}
