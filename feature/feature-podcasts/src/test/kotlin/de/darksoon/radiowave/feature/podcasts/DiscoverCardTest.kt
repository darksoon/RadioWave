// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import de.darksoon.radiowave.core.ui.theme.RadioWaveTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text sizes
@Config(sdk = [34], qualifiers = "de-w411dp-h914dp")
class DiscoverCardTest {

    @get:Rule val compose = createComposeRule()

    @Test fun `round corners do not cut the publisher`() = checkCorners(fontScale = 1f)

    @Test fun `round corners do not cut the publisher with large text`() = checkCorners(fontScale = 2f)

    private fun checkCorners(fontScale: Float) {
        val publisher = "Matze Hielscher & Mit Vergnügen"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                RadioWaveTheme(darkTheme = true) {
                    Box(Modifier.testTag("card")) {
                        DiscoverCard(title = "Hotel Matze", subtitle = publisher, artworkUrl = null, isFollowed = false, onClick = {})
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("card").getUnclippedBoundsInRoot()
        val text = compose.onNodeWithText(publisher, useUnmergedTree = true).getUnclippedBoundsInRoot()
        // How far the corner (radius 16) reaches in at the lower edge of the text.
        val above = (card.bottom - text.bottom).value.coerceIn(0f, 16f)
        val cut = 16f - sqrt(16f * 16f - (16f - above) * (16f - above))
        assertTrue("left ${text.left - card.left}, corner $cut dp", (text.left - card.left).value >= cut)
        assertTrue("right ${card.right - text.right}, corner $cut dp", (card.right - text.right).value >= cut)
    }
}
