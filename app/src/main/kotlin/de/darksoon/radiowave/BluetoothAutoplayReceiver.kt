// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import de.darksoon.radiowave.auto.BluetoothAutoplayNotice
import de.darksoon.radiowave.auto.CarProjection
import de.darksoon.radiowave.core.data.bluetooth.BluetoothAutoplayPolicy
import de.darksoon.radiowave.core.data.bluetooth.BluetoothAutoplayStore
import de.darksoon.radiowave.core.data.bluetooth.BluetoothConnectionDebouncer
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Bluetooth autoplay (opt-in, per device): when a paired audio device the user enabled
 * connects via A2DP and stays connected for [BluetoothAutoplayPolicy.SETTLE_MS], start the
 * last station (or the chosen favourite).
 *
 * Only enabled as a component while the feature is on (see [BluetoothAutoplayStore]).
 * Receiving the broadcast needs BLUETOOTH_CONNECT on Android 12+ (asked for when the user
 * turns the feature on).
 *
 * Limits, honestly: since Android 12 an app may not start a foreground service from the
 * background, and a Bluetooth connection is not one of the documented exemptions. Some
 * Android versions still allow it for a few seconds after such a broadcast; if the start is
 * refused — or, on Android 17, background audio stays muted because the start was not a user
 * action — a notification "tap to play" appears instead ([BluetoothAutoplayNotice]).
 */
class BluetoothAutoplayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: return
        val address = device.address ?: return
        val now = SystemClock.elapsedRealtime()
        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)) {
            BluetoothProfile.STATE_DISCONNECTED -> debouncer.disconnected(address, now)
            BluetoothProfile.STATE_CONNECTED -> onConnected(context.applicationContext, address, isCarAudio(device), now)
            else -> Unit
        }
    }

    private fun onConnected(context: Context, address: String, carAudio: Boolean, connectedAt: Long) {
        debouncer.connected(address, connectedAt)
        val store = BluetoothAutoplayStore(context)
        val settings = store.state
        if (!settings.enabled || address !in settings.deviceAddresses) return
        val pending = goAsync()
        scope.launch {
            try {
                // Car radios: give Android Auto time to start its projection first, so the
                // car is recognised and its own autoplay setting decides instead.
                val settle = if (carAudio) BluetoothAutoplayPolicy.CAR_SETTLE_MS else BluetoothAutoplayPolicy.SETTLE_MS
                delay(settle)
                val projecting = CarProjection.isConnected(context)
                evaluate(context, store, address, connectedAt, settle, projecting)
            } catch (error: Exception) {
                Log.w(TAG, "Bluetooth autoplay failed", error)
            } finally {
                pending.finish()
            }
        }
    }

    private fun evaluate(
        context: Context,
        store: BluetoothAutoplayStore,
        address: String,
        connectedAt: Long,
        settleMs: Long,
        androidAutoConnected: Boolean,
    ) {
        val settings = store.state
        val audio = context.getSystemService(AudioManager::class.java)
        val uiMode = context.getSystemService(UiModeManager::class.java)
        val (lastDevice, lastAt) = store.lastStart()
        val nowWall = System.currentTimeMillis()
        val decision = BluetoothAutoplayPolicy.decide(
            BluetoothAutoplayPolicy.Input(
                enabled = settings.enabled,
                deviceAllowed = address in settings.deviceAddresses,
                connectionStable = debouncer.isStable(
                    address = address,
                    connectedAt = connectedAt,
                    now = SystemClock.elapsedRealtime(),
                    settleMs = settleMs,
                ),
                nowWallClock = nowWall,
                address = address,
                lastStartDevice = lastDevice,
                lastStartAt = lastAt,
                audioAlreadyPlaying = audio?.isMusicActive == true,
                callActive = audio?.mode.let {
                    it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION ||
                        it == AudioManager.MODE_RINGTONE
                },
                carMode = androidAutoConnected || uiMode?.currentModeType == Configuration.UI_MODE_TYPE_CAR,
            ),
        )
        Log.i(TAG, "Connection of an enabled device: $decision")
        if (decision != BluetoothAutoplayPolicy.Decision.START) return
        store.markStarted(address, nowWall)
        val start = (
            settings.stationUuid?.let {
                PlaybackServiceIntents.playFavorite(context, it, PlaybackServiceIntents.ORIGIN_BLUETOOTH)
            } ?: PlaybackServiceIntents.resume(context, PlaybackServiceIntents.ORIGIN_BLUETOOTH)
            ).apply {
            store.deviceName(address)?.let { putExtra(BluetoothAutoplayNotice.EXTRA_DEVICE_NAME, it) }
        }
        try {
            CrashRecorder.step(CrashStep.ASK_FGS_BLUETOOTH)
            ContextCompat.startForegroundService(context, start)
        } catch (refused: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (Android 12+) or background start limit.
            Log.i(TAG, "Foreground start refused, offering a notification instead")
            BluetoothAutoplayNotice.show(context, start)
        }
    }

    @SuppressLint("MissingPermission") // the broadcast itself requires BLUETOOTH_CONNECT
    private fun isCarAudio(device: BluetoothDevice): Boolean = try {
        device.bluetoothClass?.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
    } catch (error: SecurityException) {
        false
    }

    private companion object {
        const val TAG = "BluetoothAutoplay"
        val debouncer = BluetoothConnectionDebouncer.shared
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
