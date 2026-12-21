// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Intent
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShortcutStationsTest {
    private fun station(uuid: String, name: String = "Radio $uuid", stream: String = "https://stream.example.org/$uuid") =
        Station(uuid = uuid, name = name, streamUrl = stream)

    private fun shortcutIntent(uuid: String, name: String, stream: String) =
        Intent(PlaybackServiceIntents.ACTION_PLAY_STATION)
            .putExtra(PlaybackServiceIntents.EXTRA_STATION_UUID, uuid)
            .putExtra(PlaybackServiceIntents.EXTRA_STATION_NAME, name)
            .putExtra(PlaybackServiceIntents.EXTRA_STREAM_URL, stream)

    @Test
    fun favouriteWinsOverShortcutCopy() {
        val favourite = station("a", stream = "https://new.example.org/a")
        val copy = station("a", stream = "https://old.example.org/a")
        assertEquals(favourite, ShortcutStations.pick("a", listOf(favourite), copy))
        assertEquals(copy, ShortcutStations.pick("a", emptyList(), copy))
    }

    @Test
    fun blockedStationsAreNeverPlayed() {
        val blockedUuid = StationDirectoryBlocklist.blockedUuids.first()
        assertNull(ShortcutStations.pick(blockedUuid, emptyList(), station(blockedUuid)))
        // Blocked by host rule, not by id.
        val byHost = station("x", stream = "https://live.alnour.com.lb/stream")
        assertNull(ShortcutStations.pick("x", emptyList(), byHost))
        // A clean favourite doesn't launder a blocked shortcut copy.
        assertNull(ShortcutStations.pick("x", listOf(station("x")), byHost))
    }

    @Test
    fun shortcutCopyNeedsNameAndHttpStream() {
        val ok = ShortcutStations.fromIntent(shortcutIntent("a", "Radio A", "https://s.example.org/a"), "a")
        assertEquals("Radio A", ok?.name)
        assertNull(ShortcutStations.fromIntent(shortcutIntent("a", "Radio A", "file:///sdcard/x.mp3"), "a"))
        assertNull(ShortcutStations.fromIntent(shortcutIntent("a", " ", "https://s.example.org/a"), "a"))
    }
}
