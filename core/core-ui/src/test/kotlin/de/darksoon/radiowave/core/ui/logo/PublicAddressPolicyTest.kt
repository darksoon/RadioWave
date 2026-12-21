// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicAddressPolicyTest {
    private fun ip(literal: String): InetAddress = InetAddress.getByName(literal)

    @Test
    fun rejectsPrivateLoopbackLinkLocalAndSpecialIpv4() {
        listOf(
            "10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.254", "192.168.1.1",
            "127.0.0.1", "127.8.9.10", "169.254.1.1", "0.0.0.0", "100.64.0.1", "100.127.255.255",
            "224.0.0.1", "239.255.255.250", "255.255.255.255", "198.18.0.1", "192.0.2.10",
        ).forEach { assertFalse(it, PublicAddressPolicy.isPublic(ip(it))) }
    }

    @Test
    fun acceptsPublicIpv4IncludingNeighboursOfPrivateRanges() {
        listOf("1.1.1.1", "8.8.8.8", "172.15.255.255", "172.32.0.1", "192.169.0.1", "100.128.0.1", "11.0.0.1")
            .forEach { assertTrue(it, PublicAddressPolicy.isPublic(ip(it))) }
    }

    @Test
    fun rejectsPrivateAndSpecialIpv6() {
        listOf(
            "::1", "::", "fc00::1", "fd12:3456:789a::1", "fe80::1", "febf::1", "ff02::1",
            "::ffff:192.168.0.1", "::ffff:127.0.0.1", "64:ff9b::a00:1", "2001:db8::1",
            // Tunnels/translation that can point at private IPv4, and the discard prefix.
            "2002:c0a8:101::1", "2001:0:4136:e378::1", "100::1", "64:ff9b:1::808:808",
        ).forEach { assertFalse(it, PublicAddressPolicy.isPublic(ip(it))) }
    }

    @Test
    fun acceptsPublicIpv6() {
        listOf("2606:4700:4700::1111", "2a00:1450:4001:81c::200e", "64:ff9b::808:808", "2001:4860::8888", "100:0:0:1::1")
            .forEach { assertTrue(it, PublicAddressPolicy.isPublic(ip(it))) }
    }

    @Test
    fun urlCheckBlocksSchemesLocalNamesAndPrivateLiterals() {
        assertTrue(PublicAddressPolicy.isAllowedUrl("https://www.example.org/".toHttpUrl()))
        assertTrue(PublicAddressPolicy.isAllowedUrl("http://93.184.216.34/".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("http://localhost:8080/".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("http://router.local/".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("http://192.168.178.1/".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("http://[::1]/".toHttpUrl()))
        assertFalse(PublicAddressPolicy.isAllowedUrl("http://[fd00::5]/".toHttpUrl()))
    }

    @Test
    fun dnsDropsPrivateAnswersAndFailsWhenNoneLeft() {
        val fake = Dns { host ->
            when (host) {
                "mixed.example" -> listOf(ip("10.0.0.5"), ip("93.184.216.34"))
                else -> listOf(ip("192.168.0.10"))
            }
        }
        val dns = PublicOnlyDns(fake)
        assertEquals(listOf(ip("93.184.216.34")), dns.lookup("mixed.example"))
        try {
            dns.lookup("rebind.example")
            throw AssertionError("expected UnknownHostException")
        } catch (expected: UnknownHostException) {
            // ok
        }
    }
}
