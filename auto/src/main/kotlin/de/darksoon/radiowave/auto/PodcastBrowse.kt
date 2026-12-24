// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.Podcast

/**
 * Shape of the Android Auto "Podcasts" branch and which source a media-button resume plays.
 *
 * Root → "Podcasts" (only with subscriptions) → "Continue listening" (only with started,
 * unfinished episodes), "Up next" (only when something is in it) + one entry per podcast → its
 * newest episodes. Episodes are playable
 * leaves; they play through the podcast player, never through the radio path.
 */
internal object PodcastBrowse {

    const val PODCASTS_ID = "podcasts"
    const val CONTINUE_ID = "podcasts:continue"
    const val QUEUE_ID = "podcasts:queue"
    const val PODCAST_PREFIX = "podcast:"
    const val EPISODE_PREFIX = "podcast_episode:"

    sealed interface Entry {
        data object ContinueListening : Entry
        data object UpNext : Entry
        data class Show(val podcast: Podcast) : Entry
    }

    /** The root lists "Podcasts" only when there is something to open. */
    fun showInRoot(podcasts: List<Podcast>): Boolean = podcasts.isNotEmpty()

    fun podcastsEntries(
        podcasts: List<Podcast>,
        inProgress: List<Episode>,
        maxChildren: Int,
        hasQueue: Boolean = false,
    ): List<Entry> {
        val items = mutableListOf<Entry>()
        if (inProgress.isNotEmpty()) items += Entry.ContinueListening
        if (hasQueue) items += Entry.UpNext
        podcasts.sortedBy { it.title.lowercase() }.mapTo(items) { Entry.Show(it) }
        return items.take(maxChildren)
    }

    /** Playable episodes of a podcast, newest first as given; finished ones stay (to listen again). */
    fun episodes(episodes: List<Episode>, maxChildren: Int): List<Episode> =
        episodes.filter { isPlayable(it) }.take(maxChildren)

    /** "Continue listening": only started and unfinished episodes. */
    fun continueEpisodes(episodes: List<Episode>, maxChildren: Int): List<Episode> =
        episodes.filter { !it.played && it.positionMs > 0L && isPlayable(it) }.take(maxChildren)

    /** A downloaded file or an http(s) stream; anything else is never handed to the player. */
    fun isPlayable(episode: Episode): Boolean =
        episode.download.isDownloaded || PlaybackResumption.isResumableStreamUrl(episode.audioUrl)

    fun podcastMediaId(podcastId: Long): String = "$PODCAST_PREFIX$podcastId"

    fun parsePodcastId(mediaId: String): Long? =
        mediaId.takeIf { it.startsWith(PODCAST_PREFIX) }?.removePrefix(PODCAST_PREFIX)?.toLongOrNull()?.takeIf { it > 0 }

    fun episodeMediaId(episodeId: Long): String = "$EPISODE_PREFIX$episodeId"

    fun parseEpisodeId(mediaId: String?): Long? =
        mediaId?.takeIf { it.startsWith(EPISODE_PREFIX) }?.removePrefix(EPISODE_PREFIX)?.toLongOrNull()?.takeIf { it > 0 }

    /** What a play key (or Android Auto's autoplay on connect) continues. */
    sealed interface ResumeTarget {
        data class EpisodeTarget(val episodeId: Long) : ResumeTarget
        data object Radio : ResumeTarget
    }

    /**
     * The episode when the podcast player was used last and its episode can still play
     * (exists, not finished, file or http(s) stream) — otherwise the radio, as before.
     */
    fun resumeTarget(lastSource: PlaybackSource?, lastEpisode: Episode?): ResumeTarget {
        if (lastSource != PlaybackSource.PODCAST || lastEpisode == null) return ResumeTarget.Radio
        if (lastEpisode.played || !isPlayable(lastEpisode)) return ResumeTarget.Radio
        return ResumeTarget.EpisodeTarget(lastEpisode.id)
    }
}
