// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

/**
 * Watches the alarm's station while "Snooze / Off" is up. Pure rules, polled by
 * [RadioAlarmRequests]:
 * - radio paused or stopped (no error) for [STOPPED_GRACE_MS]: the user is awake, the alarm ends;
 * - the stream breaks off (error, or loading/buffering without playing) for [LOST_MS], and that
 *   started within [WATCH_MS] after the station began: nobody may be awake yet, so the
 *   fallback alarm tone rings after all (from the tone service, still in the foreground);
 * - later break-offs are left to the player's own reconnect logic.
 */
internal object AlarmStreamWatch {
    const val WATCH_MS = 5 * 60_000L
    const val LOST_MS = 30_000L
    const val STOPPED_GRACE_MS = 5_000L
    const val POLL_MS = 1_000L

    enum class Health { PLAYING, STOPPED, FAILING }

    enum class Verdict { CONTINUE, END_ALARM, RING_TONE }

    fun health(isPlaying: Boolean, isLoading: Boolean, isBuffering: Boolean, hasError: Boolean): Health = when {
        isPlaying -> Health.PLAYING
        hasError || isLoading || isBuffering -> Health.FAILING
        else -> Health.STOPPED
    }

    /**
     * @param sinceStartMs time since the alarm's station started playing.
     * @param notPlayingForMs how long the station has not been playing (0 while it plays);
     *   short gaps without an error inside a break-off don't reset it.
     * @param stoppedForMs how long [health] has been STOPPED without interruption.
     */
    fun verdict(health: Health, sinceStartMs: Long, notPlayingForMs: Long, stoppedForMs: Long): Verdict = when {
        health == Health.PLAYING -> Verdict.CONTINUE
        health == Health.STOPPED && stoppedForMs >= STOPPED_GRACE_MS -> Verdict.END_ALARM
        notPlayingForMs >= LOST_MS && sinceStartMs - notPlayingForMs < WATCH_MS -> Verdict.RING_TONE
        else -> Verdict.CONTINUE
    }

    /** Polled state of one watch; [update] gives the verdict for the latest player state. */
    class Tracker(private val startMs: Long) {
        private var notPlayingSince: Long? = null
        private var stoppedSince: Long? = null

        fun update(health: Health, nowMs: Long): Verdict {
            if (health == Health.PLAYING) {
                notPlayingSince = null
                stoppedSince = null
            } else {
                if (notPlayingSince == null) notPlayingSince = nowMs
                stoppedSince = if (health == Health.STOPPED) stoppedSince ?: nowMs else null
            }
            return verdict(
                health,
                sinceStartMs = nowMs - startMs,
                notPlayingForMs = notPlayingSince?.let { nowMs - it } ?: 0L,
                stoppedForMs = stoppedSince?.let { nowMs - it } ?: 0L,
            )
        }
    }
}
