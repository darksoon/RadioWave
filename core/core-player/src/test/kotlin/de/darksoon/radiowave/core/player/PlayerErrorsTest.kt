// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import androidx.media3.common.PlaybackException
import de.darksoon.radiowave.core.model.PlayerError
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlayerErrorsTest {
    private fun map(code: Int) = PlayerErrors.map(PlaybackException("Source error", null, code))

    @Test
    fun `connection problems are network errors`() {
        assertEquals(PlayerError.NetworkError, map(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlayerError.NetworkError, map(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
    }

    @Test
    fun `everything else is a station that is not available, never a raw message`() {
        listOf(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        ).forEach { assertEquals(PlayerError.StreamBroken, map(it)) }
    }
}
