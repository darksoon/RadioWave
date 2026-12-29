// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import androidx.compose.runtime.Composable
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument

const val BROWSE_ROUTE = "browse"

/** Route up to 1.0.24. Its argument is no longer used. */
internal const val LEGACY_BROWSE_ROUTE = "browse?q={q}"

/**
 * The search screen. The old route stays a destination: Android can hand the saved navigation
 * state of the previous version to the updated app, and restoring an unknown one crashes.
 */
fun NavGraphBuilder.browseDestinations(content: @Composable () -> Unit = { BrowseScreen() }) {
    composable(BROWSE_ROUTE) { content() }
    composable(
        route = LEGACY_BROWSE_ROUTE,
        arguments = listOf(
            navArgument("q") {
                type = NavType.StringType
                defaultValue = ""
            },
        ),
    ) { content() }
}
