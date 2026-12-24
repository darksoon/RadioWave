// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import androidx.media3.common.PlaybackException
import de.darksoon.radiowave.core.model.PlayerError

/** What a playback failure means for the user; the technical message only goes to the log. */
internal object PlayerErrors {
    fun map(error: PlaybackException): PlayerError = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        -> PlayerError.NetworkError

        // HTTP errors, unreadable or unsupported streams, a web page instead of audio, …:
        // nothing the user could do but pick another station.
        else -> PlayerError.StreamBroken
    }
}
