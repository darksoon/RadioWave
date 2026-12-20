// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.coordination

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the app's independent players (live radio, podcasts) from playing at the same time.
 *
 * Each player registers a pause callback for its [PlaybackSource] and reports
 * [onPlaybackStarting] before it starts or resumes. All other registered players are then
 * paused on the main thread. The players share audio focus as well, so this is the explicit,
 * immediate path; the focus change is the backstop.
 *
 * Deliberately tiny: no state machine, no ownership of players — the radio logic in
 * PlayerControllerImpl stays untouched apart from one call when it requests audio focus.
 */
@Singleton
class PlaybackCoordinator @Inject constructor() {

    private val pausers = ConcurrentHashMap<PlaybackSource, () -> Unit>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** Registers (or replaces) the pause callback of [source]. Called on the main thread. */
    fun registerPauser(source: PlaybackSource, pause: () -> Unit) {
        pausers[source] = pause
    }

    fun unregisterPauser(source: PlaybackSource) {
        pausers.remove(source)
    }

    /** Pauses every registered player except [except] (sleep timer: everything stops). */
    fun pauseAll(except: PlaybackSource? = null) {
        pausers.forEach { (source, pause) ->
            if (source == except) return@forEach
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runCatching(pause)
            } else {
                mainHandler.post { runCatching(pause) }
            }
        }
    }

    /** [source] is about to play: pause every other registered player. */
    fun onPlaybackStarting(source: PlaybackSource) = pauseAll(except = source)

    @Volatile
    private var episodeListener: ((ended: Boolean) -> Unit)? = null

    /**
     * The sleep timer ("until the end of the episode") listens here: `true` = the episode
     * played to its end, `false` = it was paused before. Null removes the listener.
     */
    fun setEpisodeListener(listener: ((ended: Boolean) -> Unit)?) {
        episodeListener = listener
    }

    /** A podcast episode played to its end. Delivered on the main thread. */
    fun onEpisodeEnded() = notifyEpisode(ended = true)

    /** A playing podcast episode was paused or stopped before its end. */
    fun onEpisodePaused() = notifyEpisode(ended = false)

    private fun notifyEpisode(ended: Boolean) {
        val listener = episodeListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { listener(ended) }
        } else {
            mainHandler.post { runCatching { listener(ended) } }
        }
    }
}

enum class PlaybackSource {
    RADIO,
    PODCAST,
}
