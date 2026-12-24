// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import android.content.Context
import android.os.Bundle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowseNavigationTest {

    private fun controller(state: Bundle? = null, browse: NavGraphBuilder.() -> Unit): NavHostController {
        val controller = NavHostController(ApplicationProvider.getApplicationContext<Context>())
        controller.navigatorProvider.addNavigator(ComposeNavigator())
        if (state != null) controller.restoreState(state)
        controller.graph = controller.createGraph(startDestination = "home") {
            composable("home") {}
            browse()
        }
        return controller
    }

    /** The search tab as 1.0.24 left it. */
    private fun stateOfOldVersion(): Bundle {
        val old = controller {
            composable(
                route = "browse?q={q}",
                arguments = listOf(navArgument("q") { type = NavType.StringType; defaultValue = "" }),
            ) {}
        }
        old.navigate("browse?q=rock")
        return checkNotNull(old.saveState())
    }

    @Test fun `the state saved by the previous version can be restored`() {
        val updated = controller(stateOfOldVersion()) { browseDestinations {} }
        assertEquals(LEGACY_BROWSE_ROUTE, updated.currentDestination?.route)
        updated.navigate(BROWSE_ROUTE)
        assertEquals(BROWSE_ROUTE, updated.currentDestination?.route)
    }

    @Test fun `without the old route it would crash`() {
        val state = stateOfOldVersion()
        assertThrows(IllegalStateException::class.java) { controller(state) { composable(BROWSE_ROUTE) {} } }
    }

    @Test fun `the plain route leads to the new destination`() {
        val controller = controller { browseDestinations {} }
        controller.navigate(BROWSE_ROUTE)
        assertEquals(BROWSE_ROUTE, controller.currentDestination?.route)
    }
}
