// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.util.Log

/**
 * Tools to check on an emulator who changes the foreground state. Used in debuggable builds
 * only (see RadioWaveAutoService), never in a release.
 */
internal object ForegroundDebug {
    const val TAG = "RadioWaveFgs"

    /** Media3's grace period after a pause in ms (normally ten minutes), at service start. */
    const val PROPERTY_TIMEOUT_MS = "debug.radiowave.fgs_timeout_ms"

    /**
     * Any value: provoke a notification update at the worst moment of a start, right after our
     * own startForeground(). [PROVOKE_UNGUARDED] also leaves out [ForegroundStartGuard], to see
     * the failure it prevents.
     */
    const val PROPERTY_PROVOKE = "debug.radiowave.fgs_provoke"
    const val PROVOKE_UNGUARDED = "unguarded"

    /** `adb shell setprop <name> <value>` */
    fun property(name: String): String? = runCatching {
        ProcessBuilder("getprop", name).start().inputStream.bufferedReader().use { it.readText().trim() }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun log(message: String) {
        Log.i(TAG, message)
    }

    /** The calls that led here, nearest first: Media3's session classes and our own. */
    fun callers(): String = Throwable().stackTrace
        .filter { it.className.startsWith("androidx.media3.session.") || it.className.startsWith("de.darksoon.") }
        .filterNot { it.className == ForegroundDebug::class.java.name }
        .drop(1)
        .take(8)
        .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
}
