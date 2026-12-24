// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the service in the foreground between our own `startForeground()` (widget, tile,
 * reminder, alarm, media key) and the moment Media3 takes over.
 *
 * Media3 decides on every notification update whether the service belongs in the foreground, and
 * it asks its own media controller, which learns about the player one main-thread message late.
 * Any update in between (new title, artwork loaded, buttons, timeline, another player) counts as
 * "paused", and Media3 answers with `stopForeground()`. More than ten minutes after the last
 * playback nothing softens that. Android then refuses to let the service back in from the
 * background: the radio, or the alarm, plays without a foreground service and can be killed.
 *
 * So while a start is running no update gets through, whatever triggered it. As soon as the
 * player has been buffering or playing for a whole [TICK_MS], one update is requested; Media3
 * then sees the running player, enters the foreground itself and the guard is done. If nothing
 * plays any more, or after [MAX_HOLD_MS], the guard also ends and lets Media3 decide, so a
 * failed start never keeps the service in the foreground. Main thread only.
 */
internal class ForegroundStartGuard(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    /** Whoever asked for the start is still working on it. */
    private val startPending: () -> Boolean,
    /** The radio or an episode is loading, buffering or playing. */
    private val playerActive: () -> Boolean,
    /** The session's player wants to play and is buffering or ready: what Media3 asks for. */
    private val playerEngaged: () -> Boolean,
    private val notificationShowing: () -> Boolean,
    /** Makes Media3 update its notification now; comes back through [allowUpdate]. */
    private val requestUpdate: () -> Unit,
    private val log: (String) -> Unit = {},
) {
    /** True while Media3 must not touch the foreground state. */
    var holding = false
        private set

    private var job: Job? = null
    private var startedAtMs = 0L
    private var engagedBefore = false
    private var idleBefore = false
    private var suppressed = false
    private var handingOver = false
    private var tookOver = false

    /** Our own `startForeground()` succeeded. A newer start begins anew. */
    fun begin() {
        job?.cancel()
        holding = true
        startedAtMs = nowMs()
        engagedBefore = false
        idleBefore = false
        suppressed = false
        log("start guard: on")
        job = scope.launch {
            do {
                delay(TICK_MS)
            } while (!tick())
        }
    }

    /** Media3 wants to update the notification; false = not now. */
    fun allowUpdate(startInForegroundRequired: Boolean): Boolean {
        if (!holding) return true
        if (handingOver && startInForegroundRequired) {
            tookOver = true
            return true
        }
        suppressed = true
        return false
    }

    /** True when the guard is done. */
    private fun tick(): Boolean {
        if (nowMs() - startedAtMs >= MAX_HOLD_MS) return finish("time limit")
        val engaged = playerEngaged()
        // Twice in a row: by now Media3's controller knows about it as well.
        if (engaged && engagedBefore && handOver()) {
            holding = false
            log("start guard: off, Media3 took over")
            return true
        }
        engagedBefore = engaged
        val idle = !engaged && !startPending() && !playerActive()
        // Also twice: a retry may follow an error right away.
        if (idle && idleBefore) return finish("nothing plays")
        idleBefore = idle
        return false
    }

    private fun handOver(): Boolean {
        tookOver = false
        handingOver = true
        requestUpdate()
        handingOver = false
        return tookOver
    }

    private fun finish(reason: String): Boolean {
        holding = false
        log("start guard: off, $reason")
        // Not after whoever started it has removed the notification: it would come back.
        if (suppressed && notificationShowing()) requestUpdate()
        return true
    }

    companion object {
        const val TICK_MS = 500L

        /** Longer than the alarm waits for its station (30 s), the longest start there is. */
        const val MAX_HOLD_MS = 45_000L
    }
}

/**
 * Media3 also re-posts a notification once its artwork is loaded, without asking the service.
 * While [guard] holds that is dropped as well; the update at the end of the start has the artwork.
 */
@UnstableApi
internal class GuardedNotificationProvider(
    private val provider: MediaNotification.Provider,
    private val guard: ForegroundStartGuard,
) : MediaNotification.Provider {

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification =
        provider.createNotification(mediaSession, mediaButtonPreferences, actionFactory) { notification ->
            if (guard.allowUpdate(startInForegroundRequired = false)) {
                onNotificationChangedCallback.onNotificationChanged(notification)
            }
        }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean =
        provider.handleCustomCommand(session, action, extras)

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        provider.notificationChannelInfo
}
