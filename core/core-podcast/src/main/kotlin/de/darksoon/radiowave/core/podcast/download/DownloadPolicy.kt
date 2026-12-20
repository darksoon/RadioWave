// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import androidx.work.NetworkType
import java.util.Locale

/** Why a download failed; stored as its name in `episode_downloads.error`. */
enum class DownloadError {
    /** No connection, timeout, connection reset — retried automatically. */
    NETWORK,

    /** The server answered with an error status. */
    HTTP,

    /** The server sent a web page instead of audio (paywall, error page). */
    NOT_AUDIO,

    /** Larger than [DownloadPolicy.MAX_FILE_BYTES] (or an endless live stream). */
    TOO_LARGE,

    /** Not enough free space on the device. */
    NO_SPACE,

    /** HLS playlists and non-http(s) addresses can't be saved as one file. */
    NOT_DOWNLOADABLE,
    ;

    companion object {
        fun parse(raw: String?): DownloadError? = entries.firstOrNull { it.name == raw }
    }
}

/**
 * Rules for episode downloads, free of Android state so they can be tested directly.
 *
 * "Wi-Fi only" means an unmetered connection, the same notion Android uses for large
 * transfers: a phone's mobile hotspot counts as metered and is not used.
 */
object DownloadPolicy {

    /** Upper bound for one episode: protects against endless streams posing as episodes. */
    const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024

    /** Space that stays free on the device after a download. */
    const val FREE_SPACE_RESERVE_BYTES = 200L * 1024 * 1024

    /** Automatic retries of a download that failed with a network error. */
    const val MAX_ATTEMPTS = 6

    /**
     * Upper bound for runs of one job (WorkManager counts retries and runs the system stopped at
     * its ~10 minute job limit). Each run continues the partial file, so this only ends
     * downloads that make no real progress for many hours.
     */
    const val MAX_RUNS = 40

    private const val HLS_MIME = "application/x-mpegurl"

    enum class Connection { NONE, UNMETERED, METERED }

    fun requiredNetworkType(allowMobileData: Boolean): NetworkType =
        if (allowMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED

    /** Whether a download may run on [connection] right now. */
    fun mayDownloadOn(connection: Connection, allowMobileData: Boolean): Boolean = when (connection) {
        Connection.NONE -> false
        Connection.UNMETERED -> true
        Connection.METERED -> allowMobileData
    }

    fun isDownloadable(audioUrl: String, mimeType: String?): Boolean {
        val scheme = audioUrl.substringBefore("://", missingDelimiterValue = "").lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return false
        if (mimeType?.lowercase(Locale.ROOT) in setOf(HLS_MIME, "application/vnd.apple.mpegurl")) return false
        val path = audioUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return !path.endsWith(".m3u8")
    }

    /** [remainingBytes] (unknown: null) still fit with [FREE_SPACE_RESERVE_BYTES] left over. */
    fun hasRoomFor(remainingBytes: Long?, usableBytes: Long): Boolean {
        if (remainingBytes == null) return usableBytes > FREE_SPACE_RESERVE_BYTES
        return remainingBytes + FREE_SPACE_RESERVE_BYTES <= usableBytes
    }

    /** A network error is retried a few times; every other failure is final. */
    fun shouldRetry(error: DownloadError, attempt: Int): Boolean =
        error == DownloadError.NETWORK && attempt + 1 < MAX_ATTEMPTS
}
