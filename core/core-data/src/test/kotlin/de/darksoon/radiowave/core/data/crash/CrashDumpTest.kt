// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashDumpTest {

    private val dump = CrashDump(
        pid = 42,
        wallMs = 1_000_000,
        elapsedMs = 5_000,
        versionCode = 43,
        versionName = "1.0.25",
        playing = true,
        foreground = false,
        steps = listOf(CrashDump.Step("PLAY", 1_000), CrashDump.Step("STOP", 4_000)),
        errors = listOf(
            CrashDump.Error("a.B", "ümlaut\nline", listOf("a.b.c(SourceFile:12)"), 3),
            CrashDump.Error("a.C", null, emptyList(), 0),
        ),
    )

    @Test fun `comes back as it was written`() = assertEquals(dump, CrashDump.decode(dump.encode()))

    @Test fun `half a file or a damaged one is no dump`() {
        val bytes = dump.encode()
        assertNull(CrashDump.decode(ByteArray(0)))
        assertNull(CrashDump.decode(bytes.copyOf(bytes.size / 2)))
        assertNull(CrashDump.decode(bytes.also { it[bytes.size - 1] = (it[bytes.size - 1] + 1).toByte() }))
    }

    @Test fun `the old end of a longer dump does not matter`() {
        val short = dump.copy(steps = emptyList(), errors = emptyList())
        val long = dump.encode()
        short.encode().copyInto(long)
        assertEquals(short, CrashDump.decode(long))
    }

    @Test fun `circular causes end`() {
        val first = RuntimeException("first")
        first.initCause(RuntimeException("second", first))
        assertEquals(5, CrashDump.errorsOf(first).size)
    }

    @Test fun `an exception that fails to describe itself is written without a message`() {
        val broken = object : RuntimeException() {
            override val message: String get() = error("no")
        }
        assertNull(CrashDump.errorsOf(broken).single().message)
    }

    @Test fun `a huge stack keeps both ends`() {
        val error = StackOverflowError().apply {
            stackTrace = Array(1_000) { StackTraceElement("a.B", "m$it", "F.kt", it) }
        }
        val written = CrashDump.errorsOf(error).single()
        assertEquals(80, written.frames.size)
        assertEquals(920, written.omittedFrames)
        assertTrue(written.frames.first().contains("m0("))
        assertTrue(written.frames.last().contains("m999("))
    }

    @Test fun `the ring keeps the latest steps in order`() {
        val ring = StepRing(size = 3)
        assertTrue(ring.snapshot().isEmpty())
        ring.add(CrashStep.PLAY, 1)
        ring.add(CrashStep.PAUSE, 2)
        ring.add(CrashStep.PLAY, 3)
        ring.add(CrashStep.STOP, 4)
        assertEquals(
            listOf(CrashDump.Step("PAUSE", 2), CrashDump.Step("PLAY", 3), CrashDump.Step("STOP", 4)),
            ring.snapshot(),
        )
    }

    @Test fun `of a repeating step the first and the latest stay`() {
        val ring = StepRing(size = 4)
        ring.add(CrashStep.PLAY, 1)
        for (time in 2L..100L) ring.add(CrashStep.NETWORK_LOST, time)
        ring.add(CrashStep.STOP, 101)
        assertEquals(
            listOf("PLAY" to 1L, "NETWORK_LOST" to 2L, "NETWORK_LOST" to 100L, "STOP" to 101L),
            ring.snapshot().map { it.id to it.elapsedMs },
        )
    }

    @Test fun `step names are fixed words the server accepts`() {
        assertEquals(CrashStep.entries.size, CrashStep.entries.map { it.id }.toSet().size)
        assertTrue(CrashStep.entries.all { it.id.matches(Regex("[A-Z][A-Z0-9_]{1,39}")) })
    }
}
