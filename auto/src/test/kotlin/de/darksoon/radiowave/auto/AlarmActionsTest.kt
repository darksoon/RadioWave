// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.AlarmVolumeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmActionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))
    private val alarms get() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val music = AudioManager.STREAM_MUSIC
    private var radioStops = 0
    private val stopRadio: () -> Unit = { radioStops++ }

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        audio.setStreamVolume(music, 2, 0)
    }

    // Process-wide singletons: no state may leak into the next test.
    @After fun resetRinging() {
        AlarmRinging.set(null)
        AlarmToneService.toneFactory = null
    }

    /** Robolectric has no system alarm tone. */
    private class FakeTone : AlarmTone {
        override var isPlaying = false
        override fun play() { isPlaying = true }
        override fun stop() { isPlaying = false }
    }

    private fun volume() = audio.getStreamVolume(music)

    /** State right after the station started: alarm volume set, playing notification up. */
    private fun playingAlarm() {
        AlarmVolumeStore.apply(context, 100)
        assertTrue(AlarmNotices.showPlaying(context, "Radio X", 9))
        assertNotNull(notifications.getNotification(AlarmNotices.ALARM_NOTIFICATION_ID))
    }

    private fun send(action: String) = AlarmActionReceiver.handle(context, action, stopRadio)

    @Test fun `snooze while playing stops the radio, snoozes and shows the notice`() {
        playingAlarm()
        send(AlarmActionReceiver.ACTION_PLAYING_SNOOZE)

        assertEquals(1, radioStops)
        assertNull(notifications.getNotification(AlarmNotices.ALARM_NOTIFICATION_ID))
        assertNotNull(notifications.getNotification(AlarmScheduler.SNOOZE_NOTIFICATION_ID))
        assertNotNull(AlarmScheduler.snoozedUntil(context))
        assertEquals(1, alarms.size)
        // Volume record kept for the snoozed alarm.
        assertEquals(audio.getStreamMaxVolume(music), volume())
        assertFalse(AlarmNotices.isPlaying(context))
    }

    @Test fun `off in the snooze notice cancels the snooze and restores the volume`() {
        playingAlarm()
        send(AlarmActionReceiver.ACTION_PLAYING_SNOOZE)
        send(AlarmActionReceiver.ACTION_CANCEL_SNOOZE)

        assertNull(AlarmScheduler.snoozedUntil(context))
        assertTrue(alarms.isEmpty())
        assertNull(notifications.getNotification(AlarmScheduler.SNOOZE_NOTIFICATION_ID))
        assertEquals(2, volume())
    }

    @Test fun `off while playing stops the radio and restores the volume`() {
        playingAlarm()
        send(AlarmActionReceiver.ACTION_PLAYING_OFF)

        assertEquals(1, radioStops)
        assertNull(notifications.getNotification(AlarmNotices.ALARM_NOTIFICATION_ID))
        assertEquals(2, volume())
        assertTrue(alarms.isEmpty())
    }

    @Test fun `swipe while playing keeps the radio and restores the volume`() {
        playingAlarm()
        send(AlarmActionReceiver.ACTION_PLAYING_DISMISS)

        assertEquals(0, radioStops)
        assertEquals(2, volume())
        assertFalse(AlarmNotices.isPlaying(context))
    }

    @Test fun `timeout of the playing notification keeps a volume the user changed`() {
        playingAlarm()
        audio.setStreamVolume(music, 5, 0)
        AlarmActionReceiver.playing(context, AlarmCommand.TIMEOUT, stopRadio)

        assertEquals(5, volume())
        assertNull(notifications.getNotification(AlarmNotices.ALARM_NOTIFICATION_ID))
    }

    @Test fun `a second button after the alarm ended does nothing more`() {
        playingAlarm()
        send(AlarmActionReceiver.ACTION_PLAYING_OFF)
        audio.setStreamVolume(music, 6, 0)
        send(AlarmActionReceiver.ACTION_PLAYING_SNOOZE)

        assertEquals(1, radioStops)
        assertNull(AlarmScheduler.snoozedUntil(context))
        assertEquals(6, volume())
    }

    @Test fun `snooze without exact alarm access ends the alarm instead`() {
        playingAlarm()
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        send(AlarmActionReceiver.ACTION_PLAYING_SNOOZE)

        assertNull(notifications.getNotification(AlarmScheduler.SNOOZE_NOTIFICATION_ID))
        assertEquals(2, volume())
    }

    @Test fun `receiver ignores other actions`() {
        AlarmScheduler.snooze(context, 9)
        AlarmActionReceiver.handle(context, "something.else", stopRadio)
        assertNotNull(AlarmScheduler.snoozedUntil(context))
    }

    private fun armedService() = Robolectric.buildService(
        AlarmToneService::class.java,
        Intent(context, AlarmToneService::class.java).setAction("de.darksoon.radiowave.alarm.ARM"),
    ).create().startCommand(0, 1)

    private fun deliverNext(controller: org.robolectric.android.controller.ServiceController<AlarmToneService>, id: Int) {
        controller.withIntent(shadowOf(context as Application).nextStartedService).startCommand(0, id)
    }

    @Test fun `station plays - snooze and off with full screen stay up from the foreground`() {
        val controller = armedService()
        val service = controller.get()
        assertEquals(AlarmNotices.ALARM_NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)

        AlarmToneService.playing(context, 10, "Radio X")
        deliverNext(controller, 2)

        // Still in the foreground (watchdog), with the playing alarm's notification.
        assertFalse(shadowOf(service).isForegroundStopped)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertTrue(AlarmToneService.watching)
        val shown = shadowOf(service).lastForegroundNotification
        assertEquals(AlarmNotices.ALARM_NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
        assertEquals(2, shown.actions.size)
        assertNotNull(shown.fullScreenIntent)
        assertNotNull(shown.contentIntent)
        assertTrue(AlarmNotices.isPlaying(context))
        assertEquals(10, AlarmNotices.playingSnoozeMinutes(context))
        assertEquals(AlarmRinging.Phase.PLAYING, AlarmRinging.state.value?.phase)
        assertEquals("Radio X", AlarmRinging.state.value?.stationName)
    }

    @Test fun `station plays, then the stream breaks off - the fallback tone rings`() {
        val tone = FakeTone()
        AlarmToneService.toneFactory = { tone }
        val controller = armedService()
        val service = controller.get()
        AlarmToneService.playing(context, 10, "Radio X")
        deliverNext(controller, 2)

        // The watcher in RadioAlarmRequests found the stream lost (AlarmStreamWatch.RING_TONE).
        AlarmToneService.ring(context, 10, AlarmToneCause.WIFI_ONLY)
        deliverNext(controller, 3)

        assertFalse(shadowOf(service).isStoppedBySelf)
        assertFalse(shadowOf(service).isForegroundStopped)
        assertEquals(AlarmRinging.Phase.TONE, AlarmRinging.state.value?.phase)
        assertEquals(AlarmToneCause.WIFI_ONLY, AlarmRinging.state.value?.toneCause)
        // The receiver's buttons are over; the tone's own ("Snooze / Off" to the service) act.
        assertFalse(AlarmNotices.isPlaying(context))
        assertFalse(AlarmToneService.watching)
        val shown = shadowOf(service).lastForegroundNotification
        assertEquals(
            context.getString(R.string.alarm_notification_fallback_wifi),
            shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString(),
        )
        assertEquals(2, shown.actions.size)
        assertTrue(tone.isPlaying)

        // "Off" from the tone ends everything.
        context.startService(AlarmToneService.buttonIntent(context, snooze = false))
        deliverNext(controller, 4)
        assertFalse(tone.isPlaying)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(AlarmRinging.state.value)
    }

    @Test fun `watch over - the plain notification stays, the service leaves`() {
        val controller = armedService()
        val service = controller.get()
        AlarmToneService.playing(context, 10, "Radio X")
        deliverNext(controller, 2)

        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(AlarmToneService.WATCH_SERVICE_MS + 1))

        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(AlarmToneService.watching)
        assertTrue(AlarmNotices.isPlaying(context))
        val shown = notifications.getNotification(AlarmNotices.ALARM_NOTIFICATION_ID)
        assertNotNull(shown)
        assertEquals(2, shown.actions.size)
        // A late re-post must not open the full screen again.
        assertNull(shown.fullScreenIntent)
        controller.destroy()
        assertEquals(AlarmRinging.Phase.PLAYING, AlarmRinging.state.value?.phase)
    }

    @Test fun `off from the receiver during the watch ends the watchdog`() {
        AlarmVolumeStore.apply(context, 100)
        val controller = armedService()
        val service = controller.get()
        AlarmToneService.playing(context, 10, "Radio X")
        deliverNext(controller, 2)

        send(AlarmActionReceiver.ACTION_PLAYING_OFF)
        assertEquals(1, radioStops)
        assertEquals(2, volume())
        deliverNext(controller, 3)

        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).notificationShouldRemoved)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(AlarmRinging.state.value)
        // Volume restored once, not again by the service.
        assertEquals(2, volume())
    }

    @Test fun `alarm after an app update without a stored plan still arms at once`() {
        // No MissedAlarms plan (1.0.23 stored none, app not opened since the update).
        de.darksoon.radiowave.core.player.MissedAlarms.clearPlan(context)

        assertTrue(AlarmToneService.armOnFire(context))

        val started = shadowOf(context as Application).nextStartedService
        assertEquals("de.darksoon.radiowave.alarm.ARM", started.action)
        val controller = Robolectric.buildService(AlarmToneService::class.java, started).create().startCommand(0, 1)
        assertEquals(AlarmNotices.ALARM_NOTIFICATION_ID, shadowOf(controller.get()).lastForegroundNotificationId)
        assertNotNull(shadowOf(controller.get()).lastForegroundNotification.fullScreenIntent)
        assertEquals(AlarmRinging.Phase.STARTING, AlarmRinging.state.value?.phase)
    }

    @Test fun `alarm that turns out to be switched off ends the armed service at once`() {
        AlarmVolumeStore.apply(context, 100)
        assertTrue(AlarmToneService.armOnFire(context))
        val controller = Robolectric.buildService(
            AlarmToneService::class.java,
            shadowOf(context as Application).nextStartedService,
        ).create().startCommand(0, 1)
        val service = controller.get()

        // ring(): settings say the alarm is off.
        AlarmToneService.disarm(context)
        deliverNext(controller, 2)

        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).notificationShouldRemoved)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(AlarmRinging.state.value)
        assertEquals(2, volume())
    }

    @Test fun `no arming during a phone call`() {
        audio.mode = AudioManager.MODE_IN_CALL
        try {
            assertFalse(AlarmToneService.armOnFire(context))
            assertNull(shadowOf(context as Application).nextStartedService)
        } finally {
            audio.mode = AudioManager.MODE_NORMAL
        }
    }

    @Test fun `service disarm removes the notification and restores the volume`() {
        AlarmVolumeStore.apply(context, 100)
        val controller = Robolectric.buildService(
            AlarmToneService::class.java,
            Intent(context, AlarmToneService::class.java).setAction("de.darksoon.radiowave.alarm.ARM"),
        ).create().startCommand(0, 1)
        val service = controller.get()

        AlarmToneService.disarm(context)
        controller.withIntent(shadowOf(context as Application).nextStartedService).startCommand(0, 2)

        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).notificationShouldRemoved)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(2, volume())
        assertFalse(AlarmNotices.isPlaying(context))
    }

    @Test fun `full-screen state follows the alarm from start to playing to off`() {
        AlarmRinging.set(null)
        val controller = Robolectric.buildService(
            AlarmToneService::class.java,
            Intent(context, AlarmToneService::class.java).setAction("de.darksoon.radiowave.alarm.ARM"),
        ).create().startCommand(0, 1)
        assertEquals(AlarmRinging.Phase.STARTING, AlarmRinging.state.value?.phase)
        // The starting notification opens the full-screen alarm.
        assertNotNull(notifications.getNotification(AlarmNotices.ALARM_NOTIFICATION_ID).fullScreenIntent)

        AlarmToneService.playing(context, 9, "Radio X")
        controller.withIntent(shadowOf(context as Application).nextStartedService).startCommand(0, 2)
        val playing = AlarmRinging.state.value
        assertEquals(AlarmRinging.Phase.PLAYING, playing?.phase)
        assertEquals("Radio X", playing?.stationName)
        controller.destroy()
        // The playing alarm outlives the tone service.
        assertEquals(AlarmRinging.Phase.PLAYING, AlarmRinging.state.value?.phase)

        send(AlarmActionReceiver.ACTION_PLAYING_OFF)
        assertNull(AlarmRinging.state.value)
    }

    @Test fun `full-screen state ends when the alarm is disarmed`() {
        val controller = Robolectric.buildService(
            AlarmToneService::class.java,
            Intent(context, AlarmToneService::class.java).setAction("de.darksoon.radiowave.alarm.ARM"),
        ).create().startCommand(0, 1)

        AlarmToneService.disarm(context)
        controller.withIntent(shadowOf(context as Application).nextStartedService).startCommand(0, 2)

        assertNull(AlarmRinging.state.value)
    }

    @Test fun `full-screen snooze while the tone rings goes to the tone service`() {
        AlarmRinging.set(AlarmRinging.State(AlarmRinging.Phase.TONE, null, 9))

        AlarmRinging.snooze(context)

        val started = shadowOf(context as Application).nextStartedService
        assertEquals(AlarmToneService.buttonIntent(context, snooze = true).action, started.action)
        assertEquals(AlarmToneService::class.java.name, started.component?.className)
    }

    @Test fun `full-screen off while the tone rings goes to the tone service`() {
        AlarmRinging.set(AlarmRinging.State(AlarmRinging.Phase.TONE, null, 9))

        AlarmRinging.off(context)

        assertEquals(
            AlarmToneService.buttonIntent(context, snooze = false).action,
            shadowOf(context as Application).nextStartedService.action,
        )
    }

    @Test fun `full-screen buttons while the station plays go to the receiver`() {
        AlarmRinging.set(AlarmRinging.State(AlarmRinging.Phase.PLAYING, "Radio X", 9))

        AlarmRinging.snooze(context)

        val sent = shadowOf(context as Application).broadcastIntents.last()
        assertEquals(AlarmActionReceiver.ACTION_PLAYING_SNOOZE, sent.action)
    }

    @Test fun `full-screen buttons do nothing while the station starts`() {
        AlarmRinging.set(AlarmRinging.State(AlarmRinging.Phase.STARTING, null, 9))

        AlarmRinging.off(context)

        assertNull(shadowOf(context as Application).nextStartedService)
        assertTrue(shadowOf(context as Application).broadcastIntents.isEmpty())
    }

    @Test fun `swiping the playing alarm away keeps the station on the speaker`() {
        val dismiss = AlarmFlow.step(AlarmPhase.PLAYING, AlarmCommand.DISMISS)
        val timeout = AlarmFlow.step(AlarmPhase.PLAYING, AlarmCommand.TIMEOUT)
        assertFalse(AlarmActionReceiver.radioEnds(dismiss))
        assertFalse(AlarmActionReceiver.radioEnds(timeout))
        assertTrue(AlarmActionReceiver.radioEnds(AlarmFlow.step(AlarmPhase.PLAYING, AlarmCommand.OFF)))
        assertTrue(AlarmActionReceiver.radioEnds(AlarmFlow.step(AlarmPhase.PLAYING, AlarmCommand.SNOOZE)))
        assertTrue(AlarmActionReceiver.radioEnds(AlarmFlow.step(AlarmPhase.RINGING, AlarmCommand.OFF)))
    }
}
