// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

/** Silent-looking but well-formed audio frames for the rewind tests. */
internal object TestFrames {
    /** MPEG-1 Layer III, 128 kbit/s, 44.1 kHz, stereo: 417 bytes, 1152 samples. */
    const val MP3_BYTES = 417
    const val MP3_US = 26_122L

    fun mp3(fill: Int = 0): ByteArray = ByteArray(MP3_BYTES) { fill.toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xFB.toByte()
        it[2] = 0x90.toByte()
        it[3] = 0x00
    }

    /** MPEG-1 Layer III, 128 kbit/s, 48 kHz: 384 bytes. */
    fun mp3At48k(): ByteArray = ByteArray(384).also {
        it[0] = 0xFF.toByte()
        it[1] = 0xFB.toByte()
        it[2] = 0x94.toByte()
        it[3] = 0x00
    }

    /** AAC-LC, 24 kHz (as HE-AAC streams announce it), stereo, 1024 samples. */
    fun adts(size: Int = 200): ByteArray = ByteArray(size).also {
        it[0] = 0xFF.toByte()
        it[1] = 0xF1.toByte()
        it[2] = ((1 shl 6) or (6 shl 2)).toByte()
        it[3] = ((2 shl 6) or (size shr 11)).toByte()
        it[4] = ((size shr 3) and 0xFF).toByte()
        it[5] = (((size and 0x07) shl 5) or 0x1F).toByte()
        it[6] = 0xFC.toByte()
    }

    fun repeat(count: Int, frame: () -> ByteArray): ByteArray =
        (1..count).fold(ByteArray(0)) { all, _ -> all + frame() }
}
