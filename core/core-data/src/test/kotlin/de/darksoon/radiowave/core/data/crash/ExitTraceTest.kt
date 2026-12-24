// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ExitTraceTest {

    private val anr = """
        Subject: Input dispatching timed out http://a.example/x
        ----- pid 1234 at 2026-12-24 10:00:00.123+0100 -----
        Cmd line: de.darksoon.radiowave

        "OkHttp stream.example.com" daemon prio=5 tid=12 Runnable
          | group="main" sCount=0
          at java.net.SocketInputStream.read(SocketInputStream.java:173)
          - locked <0x0a1b2c3d> (a java.lang.Object)
          at q4.c.a(SourceFile:7)

        "main" prio=5 tid=1 Blocked
          | sysTid=1234 nice=-10 cgrp=top-app
          native: #00 pc 00000000000d77cc  /apex/com.android.runtime/lib64/bionic/libc.so (__epoll_pwait+12) (BuildId: abcdef)
          native: #01 pc 0000000000011b80  /data/app/~~kX9/de.darksoon.radiowave-Zz/lib/arm64/libfoo.so (???)
          at a.b.c(SourceFile:12)
          - waiting to lock <0x0a1b2c3d> (a java.lang.Object) held by thread 12
          at android.os.MessageQueue.nativePollOnce(Native method)
          at java.lang.reflect.Constructor.<init>(Native method)
          some unknown line about stream.example.com

        "pg3 www.example.org" prio=5 tid=20 Native
          at x.y.z(SourceFile:1)

        ----- end 1234 -----
        "main" prio=5 tid=1 Native
          at second.Dump.run(SourceFile:1)
    """.trimIndent()

    @Test fun `only the main thread and the one it waits for`() = assertEquals(
        listOf(
            "\"main\" tid=1 Blocked",
            "    #00 pc 00000000000d77cc libc.so (__epoll_pwait+12)",
            "    #01 pc 0000000000011b80 libfoo.so",
            "    at a.b.c(SourceFile:12)",
            "    - waiting to lock (a java.lang.Object) held by thread 12",
            "    at android.os.MessageQueue.nativePollOnce(Native method)",
            "    at java.lang.reflect.Constructor.<init>(Native method)",
            "\"other\" tid=12 Runnable",
            "    at java.net.SocketInputStream.read(SocketInputStream.java:173)",
            "    - locked (a java.lang.Object)",
            "    at q4.c.a(SourceFile:7)",
        ),
        AnrTrace.shorten(anr.lineSequence()),
    )

    @Test fun `two threads waiting for each other come to an end`() {
        val text = """
            "main" prio=5 tid=1 Blocked
              - waiting to lock <0x01> (a a.B) held by thread 2

            "x" prio=5 tid=2 Blocked
              - waiting to lock <0x02> (a a.B) held by thread 1
        """.trimIndent()
        assertEquals(4, AnrTrace.shorten(text.lineSequence()).size)
    }

    @Test fun `nothing usable gives nothing`() {
        assertTrue(AnrTrace.shorten(emptySequence()).isEmpty())
        assertTrue(AnrTrace.shorten(sequenceOf("\"main", "at a.b(c:1)", "")).isEmpty())
    }

    // Protocol buffer by hand: field number and content.
    private fun number(field: Int, value: Long) = varint(field.toLong() shl 3) + varint(value)
    private fun bytes(field: Int, value: ByteArray) =
        varint((field.toLong() shl 3) or 2) + varint(value.size.toLong()) + value
    private fun text(field: Int, value: String) = bytes(field, value.toByteArray())
    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var rest = value
        while (rest and 0x7FL.inv() != 0L) {
            out.write(((rest and 0x7F) or 0x80).toInt())
            rest = rest ushr 7
        }
        out.write(rest.toInt())
        return out.toByteArray()
    }

    private fun frame(pc: Long, function: String, file: String) =
        number(1, pc) + number(2, -1L) + text(4, function) + number(5, 16) + text(6, file)
    private fun thread(id: Long, name: String, vararg frames: ByteArray) = bytes(
        16,
        number(1, id) + bytes(2, number(1, id) + text(2, name) + frames.fold(ByteArray(0)) { all, one -> all + bytes(4, one) }),
    )

    private val tombstone = text(2, "brand/device") + number(5, 1234) + number(6, 77) +
        bytes(10, number(1, 11) + text(2, "SIGSEGV") + text(4, "SEGV_MAPERR") + number(9, 0xdeadL)) +
        text(14, "cannot open http://a.example/x") +
        bytes(15, text(1, "null pointer dereference")) +
        thread(76, "OkHttp secret.example", frame(1, "wrong", "/system/lib64/libc.so")) +
        thread(77, "main", frame(0x1f0, "art::Thread::Run(void*)", "/data/app/~~x==/base.apk!libplayer.so"), frame(2, "", "")) +
        bytes(18, text(1, "main") + bytes(2, text(6, "log about secret.example")))

    @Test fun `native crash of the crashed thread`() = assertEquals(
        listOf(
            "Signal SIGSEGV SEGV_MAPERR",
            "Abort message: cannot open <url>",
            "Cause: null pointer dereference",
            "    #00 pc 00000000000001f0 base.apk!libplayer.so (art::Thread::Run(void*)+16)",
            "    #01 pc 0000000000000002 <unknown>",
        ),
        NativeCrashTrace.read(tombstone),
    )

    @Test fun `damaged native data never fails`() {
        for (length in tombstone.indices) NativeCrashTrace.read(tombstone.copyOf(length))
        for (index in tombstone.indices) {
            val lines = NativeCrashTrace.read(tombstone.copyOf().also { it[index] = 0xFF.toByte() })
            assertFalse(lines.any { it.length > 1_000 })
        }
    }

    private fun exit(
        reason: ProcessExit.Reason,
        foreground: Boolean = false,
        service: Boolean = false,
        pid: Int = 1,
        wallMs: Long = 100_000,
    ) = ProcessExit(pid, wallMs, reason, foreground, service, null)

    private fun steps(playing: Boolean, foreground: Boolean) =
        CrashDump(1, 0, 0, 1, "", playing, foreground, emptyList())

    @Test fun `errors count, everyday endings do not`() {
        assertEquals(CrashKind.NOT_RESPONDING, exit(ProcessExit.Reason.NOT_RESPONDING).kind(null))
        assertEquals(CrashKind.NATIVE, exit(ProcessExit.Reason.NATIVE).kind(null))
        assertEquals(CrashKind.CRASH, exit(ProcessExit.Reason.CRASH).kind(null))
        assertNull(exit(ProcessExit.Reason.OTHER, foreground = true).kind(steps(playing = true, foreground = true)))
    }

    @Test fun `low memory only counts if it interrupted something`() {
        val low = ProcessExit.Reason.LOW_MEMORY
        assertNull(exit(low).kind(null))
        assertNull(exit(low, foreground = true, service = true).kind(steps(playing = false, foreground = false)))
        assertEquals(CrashKind.LOW_MEMORY, exit(low).kind(steps(playing = true, foreground = false)))
        assertEquals(CrashKind.LOW_MEMORY, exit(low).kind(steps(playing = false, foreground = true)))
        assertEquals(CrashKind.LOW_MEMORY, exit(low, service = true).kind(null))
        val maybe = ProcessExit.Reason.KILLED_MAYBE_LOW_MEMORY
        assertNull(exit(maybe).kind(steps(playing = false, foreground = true)))
        assertEquals(CrashKind.LOW_MEMORY, exit(maybe).kind(steps(playing = true, foreground = false)))
    }

    @Test fun `killed without a reason after the user swiped the app away is no error`() {
        fun after(vararg steps: CrashStep) = steps(playing = true, foreground = false)
            .copy(steps = steps.map { CrashDump.Step(it.id, 0) })
        val maybe = exit(ProcessExit.Reason.KILLED_MAYBE_LOW_MEMORY)
        assertNull(maybe.kind(after(CrashStep.APP_VISIBLE, CrashStep.APP_SWIPED_AWAY, CrashStep.STOP)))
        assertEquals(
            CrashKind.LOW_MEMORY,
            maybe.kind(after(CrashStep.APP_SWIPED_AWAY, CrashStep.APP_VISIBLE, CrashStep.APP_HIDDEN)),
        )
        assertEquals(
            CrashKind.LOW_MEMORY,
            exit(ProcessExit.Reason.LOW_MEMORY).kind(after(CrashStep.APP_SWIPED_AWAY)),
        )
    }

    @Test fun `the same end is recognized by process and time`() {
        val end = exit(ProcessExit.Reason.CRASH, pid = 7, wallMs = 100_000)
        assertTrue(end.isSameAs(HandledCrash(7, 99_000)))
        // The process waited for the user to close Android's own dialog.
        assertTrue(end.isSameAs(HandledCrash(7, 100_000 - 3_600_000)))
        assertFalse(end.isSameAs(HandledCrash(8, 99_000)))
        assertFalse(end.isSameAs(HandledCrash(7, 200_000)))
    }
}
