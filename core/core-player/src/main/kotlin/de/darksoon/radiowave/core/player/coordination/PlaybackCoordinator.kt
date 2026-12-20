// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.coordination

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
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
 * It also remembers the source that started last ([lastSource], kept across process death)
 * and tells [StartListener]s about each start — the media session service uses both to show
 * and resume the right player (Android Auto, resume with a media button).
 *
 * Deliberately tiny: no state machine, no ownership of players — the radio logic in
 * PlayerControllerImpl stays untouched apart from one call when it requests audio focus.
 */
@Singleton
class PlaybackCoordinator @Inject constructor(
    private val memory: PlaybackSourceMemory,
) {
    /** Without persistence (tests). */
    constructor() : this(PlaybackSourceMemory.NONE)

    fun interface StartListener {
        /** Main thread, after the other players were paused. */
        fun onPlaybackStarting(source: PlaybackSource)
    }

    private val pausers = ConcurrentHashMap<PlaybackSource, () -> Unit>()
    private val startListeners = CopyOnWriteArraySet<StartListener>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** Registers (or replaces) the pause callback of [source]. Called on the main thread. */
    fun registerPauser(source: PlaybackSource, pause: () -> Unit) {
        pausers[source] = pause
    }

    fun unregisterPauser(source: PlaybackSource) {
        pausers.remove(source)
    }

    fun addStartListener(listener: StartListener) {
        startListeners += listener
    }

    fun removeStartListener(listener: StartListener) {
        startListeners -= listener
    }

    /** The source that started last, or null if nothing ever played (or it isn't known). */
    fun lastSource(): PlaybackSource? = memory.lastSource()

    /** Pauses every registered player except [except] (sleep timer: everything stops). */
    fun pauseAll(except: PlaybackSource? = null) {
        pausers.forEach { (source, pause) ->
            if (source == except) return@forEach
            onMain { runCatching(pause) }
        }
    }

    /** [source] is about to play: pause every other registered player. */
    fun onPlaybackStarting(source: PlaybackSource) {
        runCatching { memory.remember(source) }
        pauseAll(except = source)
        startListeners.forEach { listener ->
            onMain { runCatching { listener.onPlaybackStarting(source) } }
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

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
        onMain { runCatching { listener(ended) } }
    }
}

enum class PlaybackSource {
    RADIO,
    PODCAST,
    ;

    companion object {
        fun parse(value: String?): PlaybackSource? = entries.firstOrNull { it.name == value }
    }
}
