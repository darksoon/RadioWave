// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class PublicAddressPolicyTest {

    private fun ip(literal: String) = InetAddress.getByName(literal) // literals: no DNS lookup

    @Test fun `only https urls with a public-looking host name`() {
        assertTrue(PublicAddressPolicy.isAllowedUrl("https://feeds.example.com/show.xml".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("http://feeds.example.com/show.xml".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://127.0.0.1/feed".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://93.184.216.34/feed".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://[::1]/feed".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://localhost/feed".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://api.localhost/feed".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://printer.local/feed".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("https://router/feed".toHttpUrl()))
    }

    @Test fun `non-public addresses are recognised`() {
        listOf(
            "0.0.0.0", "127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.1.1",
            "100.64.0.1", "100.127.255.255", "224.0.0.1", "255.255.255.255", "192.0.0.8",
            "::", "::1", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1", "::ffff:192.168.1.1", "64:ff9b::a00:1",
        ).forEach { assertFalse(it, PublicAddressPolicy.isPublic(ip(it))) }
        listOf("93.184.216.34", "100.63.0.1", "100.128.0.1", "172.32.0.1", "2001:db8::1", "2606:4700::1111", "::ffff:8.8.8.8")
            .forEach { assertTrue(it, PublicAddressPolicy.isPublic(ip(it))) }
    }

    @Test fun `dns drops private answers and fails when none are left`() {
        val dns = PublicOnlyDns(Dns { host ->
            when (host) {
                "mixed.example" -> listOf(ip("10.0.0.1"), ip("93.184.216.34"))
                else -> listOf(ip("127.0.0.1"))
            }
        })
        assertEquals(listOf(ip("93.184.216.34")), dns.lookup("mixed.example"))
        try {
            dns.lookup("rebind.example")
            fail("expected UnknownHostException")
        } catch (expected: UnknownHostException) {
        }
    }

    @Test fun `store country prefers the system region, then network and sim`() {
        assertEquals("de", StoreCountry.pick("DE", "at", "ch"))
        assertEquals("at", StoreCountry.pick("", "AT", "ch"))
        assertEquals("ch", StoreCountry.pick(null, "", "ch"))
        assertEquals("us", StoreCountry.pick(null, null, null))
        assertEquals("us", StoreCountry.pick("419", "x", "123"))
    }
}
