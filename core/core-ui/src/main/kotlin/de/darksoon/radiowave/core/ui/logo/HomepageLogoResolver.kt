// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import android.graphics.BitmapFactory
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/** What [HomepageLogoLoader] needs from the network (an interface so the loader is testable). */
interface HomepageLogoSource {
    suspend fun resolve(homepageUrl: String): HomepageLogoResolver.Outcome
    suspend fun downloadImage(imageUrl: String): HomepageLogoResolver.Logo?
}

/**
 * Network side of the homepage logo fallback: loads the station homepage (capped size,
 * timeouts, at most [MAX_REDIRECTS] redirects, public addresses only — see
 * [PublicAddressPolicy]), ranks the logo candidates ([HomepageLogoParser]) and downloads
 * them until one is a real raster image (an image content type that also decodes).
 *
 * An image is only taken when it came straight from a URL in the page (or `/favicon.ico`),
 * or when its redirects end on the homepage's own registrable domain — so a homepage can't
 * bounce the request to arbitrary third-party hosts.
 *
 * [isAllowedUrl] and [publicNetworkOnly] exist for tests with a local server; production
 * code uses the defaults.
 */
class HomepageLogoResolver(
    baseClient: OkHttpClient,
    private val imageSize: (ByteArray) -> Pair<Int, Int>? = ::decodeBounds,
    private val isAllowedUrl: (HttpUrl) -> Boolean = PublicAddressPolicy::isAllowedUrl,
    publicNetworkOnly: Boolean = true,
) : HomepageLogoSource {
    data class Logo(val imageUrl: String, val bytes: ByteArray, val mimeType: String?)

    sealed interface Outcome {
        data class Found(val logo: Logo) : Outcome

        /** The page was read, but none of its candidates is a usable image. Worth caching. */
        data object NothingUsable : Outcome

        /** Homepage not reachable right now (offline, timeout, DNS). Not worth caching on disk. */
        data object Unreachable : Outcome
    }

    private val client: OkHttpClient = baseClient.newBuilder()
        // A system/VPN proxy would hide the real target address from the checks below.
        .proxy(Proxy.NO_PROXY)
        .apply {
            if (publicNetworkOnly) {
                dns(PublicOnlyDns())
                addNetworkInterceptor(PublicAddressInterceptor())
            }
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    /** Resolves the best logo of [homepageUrl]. */
    override suspend fun resolve(homepageUrl: String): Outcome = withContext(Dispatchers.IO) {
        val start = homepageUrl.trim().toHttpUrlOrNull() ?: return@withContext Outcome.NothingUsable
        if (!isAllowedUrl(start)) return@withContext Outcome.NothingUsable
        var pageUrl = start
        val candidates = runCatching { loadPage(start).also { pageUrl = it.first }.second }
            .getOrElse { error ->
                if (error is IOException && error !is BlockedException && error !is NotHtmlException) {
                    // Homepage unreachable: its /favicon.ico is on the same host, don't bother.
                    return@withContext Outcome.Unreachable
                }
                (error as? NotHtmlException)?.finalUrl?.let {
                    pageUrl = it
                    HomepageLogoParser.faviconOnly(it)
                } ?: emptyList()
            }
        val homeDomains = setOfNotNull(registrableDomain(start), registrableDomain(pageUrl))
        var best: Logo? = null
        var bestSide = 0
        var downloads = 0
        for (candidate in candidates) {
            if (downloads >= MAX_IMAGE_DOWNLOADS) break
            downloads++
            val logo = runCatching { download(candidate.url, homeDomains) }.getOrNull() ?: continue
            val side = usableSide(logo) ?: continue
            if (side >= GOOD_ENOUGH_SIDE_PX) return@withContext Outcome.Found(logo)
            if (side > bestSide) {
                best = logo
                bestSide = side
            }
        }
        best?.let { Outcome.Found(it) } ?: Outcome.NothingUsable
    }

    /** Downloads an image URL found earlier (e.g. from the cache) with the same rules. */
    override suspend fun downloadImage(imageUrl: String): Logo? = withContext(Dispatchers.IO) {
        val url = imageUrl.toHttpUrlOrNull() ?: return@withContext null
        if (!isAllowedUrl(url)) return@withContext null
        val logo = runCatching { download(url, setOfNotNull(registrableDomain(url))) }.getOrNull()
            ?: return@withContext null
        logo.takeIf { usableSide(logo) != null }
    }

    /** Shorter side of a decodable image within [MIN_SIDE_PX]..[MAX_SIDE_PX], else null. */
    private fun usableSide(logo: Logo): Int? {
        val (w, h) = imageSize(logo.bytes) ?: return null
        if (maxOf(w, h) > MAX_SIDE_PX) return null
        return minOf(w, h).takeIf { it >= MIN_SIDE_PX }
    }

    private fun loadPage(url: HttpUrl): Pair<HttpUrl, List<HomepageLogoParser.Candidate>> {
        val (finalUrl, response) = execute(url, accept = "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
        response.use {
            val type = it.body.contentType()
            val isHtml = type == null || type.subtype.contains("html", ignoreCase = true)
            if (!it.isSuccessful || !isHtml) throw NotHtmlException(finalUrl)
            val bytes = readCapped(it, MAX_HTML_BYTES, failWhenLarger = false) ?: ByteArray(0)
            val charset = type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
            val html = String(bytes, charset)
            return finalUrl to HomepageLogoParser.candidates(html, finalUrl)
        }
    }

    private fun download(url: HttpUrl, homeDomains: Set<String>): Logo? {
        val (finalUrl, response) = execute(url, accept = "image/png,image/webp,image/jpeg,image/*;q=0.8")
        response.use {
            if (finalUrl != url && !redirectTargetAllowed(url, finalUrl, homeDomains)) return null
            if (!it.isSuccessful) return null
            val type = it.body.contentType() ?: return null
            // Only images, and not SVG (no decoder here; and it may carry scripts).
            if (type.type != "image" || type.subtype.contains("svg")) return null
            val declared = it.body.contentLength()
            if (declared > MAX_IMAGE_BYTES) return null
            val bytes = readCapped(it, MAX_IMAGE_BYTES, failWhenLarger = true) ?: return null
            return Logo(finalUrl.toString(), bytes, "${type.type}/${type.subtype}")
        }
    }

    /** Follows up to [MAX_REDIRECTS] redirects by hand so every hop is re-checked. */
    private fun execute(start: HttpUrl, accept: String): Pair<HttpUrl, Response> {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!isAllowedUrl(url)) throw BlockedException()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", accept)
                .get()
                .build()
            val response = client.newCall(request).execute()
            if (!response.isRedirect) return url to response
            val location = response.header("Location")
            response.close()
            url = location?.let(url::resolve) ?: throw IOException("Redirect without location")
        }
        throw IOException("Too many redirects")
    }

    private fun readCapped(response: Response, limit: Long, failWhenLarger: Boolean): ByteArray? {
        val source = response.body.source()
        val buffer = Buffer()
        while (buffer.size <= limit) {
            if (source.read(buffer, READ_CHUNK) == -1L) return buffer.readByteArray()
        }
        if (failWhenLarger) return null
        return buffer.readByteArray(limit)
    }

    private class BlockedException : IOException("Blocked URL")
    private class NotHtmlException(val finalUrl: HttpUrl) : IOException("Not an HTML page")

    companion object {
        const val MAX_HTML_BYTES = 512L * 1024
        const val MAX_IMAGE_BYTES = 1024L * 1024
        const val MAX_REDIRECTS = 3
        const val MAX_IMAGE_DOWNLOADS = 4
        const val MIN_SIDE_PX = 16
        const val MAX_SIDE_PX = 2048
        const val GOOD_ENOUGH_SIDE_PX = 96
        private const val READ_CHUNK = 8L * 1024
        private const val USER_AGENT = "RadioWave/1.0"

        /**
         * A redirected image counts only if it stays on the host it was requested from or
         * ends on the homepage's registrable domain (e.g. `www.radio.de` → `cdn.radio.de`).
         */
        internal fun redirectTargetAllowed(requested: HttpUrl, final: HttpUrl, homeDomains: Set<String>): Boolean {
            if (final.host == requested.host) return true
            val domain = registrableDomain(final) ?: return false
            return domain in homeDomains
        }

        /**
         * eTLD+1 via OkHttp's public-suffix list. Without the list (or for IP literals) a
         * stricter fallback: the last two labels, or the whole host for `co.uk`-like suffixes.
         */
        internal fun registrableDomain(url: HttpUrl): String? {
            runCatching { url.topPrivateDomain() }.getOrNull()?.let { return it }
            val host = url.host.takeIf { it.isNotEmpty() } ?: return null
            if (host.contains(':') || host.all { it.isDigit() || it == '.' }) return host
            val labels = host.split('.')
            if (labels.size <= 2) return host
            val twoLabels = labels.takeLast(2)
            // "co.uk", "com.au", …: two short labels — keep the full host rather than guess.
            return if (twoLabels[0].length <= 3 && twoLabels[1].length == 2) host else twoLabels.joinToString(".")
        }

        private fun decodeBounds(bytes: ByteArray): Pair<Int, Int>? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
        }
    }
}
