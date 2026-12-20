// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import de.darksoon.radiowave.core.podcast.chapters.ChapterCodec
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.feed.ParsedEpisode

/**
 * Merges freshly parsed episodes into the stored ones of one podcast.
 *
 * Identity is the guid (or the enclosure URL when the feed has none). A known episode keeps
 * its row id — and with it the listening progress in `episode_state` — and only gets its
 * metadata refreshed. As a second line of defence an episode whose guid changed but whose
 * audio URL is already stored (publishers switching their guid scheme) is treated as the same
 * episode instead of showing up twice. Episodes that vanished from the feed are kept (the
 * listener may be in the middle of one).
 */
object EpisodeMerger {

    data class Result(
        val inserts: List<EpisodeEntity>,
        val updates: List<EpisodeEntity>,
    )

    fun merge(podcastId: Long, existing: List<EpisodeEntity>, parsed: List<ParsedEpisode>): Result {
        val byGuid = existing.associateBy { it.guid }
        val byAudioUrl = existing.associateBy { it.audioUrl }
        val seenIds = HashSet<Long>()
        val seenGuids = HashSet<String>()
        val inserts = ArrayList<EpisodeEntity>()
        val updates = ArrayList<EpisodeEntity>()

        val parsedGuids = parsed.mapTo(HashSet()) { it.guid }
        parsed.forEach { episode ->
            if (!seenGuids.add(episode.guid)) return@forEach
            // Audio-URL fallback only for a stored episode whose guid is gone from the feed;
            // two live episodes that happen to share a file URL stay separate.
            val match = byGuid[episode.guid]
                ?: byAudioUrl[episode.audioUrl]?.takeIf { it.guid !in parsedGuids }
            if (match != null) {
                if (!seenIds.add(match.id)) return@forEach
                val updated = match.copy(
                    // Keep the stored guid: it is the unique key the row is known by.
                    title = episode.title,
                    description = episode.description,
                    audioUrl = episode.audioUrl,
                    mimeType = episode.mimeType,
                    publishedAtMs = episode.publishedAtMs ?: match.publishedAtMs,
                    durationMs = episode.durationMs ?: match.durationMs,
                    artworkUrl = episode.artworkUrl,
                    chapters = ChapterCodec.encode(episode.chapters),
                    chaptersUrl = episode.chaptersUrl,
                )
                if (updated != match) updates += updated
            } else {
                inserts += EpisodeEntity(
                    podcastId = podcastId,
                    guid = episode.guid,
                    title = episode.title,
                    description = episode.description,
                    audioUrl = episode.audioUrl,
                    mimeType = episode.mimeType,
                    publishedAtMs = episode.publishedAtMs,
                    durationMs = episode.durationMs,
                    artworkUrl = episode.artworkUrl,
                    chapters = ChapterCodec.encode(episode.chapters),
                    chaptersUrl = episode.chaptersUrl,
                )
            }
        }
        return Result(inserts = inserts, updates = updates)
    }
}
