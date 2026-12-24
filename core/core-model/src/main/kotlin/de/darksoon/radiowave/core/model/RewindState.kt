// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * What the player shows about rewinding the live stream. All times are broadcast times as wall
 * clock (epoch millis): [liveMs] is now, [heardMs] when the audible moment was on air.
 */
data class RewindState(
    val status: Status = Status.OFF,
    val windowMinutes: Int = 0,
    /** Oldest moment that can still be played. */
    val startMs: Long = 0L,
    val heardMs: Long = 0L,
    val liveMs: Long = 0L,
    val isLive: Boolean = true,
    /** Songs inside the window, oldest first. */
    val songs: List<RewindSong> = emptyList(),
) {
    enum class Status {
        /** Switched off, or not used for this playback (nothing playing, radio alarm). */
        OFF,

        /** Switched on, the stream is still connecting. */
        PREPARING,
        READY,

        /** This station's stream format cannot be rewound. */
        UNSUPPORTED,

        /** Not enough free storage. */
        NO_SPACE,
    }

    val behindLiveMs: Long get() = if (isLive) 0L else (liveMs - heardMs).coerceAtLeast(0L)

    /** True when there is anything before the audible moment. */
    val canGoBack: Boolean get() = status == Status.READY && heardMs - startMs >= MIN_STEP_MS

    companion object {
        const val STEP_MS = 10_000L
        private const val MIN_STEP_MS = 1_000L
    }
}

/** A song inside the rewind window; [id] is what the player needs to jump there. */
data class RewindSong(
    val id: Long,
    val title: String,
    val artist: String?,
    val startedAtMs: Long,
)
