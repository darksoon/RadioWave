// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KnownMessagesTest {

    private val promise = "Context.startForegroundService() did not then call Service.startForeground(): " +
        "ServiceRecord{c2f2a2a u0 de.darksoon.radiowave/.auto.RadioWaveAutoService"

    /** What the reports exist for: must stay complete, with the service and who asked for it. */
    @Test fun `the broken foreground promise keeps its message and its cause`() {
        val trace = CrashReport.traceOf(
            listOf(
                CrashDump.Error(
                    "android.app.RemoteServiceException\$ForegroundServiceDidNotStartInTimeException",
                    "$promise c:de.darksoon.radiowave}",
                    listOf("android.app.ActivityThread.main(ActivityThread.java:9067)"),
                    0,
                ),
                CrashDump.Error(
                    "android.app.StackTrace",
                    "Last startServiceCommon() call for this service was made here",
                    listOf("a.b.c(SourceFile:1)"),
                    0,
                ),
            ),
        )
        assertEquals(
            listOf(
                "android.app.RemoteServiceException\$ForegroundServiceDidNotStartInTimeException: " +
                    "$promise c:de.darksoon.radiowave}",
                "    at android.app.ActivityThread.main(ActivityThread.java:9067)",
                "Caused by: android.app.StackTrace: Last startServiceCommon() call for this service was made here",
                "    at a.b.c(SourceFile:1)",
            ),
            trace,
        )
        // Up to Android 13.
        assertEquals("$promise}", KnownMessages.excerpt("$promise}"))
    }

    @Test fun `known messages stay whole`() {
        for (text in listOf(
            "Service.startForeground() not allowed due to mAllowStartForeground false: service de.darksoon.radiowave/.auto.RadioWaveAutoService",
            "startForegroundService() not allowed due to mAllowStartForeground false: service de.darksoon.radiowave/.auto.AlarmToneService",
            "Attempt to invoke virtual method 'void q4.c.a(r5.b)' on a null object reference",
            "Attempt to read from field 'q4.c r5.b.d' on a null object reference",
            "Attempt to get length of null array",
            "java.lang.String cannot be cast to q4.c",
            "Index 5 out of bounds for length 3",
            "length=3; index=5",
            "lateinit property player has not been initialized",
            "Player is accessed on the wrong thread",
        )) assertEquals(text, KnownMessages.excerpt(text))
    }

    @Test fun `of longer ones only the known part`() {
        assertEquals(
            "Unable to start service de.darksoon.radiowave.auto.RadioWaveAutoService",
            KnownMessages.excerpt(
                "Unable to start service de.darksoon.radiowave.auto.RadioWaveAutoService@1a2b with Intent " +
                    "{ act=x dat=http://a.example (has extras) }: java.lang.IllegalStateException: Radio Paloma",
            ),
        )
        assertEquals(
            "Not allowed to start service Intent { act=de.darksoon.radiowave.action.APP_START cmp=de.darksoon.radiowave/.auto.X",
            KnownMessages.excerpt(
                "Not allowed to start service Intent { act=de.darksoon.radiowave.action.APP_START " +
                    "cmp=de.darksoon.radiowave/.auto.X (has extras) }: app is in background uid UidRecord{1}",
            ),
        )
        assertEquals(
            "UNIQUE constraint failed",
            KnownMessages.excerpt("UNIQUE constraint failed: stations.uuid (code 1555)"),
        )
    }

    @Test fun `everything else is left out completely`() {
        for (text in listOf(
            "Radio Paloma",
            "Unable to connect to stream.sender.de",
            "Unable to resolve host \"stream.sender.de\"",
            "Unexpected JSON token at offset 9\nJSON input: .....dio Paloma\",\"country\":\"Germany\"",
            "Expected END_TAG (position:TEXT Mein Geheimer Podcast@12:40)",
            "Text 'L'amour toujours' could not be parsed at index 0",
            "Key \"recent:\"radio paloma\"\" was already used",
            "Radio Paloma: Attempt to get length of null array",
            "",
        )) assertNull(text, KnownMessages.excerpt(text))
        assertNull(KnownMessages.excerpt(null))
    }

    @Test fun `an unknown message leaves the class, also in causes`() {
        val error = RuntimeException("Radio Paloma", IllegalStateException("inner\nhost b.example"))
        val trace = CrashReport.traceOf(CrashDump.errorsOf(error))
        assertEquals("java.lang.RuntimeException", trace.first())
        assertEquals(
            listOf("Caused by: java.lang.IllegalStateException"),
            trace.filter { it.startsWith("Caused by") },
        )
    }

    @Test(timeout = 5_000) fun `long texts do not take long`() {
        for (start in listOf("Attempt to ", "Unable to start service ", "Not allowed to start service Intent {", "a.")) {
            for (piece in listOf("a", "a ", "a.", " act=a.b")) KnownMessages.excerpt(start + piece.repeat(1_000))
        }
    }
}
