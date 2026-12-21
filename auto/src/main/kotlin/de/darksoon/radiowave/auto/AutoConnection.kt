// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionCommand

/**
 * What an accepted controller (Android Auto, Assistant, System UI, Bluetooth, the app itself —
 * see RadioWaveAutoService's allowlist) may do: browse the library, search, control playback,
 * plus RadioWave's own commands.
 *
 * Deliberately built from Media3's DEFAULT_* constants and not from `super.onConnect()`: since
 * Media3 1.11 the default `onConnect()` only returns a placeholder with NO commands (Media3 then
 * asks `onConnectAsync()` instead). Extending that placeholder accepted Android Auto without the
 * library commands, so it got no browse root ("The content of your application is not able to
 * load", Play review of 1.0.23).
 */
@UnstableApi
internal object AutoConnection {

    fun accepted(customCommands: List<SessionCommand>): ConnectionResult {
        val sessionCommands = ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
            .buildUpon()
            .apply { customCommands.forEach { add(it) } }
            .build()
        return ConnectionResult.accept(sessionCommands, ConnectionResult.DEFAULT_PLAYER_COMMANDS)
    }
}
