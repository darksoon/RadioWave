// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoConnectionTest {

    private val custom = SessionCommand("de.darksoon.radiowave.auto.action.NEXT", Bundle.EMPTY)

    @Test
    fun `accepted controllers can browse, search and play`() {
        val result = AutoConnection.accepted(listOf(custom))

        assertTrue(result.isAccepted)
        val commands = result.availableSessionCommands
        listOf(
            SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT,
            SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN,
            SessionCommand.COMMAND_CODE_LIBRARY_GET_ITEM,
            SessionCommand.COMMAND_CODE_LIBRARY_SUBSCRIBE,
            SessionCommand.COMMAND_CODE_LIBRARY_SEARCH,
            SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT,
        ).forEach { code ->
            assertTrue("library command $code missing", commands.contains(code))
        }
        assertTrue(commands.contains(custom))
        val player = result.availablePlayerCommands
        listOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA,
        ).forEach { command ->
            assertTrue("player command $command missing", player.contains(command))
        }
    }

    @Test
    fun `bookmark button with its song in the extras is a permitted command`() {
        val song = BookmarkSong("id", "Waterloo", "ABBA", "Radio Bob")
        val sent = SessionCommand(SongBookmarkButton.ACTION, SongBookmarkTap(song, save = true).toBundle())

        val commands = AutoConnection.accepted(listOf(SongBookmarkButton.COMMAND)).availableSessionCommands

        assertTrue(commands.contains(sent))
    }
}
