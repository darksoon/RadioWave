// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomepageLogoParserTest {
    private val page = "https://radio.example.org/live/index.html".toHttpUrl()

    private fun urls(html: String) = HomepageLogoParser.candidates(html, page).map { it.url.toString() }

    @Test
    fun ranksLargestDeclaredIconFirstAndAddsFaviconIcoLast() {
        val html = """
            <html><head>
            <link rel="icon" href="/fav-16.png" sizes="16x16">
            <link rel="apple-touch-icon" href="apple.png">
            <link rel='icon' type='image/png' sizes='192x192' href='https://cdn.example.org/icon-192.png'>
            <meta property="og:image" content="//img.example.org/share.jpg">
            </head><body><link rel="icon" href="/ignored-body.png"></body></html>
        """.trimIndent()
        assertEquals(
            listOf(
                "https://cdn.example.org/icon-192.png",
                "https://radio.example.org/live/apple.png",
                "https://img.example.org/share.jpg",
                "https://radio.example.org/fav-16.png",
                "https://radio.example.org/favicon.ico",
            ),
            urls(html),
        )
    }

    @Test
    fun skipsSvgDataUrisMaskIconsAndForeignSchemes() {
        val html = """
            <head>
            <link rel="icon" type="image/svg+xml" href="/logo.svg">
            <link rel="icon" href="/other.SVG">
            <link rel="mask-icon" href="/mask.png">
            <link rel="icon" href="data:image/png;base64,AAAA">
            <link rel="icon" href="javascript:alert(1)">
            <link rel="icon" href="ftp://example.org/x.png">
            <link rel="manifest" href="/site.webmanifest">
            <meta name="twitter:image" content="file:///etc/passwd">
            </head>
        """.trimIndent()
        assertEquals(listOf("https://radio.example.org/favicon.ico"), urls(html))
    }

    @Test
    fun honoursBaseHrefAndDecodesEntities() {
        val html = """<head><base href="https://static.example.net/assets/">
            <link rel="shortcut icon" href="img/icon.png?v=1&amp;x=2"></head>"""
        assertEquals("https://static.example.net/assets/img/icon.png?v=1&x=2", urls(html).first())
    }

    @Test
    fun appleTouchPrecomposedAndUnquotedAttributes() {
        val html = "<HEAD><LINK REL=apple-touch-icon-precomposed HREF=/touch.png SIZES=152x152></HEAD>"
        val first = HomepageLogoParser.candidates(html, page).first()
        assertEquals("https://radio.example.org/touch.png", first.url.toString())
        assertEquals(HomepageLogoParser.Kind.APPLE_TOUCH_ICON, first.kind)
        assertEquals(152, first.declaredSize)
    }

    @Test
    fun doesNotDuplicateExplicitFaviconIco() {
        val html = """<head><link rel="icon" href="/favicon.ico"></head>"""
        assertEquals(listOf("https://radio.example.org/favicon.ico"), urls(html))
    }

    @Test
    fun limitsNumberOfCandidates() {
        val html = buildString {
            append("<head>")
            repeat(20) { append("""<link rel="icon" sizes="${it + 16}x${it + 16}" href="/i$it.png">""") }
            append("</head>")
        }
        val result = HomepageLogoParser.candidates(html, page)
        assertEquals(HomepageLogoParser.MAX_CANDIDATES, result.size)
        assertEquals("https://radio.example.org/i19.png", result.first().url.toString())
    }

    @Test
    fun parsesSizes() {
        assertEquals(32, HomepageLogoParser.parseSize("16x16 32x32"))
        assertEquals(180, HomepageLogoParser.parseSize("180X120"))
        assertNull(HomepageLogoParser.parseSize("any"))
        assertNull(HomepageLogoParser.parseSize(null))
    }

    @Test
    fun pageWithoutHtmlStillOffersFavicon() {
        assertTrue(urls("not html at all").single().endsWith("/favicon.ico"))
        assertEquals(
            "https://radio.example.org/favicon.ico",
            HomepageLogoParser.faviconOnly(page).single().url.toString(),
        )
    }

    @Test
    fun hostileMarkupIsScannedInLinearTime() {
        // 512 KB of "<link" without a closing ">" took minutes with a regex scanner.
        val noClose = "<link".repeat(512 * 1024 / 5)
        val spaced = ("<link ".repeat(700) + ">").repeat(130)
        val unclosedQuote = "<meta content=\"".repeat(40_000) + ">"
        for (html in listOf(noClose, spaced, unclosedQuote, "<head>$noClose")) {
            val started = System.nanoTime()
            val result = HomepageLogoParser.candidates(html, page)
            val millis = (System.nanoTime() - started) / 1_000_000
            assertTrue("took $millis ms", millis < 2_000)
            assertEquals(listOf("https://radio.example.org/favicon.ico"), result.map { it.url.toString() })
        }
    }

    @Test
    fun onlyTheFirst64KbOfTheHeadAndShortTagsCount() {
        val padding = " ".repeat(HomepageLogoParser.MAX_HEAD_CHARS)
        val late = "<head>$padding<link rel=icon sizes=192x192 href=/late.png></head>"
        assertEquals(listOf("https://radio.example.org/favicon.ico"), urls(late))

        val longTag = "<link rel=icon sizes=192x192 href=/long.png data-x=\"${"x".repeat(HomepageLogoParser.MAX_TAG_CHARS)}\">"
        assertEquals(listOf("https://radio.example.org/favicon.ico"), urls("<head>$longTag</head>"))

        // Tags glued together / without spaces still parse.
        val glued = "<head><link rel=\"icon\"href=\"/a.png\"/><LINK REL=apple-touch-icon HREF=/b.png></head>"
        assertEquals(
            listOf("https://radio.example.org/b.png", "https://radio.example.org/a.png", "https://radio.example.org/favicon.ico"),
            urls(glued),
        )
    }
}
