// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Station homepages come from the community-edited Radio Browser directory. Fetching one is
 * a request to an arbitrary host chosen by a third party, so it must never reach the
 * device's own network (router admin pages, NAS, printers, localhost services): only
 * globally routable unicast addresses are allowed.
 *
 * Enforced twice: [PublicOnlyDns] drops private results of the DNS lookup, and
 * [PublicAddressInterceptor] (a network interceptor) checks the address OkHttp actually
 * connected to, which also covers IP-literal hosts (OkHttp skips DNS for those), every
 * redirect hop and DNS rebinding between lookups.
 */
object PublicAddressPolicy {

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
        if (b.size != 4) return false
        val o0 = b[0].toInt() and 0xff
        val o1 = b[1].toInt() and 0xff
        val o2 = b[2].toInt() and 0xff
        return when {
            o0 == 0 -> false // "this" network
            o0 == 10 -> false // 10/8
            o0 == 127 -> false // loopback
            o0 == 100 && o1 in 64..127 -> false // 100.64/10 carrier-grade NAT
            o0 == 169 && o1 == 254 -> false // link-local
            o0 == 172 && o1 in 16..31 -> false // 172.16/12
            o0 == 192 && o1 == 168 -> false // 192.168/16
            o0 == 192 && o1 == 0 && o2 == 0 -> false // 192.0.0/24 protocol assignments
            o0 == 192 && o1 == 0 && o2 == 2 -> false // TEST-NET-1
            o0 == 198 && (o1 == 18 || o1 == 19) -> false // 198.18/15 benchmarking
            o0 == 198 && o1 == 51 && o2 == 100 -> false // TEST-NET-2
            o0 == 203 && o1 == 0 && o2 == 113 -> false // TEST-NET-3
            o0 >= 224 -> false // multicast, reserved, broadcast
            else -> true
        }
    }

    private fun isPublicV6(b: ByteArray): Boolean {
        if (b.size != 16) return false
        val first = b[0].toInt() and 0xff
        val second = b[1].toInt() and 0xff
        // IPv4-mapped (::ffff:a.b.c.d) and IPv4-compatible (::a.b.c.d): judge the embedded address.
        val firstTenZero = (0 until 10).all { b[it].toInt() == 0 }
        if (firstTenZero) {
            val b10 = b[10].toInt() and 0xff
            val b11 = b[11].toInt() and 0xff
            if ((b10 == 0xff && b11 == 0xff) || (b10 == 0 && b11 == 0)) {
                return isPublicV4(b.copyOfRange(12, 16))
            }
        }
        // NAT64 (64:ff9b::/96) carries an IPv4 address as well.
        if (first == 0x00 && second == 0x64 && (b[2].toInt() and 0xff) == 0xff && (b[3].toInt() and 0xff) == 0x9b &&
            (4 until 12).all { b[it].toInt() == 0 }
        ) {
            return isPublicV4(b.copyOfRange(12, 16))
        }
        val b2 = b[2].toInt() and 0xff
        val b3 = b[3].toInt() and 0xff
        return when {
            first == 0x20 && second == 0x02 -> false // 2002::/16 6to4 (embeds arbitrary IPv4)
            first == 0x20 && second == 0x01 && b2 == 0 && b3 == 0 -> false // 2001::/32 Teredo
            first == 0x01 && second == 0x00 && (2 until 8).all { b[it].toInt() == 0 } -> false // 100::/64 discard
            first == 0x00 && second == 0x64 && b2 == 0xff && b3 == 0x9b &&
                (b[4].toInt() and 0xff) == 0x00 && (b[5].toInt() and 0xff) == 0x01 -> false // 64:ff9b:1::/48 local NAT64
            (first and 0xfe) == 0xfc -> false // fc00::/7 unique local
            first == 0xfe && (second and 0xc0) == 0x80 -> false // fe80::/10 link-local
            first == 0xfe && (second and 0xc0) == 0xc0 -> false // fec0::/10 site-local (deprecated)
            first == 0xff -> false // multicast
            first == 0x20 && second == 0x01 && (b[2].toInt() and 0xff) == 0x0d && (b[3].toInt() and 0xff) == 0xb8 -> false // documentation
            else -> true
        }
    }

    /** Scheme and host check before any connection: http(s) only, no private IP literals, no localhost names. */
    fun isAllowedUrl(url: HttpUrl): Boolean {
        if (url.scheme != "http" && url.scheme != "https") return false
        val host = url.host.lowercase()
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
            return false
        }
        val literal = ipLiteral(host) ?: return true
        return isPublic(literal)
    }

    /** Parses [host] only when it is an IP literal — never triggers a DNS lookup. */
    private fun ipLiteral(host: String): InetAddress? {
        val trimmed = host.removePrefix("[").removeSuffix("]")
        val looksLikeV4 = trimmed.isNotEmpty() && trimmed.all { it.isDigit() || it == '.' }
        val looksLikeV6 = trimmed.contains(':')
        if (!looksLikeV4 && !looksLikeV6) return null
        return runCatching { InetAddress.getByName(trimmed) }.getOrNull()
    }
}

/** DNS that only returns public addresses; fails like an unknown host otherwise. */
class PublicOnlyDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val allowed = delegate.lookup(hostname).filter(PublicAddressPolicy::isPublic)
        if (allowed.isEmpty()) throw UnknownHostException("No public address for $hostname")
        return allowed
    }
}

/** Network interceptor: refuses the exchange when the direct connection goes to a non-public address. */
class PublicAddressInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val route = chain.connection()?.route()
        if (route != null && route.proxy.type() == Proxy.Type.DIRECT) {
            val address = route.socketAddress.address
            if (address == null || !PublicAddressPolicy.isPublic(address)) {
                throw IOException("Blocked connection to a non-public address")
            }
        }
        return chain.proceed(chain.request())
    }
}
