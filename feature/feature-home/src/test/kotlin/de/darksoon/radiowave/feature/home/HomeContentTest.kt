// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.HomeLayout
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError
import de.darksoon.radiowave.core.ui.theme.RadioWaveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text sizes
@Config(sdk = [34], qualifiers = "en-w411dp-h914dp")
class HomeContentTest {

    @get:Rule val compose = createComposeRule()

    private var state by mutableStateOf(HomeTestData.regular)
    private val calls = mutableListOf<String>()
    private var saved: HomeLayout? = null

    private fun show(fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            RadioWaveTheme(darkTheme = false) {
                HomeContent(
                    state = state,
                    actions = HomeActions(
                        onStationClick = { calls += "play ${it.uuid}" },
                        onTogglePlayPause = { calls += "toggle" },
                        onSearch = { calls += "search" },
                        onViewAllFavorites = { calls += "favorites" },
                        onOpenPodcasts = { calls += "podcasts" },
                        onOpenPodcast = { calls += "podcast $it" },
                        onToggleEpisode = { calls += "episode $it" },
                        onOpenUpcoming = { calls += "upcoming $it" },
                        onOpenListeningStats = { calls += "stats" },
                        onUpdate = { calls += "update" },
                        onDismissUpdate = { calls += "dismiss ${it.id}" },
                        onSaveLayout = { saved = it },
                    ),
                )
            }
        }
    }

    private fun scrollTo(matcher: SemanticsMatcher) = compose.onNodeWithTag(HOME_LIST_TAG).performScrollToNode(matcher)

    private fun top(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot().top

    @Test fun `continue, often played and favorites are on the first screen in this order`() {
        show()
        assertTrue(top("Continue listening") < top("Often played"))
        assertTrue(top("Often played") < top("Favorites"))
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        compose.onNodeWithText("Often played").assert(isHeading())
    }

    @Test fun `one tap continues, the next one pauses`() {
        show()
        compose.onNodeWithText("Continue listening").performClick()
        state = state.copy(currentStation = HomeTestData.groove, isPlaying = true)
        compose.onNodeWithText("Playing now").performClick()
        assertEquals(listOf("play groove", "toggle"), calls)
    }

    @Test fun `a new user is welcomed and finds search, podcasts and genres`() {
        state = HomeTestData.firstUse
        show()
        compose.onNodeWithText("Good to have you here").assertIsDisplayed()
        compose.onNodeWithText("Search stations and genres").performClick()
        compose.onNodeWithText("Discover podcasts").performClick()
        assertEquals(listOf("search", "podcasts"), calls)
        compose.onNodeWithText("Continue listening").assertDoesNotExist()
        compose.onNodeWithText("Often played").assertDoesNotExist()
        compose.onNodeWithText("Your genres").assertIsDisplayed()
    }

    @Test fun `after the first station the place for favorites is explained`() {
        val ui = HomeTestData.firstUse.ui.copy(recentStations = listOf(HomeTestData.groove))
        state = HomeTestData.firstUse.copy(ui = ui)
        show()
        compose.onNodeWithText("Good to have you here").assertDoesNotExist()
        compose.onNodeWithText("Tap the heart in the player to keep a station here.").assertIsDisplayed()
    }

    @Test fun `alarm or reminder only when set`() {
        show()
        scrollTo(hasText("Next reminder"))
        compose.onNodeWithText("Next reminder").performClick()
        assertEquals(listOf("upcoming REMINDER"), calls)

        state = state.copy(overview = state.overview.copy(upcoming = null))
        compose.waitForIdle()
        compose.onNodeWithText("Next reminder").assertDoesNotExist()
    }

    @Test fun `an alarm that cannot ring says so`() {
        val alarm = HomeTestData.eveningReminder.copy(
            kind = HomeUpcoming.Kind.ALARM, title = null, stationName = null, isBlocked = true,
        )
        state = state.copy(overview = state.overview.copy(upcoming = alarm))
        show()
        scrollTo(hasText("Next alarm"))
        compose.onNodeWithText("It can’t ring like this. Tap to check.").assertExists()
    }

    @Test fun `episodes play from Home, their text opens the podcast`() {
        show()
        val title = HomeTestData.episodes.first().title
        scrollTo(hasContentDescription("Play $title") or hasText(title))
        compose.onNodeWithText("23 min left").assertExists()
        compose.onNodeWithContentDescription("Play $title").performClick()
        compose.onNodeWithText(title).performClick()
        assertEquals(listOf("episode 1", "podcast 1"), calls)

        state = state.copy(overview = state.overview.copy(podcast = HomePodcastPlayback(1, isActive = true)))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Pause $title").assertHasClickAction().assertHeightIsAtLeast(48.dp)

        val blocked = HomePodcastPlayback(1, error = PodcastPlaybackError.MOBILE_DATA_BLOCKED)
        state = state.copy(overview = state.overview.copy(podcast = blocked))
        compose.waitForIdle()
        compose.onNodeWithText("Mobile data is off in Settings.").assertExists()
    }

    @Test fun `the update bar stays on top and works`() {
        state = state.copy(updateHint = HomeTestData.update)
        show()
        assertTrue(top("New version available") < top("Continue listening"))
        compose.onNodeWithText("Update").performClick()
        compose.onNodeWithContentDescription("Don't show again for this version").performClick()
        assertEquals(listOf("update", "dismiss 1.1.0"), calls)
    }

    @Test fun `everything that was reachable from Home still is`() {
        show()
        assertTrue(top("Search stations and genres") < top("Continue listening"))
        compose.onNodeWithText("Search stations and genres").performClick()
        scrollTo(hasText("Recently played"))
        compose.onNodeWithText("Statistics").performClick()
        scrollTo(hasText("Your genres"))
        scrollTo(hasText("Discover"))
        // The very last thing on the page.
        scrollTo(hasText("Customize Home"))
        compose.onNodeWithText("Customize Home").assertIsDisplayed()
        assertTrue(top("Discover") < top("Customize Home"))
        assertEquals(listOf("search", "stats"), calls)
    }

    @Test fun `sections can be hidden`() {
        show()
        scrollTo(hasText("Customize Home"))
        compose.onNodeWithText("Customize Home").performClick()
        compose.onNode(hasText("Often played") and isToggleable()).performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(false, saved?.showFrequent)
        assertEquals(true, saved?.showPodcasts)

        state = state.copy(settings = AppSettingsState(homeShowFrequent = false, homeShowPodcasts = false))
        compose.waitForIdle()
        scrollTo(hasText("Continue listening"))
        compose.onAllNodesWithText("Often played").assertCountEquals(0)
    }

    @Test fun `with 200 percent text the tiles are below each other`() {
        show(fontScale = 2f)
        // The first station is also in the continue card, so look at the second and third tile.
        val names = HomeTestData.stations.slice(1..2).map { it.name }
        // Nowhere else on the page, so each name is found once.
        state = state.copy(
            ui = state.ui.copy(favoriteStations = emptyList(), recentStations = listOf(HomeTestData.groove)),
            overview = state.overview.copy(upcoming = null),
        )
        scrollTo(hasText(names[1]))
        val (second, third) = names.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertEquals(second.left.value, third.left.value, 1f)
        assertTrue(second.bottom <= third.top)
    }

    @Test fun `station cards grow with the text`() {
        show(fontScale = 2f)
        scrollTo(hasText("Recently played"))
        scrollTo(hasText("Austria"))
        // Name on two lines and the country, not cut off at the bottom.
        val card = compose.onNode(hasText("Austria")).getUnclippedBoundsInRoot()
        assertTrue("${card.height}", card.height > 175.dp)
    }

    @Test
    @Config(qualifiers = "en-w1280dp-h800dp-land")
    fun `on a tablet the reminder is beside the station`() {
        show()
        val station = compose.onNodeWithText("Continue listening").getUnclippedBoundsInRoot()
        val reminder = compose.onNodeWithText("Next reminder").getUnclippedBoundsInRoot()
        assertEquals(station.top.value, reminder.top.value, 1f)
        assertEquals(station.bottom.value, reminder.bottom.value, 1f)
    }
}
