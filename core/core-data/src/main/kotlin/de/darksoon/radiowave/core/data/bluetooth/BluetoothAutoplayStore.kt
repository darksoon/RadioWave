// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.bluetooth

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Settings of "Bluetooth autoplay" (opt-in): which paired audio devices may start the
 * radio when they connect, and which station (null = the last played one).
 *
 * Kept in its own small SharedPreferences file instead of the DataStore settings, because
 * the connection receiver reads it synchronously in onReceive. The receiver component is
 * only enabled while the feature is on ([setEnabled]), so no broadcast wakes the app
 * otherwise.
 */
@Singleton
class BluetoothAutoplayStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    data class State(
        val enabled: Boolean = false,
        val deviceAddresses: Set<String> = emptySet(),
        val stationUuid: String? = null,
    )

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val state: State
        get() = State(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            deviceAddresses = prefs.getStringSet(KEY_DEVICES, emptySet()).orEmpty().toSet(),
            stationUuid = prefs.getString(KEY_STATION_UUID, null),
        )

    val states: Flow<State> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(state) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(state)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        setReceiverEnabled(enabled)
    }

    fun setDeviceAllowed(address: String, name: String?, allowed: Boolean) {
        val devices = state.deviceAddresses.toMutableSet()
        if (allowed) devices += address else devices -= address
        prefs.edit()
            .putStringSet(KEY_DEVICES, devices)
            .apply {
                if (allowed && !name.isNullOrBlank()) putString(KEY_NAME_PREFIX + address, name) else remove(KEY_NAME_PREFIX + address)
            }
            .apply()
    }

    fun deviceName(address: String): String? = prefs.getString(KEY_NAME_PREFIX + address, null)

    fun setStationUuid(uuid: String?) {
        prefs.edit().apply { if (uuid.isNullOrBlank()) remove(KEY_STATION_UUID) else putString(KEY_STATION_UUID, uuid) }.apply()
    }

    /** Wall-clock time and device of the last autoplay start (cool-down against reconnect loops). */
    fun lastStart(): Pair<String?, Long?> =
        prefs.getString(KEY_LAST_START_DEVICE, null) to prefs.getLong(KEY_LAST_START_AT, 0L).takeIf { it > 0L }

    fun markStarted(address: String, atMillis: Long) {
        prefs.edit().putString(KEY_LAST_START_DEVICE, address).putLong(KEY_LAST_START_AT, atMillis).apply()
    }

    /** Re-applies the receiver state (e.g. after an app update reset component states). */
    fun syncReceiver() = setReceiverEnabled(state.enabled)

    private fun setReceiverEnabled(enabled: Boolean) {
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context.packageName, RECEIVER_CLASS),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    companion object {
        /** The connection receiver lives in the app module. */
        const val RECEIVER_CLASS = "de.darksoon.radiowave.BluetoothAutoplayReceiver"
        private const val PREFS = "bluetooth_autoplay"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DEVICES = "devices"
        private const val KEY_STATION_UUID = "station_uuid"
        private const val KEY_NAME_PREFIX = "name_"
        private const val KEY_LAST_START_DEVICE = "last_start_device"
        private const val KEY_LAST_START_AT = "last_start_at"
    }
}
