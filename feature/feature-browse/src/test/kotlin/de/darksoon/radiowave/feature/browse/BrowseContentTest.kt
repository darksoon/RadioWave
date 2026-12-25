// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station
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
class BrowseContentTest {

    @get:Rule val compose = createComposeRule()

    private var state by mutableStateOf(BrowseContentState())
    private var submitted = 0
    private val removedFilters = mutableListOf<String>()

    private fun show() = compose.setContent {
        RadioWaveTheme(darkTheme = false) {
            BrowseContent(
                state = state,
                actions = BrowseActions(
                    onSearchTextChange = { state = state.copy(searchText = it) },
                    onSubmitSearch = { submitted++ },
                    onCountrySelected = { if (it == null) removedFilters += "country" },
                    onGenreSelected = { if (it == null) removedFilters += "genre" },
                ),
            )
        }
    }

    private fun results(query: String, vararg names: String) = SearchResults(
        request = SearchRequest(query),
        rows = names.map { name ->
            StationRow(key = name, station = Station(uuid = name, name = name, streamUrl = "https://x.example/$name"), name = name)
        },
    )

    private fun field() = compose.onNodeWithTag(SEARCH_FIELD_TAG)

    @Test fun `the search field keeps focus and place while loading, with results and without`() {
        show()
        field().performClick()
        field().performTextInput("hardb")
        field().assertIsFocused()
        val place = field().getUnclippedBoundsInRoot()

        val steps = listOf(
            SearchState(isLoading = true),
            SearchState(results("hardb", "HardBase.FM", "Hardbeat"), isLoading = true),
            SearchState(results("hardb", "HardBase.FM")),
            SearchState(results("hardbx"), isLoading = true),
            SearchState(results("hardbx")),
        )
        for (step in steps) {
            state = state.copy(search = step)
            compose.waitForIdle()
            field().assertIsFocused()
            assertEquals(place, field().getUnclippedBoundsInRoot())
        }
        state = state.copy(directoryAvailable = false)
        compose.waitForIdle()
        field().assertIsFocused()
        assertEquals(place, field().getUnclippedBoundsInRoot())
    }

    @Test fun `results stay visible while loading`() {
        state = state.copy(search = SearchState(results("hard", "HardBase.FM"), isLoading = true))
        show()
        compose.onNodeWithText("HardBase.FM").assertIsDisplayed()
        compose.onNodeWithText("1 station").assertIsDisplayed()
    }

    @Test fun `an empty result names the search and offers to remove each filter`() {
        val request = SearchRequest("xyz", countryCode = "AT", tag = "jazz")
        state = state.copy(
            searchText = TextFieldValue("xyz"),
            selectedCountry = "AT",
            selectedGenre = "jazz",
            search = SearchState(SearchResults(request, rows = emptyList())),
        )
        show()
        compose.onNodeWithText("Nothing found for “xyz”").assertIsDisplayed()
        compose.onNodeWithText("Remove Austria").performClick()
        compose.onNodeWithText("Remove Jazz").performClick()
        assertEquals(listOf("country", "genre"), removedFilters)
    }

    @Test fun `without the directory it does not claim that nothing exists`() {
        state = state.copy(directoryAvailable = false, search = SearchState(results("xyz")))
        show()
        compose.onNodeWithText("Nothing found for “xyz”").assertDoesNotExist()
        compose.onNodeWithText("Try again").assertIsDisplayed()
    }

    @Test fun `five results fit above the keyboard of a normal phone`() {
        val names = (1..12).map { "Station $it" }.toTypedArray()
        state = state.copy(search = SearchState(results("station", *names)))
        show()
        // 914 dp high window with a 340 dp keyboard and a status bar of up to 52 dp.
        val bounds = (1..5).map { compose.onNodeWithText("Station $it").getUnclippedBoundsInRoot() }
        val field = field().getUnclippedBoundsInRoot()
        assertTrue("field $field, rows $bounds", bounds.last().bottom < (914 - 340 - 52).dp)
    }

    @Test fun `similar stations have their own heading and are not counted`() {
        val found = results("hardbase", "HardBase.FM")
        state = state.copy(search = SearchState(found))
        show()
        val place = compose.onNodeWithText("HardBase.FM").getUnclippedBoundsInRoot()
        compose.onNodeWithText("Similar stations").assertDoesNotExist()

        state = state.copy(search = SearchState(found.copy(similar = results("", "TechnoBase.FM").rows)))
        compose.waitForIdle()
        compose.onNodeWithText("Similar stations").assertIsDisplayed()
        compose.onNodeWithText("TechnoBase.FM").assertIsDisplayed()
        compose.onNodeWithText("1 station").assertIsDisplayed()
        assertEquals(place, compose.onNodeWithText("HardBase.FM").getUnclippedBoundsInRoot())
    }

    @Test fun `the search key submits`() {
        show()
        field().performClick()
        field().performTextInput("jazz")
        field().performImeAction()
        assertEquals(1, submitted)
    }
}
