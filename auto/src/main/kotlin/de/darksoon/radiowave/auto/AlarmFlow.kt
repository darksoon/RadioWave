// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

/**
 * Where a ringing radio alarm is. ARMED and RINGING run in [AlarmToneService] as a foreground
 * service (it waits for the station or plays the tone). In PLAYING the station plays in the
 * Media3 service and the buttons go to [AlarmActionReceiver]; for the first minutes the tone
 * service stays in the foreground as a watchdog (it can still ring the fallback tone if the
 * stream breaks off, see [AlarmStreamWatch]), after that it is only a plain notification.
 */
internal enum class AlarmPhase { IDLE, ARMED, RINGING, PLAYING }

internal enum class AlarmCommand {
    /** The station did not start: ring the fallback tone. */
    RING,

    /** The station plays. */
    PLAYING,

    /** The alarm is skipped (off, phone call). */
    DISARM,
    SNOOZE,

    /** "Off" button. */
    OFF,

    /** Notification swiped away. */
    DISMISS,

    /** Safety timeout, the playing notification's time is up or the radio was stopped elsewhere. */
    TIMEOUT,

    /** Tone service: the watch over the playing station is over, the stream held. */
    WATCH_END,

    /** Tone service: the playing alarm was ended by [AlarmActionReceiver] (its buttons, swipe). */
    ENDED_ELSEWHERE,
}

/** What to do for one command; executed by [AlarmToneService] or [AlarmActionReceiver]. */
internal data class AlarmStep(
    val next: AlarmPhase,
    val startTone: Boolean = false,
    val stopTone: Boolean = false,
    /** Stop the alarm's station (PLAYING only; a podcast started meanwhile stays). */
    val stopRadio: Boolean = false,
    /** Register the snooze and show "Snoozing until …" (falls back to [restoreVolume]). */
    val snooze: Boolean = false,
    /** Give the media volume back (see AlarmVolumeStore). */
    val restoreVolume: Boolean = false,
    /** Replace the foreground notification by the plain "Snooze / Off" one. */
    val showPlaying: Boolean = false,
    /** Remove the alarm notification 43. */
    val removeNotification: Boolean = false,
    /** Leave the foreground and stop the service (detaching the notification for [showPlaying]). */
    val endService: Boolean = false,
)

/** The alarm's state machine as a pure function, so every path can be unit tested. */
internal object AlarmFlow {
    fun step(phase: AlarmPhase, command: AlarmCommand): AlarmStep = when (phase) {
        AlarmPhase.IDLE -> AlarmStep(AlarmPhase.IDLE, endService = true)
        AlarmPhase.ARMED -> when (command) {
            AlarmCommand.RING -> AlarmStep(AlarmPhase.RINGING, startTone = true)
            // The station plays: "Snooze / Off" with the watchdog still in the foreground.
            AlarmCommand.PLAYING -> AlarmStep(AlarmPhase.PLAYING, showPlaying = true)
            // Nothing to snooze yet (no button while starting).
            AlarmCommand.SNOOZE, AlarmCommand.WATCH_END, AlarmCommand.ENDED_ELSEWHERE -> AlarmStep(AlarmPhase.ARMED)
            AlarmCommand.DISARM, AlarmCommand.OFF, AlarmCommand.DISMISS, AlarmCommand.TIMEOUT ->
                AlarmStep(AlarmPhase.IDLE, restoreVolume = true, removeNotification = true, endService = true)
        }
        AlarmPhase.RINGING -> when (command) {
            AlarmCommand.RING -> AlarmStep(AlarmPhase.RINGING, startTone = true)
            AlarmCommand.PLAYING, AlarmCommand.WATCH_END, AlarmCommand.ENDED_ELSEWHERE -> AlarmStep(AlarmPhase.RINGING)
            AlarmCommand.SNOOZE ->
                AlarmStep(AlarmPhase.IDLE, stopTone = true, snooze = true, removeNotification = true, endService = true)
            // Swiping the ringing tone away silences it, like "Off".
            AlarmCommand.DISARM, AlarmCommand.OFF, AlarmCommand.DISMISS, AlarmCommand.TIMEOUT ->
                AlarmStep(
                    AlarmPhase.IDLE,
                    stopTone = true,
                    restoreVolume = true,
                    removeNotification = true,
                    endService = true,
                )
        }
        AlarmPhase.PLAYING -> when (command) {
            AlarmCommand.SNOOZE ->
                AlarmStep(AlarmPhase.IDLE, stopRadio = true, snooze = true, removeNotification = true)
            AlarmCommand.OFF ->
                AlarmStep(AlarmPhase.IDLE, stopRadio = true, restoreVolume = true, removeNotification = true)
            // The radio keeps playing; only the alarm (and its volume) ends.
            AlarmCommand.DISMISS, AlarmCommand.TIMEOUT, AlarmCommand.DISARM ->
                AlarmStep(AlarmPhase.IDLE, restoreVolume = true, removeNotification = true)
            AlarmCommand.PLAYING -> AlarmStep(AlarmPhase.PLAYING)
            // The stream broke off during the watch: ring the fallback tone after all.
            AlarmCommand.RING -> AlarmStep(AlarmPhase.RINGING, startTone = true)
            // Watch over: the plain notification stays, the tone service leaves.
            AlarmCommand.WATCH_END -> AlarmStep(AlarmPhase.PLAYING, showPlaying = true, endService = true)
            // The receiver already did everything; the tone service leaves with the notification.
            AlarmCommand.ENDED_ELSEWHERE -> AlarmStep(AlarmPhase.IDLE, removeNotification = true, endService = true)
        }
    }
}
