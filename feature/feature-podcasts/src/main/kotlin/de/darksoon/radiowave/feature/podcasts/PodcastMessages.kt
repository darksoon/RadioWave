// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import android.content.res.Resources
import de.darksoon.radiowave.core.podcast.data.FeedError

/** Snackbar text for a [PodcastMessage]; resolved from LocalResources at the call site. */
internal fun messageText(resources: Resources, message: PodcastMessage): String = when (message) {
    is PodcastMessage.Feed -> feedErrorText(resources, message.error, message.httpCode)
    PodcastMessage.AlreadySubscribed -> resources.getString(R.string.podcasts_already_subscribed)
    is PodcastMessage.Refreshed -> resources.getString(
        R.string.podcasts_refresh_result,
        message.summary.refreshed,
        message.summary.failed,
    )
    PodcastMessage.SearchFailed -> resources.getString(R.string.podcasts_search_error)
    PodcastMessage.DownloadWaitingForWifi -> resources.getString(R.string.podcasts_download_waiting_wifi)
    PodcastMessage.DownloadNotPossible -> resources.getString(R.string.podcasts_download_not_possible)
    PodcastMessage.AutoDownloadOn -> resources.getString(R.string.podcasts_auto_download_on)
    PodcastMessage.AddedFirst -> resources.getString(R.string.podcasts_queue_added_first)
    PodcastMessage.AddedLast -> resources.getString(R.string.podcasts_queue_added_last)
    PodcastMessage.QueueFull -> resources.getString(R.string.podcasts_queue_full)
    PodcastMessage.DiscoverFailed -> resources.getString(R.string.podcasts_discover_lookup_error)
    PodcastMessage.DiscoverNoFeed -> resources.getString(R.string.podcasts_discover_no_feed)
}

internal fun feedErrorText(resources: Resources, error: FeedError, httpCode: Int?): String = when (error) {
    FeedError.INVALID_URL -> resources.getString(R.string.podcasts_error_invalid_url)
    FeedError.NETWORK -> resources.getString(R.string.podcasts_error_network)
    FeedError.HTTP -> resources.getString(R.string.podcasts_error_http, httpCode?.toString() ?: "?")
    FeedError.NOT_A_FEED -> resources.getString(R.string.podcasts_error_not_a_feed)
    FeedError.TOO_LARGE -> resources.getString(R.string.podcasts_error_too_large)
}
