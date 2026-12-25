// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class IcyDemuxerTest {
    private val audio = ByteArrayOutputStream()
    private val titles = mutableListOf<String>()

    private fun demuxer(interval: Int) =
        IcyDemuxer(interval, { data, offset, length -> audio.write(data, offset, length) }, { titles += it })

    private fun block(text: ByteArray): ByteArray {
        val units = (text.size + 15) / 16
        return byteArrayOf(units.toByte()) + text.copyOf(units * 16)
    }

    @Test
    fun `separates titles from audio in any chunk size`() {
        val body = ByteArray(10) { 1 } + block("StreamTitle='A - B';".toByteArray()) +
            ByteArray(10) { 2 } + byteArrayOf(0) + ByteArray(10) { 3 } + block("StreamTitle='';".toByteArray())
        for (chunk in listOf(1, 3, 17, body.size)) {
            audio.reset()
            titles.clear()
            val demuxer = demuxer(10)
            body.toList().chunked(chunk).forEach { part -> demuxer.feed(part.toByteArray(), part.size) }

            assertArrayEquals(ByteArray(30) { (it / 10 + 1).toByte() }, audio.toByteArray())
            assertEquals(listOf("StreamTitle='A - B';", "StreamTitle='';"), titles)
        }
    }

    @Test
    fun `without an interval everything is audio`() {
        demuxer(0).feed(ByteArray(50), 50)

        assertEquals(50, audio.size())
    }

    @Test
    fun `titles that are not utf-8 are read as latin-1`() {
        assertEquals("Für Elise", IcyDemuxer.decode("Für Elise".toByteArray(Charsets.ISO_8859_1) + ByteArray(5)))
        assertEquals("Für Elise", IcyDemuxer.decode("Für Elise".toByteArray(Charsets.UTF_8)))
    }
}
