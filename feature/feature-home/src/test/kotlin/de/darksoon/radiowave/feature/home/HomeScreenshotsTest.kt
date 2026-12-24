// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import de.darksoon.radiowave.core.ui.theme.RadioWaveTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws Home in its states to build/outputs/home-screenshots, for people to look at; nothing is
 * compared. The tall windows show the whole page at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "de-rDE-w411dp-h1700dp-xhdpi")
class HomeScreenshotsTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun draw(name: String, state: HomeContentState, dark: Boolean = false, fontScale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                RadioWaveTheme(darkTheme = dark) {
                    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        HomeContent(
                            state = state,
                            actions = HomeActions(),
                            savedTracksButton = {
                                IconButton(onClick = {}) {
                                    Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary)
                                }
                            },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val file = File("build/outputs/home-screenshots/$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue(file.length() > 0)
        }
    }

    private val playing = HomeTestData.regular.copy(currentStation = HomeTestData.groove, isPlaying = true)

    /** The app language "German" names no region. */
    @Test
    @Config(qualifiers = "de-w411dp-h2100dp-xhdpi")
    fun regularLight() = draw("01-regular-light", HomeTestData.regular)

    @Test
    @Config(qualifiers = "de-rDE-w411dp-h2100dp-xhdpi")
    fun regularDark() = draw("02-regular-dark", playing, dark = true)

    @Test fun firstUseLight() = draw("03-first-use-light", HomeTestData.firstUse)

    @Test fun firstUseDark() = draw("04-first-use-dark", HomeTestData.firstUse, dark = true)

    @Test fun firstStation() = draw(
        "05-first-station",
        HomeTestData.firstUse.copy(ui = HomeTestData.firstUse.ui.copy(recentStations = listOf(HomeTestData.groove))),
    )

    @Test fun updateAndBlockedAlarm() = draw(
        "06-update-blocked-alarm",
        HomeTestData.regular.copy(
            updateHint = HomeTestData.update,
            overview = HomeTestData.regular.overview.copy(
                upcoming = HomeTestData.eveningReminder.copy(
                    kind = HomeUpcoming.Kind.ALARM,
                    day = HomeUpcoming.Day.TOMORROW,
                    title = null,
                    stationName = null,
                    isBlocked = true,
                ),
            ),
        ),
    )

    @Test
    @Config(qualifiers = "de-rDE-w411dp-h3000dp-xhdpi")
    fun largeText() = draw("07-text-200-percent", playing, fontScale = 2f)

    @Test
    @Config(qualifiers = "de-rDE-w411dp-h3000dp-xhdpi")
    fun firstUseLargeText() = draw("08-first-use-text-200-percent", HomeTestData.firstUse, fontScale = 2f)

    @Test
    @Config(qualifiers = "de-rDE-w914dp-h411dp-land-xhdpi")
    fun landscape() = draw("09-landscape", HomeTestData.regular, dark = true)

    @Test
    @Config(qualifiers = "de-rDE-w1280dp-h1400dp-hdpi")
    fun tabletDark() = draw("10-tablet-dark", playing, dark = true)

    @Test
    @Config(qualifiers = "de-rDE-w800dp-h1280dp-hdpi")
    fun tabletLight() = draw("11-tablet-portrait-light", HomeTestData.regular)

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h1700dp-xhdpi")
    fun smallEnglish() = draw("12-small-english", HomeTestData.regular)
}
