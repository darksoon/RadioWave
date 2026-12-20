// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.Station

/**
 * Decides when a station found by voice search really starts.
 *
 * Media3 hands both "play from search" and "prepare from search" to `onSetMediaItems`
 * without saying which one it is. Only afterwards, in `onPlayerInteractionFinished`, the
 * player shows whether play was requested (`playWhenReady`). So the service resolves the
 * station, returns it as the media item, parks it here ([offer]) and starts it only once
 * the player wants to play ([onInteractionFinished]):
 *
 *  - play from search (Assistant, Android Auto): set + play in one go → starts at once;
 *  - prepare from search: the station is only shown; a later play from the same request's
 *    item starts it;
 *  - a prepare while the radio is already playing (Media3 swaps the item, the player keeps
 *    playing) starts it as well, so the switch runs through the normal start path;
 *  - something else selected meanwhile, or [maxAgeMs] passed: the parked station is dropped.
 *
 * Pure (time passed in), so every case has a unit test.
 */
internal class VoiceStartGate(private val maxAgeMs: Long = MAX_AGE_MS) {

    private data class Pending(val station: Station, val mediaId: String, val offeredAtMs: Long)

    private var pending: Pending? = null

    /** A voice request resolved to [station], returned to Media3 as the item [mediaId]. */
    @Synchronized
    fun offer(station: Station, mediaId: String, nowMs: Long) {
        pending = Pending(station, mediaId, nowMs)
    }

    /** Another selection replaced the voice result. */
    @Synchronized
    fun cancel() {
        pending = null
    }

    /**
     * After Media3 applied a controller's commands: the station to start now, or null.
     *
     * @param playWhenReady the player's state after the commands (play → true; prepare or
     *   pause → unchanged/false)
     * @param currentMediaItemId the player's current item after the commands
     */
    @Synchronized
    fun onInteractionFinished(
        playWhenReady: Boolean,
        currentMediaItemId: String?,
        nowMs: Long,
    ): Station? {
        val parked = pending ?: return null
        if (nowMs - parked.offeredAtMs > maxAgeMs || currentMediaItemId != parked.mediaId) {
            pending = null
            return null
        }
        if (!playWhenReady) return null // prepared only (or paused): wait for play
        pending = null
        return parked.station
    }

    @Synchronized
    fun hasPending(): Boolean = pending != null

    companion object {
        /** A prepared voice result is started by a play within this time, not later. */
        const val MAX_AGE_MS = 10 * 60_000L
    }
}
