// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Loads one episode file into a `.part` file, continuing a previous partial download when the
 * server supports ranges and the file did not change. "Did not change" is proven by `If-Range`
 * with the stored ETag/Last-Modified, or — for servers that send neither — by the total size in
 * `Content-Range` matching the size stored on the first run. Anything else starts from zero;
 * a server that ignores the range simply sends the whole file again.
 */
class EpisodeDownloader(
    private val client: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = DownloadPolicy.MAX_FILE_BYTES,
) {

    sealed interface Result {
        data class Success(val size: Long) : Result
        data class Failed(val error: DownloadError, val httpCode: Int? = null) : Result
    }

    suspend fun download(
        url: String,
        partFile: File,
        validator: String?,
        /** Size of the whole file as stored by an earlier run, or null if unknown. */
        expectedTotal: Long?,
        usableSpace: () -> Long,
        /** Bytes on disk, total size if known, validator for a later resume. */
        listener: suspend (downloadedBytes: Long, totalBytes: Long?, validator: String?) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        // Without a validator only a known total size lets us check the file is unchanged.
        val canResume = validator != null || expectedTotal != null
        val existing = if (canResume && partFile.isFile) partFile.length() else 0L
        if (existing == 0L) partFile.delete()
        val request = try {
            Request.Builder()
                .url(url)
                // Identity: byte offsets must refer to the file, not a compressed stream.
                .header("Accept-Encoding", "identity")
                .apply {
                    if (existing > 0L) {
                        header("Range", "bytes=$existing-")
                        validator?.let { header("If-Range", it) }
                    }
                }
                .build()
        } catch (e: IllegalArgumentException) {
            return@withContext Result.Failed(DownloadError.NOT_DOWNLOADABLE)
        }
        try {
            client.newCall(request).execute().use { response -> handle(response, partFile, existing, expectedTotal, usableSpace, listener) }
        } catch (e: IOException) {
            Result.Failed(if (isOutOfSpace(e)) DownloadError.NO_SPACE else DownloadError.NETWORK)
        }
    }

    private suspend fun handle(
        response: Response,
        partFile: File,
        existing: Long,
        expectedTotal: Long?,
        usableSpace: () -> Long,
        listener: suspend (Long, Long?, String?) -> Unit,
    ): Result {
        val code = response.code
        if (code == 416) {
            // The stored part no longer matches the file: start over on the next attempt.
            partFile.delete()
            return Result.Failed(DownloadError.NETWORK, code)
        }
        if (!response.isSuccessful) {
            val retryable = code == 408 || code == 429 || code >= 500
            return Result.Failed(if (retryable) DownloadError.NETWORK else DownloadError.HTTP, code)
        }
        if (!isAcceptedContentType(response.header("Content-Type"))) {
            return Result.Failed(DownloadError.NOT_AUDIO, code)
        }
        val contentRange = response.header("Content-Range")
        val rangeTotal = totalFromContentRange(contentRange)
        // The whole file must still be the one the part belongs to (same size; with a
        // validator the server already confirmed it through If-Range).
        val sameFile = expectedTotal == null || rangeTotal == expectedTotal
        val resumed = code == 206 && existing > 0L && rangeStart(contentRange) == existing && sameFile
        if (code == 206 && !resumed) {
            // A range we did not ask for: never mix it into the file, start over next time.
            partFile.delete()
            return Result.Failed(DownloadError.NETWORK, code)
        }
        val offset = if (resumed) existing else 0L
        val bodyLength = response.body.contentLength().takeIf { it >= 0L }
        val total = when {
            resumed -> totalFromContentRange(response.header("Content-Range")) ?: bodyLength?.plus(offset)
            else -> bodyLength
        }
        if (total != null && total > maxBytes) return Result.Failed(DownloadError.TOO_LARGE, code)
        if (!DownloadPolicy.hasRoomFor(total?.minus(offset), usableSpace())) return Result.Failed(DownloadError.NO_SPACE, code)
        val newValidator = validatorOf(response)

        var downloaded = offset
        var lastReport = 0L
        FileOutputStream(partFile, resumed).use { out ->
            response.body.byteStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    downloaded += read
                    if (downloaded > maxBytes) {
                        partFile.delete()
                        return Result.Failed(DownloadError.TOO_LARGE, code)
                    }
                    out.write(buffer, 0, read)
                    val now = clock()
                    if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                        lastReport = now
                        listener(downloaded, total, newValidator)
                    }
                }
            }
        }
        if (total != null && downloaded < total) return Result.Failed(DownloadError.NETWORK, code)
        if (downloaded == 0L) return Result.Failed(DownloadError.NOT_AUDIO, code)
        listener(downloaded, total ?: downloaded, newValidator)
        return Result.Success(downloaded)
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 750L

        private val ACCEPTED_TYPES = setOf("video/mp4", "application/octet-stream", "binary/octet-stream", "application/ogg")

        /**
         * Audio (or what podcast hosts send audio as). A missing type is accepted; HTML pages,
         * JSON errors, images and the like are not.
         */
        internal fun isAcceptedContentType(header: String?): Boolean {
            val type = header?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return type.isEmpty() || type.startsWith("audio/") || type in ACCEPTED_TYPES
        }

        /** Strong ETag, else Last-Modified; weak ETags are not allowed in If-Range. */
        internal fun validatorOf(response: Response): String? {
            val etag = response.header("ETag")?.trim()
            if (!etag.isNullOrEmpty() && !etag.startsWith("W/")) return etag
            return response.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
        }

        /** "bytes 100-999/1000" → 100. */
        internal fun rangeStart(contentRange: String?): Long? =
            contentRange?.trim()?.removePrefix("bytes")?.trim()?.substringBefore('-')?.trim()?.toLongOrNull()

        /** "bytes 100-999/1000" → 1000; "*" → null. */
        internal fun totalFromContentRange(contentRange: String?): Long? =
            contentRange?.substringAfterLast('/', missingDelimiterValue = "")?.trim()?.toLongOrNull()

        private fun isOutOfSpace(e: IOException): Boolean =
            e.message?.contains("ENOSPC") == true || e.message?.contains("No space left", ignoreCase = true) == true
    }
}
