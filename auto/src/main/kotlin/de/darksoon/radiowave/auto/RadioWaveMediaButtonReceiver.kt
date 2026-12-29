// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Media3's [MediaButtonReceiver] with RadioWave's guards for playback resumption.
 *
 * The base receiver turns a play button (headset, Bluetooth device, System UI card) into
 * `startForegroundService()` of [RadioWaveAutoService]. From that moment Android requires the
 * service to reach the foreground within a few seconds, or it crashes the app. So the cases in
 * which RadioWave must NOT play are refused here, before any service is started:
 *  - the user turned off "Mit Medientasten fortsetzen",
 *  - a phone call is ringing or active.
 * The remaining failure cases (no station, Wi-Fi-only lock, audio focus refused) are handled in
 * the service, which enters the foreground right away and leaves it again if nothing plays.
 */
@UnstableApi
class RadioWaveMediaButtonReceiver : MediaButtonReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReceiverEntryPoint {
        fun settingsRepository(): SettingsRepository
    }

    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val enabled = runCatching {
            val settings = EntryPointAccessors
                .fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
                .settingsRepository()
            // Fresh read (DataStore keeps it in memory after the first load), not
            // initialSnapshotBlocking(), which is frozen at the first read of the process.
            runBlocking { withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) { settings.data.first() } }
                ?.resumeOnMediaButton
                ?: true
        }.getOrDefault(true)
        if (!enabled) {
            Log.i(LOG_TAG, "Media button resumption disabled in settings")
            return false
        }
        if (isCallActive(context)) {
            Log.i(LOG_TAG, "Call active, ignoring media button resumption")
            return false
        }
        CrashRecorder.step(CrashStep.ASK_FGS_MEDIA_BUTTON)
        return true
    }

    private fun isCallActive(context: Context): Boolean {
        val mode = context.getSystemService(AudioManager::class.java)?.mode ?: return false
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    private companion object {
        const val LOG_TAG = "RadioWaveMediaButton"
        /** onReceive runs on the main thread; never block it on a stuck DataStore. */
        const val SETTINGS_READ_TIMEOUT_MS = 1_000L
    }
}
