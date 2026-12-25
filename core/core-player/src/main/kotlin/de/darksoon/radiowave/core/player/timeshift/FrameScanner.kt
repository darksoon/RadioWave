// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.MpegAudioUtil

/**
 * Cuts a continuous MP3 or AAC (ADTS) stream into whole frames. Both formats consist of
 * self-contained frames, so playback can start at any frame boundary, and the frame header
 * tells the exact duration. Bytes that belong to no frame (a cut-off frame after a reconnect,
 * garbage) are dropped; ID3 tags inside the stream are handed out separately.
 *
 * Any other format ends in a [TimeshiftException] with [TimeshiftException.Reason.UNSUPPORTED].
 * One instance per connection; not thread-safe.
 */
@UnstableApi
internal class FrameScanner(private val sink: Sink) {

    interface Sink {
        /** A whole frame. [signature] changes with codec, sample rate or channel count. */
        fun onFrame(data: ByteArray, offset: Int, length: Int, durationUs: Long, signature: Int)

        fun onId3(tag: ByteArray)
    }

    private class Header(val size: Int, val samples: Int, val sampleRate: Int, val signature: Int)

    private var buffer = ByteArray(INITIAL_BUFFER_BYTES)
    private var count = 0
    private var signature = NO_SIGNATURE
    private var samples = 0L
    private var bytesWithoutFrame = 0
    private val mpegHeader = MpegAudioUtil.Header()

    fun feed(data: ByteArray, offset: Int, length: Int) {
        ensureCapacity(count + length)
        data.copyInto(buffer, count, offset, offset + length)
        count += length
        var position = 0
        while (true) {
            val used = step(position)
            if (used == NEED_MORE) break
            position += used
        }
        if (position > 0) {
            buffer.copyInto(buffer, 0, position, count)
            count -= position
        }
    }

    /** Handles what starts at [position]; returns the bytes consumed or [NEED_MORE]. */
    private fun step(position: Int): Int {
        val available = count - position
        if (available < HEADER_BYTES) return NEED_MORE
        if (signature == NO_SIGNATURE) rejectKnownContainers(position)

        val id3Size = id3SizeAt(position)
        if (id3Size > 0) {
            if (available < id3Size) return NEED_MORE
            sink.onId3(buffer.copyOfRange(position, position + id3Size))
            return id3Size
        }

        val header = headerAt(position) ?: return skipByte()
        if (header.signature != signature) {
            // Not in sync, or the format changes: a header alone can be a coincidence.
            when (followedByFrames(position, header)) {
                null -> return NEED_MORE
                false -> return skipByte()
                true -> {
                    signature = header.signature
                    samples = 0L
                }
            }
        }
        if (available < header.size) return NEED_MORE
        bytesWithoutFrame = 0
        // Difference of rounded totals, so rounding never adds up.
        val before = samples * MICROS / header.sampleRate
        samples += header.samples
        val durationUs = samples * MICROS / header.sampleRate - before
        sink.onFrame(buffer, position, header.size, durationUs, header.signature)
        return header.size
    }

    /** True/false once decided, null while more data is needed. */
    private fun followedByFrames(position: Int, first: Header): Boolean? {
        var next = position + first.size
        repeat(SYNC_FRAMES - 1) {
            if (next + HEADER_BYTES > count) return null
            if (id3SizeAt(next) > 0) return true
            val header = headerAt(next) ?: return false
            if (header.signature != first.signature) return false
            next += header.size
        }
        return true
    }

    private fun skipByte(): Int {
        if (++bytesWithoutFrame > MAX_BYTES_WITHOUT_FRAME) unsupported("no MP3 or AAC frames")
        return 1
    }

    private fun rejectKnownContainers(position: Int) {
        val magic = String(buffer, position, 4, Charsets.ISO_8859_1)
        if (magic == "OggS" || magic == "fLaC" || magic == "#EXT" || magic == "RIFF" || magic.startsWith("FLV")) {
            unsupported("container $magic")
        }
    }

    private fun unsupported(detail: String): Nothing =
        throw TimeshiftException(TimeshiftException.Reason.UNSUPPORTED, detail)

    /** Size of the ID3v2 tag at [position], or 0. Oversized tags count as garbage. */
    private fun id3SizeAt(position: Int): Int {
        if (buffer[position] != 'I'.code.toByte() ||
            buffer[position + 1] != 'D'.code.toByte() ||
            buffer[position + 2] != '3'.code.toByte()
        ) return 0
        var size = 0
        for (index in 6..9) {
            val value = byteAt(position + index)
            if (value > 0x7F) return 0
            size = (size shl 7) or value
        }
        val footer = if (byteAt(position + 5) and 0x10 != 0) HEADER_BYTES else 0
        return (size + HEADER_BYTES + footer).takeIf { it <= MAX_ID3_BYTES } ?: 0
    }

    private fun headerAt(position: Int): Header? {
        if (byteAt(position) != 0xFF) return null
        val second = byteAt(position + 1)
        return when {
            second and 0xF6 == 0xF0 -> adtsHeaderAt(position)
            second and 0xE0 == 0xE0 -> mpegHeaderAt(position)
            else -> null
        }
    }

    private fun adtsHeaderAt(position: Int): Header? {
        val b1 = byteAt(position + 1)
        val b2 = byteAt(position + 2)
        val b3 = byteAt(position + 3)
        val sampleRate = ADTS_SAMPLE_RATES.getOrNull((b2 shr 2) and 0x0F) ?: return null
        val size = ((b3 and 0x03) shl 11) or (byteAt(position + 4) shl 3) or (byteAt(position + 5) shr 5)
        if (size < if (b1 and 0x01 == 0) 9 else 7) return null
        val blocks = (byteAt(position + 6) and 0x03) + 1
        val channels = ((b2 and 0x01) shl 2) or (b3 shr 6)
        val profile = b2 shr 6
        return Header(size, blocks * ADTS_SAMPLES, sampleRate, signature(ADTS_CODEC + profile, sampleRate, channels))
    }

    private fun mpegHeaderAt(position: Int): Header? {
        val bits = (byteAt(position) shl 24) or (byteAt(position + 1) shl 16) or
            (byteAt(position + 2) shl 8) or byteAt(position + 3)
        if (!mpegHeader.setForHeaderData(bits) || mpegHeader.frameSize < HEADER_BYTES) return null
        val layer = (bits ushr 17) and 0x03
        return Header(
            size = mpegHeader.frameSize,
            samples = mpegHeader.samplesPerFrame,
            sampleRate = mpegHeader.sampleRate,
            signature = signature(layer, mpegHeader.sampleRate, mpegHeader.channels),
        )
    }

    private fun signature(codec: Int, sampleRate: Int, channels: Int): Int =
        (codec shl 24) or (sampleRate / 25 shl 8) or channels

    private fun byteAt(index: Int): Int = buffer[index].toInt() and 0xFF

    private fun ensureCapacity(size: Int) {
        if (size > buffer.size) buffer = buffer.copyOf(maxOf(size, buffer.size * 2))
    }

    internal companion object {
        const val MAX_BYTES_WITHOUT_FRAME = 64 * 1024
        private const val SYNC_FRAMES = 3
        private const val HEADER_BYTES = 10
        private const val MAX_ID3_BYTES = 256 * 1024
        private const val INITIAL_BUFFER_BYTES = 16 * 1024
        private const val NEED_MORE = -1
        private const val NO_SIGNATURE = 0
        private const val MICROS = 1_000_000L
        private const val ADTS_SAMPLES = 1_024
        private const val ADTS_CODEC = 16
        private val ADTS_SAMPLE_RATES = listOf(
            96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350,
        )
    }
}
