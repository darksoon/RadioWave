// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import com.google.common.collect.ImmutableList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmSpeakerRouteTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** ExoPlayer stand-in: records the preferred device and the listeners. */
    private class FakePlayer(var mediaId: String = "alarm-station") {
        val preferred = mutableListOf<AudioDeviceInfo?>()
        val listeners = mutableListOf<Player.Listener>()
        val player: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "setPreferredAudioDevice" -> preferred += args?.get(0) as AudioDeviceInfo?
                "addListener" -> listeners += args!![0] as Player.Listener
                "removeListener" -> listeners -= args!![0] as Player.Listener
            }
            when (method.name) {
                "getApplicationLooper" -> Looper.getMainLooper()
                "getCurrentMediaItem" -> MediaItem.Builder().setMediaId(mediaId).build()
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "FakePlayer"
                else -> if (method.returnType == Boolean::class.javaPrimitiveType) false else null
            }
        } as ExoPlayer
    }

    @Before fun speaker() {
        val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        shadowOf(context.getSystemService(AudioManager::class.java)).setOutputDevices(listOf(speaker))
    }

    @After fun reset() = AlarmSpeakerRoute.release()

    @Test fun `apply prefers the speaker`() {
        val fake = FakePlayer()
        assertTrue(AlarmSpeakerRoute.apply(context, fake.player))
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, fake.preferred.single()?.type)
        assertTrue(AlarmSpeakerRoute.isActive)
    }

    @Test fun `no exoplayer, no route`() {
        assertFalse(AlarmSpeakerRoute.apply(context, null))
        assertFalse(AlarmSpeakerRoute.isActive)
    }

    @Test fun `the speaker stays while the alarm station keeps playing`() {
        val fake = FakePlayer()
        AlarmSpeakerRoute.apply(context, fake.player)
        // The same station again (reconnect) does not end it.
        fake.listeners.toList().forEach { it.onMediaItemTransition(MediaItem.Builder().setMediaId("alarm-station").build(), 0) }
        assertTrue(AlarmSpeakerRoute.isActive)
        assertEquals(1, fake.preferred.size)
    }

    @Test fun `pausing the radio gives the routing back`() {
        val fake = FakePlayer()
        AlarmSpeakerRoute.apply(context, fake.player)
        fake.listeners.toList().forEach { it.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        assertFalse(AlarmSpeakerRoute.isActive)
        assertNull(fake.preferred.last())
        assertTrue(fake.listeners.isEmpty())
    }

    @Test fun `reconnecting the station keeps the speaker`() {
        val fake = FakePlayer()
        AlarmSpeakerRoute.apply(context, fake.player)
        // stop(), setMediaItem(), prepare(): idle without an error, playWhenReady stays.
        fake.listeners.toList().forEach {
            it.onPlaybackStateChanged(Player.STATE_IDLE)
            it.onPlaybackStateChanged(Player.STATE_BUFFERING)
        }
        assertTrue(AlarmSpeakerRoute.isActive)
        assertEquals(1, fake.preferred.size)
    }

    @Test fun `another station gives the routing back`() {
        val fake = FakePlayer()
        AlarmSpeakerRoute.apply(context, fake.player)
        fake.listeners.toList().forEach { it.onMediaItemTransition(MediaItem.Builder().setMediaId("other").build(), 0) }
        assertFalse(AlarmSpeakerRoute.isActive)
        assertNull(fake.preferred.last())
    }

    @Test fun `starting another station gives the routing back, the same one does not`() {
        val fake = FakePlayer(mediaId = "") // the radio's own items have none
        AlarmSpeakerRoute.apply(context, fake.player, "alarm-station")
        AlarmSpeakerRoute.onStationStarting("alarm-station")
        assertTrue(AlarmSpeakerRoute.isActive)
        AlarmSpeakerRoute.onStationStarting("other")
        assertFalse(AlarmSpeakerRoute.isActive)
        assertNull(fake.preferred.last())
    }

    @Test fun `a rebuilt player gets the speaker again`() {
        val old = FakePlayer()
        AlarmSpeakerRoute.apply(context, old.player)
        val rebuilt = FakePlayer()
        AlarmSpeakerRoute.onPlayerCreated(rebuilt.player)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, rebuilt.preferred.single()?.type)
        assertTrue(old.listeners.isEmpty())
    }

    @Test fun `a rebuilt player after the alarm stays untouched`() {
        AlarmSpeakerRoute.apply(context, FakePlayer().player)
        AlarmSpeakerRoute.release()
        val rebuilt = FakePlayer()
        AlarmSpeakerRoute.onPlayerCreated(rebuilt.player)
        assertTrue(rebuilt.preferred.isEmpty())
    }

    @Test fun `alarm sound follows the headphones alone and lets go afterwards`() {
        val headset = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_WIRED_HEADSET).build()
        shadowOf(context.getSystemService(AudioManager::class.java)).setAudioDevicesForAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
            ImmutableList.of(headset),
        )
        val fake = FakePlayer()
        assertTrue(AlarmSpeakerRoute.followMedia(context, fake.player))
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, fake.preferred.single()?.type)

        AlarmSpeakerRoute.releaseMediaRoute()
        assertNull(fake.preferred.last())
        assertFalse(AlarmSpeakerRoute.isActive)
    }

    @Test fun `without headphones the alarm sound needs no route`() {
        val fake = FakePlayer()
        assertFalse(AlarmSpeakerRoute.followMedia(context, fake.player))
        assertTrue(fake.preferred.isEmpty())
    }

    @Test fun `the chosen speaker stays when the alarm sound ends`() {
        val fake = FakePlayer()
        AlarmSpeakerRoute.apply(context, fake.player)
        AlarmSpeakerRoute.releaseMediaRoute()
        assertTrue(AlarmSpeakerRoute.isActive)
    }
}
