// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import androidx.navigation.navArgument

/** Route of the podcasts tab (a nested graph). */
const val PODCASTS_ROUTE = "podcasts"

internal const val PODCAST_ID_ARG = "podcastId"
internal const val PREVIEW_FEED_ARG = "feedUrl"
internal const val PREVIEW_APPLE_ARG = "appleId"
internal const val PREVIEW_GENRE_ARG = "genreId"
private const val LIBRARY_ROUTE = "podcasts/library"
private const val SEARCH_ROUTE = "podcasts/search"
private const val DETAIL_ROUTE = "podcasts/detail/{$PODCAST_ID_ARG}"
private const val PLAYER_ROUTE = "podcasts/player"
private const val QUEUE_ROUTE = "podcasts/queue"
private const val PREVIEW_ROUTE =
    "podcasts/preview?$PREVIEW_FEED_ARG={$PREVIEW_FEED_ARG}&$PREVIEW_APPLE_ARG={$PREVIEW_APPLE_ARG}&$PREVIEW_GENRE_ARG={$PREVIEW_GENRE_ARG}"

private fun detailRoute(podcastId: Long) = "podcasts/detail/$podcastId"

/** Opens the page of a followed podcast from outside the tab; the tab must be open already. */
fun NavController.openPodcast(podcastId: Long) = navigate(detailRoute(podcastId))

internal fun previewRoute(feedUrl: String?, appleId: Long?, genreId: Int?): String =
    "podcasts/preview?$PREVIEW_FEED_ARG=${Uri.encode(feedUrl.orEmpty())}" +
        "&$PREVIEW_APPLE_ARG=${appleId ?: -1L}&$PREVIEW_GENRE_ARG=${genreId ?: -1}"

/** Opens a podcast page in place of the preview (back then returns to where the preview came from). */
private fun NavController.openDetailFromPreview(podcastId: Long) = navigate(detailRoute(podcastId)) {
    popUpTo(PREVIEW_ROUTE) { inclusive = true }
}

/**
 * The podcasts section. Library is the start destination; search, podcast detail and the
 * episode player are pushed on top of it within the tab.
 */
fun NavGraphBuilder.podcastsGraph(navController: NavController) {
    navigation(startDestination = LIBRARY_ROUTE, route = PODCASTS_ROUTE) {
        composable(LIBRARY_ROUTE) {
            WithMiniPlayer(onOpenPlayer = { navController.navigate(PLAYER_ROUTE) }) {
                PodcastLibraryScreen(
                    onOpenSearch = { navController.navigate(SEARCH_ROUTE) },
                    onOpenPodcast = { id -> navController.navigate(detailRoute(id)) },
                    onOpenQueue = { navController.navigate(QUEUE_ROUTE) { launchSingleTop = true } },
                    onOpenPreview = { feedUrl, appleId, genreId ->
                        navController.navigate(previewRoute(feedUrl, appleId, genreId))
                    },
                )
            }
        }
        composable(SEARCH_ROUTE) {
            WithMiniPlayer(onOpenPlayer = { navController.navigate(PLAYER_ROUTE) }) {
                PodcastSearchScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPodcast = { id ->
                        navController.navigate(detailRoute(id)) {
                            popUpTo(SEARCH_ROUTE) { inclusive = false }
                        }
                    },
                    onOpenPreview = { feedUrl, appleId, genreId ->
                        navController.navigate(previewRoute(feedUrl, appleId, genreId))
                    },
                )
            }
        }
        composable(
            route = PREVIEW_ROUTE,
            arguments = listOf(
                navArgument(PREVIEW_FEED_ARG) { type = NavType.StringType; defaultValue = "" },
                navArgument(PREVIEW_APPLE_ARG) { type = NavType.LongType; defaultValue = -1L },
                navArgument(PREVIEW_GENRE_ARG) { type = NavType.IntType; defaultValue = -1 },
            ),
        ) {
            WithMiniPlayer(onOpenPlayer = { navController.navigate(PLAYER_ROUTE) }) {
                PodcastPreviewScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPodcast = { id -> navController.openDetailFromPreview(id) },
                )
            }
        }
        composable(
            route = DETAIL_ROUTE,
            arguments = listOf(navArgument(PODCAST_ID_ARG) { type = NavType.LongType }),
        ) {
            WithMiniPlayer(onOpenPlayer = { navController.navigate(PLAYER_ROUTE) }) {
                PodcastDetailScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPlayer = { navController.navigate(PLAYER_ROUTE) { launchSingleTop = true } },
                )
            }
        }
        composable(PLAYER_ROUTE) {
            EpisodePlayerScreen(
                onBack = { navController.popBackStack() },
                onOpenQueue = { navController.navigate(QUEUE_ROUTE) { launchSingleTop = true } },
            )
        }
        composable(QUEUE_ROUTE) {
            WithMiniPlayer(onOpenPlayer = { navController.navigate(PLAYER_ROUTE) { launchSingleTop = true } }) {
                EpisodeQueueScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}

/** Screen content with the podcast mini player floating at the bottom. */
@Composable
private fun WithMiniPlayer(
    onOpenPlayer: () -> Unit,
    content: @Composable () -> Unit,
) {
    val playback: PodcastPlaybackViewModel = hiltViewModel()
    val state by playback.state.collectAsStateWithLifecycle()
    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (state.episode != null) {
            PodcastMiniPlayer(
                state = state,
                onTogglePlayPause = playback::togglePlayPause,
                onOpen = onOpenPlayer,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

/** Extra bottom padding for lists so the mini player never covers the last row. */
internal val MiniPlayerClearance = 96.dp
