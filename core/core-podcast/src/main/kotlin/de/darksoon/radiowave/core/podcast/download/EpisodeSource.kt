// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import de.darksoon.radiowave.core.podcast.model.Episode
import java.io.File

/**
 * Where an episode is played from: the downloaded file when it is complete and still on disk,
 * otherwise the publisher's address. A local file needs no network, so the "Wi-Fi only"
 * playback rule does not apply to it.
 */
object EpisodeSource {

    data class Selection(val uri: String, val isLocal: Boolean)

    fun select(episode: Episode, files: DownloadFiles): Selection = select(episode, files.completedFile(episode.download))

    fun select(episode: Episode, localFile: File?): Selection =
        if (localFile != null) {
            Selection(uri = localFile.toURI().toString(), isLocal = true)
        } else {
            Selection(uri = episode.audioUrl, isLocal = false)
        }

    fun isLocalUri(uri: String?): Boolean = uri?.startsWith("file:", ignoreCase = true) == true

    /** Whether the file behind a `file:` URI built by [select] still exists. */
    fun localFileExists(uri: String?): Boolean {
        if (!isLocalUri(uri)) return false
        return runCatching { File(java.net.URI(uri)).isFile }.getOrDefault(false)
    }
}
