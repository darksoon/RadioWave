// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.random.Random

class SyncCipherTest {
    private val secret = SyncSecret.create()
    private val cipher = SyncCipher(secret)

    private fun refuses(block: ByteArray, version: Long = 7, with: SyncCipher = cipher) {
        assertThrows(SyncContentException::class.java) { with.decrypt(block, version) }
    }

    @Test
    fun `round trip`() {
        for (text in listOf("", "{}", "äöü 📻", String(CharArray(300_000) { 'a' + Random.nextInt(26) }))) {
            assertEquals(text, cipher.decrypt(cipher.encrypt(text, 7), 7))
        }
    }

    @Test
    fun `another version, box or key is refused`() {
        val block = cipher.encrypt("{}", 7)
        refuses(block, version = 6)
        refuses(block, version = 8)
        refuses(block, with = SyncCipher(SyncSecret.create()))
    }

    @Test
    fun `every changed byte is noticed`() {
        val block = cipher.encrypt("{}", 7)
        block.indices.forEach { at -> refuses(block.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }) }
        for (size in listOf(0, 1, 12, 13, 14, 28, 29, block.size - 1)) refuses(block.copyOf(size))
        refuses(block + 0)
    }

    @Test
    fun `the same text never looks the same and its length is hidden`() {
        val blocks = List(200) { cipher.encrypt("x".repeat(it), 7) }
        assertEquals(1, blocks.map { it.size }.distinct().size)
        assertEquals(200, blocks.map { it.copyOfRange(1, 13).toList() }.distinct().size)
        assertFalse(cipher.encrypt("x", 7).contentEquals(cipher.encrypt("x", 7)))
    }

    @Test
    fun `a block that unpacks to far too much is refused`() {
        refuses(cipher.encrypt("a".repeat(SyncCipher.MAX_TEXT_BYTES + 1), 7))
    }
}
