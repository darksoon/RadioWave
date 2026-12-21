// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import android.media.AudioManager

/**
 * Phone calls for the radio alarm: it never rings into a call, and the fallback tone falls
 * silent during one.
 *
 * Only a real phone call counts (ringing or in call). MODE_IN_COMMUNICATION is left out on
 * purpose: VoIP and messenger apps sometimes leave the audio mode there long after a call, and
 * an alarm that never rings is worse than one that rings over a video call.
 */
internal object AlarmCalls {
    fun isCall(mode: Int): Boolean = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE

    fun isCallActive(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java)?.mode?.let(::isCall) == true
}

/** What the ringing fallback tone does on each check (every second). Pure, for tests. */
internal enum class ToneAction {
    /** Keep ringing (restart a finished tone on Android 8). */
    RING,

    /** A call started: silence the tone and stop the safety timer. */
    PAUSE,

    /** Still in the call: stay silent. */
    STAY_PAUSED,

    /** The call ended: ring again with a fresh safety timer. */
    RESUME,

    /** The call ended but the alarm has been going on too long: end it like a timeout. */
    END,
}

internal object AlarmTonePolicy {
    /** Total time an alarm tone may span, including pauses for calls. */
    const val MAX_SPAN_MS = 30 * 60_000L

    fun next(inCall: Boolean, pausedForCall: Boolean, sinceRingStartMs: Long): ToneAction = when {
        inCall && pausedForCall -> ToneAction.STAY_PAUSED
        inCall -> ToneAction.PAUSE
        pausedForCall && sinceRingStartMs >= MAX_SPAN_MS -> ToneAction.END
        pausedForCall -> ToneAction.RESUME
        else -> ToneAction.RING
    }
}
