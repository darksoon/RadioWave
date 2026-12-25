// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import java.io.IOException

/** Ends reading from the rewind buffer; the player reacts to [reason] (network errors stay as they are). */
internal class TimeshiftException(
    val reason: Reason,
    detail: String? = null,
    /** [Reason.FORMAT_CHANGE]: the media time at which the new format starts. */
    val positionUs: Long = 0L,
    cause: Throwable? = null,
) : IOException(detail ?: reason.name, cause) {
    enum class Reason {
        /** Not a continuous MP3/AAC stream. */
        UNSUPPORTED,

        /** The buffer cannot be written. */
        STORAGE,

        /** The position is no longer in the buffer. */
        POSITION_LOST,

        /** Codec, sample rate or channels change here; the decoder has to start afresh. */
        FORMAT_CHANGE,

        /** The buffer was closed (station switched, stopped). */
        CLOSED,
    }

    companion object {
        fun find(error: Throwable?): TimeshiftException? =
            generateSequence(error) { it.cause }.take(MAX_CAUSES).filterIsInstance<TimeshiftException>().firstOrNull()

        private const val MAX_CAUSES = 12
    }
}
