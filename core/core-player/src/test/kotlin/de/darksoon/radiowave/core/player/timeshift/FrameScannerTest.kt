// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FrameScannerTest {
    private class Frame(val bytes: ByteArray, val durationUs: Long, val signature: Int)

    private val frames = mutableListOf<Frame>()
    private val tags = mutableListOf<ByteArray>()
    private val scanner = FrameScanner(object : FrameScanner.Sink {
        override fun onFrame(data: ByteArray, offset: Int, length: Int, durationUs: Long, signature: Int) {
            frames += Frame(data.copyOfRange(offset, offset + length), durationUs, signature)
        }

        override fun onId3(tag: ByteArray) {
            tags += tag
        }
    })

    private fun feed(data: ByteArray, chunk: Int = data.size) {
        var position = 0
        while (position < data.size) {
            val length = minOf(chunk, data.size - position)
            scanner.feed(data, position, length)
            position += length
        }
    }

    @Test
    fun `cuts mp3 into whole frames with their exact duration`() {
        feed(TestFrames.repeat(100) { TestFrames.mp3() })

        assertEquals(100, frames.size)
        assertEquals(100L * 1_152 * 1_000_000 / 44_100, frames.sumOf { it.durationUs })
        assertArrayEquals(TestFrames.mp3(), frames.last().bytes)
    }

    @Test
    fun `cuts aac at its core sample rate`() {
        feed(TestFrames.repeat(50) { TestFrames.adts() })

        assertEquals(50, frames.size)
        assertEquals(50L * 1_024 * 1_000_000 / 24_000, frames.sumOf { it.durationUs })
    }

    @Test
    fun `the size of the network chunks does not matter`() {
        feed(TestFrames.repeat(20) { TestFrames.mp3(fill = 7) }, chunk = 13)

        assertEquals(20, frames.size)
    }

    @Test
    fun `a cut-off frame at the start is dropped`() {
        feed(TestFrames.mp3().copyOfRange(100, TestFrames.MP3_BYTES) + TestFrames.repeat(10) { TestFrames.mp3() })

        assertEquals(10, frames.size)
        assertEquals(TestFrames.MP3_BYTES, frames.first().bytes.size)
    }

    @Test
    fun `garbage in the middle is skipped`() {
        feed(TestFrames.repeat(5) { TestFrames.mp3() } + ByteArray(333) { 1 } + TestFrames.repeat(5) { TestFrames.mp3() })

        assertEquals(10, frames.size)
        assertEquals(1, frames.map { it.signature }.distinct().size)
    }

    @Test
    fun `id3 tags are handed out and are no audio`() {
        val tag = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0, 20) + ByteArray(20)
        feed(TestFrames.repeat(5) { TestFrames.adts() } + tag + TestFrames.repeat(5) { TestFrames.adts() }, chunk = 7)

        assertEquals(10, frames.size)
        assertArrayEquals(tag, tags.single())
    }

    @Test
    fun `a new sample rate changes the signature`() {
        feed(TestFrames.repeat(5) { TestFrames.mp3() } + TestFrames.repeat(5) { TestFrames.mp3At48k() })

        assertEquals(10, frames.size)
        assertEquals(2, frames.map { it.signature }.distinct().size)
    }

    @Test
    fun `other containers are rejected at once`() {
        for (magic in listOf("OggS", "fLaC", "#EXTM3U\n#EXT")) {
            val other = FrameScanner(object : FrameScanner.Sink {
                override fun onFrame(data: ByteArray, offset: Int, length: Int, durationUs: Long, signature: Int) = Unit
                override fun onId3(tag: ByteArray) = Unit
            })
            val data = magic.toByteArray() + ByteArray(20)
            val error = assertThrows(TimeshiftException::class.java) { other.feed(data, 0, data.size) }
            assertEquals(TimeshiftException.Reason.UNSUPPORTED, error.reason)
        }
    }

    @Test
    fun `a stream without frames is rejected after a while`() {
        val error = assertThrows(TimeshiftException::class.java) {
            feed(ByteArray(FrameScanner.MAX_BYTES_WITHOUT_FRAME + 100), chunk = 4_096)
        }
        assertEquals(TimeshiftException.Reason.UNSUPPORTED, error.reason)
    }
}
