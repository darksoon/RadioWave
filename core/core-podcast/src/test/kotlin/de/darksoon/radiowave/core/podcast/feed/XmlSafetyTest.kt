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

    @Test fun `internal subsets and entities are rejected, also after a BOM or in UTF-16`() {
        rejected(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bomb.toByteArray())
        rejected(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "\n<!doctype rss [ ]><rss/>".toByteArray(Charsets.UTF_16BE))
        rejected("<!ENTITY x \"y\"><rss/>".toByteArray())
        rejected("<!DOCTYPE rss SYSTEM \"a.dtd\"><!ENTITY x \"y\"><rss/>".toByteArray())
        rejected("<!DOCTYPE rss SYSTEM \"a.dtd\" [<!ENTITY x \"y\">]><rss/>".toByteArray())
        rejected("<!DOCTYPE rss SYSTEM \"unterminated".toByteArray())
    }

    @Test fun `doctype with only a public or system identifier is allowed`() {
        XmlSafety.requireNoEntityDeclarations(
            """<?xml version="1.0"?>
            <!DOCTYPE rss PUBLIC "-//Netscape Communications//DTD RSS 0.91//EN" "http://my.netscape.com/publish/formats/rss-0.91.dtd">
            <rss version="0.91"/>""".toByteArray(),
        )
        // A "[" inside the quoted identifier is no internal subset.
        XmlSafety.requireNoEntityDeclarations("<!DOCTYPE rss SYSTEM 'x[1].dtd'><rss/>".toByteArray())
    }

    @Test fun `comments, processing instructions and later markup are fine`() {
        XmlSafety.requireNoEntityDeclarations(
            """<?xml version="1.0"?><?xml-stylesheet href="s.xsl"?><!-- <!DOCTYPE in a comment --><rss><channel><title>x</title><description><![CDATA[<!DOCTYPE text>]]></description></channel></rss>""".toByteArray(),
        )
        XmlSafety.requireNoEntityDeclarations(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<rss/>".toByteArray())
    }
}
