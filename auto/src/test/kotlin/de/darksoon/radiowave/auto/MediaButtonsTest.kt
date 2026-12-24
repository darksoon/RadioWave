// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Runs the buttons through Media3's own notification layout, as the service does. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaButtonsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val bookmark = SongBookmark(BookmarkSong("id", "Waterloo", "ABBA", "Radio Bob"), saved = false)

    @Test
    fun `bookmark never displaces previous, play or next, also in the compact view`() {
        val provider = OpenProvider(context)
        val session = MediaSession.Builder(context, IdlePlayer()).build()
        val play = Player.Commands.Builder().add(Player.COMMAND_PLAY_PAUSE).build()
        val playAndSkip = play.buildUpon()
            .addAll(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .build()
        try {
            for (commands in listOf(play, playAndSkip)) {
                for (previous in listOf(true, false)) {
                    for (next in listOf(true, false)) {
                        val case = "previous=$previous next=$next commands=${commands.size()}"
                        val without = provider.layout(session, commands, MediaButtons.radio(context, previous, next, null))
                        val with = provider.layout(session, commands, MediaButtons.radio(context, previous, next, bookmark))

                        assertEquals(case, without, with.dropLast(1))
                        assertEquals(case, SongBookmarkButton.COMMAND, with.last().sessionCommand)
                        assertTrue(case, with.any { it.playerCommand == Player.COMMAND_PLAY_PAUSE })

                        val compact = provider.compactView(session, with)
                        assertEquals(case, provider.compactView(session, without), compact)
                        assertFalse(case, with.lastIndex in compact)
                    }
                }
            }
        } finally {
            session.release()
        }
    }

    @Test
    fun `car order is previous, next, bookmark`() {
        val buttons = MediaButtons.radio(context, showPrevious = true, showNext = true, bookmark = bookmark)
        assertEquals(
            listOf(MediaButtons.ACTION_PREVIOUS, MediaButtons.ACTION_NEXT, SongBookmarkButton.ACTION),
            buttons.map { it.sessionCommand?.customAction },
        )
        assertEquals(
            listOf(CommandButton.SLOT_BACK, CommandButton.SLOT_FORWARD, CommandButton.SLOT_OVERFLOW),
            buttons.map { it.slots.get(0) },
        )
    }

    @Test
    fun `switched off buttons stay in the car, so the bookmark never takes the place of next`() {
        val allOff = AppSettingsState(
            notificationShowPrevious = false,
            notificationShowNext = false,
            notificationShowSaveSong = false,
        )
        val all = listOf(MediaButtons.ACTION_PREVIOUS, MediaButtons.ACTION_NEXT, SongBookmarkButton.ACTION)
        fun actions(settings: AppSettingsState, inCar: Boolean) =
            MediaButtons.radio(context, settings, inCar, bookmark).map { it.sessionCommand?.customAction }

        assertEquals(all, actions(allOff, inCar = true))
        assertEquals(all, actions(allOff.copy(notificationShowSaveSong = true), inCar = true))
        assertEquals(emptyList<String>(), actions(allOff, inCar = false))
        assertEquals(all, actions(AppSettingsState(), inCar = false))
    }

    private class OpenProvider(private val context: Context) : DefaultMediaNotificationProvider(context) {
        fun layout(session: MediaSession, commands: Player.Commands, buttons: List<CommandButton>): List<CommandButton> =
            getMediaButtons(session, commands, ImmutableList.copyOf(buttons), /* showPauseButton= */ true)

        fun compactView(session: MediaSession, buttons: List<CommandButton>): List<Int> =
            addNotificationActions(
                session,
                ImmutableList.copyOf(buttons),
                NotificationCompat.Builder(context, "test"),
                PlainActions,
            ).toList()
    }

    private object PlainActions : MediaNotification.ActionFactory {
        override fun createMediaAction(
            mediaSession: MediaSession,
            icon: IconCompat,
            title: CharSequence,
            command: Int,
        ) = NotificationCompat.Action(icon, title, null)

        override fun createCustomAction(
            mediaSession: MediaSession,
            icon: IconCompat,
            title: CharSequence,
            customAction: String,
            extras: Bundle,
        ) = NotificationCompat.Action(icon, title, null)

        override fun createCustomActionFromCustomCommandButton(
            mediaSession: MediaSession,
            customCommandButton: CommandButton,
        ) = NotificationCompat.Action(null as IconCompat?, customCommandButton.displayName, null)

        override fun createMediaActionPendingIntent(mediaSession: MediaSession, command: Int): PendingIntent =
            error("not used")
    }

    private class IdlePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder().build()
    }
}
