// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CrashTextFilterTest {

    private fun check(expected: String, text: String) = assertEquals(expected, CrashTextFilter.clean(text))

    @Test fun `the service behind a broken foreground promise stays readable`() = check(
        "Context.startForegroundService() did not then call Service.startForeground(): " +
            "ServiceRecord{c2f2a2a u0 de.darksoon.radiowave/.auto.RadioWaveAutoService c:de.darksoon.radiowave}",
        "Context.startForegroundService() did not then call Service.startForeground(): " +
            "ServiceRecord{c2f2a2a u0 de.darksoon.radiowave/.auto.RadioWaveAutoService c:de.darksoon.radiowave}",
    )

    @Test fun `class names, constants and signatures stay`() {
        for (text in listOf(
            "Unable to create service de.darksoon.radiowave.auto.RadioWaveAutoService: java.lang.IllegalStateException",
            "Attempt to invoke virtual method 'int java.lang.String.length()' on a null object reference",
            "Attempt to invoke virtual method 'void q4.c.a(r5.b)' on a null object reference",
            "Attempt to read from field 'int q4.c.b' on a null object reference",
            "class androidx.media3.session.MediaSession\$a cannot be cast to android.app.Service (java.lang.Object@1a2b3c)",
            "Broadcast of Intent { act=android.intent.action.MEDIA_BUTTON flg=0x10 }",
            "Input dispatching timed out (de.darksoon.radiowave/de.darksoon.radiowave.MainActivity (server) is not responding.)",
            "ForegroundServiceDidNotStartInTimeException",
            "Index 5 out of bounds for length 3",
        )) check(text, text)
    }

    @Test fun `addresses and hosts go`() {
        check("Response code: 404 <url>", "Response code: 404 http://user:pw@1.2.3.4:8000/live?token=abc")
        check("dat=<url> }", "dat=content://media/external/1 }")
        check("java.net.UnknownHostException", "java.net.UnknownHostException: www.müller-radio.fm")
        check("lost <host> and <host> and <host>", "lost localhost:8000 and xn--mller-kva.de and STREAM.Sender.DE:80/live.mp3")
        check("Unable to resolve host <text>: No address", "Unable to resolve host \"stream.sender.de\": No address")
        check(
            "failed to connect to <host> (port 80) from <ip> (port 43210) after 8000ms",
            "failed to connect to stream.example.org/93.184.216.34 (port 80) from /192.168.1.5 (port 43210) after 8000ms",
        )
    }

    @Test fun `ip addresses of both kinds go`() = check(
        "from <ip> to <ip> via <ip>",
        "from /[2a02:810a::1]:8000 to fe80::1%wlan0 via 10.0.0.1:53",
    )

    @Test fun `paths go completely, also with spaces and brackets`() {
        check(
            "<path>: open failed: ENOENT (No such file or directory)",
            "/data/user/0/de.darksoon.radiowave/files/Let's go (live) mix.mp3: open failed: ENOENT (No such file or directory)",
        )
        check("<path> (Permission denied)", "/storage/emulated/0/Music/Meine Musik.mp3 (Permission denied)")
    }

    @Test fun `e-mail addresses, quoted texts and codes go`() {
        check("from <email>", "from sven.x@example.com")
        check("No station <text>", "No station 'Radio swr3.de' and 'Mein Sender'")
        check("No station <text> or <text>", "No station \"Mein Sender\" or „Antenne“")
        check("open <text>", "open \"Mein halber Sender")
        check("<id> <id> <id>", "960e8f3a-0601-11e8-ae97-52543be04c81 eyJhbGciOiJIUzI1NiIsInR5cCI6 0171123456789")
    }

    @Test fun `an apostrophe is no quotation mark`() = check("can't play, don't know", "can't play, don't know")

    @Test fun `several lines become one, so a message cannot pose as a frame`() = check(
        "first at <host>(<host>) Caused by: <url>",
        "first\n\tat evil.Frame(x.kt)\r\nCaused by: https://a.example/b",
    )

    @Test(timeout = 5_000) fun `long texts are cut and do not take long`() {
        for (piece in listOf("a", "a.", "/data/a b", "1:", "java.a", "a@", "'", "\"")) {
            val cleaned = CrashTextFilter.clean(piece.repeat(20_000))
            assertFalse(cleaned.length > CrashTextFilter.MAX_INPUT * 6)
        }
    }

    /** From the review of 1.0.25. */
    @Test fun `quotes within quotes and texts that start in the middle of one`() {
        for ((text, secrets) in listOf(
            "Unexpected JSON token at offset 9 JSON input: .....dio Paloma\",\"country\":\"Germany\",\"x" to listOf("Paloma", "Germany"),
            "at offset 9\nJSON input: .....e\":\"Radio Paloma\",....." to listOf("Paloma"),
            "Expected END_TAG (position:TEXT Mein Geheimer Podcast@12:40 in java.io.InputStreamReader@1a)" to listOf("Geheimer"),
            "Text 'L'amour toujours' could not be parsed at index 0" to listOf("amour", "toujours"),
            "Key \"recent:\"radio paloma\"\" was already used" to listOf("paloma", "recent"),
            "Pending exception java.lang.IllegalStateException: Radio Paloma is gone" to listOf("Paloma"),
        )) {
            val cleaned = CrashTextFilter.clean(text)
            for (secret in secrets) assertFalse(cleaned, secret in cleaned)
        }
        check("Text <text> could not be parsed", "Text 'L'amour toujours' could not be parsed")
        check("Key <text> was already used", "Key \"recent:\"radio paloma\"\" was already used")
    }

    @Test fun `a signature stays, a text after it does not`() = check(
        "'int java.lang.String.length()' for <text>",
        "'int java.lang.String.length()' for 'Radio Paloma'",
    )
}
