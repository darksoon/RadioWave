// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.update

import de.darksoon.radiowave.core.model.update.AppVersion
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/** Reads which version is the latest release. Only the number is used, nothing is downloaded. */
internal class GitHubReleases(
    client: OkHttpClient,
    private val url: String = LATEST_RELEASE_API,
) {
    // Fixed address: an answer that points somewhere else is not followed.
    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    /** Null when there is no usable answer. */
    suspend fun latest(): AppVersion? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "RadioWave/1.0")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val source = response.body.source()
                if (source.request(MAX_ANSWER_BYTES + 1)) return@use null
                parse(source.buffer.readUtf8())
            }
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        private const val LATEST_RELEASE_API = "https://api.github.com/repos/darksoon/RadioWave/releases/latest"
        internal const val MAX_ANSWER_BYTES = 512L * 1024
        private const val CALL_TIMEOUT_S = 15L

        /** Version of a finished release that has an app file; anything else is null. */
        fun parse(answer: String): AppVersion? = runCatching {
            val release = Json.parseToJsonElement(answer).jsonObject
            if (release.flag("draft") || release.flag("prerelease")) return null
            val hasApp = release["assets"]?.jsonArray.orEmpty()
                .any { it.jsonObject.text("name").orEmpty().endsWith(".apk", ignoreCase = true) }
            if (!hasApp) return null
            AppVersion.parse(release.text("tag_name"))?.takeUnless { it.isPreRelease }
        }.getOrNull()

        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull == true
    }
}
