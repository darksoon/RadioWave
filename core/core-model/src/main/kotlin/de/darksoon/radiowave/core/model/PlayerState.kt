// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * Represents the current state of the audio player.
 */
data class PlayerState(
    val currentStation: Station? = null,
    val isPlaying: Boolean = false,
    val isMuted: Boolean = false,
    val isBuffering: Boolean = false,
    val isLoading: Boolean = false,
    val sessionStartedAtElapsedMs: Long? = null,
    val playedDurationMs: Long = 0L,
    val error: PlayerError? = null,
    val metadata: StreamMetadata? = null,
    /** Hint shown next to the player state, see [PlayerNotice]. */
    val notice: PlayerNotice? = null,
    /** Goes up whenever the user jumps to another moment of the stream (rewind). */
    val jumpCount: Int = 0,
    /** True while something is audible that was heard before (rewind). */
    val isReplay: Boolean = false,
)

/** Hints about a stream that may not work as expected. */
enum class PlayerNotice {
    /** Only digital silence arrives, even after switching to another stream variant. */
    SilentStream,

    /** No network: the player keeps trying for some minutes and goes on by itself. */
    WaitingForNetwork,
}

