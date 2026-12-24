// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the full-screen alarm (lock screen) shows, and its two buttons.
 *
 * The state lives in this process only: [AlarmToneService] and [AlarmActionReceiver] set it as
 * the alarm moves through [AlarmFlow]; null means no alarm is ringing and the screen closes.
 * The screen itself (AlarmRingingActivity) is in the app module and is opened by the
 * full-screen intent of the alarm notification. Without the full-screen access (Android 14+)
 * or with the screen on and unlocked, Android shows that notification as heads-up instead.
 */
object AlarmRinging {
    private const val LOG_TAG = "RadioWaveAlarm"

    /** The lock-screen alarm activity (app module). */
    const val ACTIVITY_CLASS = "de.darksoon.radiowave.AlarmRingingActivity"
    private const val ACTIVITY_REQUEST_CODE = 0x4A1F

    enum class Phase {
        /** Waiting for the station (up to 30 s); no buttons yet. */
        STARTING,

        /** The station plays. */
        PLAYING,

        /** The fallback alarm tone rings. */
        TONE,
    }

    data class State(
        val phase: Phase,
        val stationName: String?,
        val snoozeMinutes: Int,
        /** Only for [Phase.TONE]. */
        val toneCause: AlarmToneCause = AlarmToneCause.UNREACHABLE,
    )

    private val mutableState = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = mutableState.asStateFlow()

    internal fun set(state: State?) {
        mutableState.value = state
    }

    /** Snooze from the full-screen alarm; same effect as the notification button. */
    fun snooze(context: Context) = press(context, snooze = true)

    /** "Off" from the full-screen alarm; same effect as the notification button. */
    fun off(context: Context) = press(context, snooze = false)

    private fun press(context: Context, snooze: Boolean) {
        when (state.value?.phase) {
            Phase.PLAYING -> context.sendBroadcast(
                Intent(context, AlarmActionReceiver::class.java).setAction(
                    if (snooze) AlarmActionReceiver.ACTION_PLAYING_SNOOZE else AlarmActionReceiver.ACTION_PLAYING_OFF,
                ),
            )
            Phase.TONE -> runCatching {
                // The tone service is in the foreground and the screen is visible.
                context.startService(AlarmToneService.buttonIntent(context, snooze))
            }.onFailure { Log.w(LOG_TAG, "Could not reach the alarm tone service", it) }
            // Nothing to stop yet; the buttons are disabled while the station starts.
            Phase.STARTING, null -> Unit
        }
    }

    /** Opens the full-screen alarm (notification tap and full-screen intent). */
    internal fun activityIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            ACTIVITY_REQUEST_CODE,
            Intent()
                .setComponent(ComponentName(context.packageName, ACTIVITY_CLASS))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
