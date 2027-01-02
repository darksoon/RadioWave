// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.AlarmSpeakerRoute
import de.darksoon.radiowave.core.player.AlarmVolumeStore
import de.darksoon.radiowave.core.player.RadioPlayerManager

/**
 * Buttons of the alarm notifications that are not a foreground service: "Snooze / Off" and
 * the swipe while the station plays, "Off" while snoozing. A receiver, because nothing of the
 * alarm runs in the background then and a receiver may always be started from a notification.
 */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val radio by lazy {
            EntryPointAccessors.fromApplication(context.applicationContext, AlarmEntryPoint::class.java)
                .radioPlayerManager()
        }
        // Not for a stale button: a newer alarm may just be starting.
        val endsAlarm = intent.action in PLAYING_ACTIONS && AlarmNotices.isPlaying(context)
        handle(context, intent.action) {
            // Only the radio: a podcast the user started meanwhile is left alone.
            radio.stop(pauseOtherPlayers = false)
        }
        // The alarm is over; swiped away, its station plays on as ordinary radio.
        if (endsAlarm) radio.endAlarm()
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AlarmEntryPoint {
        fun radioPlayerManager(): RadioPlayerManager
    }

    companion object {
        private const val LOG_TAG = "RadioWaveAlarm"
        const val ACTION_CANCEL_SNOOZE = "de.darksoon.radiowave.alarm.CANCEL_SNOOZE"
        const val ACTION_PLAYING_SNOOZE = "de.darksoon.radiowave.alarm.PLAYING_SNOOZE"
        const val ACTION_PLAYING_OFF = "de.darksoon.radiowave.alarm.PLAYING_OFF"
        const val ACTION_PLAYING_DISMISS = "de.darksoon.radiowave.alarm.PLAYING_DISMISS"
        private val PLAYING_ACTIONS = setOf(ACTION_PLAYING_SNOOZE, ACTION_PLAYING_OFF, ACTION_PLAYING_DISMISS)

        /** [stopRadio] is a parameter so tests need no Hilt graph. */
        internal fun handle(context: Context, action: String?, stopRadio: () -> Unit) {
            when (action) {
                ACTION_CANCEL_SNOOZE -> AlarmScheduler.cancelSnooze(context)
                ACTION_PLAYING_SNOOZE -> playing(context, AlarmCommand.SNOOZE, stopRadio)
                ACTION_PLAYING_OFF -> playing(context, AlarmCommand.OFF, stopRadio)
                ACTION_PLAYING_DISMISS -> playing(context, AlarmCommand.DISMISS, stopRadio)
            }
        }

        /** A command for the playing phase; also used by the watcher in [RadioAlarmRequests]. */
        internal fun playing(context: Context, command: AlarmCommand, stopRadio: () -> Unit) {
            val phase = if (AlarmNotices.isPlaying(context)) AlarmPhase.PLAYING else AlarmPhase.IDLE
            val step = AlarmFlow.step(phase, command)
            // The full-screen alarm closes: the playing phase ends with every command here.
            if (AlarmRinging.state.value?.phase == AlarmRinging.Phase.PLAYING) AlarmRinging.set(null)
            if (phase == AlarmPhase.IDLE) {
                // A stale button (the phase already ended): just tidy up.
                AlarmNotices.removeAlarmNotification(context)
                return
            }
            AlarmNotices.endPlaying(context)
            perform(context, step, AlarmNotices.playingSnoozeMinutes(context), stopRadio)
            // During its first minutes the tone service still holds notification 43 in the
            // foreground as a watchdog: it removes it and leaves.
            AlarmToneService.endedElsewhere(context)
        }

        /** True unless [step] ends only the alarm and leaves its station playing. */
        internal fun radioEnds(step: AlarmStep): Boolean = step.stopRadio || step.snooze || step.endService

        /** The effects of [step] that don't belong to the foreground service. */
        internal fun perform(context: Context, step: AlarmStep, snoozeMinutes: Int, stopRadio: () -> Unit) {
            if (step.stopRadio) {
                runCatching(stopRadio).onFailure { Log.w(LOG_TAG, "Could not stop the alarm stream", it) }
            }
            if (step.removeNotification) AlarmNotices.removeAlarmNotification(context)
            if (step.snooze) {
                val minutes = AlarmSchedule.sanitizeSnoozeMinutes(snoozeMinutes)
                val triggerAt = AlarmScheduler.snooze(context, minutes)
                if (triggerAt != null) {
                    // The volume record stays: the snoozed alarm sets it again, "Off" restores.
                    AlarmNotices.showSnoozed(context, triggerAt)
                } else {
                    // No exact-alarm access (anymore): a snooze that never rings would be
                    // worse than none, so this acts like "Off".
                    Log.w(LOG_TAG, "Snooze not possible, ending the alarm")
                    AlarmVolumeStore.restore(context)
                }
            }
            if (step.restoreVolume) AlarmVolumeStore.restore(context)
            // The alarm is over. If its station keeps playing (notification swiped away or
            // timed out) the speaker stays until the radio stops (AlarmSpeakerRoute's listener).
            if (step.next == AlarmPhase.IDLE && radioEnds(step)) AlarmSpeakerRoute.release()
        }
    }
}
