// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import de.darksoon.radiowave.core.podcast.model.EpisodeDownload
import java.io.File
import java.util.Locale

/**
 * The download folder (`files/podcast_downloads`, private to the app and separate from every
 * cache, so Android never clears it on its own). Files are named after the episode id only —
 * nothing from the feed ends up in a path.
 */
class DownloadFiles(val directory: File) {

    /** Unfinished file of one job generation: two jobs of one episode never share a file. */
    fun partFile(episodeId: Long, generation: Long): File = File(directory, "$episodeId-$generation$PART_SUFFIX")

    /** Partial files of [episodeId], except the one of [keepGeneration]. */
    fun deleteParts(episodeId: Long, keepGeneration: Long? = null) {
        directory.listFiles()?.forEach { file ->
            val name = file.name
            if (!name.endsWith(PART_SUFFIX) || episodeIdOf(name) != episodeId) return@forEach
            if (keepGeneration != null && name == "$episodeId-$keepGeneration$PART_SUFFIX") return@forEach
            file.delete()
        }
    }

    fun file(fileName: String): File? {
        // Only names this class created: "<id>.<ext>". Never follow anything else.
        if (!fileName.matches(NAME_PATTERN)) return null
        return File(directory, fileName)
    }

    /** The finished file of [download], or null if it isn't complete or vanished from disk. */
    fun completedFile(download: EpisodeDownload): File? {
        if (!download.isDownloaded) return null
        val file = download.fileName?.let(::file) ?: return null
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    fun finalFileName(episodeId: Long, audioUrl: String, mimeType: String?): String =
        "$episodeId.${extensionFor(audioUrl, mimeType)}"

    fun ensureDirectory(): Boolean = directory.isDirectory || directory.mkdirs()

    /** Removes the finished and the partial file of one episode. */
    fun delete(episodeId: Long, fileName: String?) {
        fileName?.let(::file)?.delete()
        deleteParts(episodeId)
    }

    fun deleteAll() {
        directory.listFiles()?.forEach { it.delete() }
    }

    /** Bytes used by finished and partial downloads. */
    fun usedBytes(): Long = directory.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    /** Deletes files no download row refers to (left over after a race or a crash). */
    fun deleteOrphans(knownEpisodeIds: Set<Long>) {
        directory.listFiles()?.forEach { file ->
            val id = episodeIdOf(file.name)
            if (id == null || id !in knownEpisodeIds) file.delete()
        }
    }

    companion object {
        const val DIRECTORY_NAME = "podcast_downloads"
        private const val PART_SUFFIX = ".part"
        private val NAME_PATTERN = Regex("""\d+\.[a-z0-9]{1,5}""")
        private val EXTENSION_PATTERN = Regex("""[a-z0-9]{1,5}""")

        /** "12.mp3" and "12-1700000000000.part" → 12. */
        internal fun episodeIdOf(fileName: String): Long? =
            fileName.substringBefore('.').substringBefore('-').toLongOrNull()

        private val MIME_EXTENSIONS = mapOf(
            "audio/mpeg" to "mp3",
            "audio/mp3" to "mp3",
            "audio/mp4" to "m4a",
            "audio/x-m4a" to "m4a",
            "audio/m4a" to "m4a",
            "audio/aac" to "aac",
            "audio/ogg" to "ogg",
            "audio/opus" to "opus",
            "audio/flac" to "flac",
            "audio/wav" to "wav",
            "audio/x-wav" to "wav",
            "video/mp4" to "mp4",
        )

        internal fun extensionFor(audioUrl: String, mimeType: String?): String {
            MIME_EXTENSIONS[mimeType?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()]?.let { return it }
            val path = audioUrl.substringBefore('?').substringBefore('#')
            val ext = path.substringAfterLast('/').substringAfterLast('.', missingDelimiterValue = "")
                .lowercase(Locale.ROOT)
            // "part" is reserved for unfinished downloads.
            return ext.takeIf { it.matches(EXTENSION_PATTERN) && it != "part" } ?: "audio"
        }
    }
}
