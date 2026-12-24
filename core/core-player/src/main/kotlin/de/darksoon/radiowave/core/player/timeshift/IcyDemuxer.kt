// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * Splits a Shoutcast/Icecast body into audio and metadata: after every [interval] audio bytes
 * comes one length byte (times 16) and that many bytes of text. Without an interval everything
 * is audio.
 */
internal class IcyDemuxer(
    private val interval: Int,
    private val onAudio: (data: ByteArray, offset: Int, length: Int) -> Unit,
    private val onMetadata: (String) -> Unit,
) {
    private var audioLeft = interval
    private var metadata: ByteArray? = null
    private var metadataCount = 0

    fun feed(data: ByteArray, length: Int) {
        if (interval <= 0) {
            if (length > 0) onAudio(data, 0, length)
            return
        }
        var position = 0
        while (position < length) {
            val block = metadata
            when {
                block != null -> {
                    val part = minOf(block.size - metadataCount, length - position)
                    data.copyInto(block, metadataCount, position, position + part)
                    metadataCount += part
                    position += part
                    if (metadataCount == block.size) {
                        metadata = null
                        audioLeft = interval
                        onMetadata(decode(block))
                    }
                }
                audioLeft > 0 -> {
                    val part = minOf(audioLeft, length - position)
                    onAudio(data, position, part)
                    audioLeft -= part
                    position += part
                }
                else -> {
                    val size = (data[position].toInt() and 0xFF) * LENGTH_UNIT
                    position++
                    if (size == 0) {
                        audioLeft = interval
                    } else {
                        metadata = ByteArray(size)
                        metadataCount = 0
                    }
                }
            }
        }
    }

    internal companion object {
        private const val LENGTH_UNIT = 16

        /** UTF-8, or Latin-1 when it is not valid UTF-8 (like Media3's own ICY decoder). */
        fun decode(bytes: ByteArray): String {
            val end = bytes.indexOfLast { it != 0.toByte() } + 1
            return try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, end)).toString()
            } catch (_: CharacterCodingException) {
                String(bytes, 0, end, Charsets.ISO_8859_1)
            }
        }
    }
}
