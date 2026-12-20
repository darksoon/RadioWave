// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.EpisodeDownload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadFilesTest {

    @get:Rule val tmp = TemporaryFolder()

    private val files by lazy { DownloadFiles(File(tmp.root, "podcast_downloads")).also { it.ensureDirectory() } }

    private fun episode(download: EpisodeDownload = EpisodeDownload.NONE) = Episode(
        id = 7, podcastId = 1, guid = "g", title = "t", description = null,
        audioUrl = "https://cdn.example.com/ep7.mp3", mimeType = "audio/mpeg",
        publishedAtMs = null, durationMs = null, artworkUrl = null, download = download,
    )

    private fun completed(name: String) = EpisodeDownload(DownloadStatus.COMPLETED, 3, 3, name)

    @Test fun `plays the downloaded file when it is complete and on disk`() {
        File(files.directory, "7.mp3").writeBytes(byteArrayOf(1, 2, 3))
        val selection = EpisodeSource.select(episode(completed("7.mp3")), files)
        assertTrue(selection.isLocal)
        assertTrue(EpisodeSource.isLocalUri(selection.uri))
        assertTrue(EpisodeSource.localFileExists(selection.uri))
        assertEquals(File(files.directory, "7.mp3").canonicalFile, File(java.net.URI(selection.uri)).canonicalFile)
    }

    @Test fun `streams when there is no usable local file`() {
        val stream = "https://cdn.example.com/ep7.mp3"
        // Never downloaded.
        assertEquals(EpisodeSource.Selection(stream, false), EpisodeSource.select(episode(), files))
        // Still downloading: the partial file is not played.
        files.partFile(7, 1).writeBytes(byteArrayOf(1))
        assertFalse(EpisodeSource.select(episode(EpisodeDownload(DownloadStatus.DOWNLOADING, 1, 10)), files).isLocal)
        // Marked complete but the file vanished (cleared by the user, restored backup …).
        assertEquals(EpisodeSource.Selection(stream, false), EpisodeSource.select(episode(completed("7.mp3")), files))
        // Empty file.
        File(files.directory, "7.mp3").createNewFile()
        assertFalse(EpisodeSource.select(episode(completed("7.mp3")), files).isLocal)
        assertFalse(EpisodeSource.isLocalUri(stream))
        assertFalse(EpisodeSource.localFileExists(stream))
    }

    @Test fun `stored names can never point outside the folder`() {
        listOf("../7.mp3", "/etc/passwd", "7.mp3/../../x", "7", "abc.mp3", "7.toolongext", "").forEach {
            assertNull("'$it' must be rejected", files.file(it))
        }
        assertEquals(File(files.directory, "7.mp3"), files.file("7.mp3"))
    }

    @Test fun `file extension from mime type or address`() {
        assertEquals("7.mp3", files.finalFileName(7, "https://x/a", "audio/mpeg"))
        assertEquals("7.m4a", files.finalFileName(7, "https://x/a.mp3", "audio/x-m4a"))
        assertEquals("7.ogg", files.finalFileName(7, "https://x/a.OGG?dl=1", null))
        assertEquals("7.audio", files.finalFileName(7, "https://x/download?id=5", null))
        assertEquals("7.audio", files.finalFileName(7, "https://x/a.part", null))
        assertEquals("7.audio", files.finalFileName(7, "https://x/a.mp3%2F..%2Fevil", null))
    }

    @Test fun `delete, delete all, orphans and used space`() {
        File(files.directory, "1.mp3").writeBytes(ByteArray(10))
        files.partFile(1, 100).writeBytes(ByteArray(5))
        File(files.directory, "2.mp3").writeBytes(ByteArray(20))
        files.partFile(3, 100).writeBytes(ByteArray(7))
        File(files.directory, "junk.tmp").writeBytes(ByteArray(1))
        assertEquals(43L, files.usedBytes())

        files.delete(1, "1.mp3")
        assertFalse(File(files.directory, "1.mp3").exists())
        assertFalse(files.partFile(1, 100).exists())

        files.deleteOrphans(knownEpisodeIds = setOf(2))
        assertTrue(File(files.directory, "2.mp3").exists())
        assertFalse(files.partFile(3, 100).exists())
        assertFalse(File(files.directory, "junk.tmp").exists())

        files.deleteAll()
        assertEquals(0L, files.usedBytes())
    }

    @Test fun `each job generation has its own part file`() {
        val old = files.partFile(5, 1)
        val new = files.partFile(5, 2)
        assertTrue(old != new)
        old.writeBytes(ByteArray(3))
        new.writeBytes(ByteArray(4))
        files.partFile(6, 1).writeBytes(ByteArray(1))

        files.deleteParts(5, keepGeneration = 2)
        assertFalse(old.exists())
        assertTrue(new.exists())
        assertTrue("other episodes are untouched", files.partFile(6, 1).exists())

        assertEquals(5L, DownloadFiles.episodeIdOf(new.name))
        assertEquals(12L, DownloadFiles.episodeIdOf("12.mp3"))
        assertNull(DownloadFiles.episodeIdOf("junk.tmp"))
        // Part files survive the orphan clean-up while their episode has a download.
        files.deleteOrphans(setOf(5L))
        assertTrue(new.exists())
        assertFalse(files.partFile(6, 1).exists())
    }
}
