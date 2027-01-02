// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.backup.BackupReader
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The block is not what a device with this secret wrote for this version. */
class SyncContentException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Packs, pads and encrypts the contents of a box (AES-256-GCM). Box and version are authenticated
 * along: a server can't pass off an older block as a newer one or swap blocks between boxes.
 *
 * Block: format (1 byte), nonce (12), ciphertext with tag. Inside: length of the packed data (4),
 * packed data, zeros up to a multiple of [PADDING], so the size tells little about the contents.
 */
internal class SyncCipher(private val secret: SyncSecret, private val random: SecureRandom = SecureRandom()) {

    fun encrypt(text: String, version: Long): ByteArray {
        val packed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        val padded = ByteArray((packed.size + LENGTH_SIZE + PADDING - 1) / PADDING * PADDING)
        ByteBuffer.wrap(padded).putInt(packed.size).put(packed)
        val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
        return byteArrayOf(FORMAT) + nonce + cipher(Cipher.ENCRYPT_MODE, nonce, version).doFinal(padded)
    }

    @Throws(SyncContentException::class)
    fun decrypt(block: ByteArray, version: Long): String {
        if (block.size <= 1 + NONCE_SIZE || block[0] != FORMAT) throw SyncContentException("unknown format")
        val padded = try {
            cipher(Cipher.DECRYPT_MODE, block.copyOfRange(1, 1 + NONCE_SIZE), version)
                .doFinal(block, 1 + NONCE_SIZE, block.size - 1 - NONCE_SIZE)
        } catch (e: GeneralSecurityException) {
            throw SyncContentException("not authentic", e)
        }
        if (padded.size < LENGTH_SIZE) throw SyncContentException("too short")
        val length = ByteBuffer.wrap(padded).int
        if (length !in 0..padded.size - LENGTH_SIZE) throw SyncContentException("wrong length")
        return try {
            GZIPInputStream(padded.inputStream(LENGTH_SIZE, length)).use { BackupReader.readBounded(it, MAX_TEXT_BYTES) }
                ?.toString(Charsets.UTF_8)
        } catch (e: java.io.IOException) {
            throw SyncContentException("not packed", e)
        } ?: throw SyncContentException("too large")
    }

    private fun cipher(mode: Int, nonce: ByteArray, version: Long): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(secret.contentKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD("radiowave-sync|$FORMAT|${secret.boxId}|$version".toByteArray(Charsets.US_ASCII))
        }

    companion object {
        private const val FORMAT: Byte = 1
        private const val NONCE_SIZE = 12
        private const val TAG_BITS = 128
        private const val LENGTH_SIZE = 4
        internal const val PADDING = 4096

        /** Unpacked; far above what fits into a box with real data. */
        internal const val MAX_TEXT_BYTES = 12 * 1024 * 1024
    }
}
