// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

/**
 * The podcast player as the main session sees it (adapter around PodcastPlayer; a fake in tests).
 */
internal interface HostablePodcastPlayer<P> {
    fun player(): P

    /** The main session shows [player] now; the podcast's own service hands over. */
    fun attach()

    /** The main session shows the radio again; an idle player is freed. */
    fun detach()

    fun pause()

    fun saveProgress()
}

/**
 * Which player the main media session (RadioWaveAutoService: Android Auto, notification 42,
 * media keys) shows: the radio player or the podcast player.
 *
 * Order matters and is the reason this is its own class:
 * - podcast in: attach first (the podcast service drops its session), then swap;
 * - radio back: pause the episode first — a still-playing player would otherwise move back to
 *   the podcast service and show a second notification next to the radio — then swap, then
 *   detach (which may free the player, so never while the session still holds it).
 */
internal class SessionPlayerSwitch<P>(
    private val podcast: HostablePodcastPlayer<P>,
    private val radioPlayer: () -> P,
    private val setSessionPlayer: (P) -> Unit,
    private val onSwitched: () -> Unit = {},
) {
    var podcastPresented: Boolean = false
        private set

    /** Returns true when it switched (false: the podcast player was shown already). */
    fun presentPodcast(): Boolean {
        if (podcastPresented) return false
        podcastPresented = true
        podcast.attach()
        setSessionPlayer(podcast.player())
        onSwitched()
        return true
    }

    /** Returns true when it switched (false: the radio player was shown already). */
    fun presentRadio(): Boolean {
        if (!podcastPresented) return false
        podcastPresented = false
        podcast.pause()
        podcast.saveProgress()
        setSessionPlayer(radioPlayer())
        podcast.detach()
        onSwitched()
        return true
    }

    /** The session is going away: stop and free the episode without touching the session. */
    fun release() {
        if (!podcastPresented) return
        podcastPresented = false
        podcast.pause()
        podcast.saveProgress()
        podcast.detach()
    }
}

/**
 * Lets only one of the two cold-start paths (the service's own media-key handling and Media3's
 * playback resumption) start the last episode: both can fire for the same key press.
 */
internal class StartGate(private val clock: () -> Long, private val windowMs: Long) {
    private var startedAtMs: Long? = null

    /** True for the first caller within [windowMs]; later callers must not start again. */
    fun tryEnter(): Boolean {
        val now = clock()
        val last = startedAtMs
        if (last != null && now - last in 0L until windowMs) return false
        startedAtMs = now
        return true
    }
}
