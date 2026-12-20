// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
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
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return false
        val wifiOrEthernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!wifiOrEthernet) return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !manager.isActiveNetworkMetered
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
