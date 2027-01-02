// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What the devices of one user share: 128 random bits, shown as pairing code. Everything else is
 * derived from it. It never leaves the devices; the server only sees [boxId] and [authToken],
 * from which neither the secret nor [contentKey] can be computed.
 */
class SyncSecret private constructor(private val bytes: ByteArray) {

    private val prk = hmac(SALT, bytes)

    /** Names the box on the server, 32 hex digits. */
    val boxId: String by lazy { expand("box", 16).toHex() }

    /** Proves to the server that this device may use the box, 64 hex digits. */
    val authToken: String by lazy { expand("auth", 32).toHex() }

    /** AES-256 key of the contents. */
    internal val contentKey: ByteArray by lazy { expand("content", 32) }

    /** Seven groups of four characters; without letters that look alike, the last ones are a checksum. */
    val code: String by lazy {
        val bits = bytes + checksum(bytes)
        buildString {
            for (index in 0 until CODE_LENGTH) {
                if (index > 0 && index % 4 == 0) append('-')
                append(ALPHABET[fiveBits(bits, index * 5)])
            }
        }
    }

    /** One block of HKDF-SHA256 (RFC 5869), enough for up to 32 bytes. */
    private fun expand(purpose: String, length: Int): ByteArray =
        hmac(prk, purpose.toByteArray(Charsets.US_ASCII) + 1).copyOf(length)

    override fun equals(other: Any?): Boolean = other is SyncSecret && MessageDigest.isEqual(bytes, other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    /** Never the secret: this ends up in logs and crash reports. */
    override fun toString(): String = "SyncSecret"

    companion object {
        private const val SIZE = 16
        private const val CODE_LENGTH = 28
        private val SALT = "radiowave-sync-v1".toByteArray(Charsets.US_ASCII)

        // Crockford's Base32: no I, L, O, U.
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun create(random: SecureRandom = SecureRandom()): SyncSecret = SyncSecret(ByteArray(SIZE).also(random::nextBytes))

        /** Null when [code] is incomplete or mistyped. Case, spaces and dashes don't matter. */
        fun fromCode(code: String): SyncSecret? {
            if (code.length > 200) return null
            val digits = code.filterNot { it == '-' || it.isWhitespace() }.map { char ->
                val upper = when (val it = char.uppercaseChar()) {
                    'O' -> '0'
                    'I', 'L' -> '1'
                    else -> it
                }
                ALPHABET.indexOf(upper).also { if (it < 0) return null }
            }
            if (digits.size != CODE_LENGTH) return null
            // 140 bits: the secret and the first 12 bits of its checksum.
            val bits = ByteArray(SIZE + 2)
            digits.forEachIndexed { index, value ->
                for (bit in 0 until 5) {
                    if (value shr (4 - bit) and 1 == 0) continue
                    val at = index * 5 + bit
                    bits[at / 8] = (bits[at / 8].toInt() or (0x80 shr at % 8)).toByte()
                }
            }
            val secret = bits.copyOf(SIZE)
            val expected = checksum(secret)
            return SyncSecret(secret).takeIf { bits[SIZE] == expected[0] && bits[SIZE + 1] == expected[1] }
        }

        /** 12 bits in two bytes. */
        private fun checksum(secret: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(secret).copyOf(2).also { it[1] = (it[1].toInt() and 0xF0).toByte() }

        private fun fiveBits(bytes: ByteArray, from: Int): Int =
            (from until from + 5).fold(0) { value, at -> value shl 1 or (bytes[at / 8].toInt() shr (7 - at % 8) and 1) }

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

        // Not String.format: that depends on the language of the device.
        private fun ByteArray.toHex() = buildString {
            for (byte in this@toHex) append(HEX[byte.toInt() shr 4 and 0xF]).append(HEX[byte.toInt() and 0xF])
        }
        private const val HEX = "0123456789abcdef"
    }
}
