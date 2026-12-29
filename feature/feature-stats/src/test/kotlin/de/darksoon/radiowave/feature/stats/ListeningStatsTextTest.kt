// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.stats

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.ListeningPeriod
import de.darksoon.radiowave.core.model.ListeningStats
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class ListeningStatsTextTest {

    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun `durations`() {
        assertEquals("0 min", durationText(resources, 0))
        assertEquals("less than 1 min", durationText(resources, 59_999))
        assertEquals("59 min", durationText(resources, 59 * 60_000L))
        assertEquals("1 h 0 min", durationText(resources, 60 * 60_000L))
        assertEquals("125 h 7 min", durationText(resources, (125 * 60 + 7) * 60_000L))
    }

    @Test
    fun `summary lists at most three entries per section`() {
        val stats = ListeningStats(
            totalMs = 2 * 3_600_000L,
            stations = List(5) { ListeningStats.StationTime("s$it", "Station $it", 60_000L) },
            songs = listOf(ListeningStats.SongPlays("ABBA", "SOS", 2)),
            artists = listOf(ListeningStats.ArtistPlays("ABBA", 2)),
        )
        assertEquals(
            """
            My radio time this week: 2 h 0 min

            Top stations
            1. Station 0 (1 min)
            2. Station 1 (1 min)
            3. Station 2 (1 min)

            Most heard songs
            1. ABBA – SOS

            Most heard artists
            1. ABBA

            Listened with RadioWave
            """.trimIndent(),
            shareText(resources, ListeningPeriod.WEEK, stats),
        )
    }

    @Test
    fun `summary leaves out empty sections`() {
        assertEquals(
            "My total radio time: 1 min\n\nListened with RadioWave",
            shareText(resources, ListeningPeriod.ALL, ListeningStats(totalMs = 60_000L)),
        )
    }
}
