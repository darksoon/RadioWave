// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSecretTest {

    @Test
    fun `the code brings back the same secret`() = repeat(500) {
        val secret = SyncSecret.create()
        assertTrue(secret.code.matches(Regex("([0-9A-HJKMNP-TV-Z]{4}-){6}[0-9A-HJKMNP-TV-Z]{4}")))
        val typed = SyncSecret.fromCode(" " + secret.code.lowercase().replace("-", " ").replace('0', 'o').replace('1', 'l') + "\n")
        assertEquals(secret, typed)
        assertEquals(secret.boxId, typed?.boxId)
        assertEquals(secret.authToken, typed?.authToken)
    }

    @Test
    fun `what the server sees has the right form and differs per secret`() {
        val one = SyncSecret.create()
        val other = SyncSecret.create()
        assertTrue(one.boxId.matches(Regex("[0-9a-f]{32}")))
        assertTrue(one.authToken.matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(one.boxId, other.boxId)
        assertNotEquals(one.authToken, other.authToken)
        assertFalse(one.contentKey.contentEquals(other.contentKey))
        val key = one.contentKey.joinToString("") { "%02x".format(it) }
        assertNotEquals(key, one.authToken)
        assertFalse(key.startsWith(one.boxId) || one.authToken.startsWith(one.boxId))
    }

    /** Values computed with another implementation (Python, hmac and hashlib). They must never change: paired devices would lose each other. */
    @Test
    fun `derived values are fixed and do not depend on the language`() {
        val before = java.util.Locale.getDefault()
        try {
            for (tag in listOf("en", "ar-EG", "bn-IN-u-nu-beng", "fa", "tr")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag))
                val secret = SyncSecret.fromCode("000g-40r4-0m30-e209-185g-r38e-1yz4")!!
                assertEquals("000G-40R4-0M30-E209-185G-R38E-1YZ4", secret.code)
                assertEquals("0ee739e14b2b89cf443bc49b52024cfe", secret.boxId)
                assertEquals("389033db3deab3177ad9aea02d8928a513d88ef905e077dfc145387015587751", secret.authToken)
                assertEquals(
                    "dbd8735d04ee5c1e31aab534e41a82fb8068a9bd1105f1bea1d2f92ca2b6fa7a",
                    secret.contentKey.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') },
                )
            }
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun `mistyped codes are refused`() {
        val code = SyncSecret.create().code
        var accepted = 0
        var tried = 0
        code.indices.filter { code[it] != '-' }.forEach { at ->
            "0123456789ABCDEFGHJKMNPQRSTVWXYZ".filter { it != code[at] }.forEach { wrong ->
                tried++
                if (SyncSecret.fromCode(code.replaceRange(at, at + 1, wrong.toString())) != null) accepted++
            }
        }
        // 12 bits of checksum: about one in 4096 gets through.
        assertTrue("$accepted of $tried", accepted <= 5)
        listOf("", "-", code.dropLast(1), code + "0", code.replaceRange(0, 1, "U"), "ä".repeat(28), "0".repeat(5_000)).forEach {
            assertNull(SyncSecret.fromCode(it))
        }
    }

    @Test
    fun `text form does not show the secret`() {
        val secret = SyncSecret.create()
        assertEquals("SyncSecret", "$secret")
    }
}
