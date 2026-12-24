// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.model

/** An episode in "Up next" with what a list needs of its podcast. */
data class QueuedEpisode(
    val episode: Episode,
    val podcastTitle: String,
    val artworkUrl: String?,
)
