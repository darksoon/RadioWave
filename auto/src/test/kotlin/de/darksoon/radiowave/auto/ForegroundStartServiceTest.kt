// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Media3's real session service with its real notification logic: a start long after a pause,
 * with a notification update before Media3's controller knows that the player runs.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForegroundStartServiceTest {

    private lateinit var controller: ServiceController<TestService>
    private val service get() = controller.get()

    @Before
    fun startPausedService() {
        controller = Robolectric.buildService(TestService::class.java).create()
        idle()
    }

    @After
    fun destroy() {
        controller.destroy()
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Like WidgetPlaybackRequests.enterForeground(). */
    private fun enterForeground(guarded: Boolean) {
        service.startForeground(OWN_ID, NotificationCompat.Builder(service, "test").build())
        assertFalse(shadowOf(service).isForegroundStopped)
        if (guarded) service.guard.begin()
    }

    @Test
    fun `Media3 alone leaves the foreground in the middle of a start`() {
        enterForeground(guarded = false)
        service.player.show(playWhenReady = true, playbackState = Player.STATE_BUFFERING)
        service.triggerNotificationUpdate()
        assertTrue("the failure this is about", shadowOf(service).isForegroundStopped)
    }

    @Test
    fun `guarded start stays in the foreground until Media3 has taken over`() {
        enterForeground(guarded = true)
        service.triggerNotificationUpdate()
        service.player.show(playWhenReady = true, playbackState = Player.STATE_BUFFERING)
        service.triggerNotificationUpdate()
        assertFalse(shadowOf(service).isForegroundStopped)
        assertEquals(OWN_ID, shadowOf(service).lastForegroundNotificationId)

        // Media3's controller hears about the player with the next message and takes over.
        idle()
        assertFalse(shadowOf(service).isForegroundStopped)
        assertEquals(
            DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            shadowOf(service).lastForegroundNotificationId,
        )
    }

    @Test
    fun `guarded start that fails leaves the foreground`() {
        enterForeground(guarded = true)
        service.triggerNotificationUpdate()
        assertFalse(shadowOf(service).isForegroundStopped)
        idle(2 * ForegroundStartGuard.TICK_MS)
        assertTrue(shadowOf(service).isForegroundStopped)
    }

    @Test
    fun `unused foreground start ends although Media3 has nothing to report`() {
        service.startForeground(OWN_ID, NotificationCompat.Builder(service, "test").build())
        service.guard.begin(leaveIfUnused = true)
        idle(2 * ForegroundStartGuard.TICK_MS)
        assertTrue(shadowOf(service).isForegroundStopped)
    }

    internal class TestService : MediaSessionService() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var player: TestPlayer
            private set
        private lateinit var session: MediaSession
        val guard = ForegroundStartGuard(
            scope = scope,
            nowMs = SystemClock::elapsedRealtime,
            starting = { player.playWhenReady },
            notificationShowing = { true },
            requestUpdate = { triggerNotificationUpdate() },
            leaveForeground = { error("Media3 is connected here") },
        )

        override fun onCreate() {
            super.onCreate()
            player = TestPlayer()
            setMediaNotificationProvider(DefaultMediaNotificationProvider(this))
            // As if the last playback was more than ten minutes ago.
            setForegroundServiceTimeoutMs(0)
            session = MediaSession.Builder(this, player).build()
            addSession(session)
        }

        override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

        override fun onUpdateNotificationAsync(
            session: MediaSession,
            startInForegroundRequired: Boolean,
        ): ListenableFuture<Void?> {
            if (!guard.allowUpdate(startInForegroundRequired)) return Futures.immediateVoidFuture()
            return super.onUpdateNotificationAsync(session, startInForegroundRequired)
        }

        override fun onDestroy() {
            scope.cancel()
            session.release()
            super.onDestroy()
        }
    }

    internal class TestPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var current = stateOf(playWhenReady = false, playbackState = Player.STATE_READY)

        fun show(playWhenReady: Boolean, playbackState: Int) {
            current = stateOf(playWhenReady, playbackState)
            invalidateState()
        }

        private fun stateOf(playWhenReady: Boolean, playbackState: Int): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist(
                ImmutableList.of(
                    MediaItemData.Builder("radio").setMediaItem(MediaItem.fromUri("https://radio.example/live")).build(),
                ),
            )
            .setCurrentMediaItemIndex(0)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playbackState)
            .build()

        override fun getState(): State = current
    }

    private companion object {
        const val OWN_ID = 7
    }
}
