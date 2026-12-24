// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

/** Finished downloads as CleanupCandidate. */
internal const val CLEANUP_QUERY = "SELECT d.episodeId AS episodeId, e.podcastId AS podcastId, e.title AS title, " +
    "p.title AS podcastTitle, e.publishedAtMs AS publishedAtMs, IFNULL(s.positionMs, 0) AS positionMs, " +
    "IFNULL(s.played, 0) AS played, IFNULL(d.totalBytes, d.downloadedBytes) AS bytes, d.automatic AS automatic, " +
    "d.updatedAtMs AS completedAtMs, d.fileName AS fileName, d.generation AS generation, " +
    "EXISTS(SELECT 1 FROM episode_queue q WHERE q.episodeId = d.episodeId) AS queued " +
    "FROM episode_downloads d JOIN episodes e ON e.id = d.episodeId JOIN podcasts p ON p.id = e.podcastId " +
    "LEFT JOIN episode_state s ON s.episodeId = e.id WHERE d.status = 'COMPLETED'"
