package de.darksoon.radiowave.auto

import de.darksoon.radiowave.auto.PodcastBrowse.Entry
import de.darksoon.radiowave.auto.PodcastBrowse.ResumeTarget
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.EpisodeDownload
import de.darksoon.radiowave.core.podcast.model.Podcast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastBrowseTest {

    private fun podcast(id: Long, title: String) = Podcast(
        id = id, feedUrl = "https://example.com/$id.xml", title = title, author = null,
        description = null, artworkUrl = null, websiteUrl = null, lastRefreshedAtMs = null,
    )

    private fun episode(
        id: Long,
        positionMs: Long = 0,
        played: Boolean = false,
        audioUrl: String = "https://cdn.example.com/$id.mp3",
        download: EpisodeDownload = EpisodeDownload.NONE,
    ) = Episode(
        id = id, podcastId = 1, guid = "g$id", title = "Episode $id", description = null,
        audioUrl = audioUrl, mimeType = "audio/mpeg", publishedAtMs = id, durationMs = 3_600_000,
        artworkUrl = null, positionMs = positionMs, played = played, download = download,
    )

    @Test fun `podcasts node only with subscriptions`() {
        assertFalse(PodcastBrowse.showInRoot(emptyList()))
        assertTrue(PodcastBrowse.showInRoot(listOf(podcast(1, "A"))))
    }

    @Test fun `continue listening first, then podcasts sorted by title`() {
        val podcasts = listOf(podcast(1, "zebra talk"), podcast(2, "Apfel"), podcast(3, "mittag"))

        val withProgress = PodcastBrowse.podcastsEntries(podcasts, listOf(episode(9, positionMs = 1)), maxChildren = 50)
        assertEquals(
            listOf(Entry.ContinueListening, Entry.Show(podcasts[1]), Entry.Show(podcasts[2]), Entry.Show(podcasts[0])),
            withProgress,
        )

        val without = PodcastBrowse.podcastsEntries(podcasts, emptyList(), maxChildren = 2)
        assertEquals(listOf(Entry.Show(podcasts[1]), Entry.Show(podcasts[2])), without)
    }

    @Test fun `up next comes after continue listening and only when something is lined up`() {
        val podcasts = listOf(podcast(1, "A"))
        assertEquals(
            listOf(Entry.ContinueListening, Entry.UpNext, Entry.Show(podcasts[0])),
            PodcastBrowse.podcastsEntries(podcasts, listOf(episode(9, positionMs = 1)), maxChildren = 50, hasQueue = true),
        )
        assertEquals(listOf(Entry.Show(podcasts[0])), PodcastBrowse.podcastsEntries(podcasts, emptyList(), maxChildren = 50))
        // Not mistaken for a podcast or an episode.
        assertNull(PodcastBrowse.parsePodcastId(PodcastBrowse.QUEUE_ID))
        assertNull(PodcastBrowse.parseEpisodeId(PodcastBrowse.QUEUE_ID))
    }

    @Test fun `continue listening holds only started, unfinished, playable episodes`() {
        val episodes = listOf(
            episode(1, positionMs = 5_000),
            episode(2, positionMs = 0),
            episode(3, positionMs = 5_000, played = true),
            episode(4, positionMs = 5_000, audioUrl = "file:///sdcard/x.mp3"),
            episode(5, positionMs = 7_000),
        )
        assertEquals(listOf(1L, 5L), PodcastBrowse.continueEpisodes(episodes, maxChildren = 50).map { it.id })
        assertEquals(listOf(1L), PodcastBrowse.continueEpisodes(episodes, maxChildren = 1).map { it.id })
    }

    @Test fun `episode lists keep finished episodes but never unplayable ones`() {
        val downloaded = EpisodeDownload(DownloadStatus.COMPLETED, 10, 10, "4.mp3")
        val episodes = listOf(
            episode(1),
            episode(2, played = true),
            episode(3, audioUrl = "content://evil/x"),
            // Local file only: playable although the feed address is odd.
            episode(4, audioUrl = "ftp://old.example.com/4.mp3", download = downloaded),
        )
        assertEquals(listOf(1L, 2L, 4L), PodcastBrowse.episodes(episodes, maxChildren = 50).map { it.id })
    }

    @Test fun `media ids round trip and reject foreign ids`() {
        assertEquals(12L, PodcastBrowse.parsePodcastId(PodcastBrowse.podcastMediaId(12)))
        assertEquals(34L, PodcastBrowse.parseEpisodeId(PodcastBrowse.episodeMediaId(34)))
        // The episode prefix must not be mistaken for a podcast and vice versa.
        assertNull(PodcastBrowse.parsePodcastId(PodcastBrowse.episodeMediaId(34)))
        assertNull(PodcastBrowse.parseEpisodeId(PodcastBrowse.podcastMediaId(12)))
        listOf(null, "", "station:abc", "podcast:", "podcast:x", "podcast:-1", "podcast:0", "podcast_episode:1.5", "genre:podcast:1")
            .forEach {
                assertNull("$it", PodcastBrowse.parseEpisodeId(it))
                if (it != null) assertNull("$it", PodcastBrowse.parsePodcastId(it))
            }
        // Fixed ids of the branch are not podcasts.
        assertNull(PodcastBrowse.parsePodcastId(PodcastBrowse.CONTINUE_ID))
        assertNull(PodcastBrowse.parsePodcastId(PodcastBrowse.PODCASTS_ID))
    }

    @Test fun `resume continues the episode only when the podcast player was used last`() {
        val started = episode(7, positionMs = 60_000)
        assertEquals(ResumeTarget.EpisodeTarget(7), PodcastBrowse.resumeTarget(PlaybackSource.PODCAST, started))
        // Never started is fine too: it starts from the beginning.
        assertEquals(ResumeTarget.EpisodeTarget(8), PodcastBrowse.resumeTarget(PlaybackSource.PODCAST, episode(8)))

        assertEquals(ResumeTarget.Radio, PodcastBrowse.resumeTarget(PlaybackSource.RADIO, started))
        assertEquals(ResumeTarget.Radio, PodcastBrowse.resumeTarget(null, started))
        // Episode deleted (podcast unfollowed), finished, or with an address we never play.
        assertEquals(ResumeTarget.Radio, PodcastBrowse.resumeTarget(PlaybackSource.PODCAST, null))
        assertEquals(ResumeTarget.Radio, PodcastBrowse.resumeTarget(PlaybackSource.PODCAST, episode(9, played = true)))
        assertEquals(
            ResumeTarget.Radio,
            PodcastBrowse.resumeTarget(PlaybackSource.PODCAST, episode(10, audioUrl = "javascript:alert(1)")),
        )
    }
}
