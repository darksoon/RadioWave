// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/** Snapshot of the device state [NeighborPreloadPolicy] needs. */
data class DeviceState(
    val onUnmeteredWifi: Boolean,
    val powerSaveMode: Boolean,
    val deviceThrottling: Boolean,
)

/** Reads the device state [NeighborPreloadPolicy] needs. Unknown always means "don't preload". */
@Singleton
class DeviceConditions @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /**
     * The device state, updated the moment it changes: default network (Wi-Fi ↔ mobile data,
     * metered), battery saver and thermal status. Listeners are registered while collected.
     */
    fun states(): Flow<DeviceState> = callbackFlow {
        val update: () -> Unit = { trySend(current()) }
        update()

        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                update()
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                // activeNetwork may still name the old network here: decide from the
                // capabilities just reported for the new default network.
                trySend(current().copy(onUnmeteredWifi = isUnmeteredWifi(capabilities)))
            }

            override fun onLost(network: Network) {
                trySend(current().copy(onUnmeteredWifi = false))
            }
        }
        val networkRegistered = connectivity != null &&
            runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }.isSuccess

        val powerReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                update()
            }
        }
        ContextCompat.registerReceiver(
            context,
            powerReceiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val thermalListener = registerThermalListener { update() }

        awaitClose {
            if (networkRegistered) runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
            runCatching { context.unregisterReceiver(powerReceiver) }
            thermalListener?.invoke()
        }
    }.distinctUntilChanged()

    /** Registers a thermal-status listener (Android 10+); returns how to unregister it. */
    private fun registerThermalListener(onChange: () -> Unit): (() -> Unit)? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val manager = context.getSystemService(PowerManager::class.java) ?: return null
        val listener = PowerManager.OnThermalStatusChangedListener { onChange() }
        val registered = runCatching { manager.addThermalStatusListener(context.mainExecutor, listener) }.isSuccess
        if (!registered) return null
        return { runCatching { manager.removeThermalStatusListener(listener) } }
    }

    fun current(): DeviceState = DeviceState(
        onUnmeteredWifi = runCatching { onUnmeteredWifi() }.getOrDefault(false),
        powerSaveMode = runCatching { powerSaveMode() }.getOrDefault(true),
        deviceThrottling = runCatching { deviceThrottling() }.getOrDefault(true),
    )

    /**
     * Wi-Fi or Ethernet, not cellular, and not metered (a phone hotspot is Wi-Fi but
     * metered). VPNs keep the capabilities of the underlying network.
     */
    fun onUnmeteredWifi(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return isUnmeteredWifi(capabilities) && !manager.isActiveNetworkMetered
    }

    private fun isUnmeteredWifi(capabilities: NetworkCapabilities): Boolean {
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return false
        val wifiOrEthernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return wifiOrEthernet && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun powerSaveMode(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode ?: true

    /** Thermal status is only reported from Android 10 on; older devices count as not throttling. */
    fun deviceThrottling(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val manager = context.getSystemService(PowerManager::class.java) ?: return true
        return manager.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
    }
}
