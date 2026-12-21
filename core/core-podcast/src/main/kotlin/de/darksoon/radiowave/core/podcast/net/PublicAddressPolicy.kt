// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import okhttp3.Dns
import okhttp3.HttpUrl
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale

/**
 * Addresses the app may contact on its own for third-party links it did not choose (feed
 * URLs recommended inside other feeds): public internet only. Blocks loopback, link-local,
 * private (site-local / ULA), CGNAT, multicast and unspecified addresses, plus host names
 * that only make sense locally.
 */
object PublicAddressPolicy {

    /** https, a DNS name (no IP literal), not `localhost` or `*.local`, default or explicit port. */
    fun isAllowedUrl(url: HttpUrl): Boolean {
        if (!url.isHttps) return false
        val host = url.host.lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty() || isIpLiteral(host)) return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false
        // A single label ("router", "nas") only resolves inside a local network.
        if (!host.contains('.')) return false
        return true
    }

    fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        return when (address) {
            is Inet4Address -> isPublicV4(bytes)
            is Inet6Address -> isPublicV6(bytes)
            else -> false
        }
    }

    private fun isPublicV4(b: ByteArray): Boolean {
        val first = b[0].toInt() and 0xFF
        val second = b[1].toInt() and 0xFF
        return when {
            first == 0 -> false // "this network"
            first == 10 -> false
            first == 100 && second in 64..127 -> false // CGNAT 100.64.0.0/10
            first == 127 -> false
            first == 169 && second == 254 -> false
            first == 172 && second in 16..31 -> false
            first == 192 && second == 168 -> false
            first == 192 && second == 0 && (b[2].toInt() and 0xFF) == 0 -> false // IETF protocol assignments
            first >= 224 -> false // multicast, reserved, broadcast
            else -> true
        }
    }

    private fun isPublicV6(b: ByteArray): Boolean {
        val first = b[0].toInt() and 0xFF
        if (first and 0xFE == 0xFC) return false // ULA fc00::/7
        if (first == 0xFE && (b[1].toInt() and 0xC0) == 0x80) return false // link-local fe80::/10
        if (first == 0xFF) return false // multicast
        // IPv4-mapped (::ffff:a.b.c.d) and NAT64 (64:ff9b::a.b.c.d): judge the embedded IPv4 address.
        val mapped = b.copyOfRange(0, 10).all { it.toInt() == 0 } && (b[10].toInt() and 0xFF) == 0xFF && (b[11].toInt() and 0xFF) == 0xFF
        val nat64 = (b[0].toInt() and 0xFF) == 0x00 && (b[1].toInt() and 0xFF) == 0x64 &&
            (b[2].toInt() and 0xFF) == 0xFF && (b[3].toInt() and 0xFF) == 0x9B && b.copyOfRange(4, 12).all { it.toInt() == 0 }
        if (mapped || nat64) return isPublicV4(b.copyOfRange(12, 16))
        // Everything up to ::ffff:0:0 that is not mapped (::, ::1, IPv4-compatible) is not public.
        if (b.copyOfRange(0, 10).all { it.toInt() == 0 }) return false
        return true
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it.isDigit() || it == '.' } ||
            // Hex/octal shorthand such as 0x7f.1 is resolved by some resolvers.
            host.split('.').all { part -> part.isNotEmpty() && (part.startsWith("0x") || part.all(Char::isDigit)) }
}

/** Resolves like [delegate] but drops every non-public address; none left → UnknownHostException. */
class PublicOnlyDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname).filter(PublicAddressPolicy::isPublic)
        if (addresses.isEmpty()) throw UnknownHostException("$hostname has no public address")
        return addresses
    }
}
