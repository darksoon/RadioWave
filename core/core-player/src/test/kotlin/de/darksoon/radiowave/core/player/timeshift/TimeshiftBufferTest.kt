// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class TimeshiftBufferTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    @Volatile private var now = 1_000_000L
    @Volatile private var free = Long.MAX_VALUE
    private val directory: File by lazy { File(folder.root, "session") }

    private fun buffer(
        windowMs: Long = 60_000L,
        segmentBytes: Int = 1_000,
        maxBytes: Long = Long.MAX_VALUE,
    ) = TimeshiftBuffer(
        directory = directory,
        windowMs = windowMs,
        clock = { now },
        freeBytes = { free },
        segmentBytes = segmentBytes,
        reserveBytes = RESERVE,
        maxBytes = { maxBytes },
    )

    /** One second of audio per call: ten frames of 10 bytes with rising values. */
    private var counter = 0

    private fun TimeshiftBuffer.appendSeconds(seconds: Int, signature: Int = 1) = repeat(seconds) {
        now += 1_000L
        repeat(10) {
            val value = (counter++ % 100).toByte()
            appendFrame(ByteArray(10) { value }, 0, 10, 100_000L, signature)
        }
        commit()
    }

    private fun TimeshiftBuffer.Reader.readFully(count: Int): ByteArray {
        val result = ByteArray(count)
        var done = 0
        while (done < count) done += read(result, done, count - done)
        return result
    }

    private fun expected(from: Int, count: Int) = ByteArray(count) { ((from + it) / 10 % 100).toByte() }

    @After fun noFilesLeftOutside() {
        assertTrue(folder.root.listFiles().orEmpty().all { it == directory })
    }

    @Test
    fun `reads across files what was written`() {
        val buffer = buffer(segmentBytes = 250)
        buffer.appendSeconds(10)

        assertArrayEquals(expected(0, 1_000), buffer.openReader(0).readFully(1_000))
        assertEquals(1_000L, buffer.storedBytes)
    }

    @Test
    fun `there is never a file that could outlive the process`() {
        val buffer = buffer(segmentBytes = 250)
        repeat(10) {
            buffer.appendSeconds(1)
            assertEquals(emptyList<File>(), folder.root.walk().filter { it.isFile }.toList())
        }
    }

    @Test
    fun `drops what is older than the window`() {
        val buffer = buffer(windowMs = 60_000L)
        buffer.appendSeconds(300)

        val start = buffer.start()
        assertEquals(300_000_000L, buffer.end().us)
        assertEquals(60_000L, now - buffer.broadcastAt(start.us))
        // Window, 30 s slack and one file at most.
        assertTrue("${buffer.storedBytes}", buffer.storedBytes in 6_000L..10_100L)
        val error = assertThrows(TimeshiftException::class.java) { buffer.openReader(0).readFully(1) }
        assertEquals(TimeshiftException.Reason.POSITION_LOST, error.reason)
    }

    @Test
    fun `never exceeds the size limit`() {
        val buffer = buffer(windowMs = 600_000L, maxBytes = 5_000L)
        buffer.appendSeconds(300)

        assertTrue("${buffer.storedBytes}", buffer.storedBytes in 3_000L..5_000L)
        val start = buffer.start()
        assertArrayEquals(expected(start.offset.toInt(), 1_000), buffer.openReader(start.offset).readFully(1_000))
    }

    @Test
    fun `gives up old audio when the phone runs out of space`() {
        val buffer = buffer(windowMs = 600_000L)
        buffer.appendSeconds(100)
        val before = buffer.storedBytes
        free = RESERVE - 2_500L
        buffer.appendSeconds(10)

        // Three files of 1,000 bytes given up, one new.
        assertEquals(before - 2_000L, buffer.storedBytes)
        assertTrue(buffer.start().offset > 0L)
    }

    @Test
    fun `reports missing space when there is nothing to give up`() {
        free = RESERVE - 1L
        val buffer = buffer()
        val error = assertThrows(TimeshiftException::class.java) { buffer.appendSeconds(1) }
        assertEquals(TimeshiftException.Reason.STORAGE, error.reason)
    }

    @Test
    fun `an unusable folder is a storage error`() {
        directory.writeText("a file, no folder")
        val error = assertThrows(TimeshiftException::class.java) { buffer().appendSeconds(1) }
        assertEquals(TimeshiftException.Reason.STORAGE, error.reason)
    }

    @Test
    fun `reader and writer work at the same time`() {
        val buffer = buffer(windowMs = 10_000_000L, segmentBytes = 4_000)
        val total = 200_000
        val received = AtomicReference<ByteArray>()
        val reader = thread { received.set(buffer.openReader(0).readFully(total)) }
        repeat(total / 100) { buffer.appendSeconds(1) }
        reader.join()

        assertArrayEquals(expected(0, total), received.get())
    }

    private fun waitingReader(buffer: TimeshiftBuffer, started: CountDownLatch, result: AtomicReference<Throwable>) =
        thread {
            val reader = buffer.openReader(buffer.end().offset)
            started.countDown()
            result.set(runCatching { reader.readFully(1) }.exceptionOrNull())
        }

    @Test
    fun `a waiting reader gets the network error, audio before it stays readable`() {
        val buffer = buffer()
        buffer.appendSeconds(5)
        val started = CountDownLatch(1)
        val result = AtomicReference<Throwable>()
        val reader = waitingReader(buffer, started, result)
        started.await(5, TimeUnit.SECONDS)
        val networkError = IOException("connection lost")
        buffer.fail(networkError)
        reader.join()

        assertEquals(networkError, result.get())
        assertArrayEquals(expected(0, 500), buffer.openReader(0).readFully(500))
        // New audio ends the failure.
        buffer.beginConnection()
        buffer.appendSeconds(1)
        assertArrayEquals(expected(500, 100), buffer.openReader(500).readFully(100))
    }

    @Test
    fun `closing wakes the reader and deletes the files`() {
        val buffer = buffer()
        buffer.appendSeconds(5)
        val started = CountDownLatch(1)
        val result = AtomicReference<Throwable>()
        val reader = waitingReader(buffer, started, result)
        started.await(5, TimeUnit.SECONDS)
        buffer.close()
        reader.join()
        buffer.deleteFiles()

        assertEquals(TimeshiftException.Reason.CLOSED, (result.get() as TimeshiftException).reason)
        assertFalse(directory.exists())
        assertEquals(0L, buffer.storedBytes)
    }

    @Test
    fun `a lost connection is no error while there is enough left to hear`() {
        val buffer = buffer()
        buffer.appendSeconds(20)
        val heardUs = AtomicLong(0L)
        val result = AtomicReference<Any>()
        val reader = thread {
            val open = buffer.openReader(buffer.end().offset) { heardUs.get() }
            result.set(runCatching { open.readFully(100) }.getOrElse { it })
        }
        val networkError = IOException("connection lost")
        buffer.fail(networkError)
        reader.join(1_500L)
        assertTrue(reader.isAlive)
        // Back in time: the reader just goes on.
        buffer.beginConnection()
        buffer.appendSeconds(1)
        reader.join()
        assertArrayEquals(expected(2_000, 100), result.get() as ByteArray)

        // Not back in time: the usual recovery has to know.
        buffer.fail(networkError)
        heardUs.set(buffer.end().us - 5_000_000L)
        val error = assertThrows(IOException::class.java) {
            buffer.openReader(buffer.end().offset) { heardUs.get() }.readFully(1)
        }
        assertEquals(networkError, error)
    }

    @Test
    fun `discarded audio is gone, new audio follows at the same position`() {
        val buffer = buffer()
        buffer.appendSeconds(20)
        val end = buffer.end()
        assertEquals(60_000L, buffer.expiresInMs())
        buffer.discard().close()

        assertEquals(0L, buffer.storedBytes)
        assertEquals(end, buffer.start())
        assertEquals(end, buffer.end())
        assertFalse(buffer.isEmpty)
        val error = assertThrows(TimeshiftException::class.java) { buffer.openReader(0).readFully(1) }
        assertEquals(TimeshiftException.Reason.POSITION_LOST, error.reason)
        buffer.beginConnection()
        buffer.appendSeconds(2)
        assertEquals(end, buffer.start())
        assertArrayEquals(expected(2_000, 200), buffer.openReader(end.offset).readFully(200))
    }

    @Test
    fun `an interrupted reader stops like a cancelled load`() {
        val buffer = buffer()
        val started = CountDownLatch(1)
        val result = AtomicReference<Throwable>()
        val reader = waitingReader(buffer, started, result)
        started.await(5, TimeUnit.SECONDS)
        reader.interrupt()
        reader.join()

        assertTrue(result.get() is InterruptedIOException)
    }

    @Test
    fun `a cache emptied by Android changes nothing`() {
        val buffer = buffer(segmentBytes = 250)
        buffer.appendSeconds(5)
        directory.deleteRecursively()
        buffer.appendSeconds(5)

        assertArrayEquals(expected(0, 1_000), buffer.openReader(0).readFully(1_000))
    }

    @Test
    fun `reading stops where the format changes and goes on behind it`() {
        val buffer = buffer()
        buffer.appendSeconds(3, signature = 1)
        buffer.appendSeconds(3, signature = 2)
        val reader = buffer.openReader(0)
        assertArrayEquals(expected(0, 300), reader.readFully(300))

        val error = assertThrows(TimeshiftException::class.java) { reader.readFully(1) }
        assertEquals(TimeshiftException.Reason.FORMAT_CHANGE, error.reason)
        val next = buffer.positionAt(error.positionUs)
        assertEquals(TimeshiftPosition(300L, 3_000_000L), next)
        assertArrayEquals(expected(300, 300), buffer.openReader(next.offset).readFully(300))
    }

    @Test
    fun `positions are frame boundaries at or after the wanted time`() {
        val buffer = buffer()
        buffer.appendSeconds(20)

        val position = buffer.positionAt(10_050_000L)
        assertTrue(position.us in 10_050_000L..10_400_000L)
        assertEquals(position.us / 100_000L * 10L, position.offset)
        assertEquals(buffer.end(), buffer.positionAt(99_000_000L))
        assertEquals(TimeshiftPosition(0L, 0L), buffer.positionAt(-5L))
    }

    @Test
    fun `the first burst counts as past, not as now`() {
        val buffer = buffer()
        // Ten seconds arrive at once, then the stream runs in real time.
        repeat(100) { buffer.appendFrame(ByteArray(10), 0, 10, 100_000L, 1) }
        buffer.commit()

        assertEquals(now - 10_000L, buffer.broadcastAt(0L))
        assertEquals(now, buffer.broadcastAt(10_000_000L))
    }

    @Test
    fun `times stay right across a gap`() {
        val buffer = buffer()
        val begin = now
        buffer.appendSeconds(10)
        now += 20_000L
        buffer.beginConnection()
        buffer.appendSeconds(5)

        assertEquals(10_000_000L, buffer.connectionStartUs())
        assertEquals(begin + 5_000L, buffer.broadcastAt(5_000_000L))
        assertEquals(begin + 32_000L, buffer.broadcastAt(12_000_000L))
        assertEquals(12_000_000L, buffer.usAt(begin + 32_000L))
        // Inside the gap: the next audio there is.
        assertEquals(10_000_000L, buffer.usAt(begin + 20_000L))
    }

    private companion object {
        const val RESERVE = 1_000_000L
    }
}
