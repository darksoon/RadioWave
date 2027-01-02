// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.backup.BackupReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

internal sealed interface SyncAnswer {
    class Block(val bytes: ByteArray, val version: Long) : SyncAnswer

    /** The version asked about is still the newest. */
    data object NotModified : SyncAnswer
    data class Stored(val version: Long) : SyncAnswer

    /** Somebody else was faster. */
    data object Conflict : SyncAnswer

    /** No such box, or not with this secret. */
    data object Missing : SyncAnswer
    data object TooLarge : SyncAnswer

    /** Enough for today. */
    data object Busy : SyncAnswer
    data object Failed : SyncAnswer
}

/** Talks to functions/sync.js of the website. Sends nothing but box id, token and encrypted blocks. */
internal class SyncServer(client: OkHttpClient, private val url: String = URL) {

    // The secret parts are in headers: never pass them on to wherever a redirect points.
    private val client = client.newBuilder()
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun load(secret: SyncSecret, known: Long?): SyncAnswer =
        call(request(secret).apply { if (known != null) header("If-None-Match", "\"$known\"") }.get()) { response ->
            when (response.code) {
                200 -> {
                    val version = response.header("ETag")?.removePrefix("W/")?.trim('"')?.toLongOrNull()
                    val text = BackupReader.readBounded(response.body.byteStream(), MAX_CHARS)
                    val bytes = text?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                    if (version == null || version < 1 || bytes == null) SyncAnswer.Failed else SyncAnswer.Block(bytes, version)
                }
                304 -> if (known != null) SyncAnswer.NotModified else SyncAnswer.Failed
                else -> other(response)
            }
        }

    /** Stores [block] as version [replaces] + 1; 0 creates the box. */
    suspend fun store(secret: SyncSecret, block: ByteArray, replaces: Long): SyncAnswer {
        if (!fits(block)) return SyncAnswer.TooLarge
        val text = Base64.getEncoder().encode(block)
        val request = request(secret).header("If-Match", "\"$replaces\"").put(text.toRequestBody(TEXT))
        return call(request) { response -> if (response.code == 200) SyncAnswer.Stored(replaces + 1) else other(response) }
    }

    suspend fun delete(secret: SyncSecret): SyncAnswer =
        call(request(secret).delete()) { response -> if (response.code == 204) SyncAnswer.Missing else other(response) }

    private fun other(response: Response): SyncAnswer = when (response.code) {
        404 -> if (response.header(SERVER_HEADER) != null) SyncAnswer.Missing else SyncAnswer.Failed
        412 -> SyncAnswer.Conflict
        413 -> SyncAnswer.TooLarge
        // Without our header it is the brake for too many requests in a few seconds: soon over.
        429 -> if (response.header(SERVER_HEADER) != null) SyncAnswer.Busy else SyncAnswer.Failed
        else -> SyncAnswer.Failed
    }

    private fun request(secret: SyncSecret) = Request.Builder().url(url)
        .header("X-Sync-Box", secret.boxId)
        .header("Authorization", "Bearer ${secret.authToken}")
        // No app version and no device: the server has no use for it.
        .header("User-Agent", "RadioWave")

    private suspend fun call(request: Request.Builder, read: (Response) -> SyncAnswer): SyncAnswer = runInterruptible(Dispatchers.IO) {
        try {
            client.newCall(request.build()).execute().use(read)
        } catch (_: IOException) {
            SyncAnswer.Failed
        }
    }

    internal companion object {
        const val URL = "https://radiowave.sven-neurath.de/sync"

        /** Same as MAX_CHARS of the server. */
        const val MAX_CHARS = 1_000_000

        fun fits(block: ByteArray): Boolean = (block.size + 2) / 3 * 4 <= MAX_CHARS

        /** On every answer of sync.js. A 404 without it is some other page and must not end the sync. */
        const val SERVER_HEADER = "X-Sync"
        private val TEXT = "text/plain".toMediaType()
    }
}
