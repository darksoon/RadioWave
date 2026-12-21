// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.bluetooth

/**
 * Remembers connect/disconnect times per device, so a connection that drops again within
 * the settle time (devices that connect briefly to every phone in range, flaky pairing,
 * a headset switching profiles) does not start the radio.
 *
 * Times are monotonic (elapsedRealtime). One instance per process is enough: the receiver
 * keeps the process alive (goAsync) while it waits for the settle time, so the disconnect
 * broadcast of the same device arrives in the same process.
 */
class BluetoothConnectionDebouncer {
    private val lastConnect = HashMap<String, Long>()
    private val lastDisconnect = HashMap<String, Long>()

    @Synchronized
    fun connected(address: String, at: Long) {
        lastConnect[address] = at
    }

    @Synchronized
    fun disconnected(address: String, at: Long) {
        lastDisconnect[address] = at
    }

    /**
     * True when the connection made at [connectedAt] is still the device's latest one, has
     * not been followed by a disconnect and has lasted at least [settleMs].
     */
    @Synchronized
    fun isStable(address: String, connectedAt: Long, now: Long, settleMs: Long): Boolean {
        if (lastConnect[address] != connectedAt) return false
        val disconnect = lastDisconnect[address]
        if (disconnect != null && disconnect >= connectedAt) return false
        return now - connectedAt >= settleMs
    }

    companion object {
        val shared = BluetoothConnectionDebouncer()
    }
}

/** The pure decision whether a Bluetooth connection may start the radio. */
object BluetoothAutoplayPolicy {
    /** How long a connection must last before it counts. */
    const val SETTLE_MS = 3_000L

    /** Car radios: longer, so a starting Android Auto projection is seen first. */
    const val CAR_SETTLE_MS = 7_000L

    /** No second autoplay for the same device within this time (reconnect loops). */
    const val COOLDOWN_MS = 2 * 60_000L

    enum class Decision {
        START,
        DISABLED,
        DEVICE_NOT_ALLOWED,
        UNSTABLE_CONNECTION,
        COOLDOWN,
        AUDIO_ALREADY_PLAYING,
        CALL_ACTIVE,
        ANDROID_AUTO,
    }

    data class Input(
        val enabled: Boolean,
        val deviceAllowed: Boolean,
        val connectionStable: Boolean,
        val nowWallClock: Long,
        val address: String,
        val lastStartDevice: String?,
        val lastStartAt: Long?,
        val audioAlreadyPlaying: Boolean,
        val callActive: Boolean,
        /** Car mode is on: Android Auto is connected and has its own autoplay setting. */
        val carMode: Boolean,
    )

    fun decide(input: Input): Decision = when {
        !input.enabled -> Decision.DISABLED
        !input.deviceAllowed -> Decision.DEVICE_NOT_ALLOWED
        !input.connectionStable -> Decision.UNSTABLE_CONNECTION
        input.carMode -> Decision.ANDROID_AUTO
        input.callActive -> Decision.CALL_ACTIVE
        input.audioAlreadyPlaying -> Decision.AUDIO_ALREADY_PLAYING
        input.lastStartDevice == input.address && input.lastStartAt != null &&
            input.nowWallClock - input.lastStartAt in 0 until COOLDOWN_MS -> Decision.COOLDOWN
        else -> Decision.START
    }
}
