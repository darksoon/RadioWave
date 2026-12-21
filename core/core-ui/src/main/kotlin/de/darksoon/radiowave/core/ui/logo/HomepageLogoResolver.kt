// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import android.graphics.BitmapFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/**
 * Network side of the homepage logo fallback: loads the station homepage (capped size,
 * timeouts, at most [MAX_REDIRECTS] redirects, public addresses only — see
 * [PublicAddressPolicy]), ranks the logo candidates ([HomepageLogoParser]) and downloads
 * them until one is a real raster image (an image content type that also decodes).
 */
class HomepageLogoResolver(
    baseClient: OkHttpClient,
    private val imageSize: (ByteArray) -> Pair<Int, Int>? = ::decodeBounds,
) {
    data class Logo(val imageUrl: String, val bytes: ByteArray, val mimeType: String?)

    sealed interface Outcome {
        data class Found(val logo: Logo) : Outcome

        /** The page was read, but none of its candidates is a usable image. Worth caching. */
        data object NothingUsable : Outcome

        /** Homepage not reachable right now (offline, timeout, DNS). Not worth caching on disk. */
        data object Unreachable : Outcome
    }

    private val client: OkHttpClient = baseClient.newBuilder()
        .dns(PublicOnlyDns())
        .addNetworkInterceptor(PublicAddressInterceptor())
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    /** Resolves the best logo of [homepageUrl]. */
    suspend fun resolve(homepageUrl: String): Outcome = withContext(Dispatchers.IO) {
        val start = homepageUrl.trim().toHttpUrlOrNull() ?: return@withContext Outcome.NothingUsable
        if (!PublicAddressPolicy.isAllowedUrl(start)) return@withContext Outcome.NothingUsable
        val candidates = runCatching { loadPage(start) }
            .getOrElse { error ->
                if (error is IOException && error !is BlockedException && error !is NotHtmlException) {
                    // Homepage unreachable: its /favicon.ico is on the same host, don't bother.
                    return@withContext Outcome.Unreachable
                }
                (error as? NotHtmlException)?.finalUrl?.let(HomepageLogoParser::faviconOnly) ?: emptyList()
            }
        var best: Logo? = null
        var bestSide = 0
        var downloads = 0
        for (candidate in candidates) {
            if (downloads >= MAX_IMAGE_DOWNLOADS) break
            downloads++
            val logo = runCatching { download(candidate.url) }.getOrNull() ?: continue
            val (w, h) = imageSize(logo.bytes) ?: continue
            val side = minOf(w, h)
            if (side < MIN_SIDE_PX) continue
            if (side >= GOOD_ENOUGH_SIDE_PX) return@withContext Outcome.Found(logo)
            if (side > bestSide) {
                best = logo
                bestSide = side
            }
        }
        best?.let { Outcome.Found(it) } ?: Outcome.NothingUsable
    }

    /** Downloads an image URL found earlier (e.g. from the cache) with the same rules. */
    suspend fun downloadImage(imageUrl: String): Logo? = withContext(Dispatchers.IO) {
        val url = imageUrl.toHttpUrlOrNull() ?: return@withContext null
        val logo = runCatching { download(url) }.getOrNull() ?: return@withContext null
        val (w, h) = imageSize(logo.bytes) ?: return@withContext null
        logo.takeIf { minOf(w, h) >= MIN_SIDE_PX }
    }

    private fun loadPage(url: HttpUrl): List<HomepageLogoParser.Candidate> {
        val (finalUrl, response) = execute(url, accept = "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
        response.use {
            val type = it.body.contentType()
            val isHtml = type == null || type.subtype.contains("html", ignoreCase = true)
            if (!it.isSuccessful || !isHtml) throw NotHtmlException(finalUrl)
            val bytes = readCapped(it, MAX_HTML_BYTES, failWhenLarger = false) ?: ByteArray(0)
            val charset = type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
            val html = String(bytes, charset)
            return HomepageLogoParser.candidates(html, finalUrl)
        }
    }

    private fun download(url: HttpUrl): Logo? {
        val (finalUrl, response) = execute(url, accept = "image/png,image/webp,image/jpeg,image/*;q=0.8")
        response.use {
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
            if (!PublicAddressPolicy.isAllowedUrl(url)) throw BlockedException()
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
        const val GOOD_ENOUGH_SIDE_PX = 96
        private const val READ_CHUNK = 8L * 1024
        private const val USER_AGENT = "RadioWave/1.0"

        private fun decodeBounds(bytes: ByteArray): Pair<Int, Int>? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
        }
    }
}
