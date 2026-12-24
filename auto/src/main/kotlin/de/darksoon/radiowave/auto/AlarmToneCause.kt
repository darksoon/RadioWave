// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import androidx.annotation.StringRes
import de.darksoon.radiowave.core.model.PlayerError

/** Why the fallback tone rings instead of the station; decides what the alarm says. */
enum class AlarmToneCause(@param:StringRes val textRes: Int) {
    /** No connection in time, a dead stream, or it broke off. */
    UNREACHABLE(R.string.alarm_notification_fallback),

    /** "Wi-Fi only" on mobile data. */
    WIFI_ONLY(R.string.alarm_notification_fallback_wifi),

    /** Anything else, e.g. Android refused the sound or there is no station. */
    NOT_STARTED(R.string.alarm_notification_fallback_other),
    ;

    companion object {
        /** [error] of the start attempt; null when it simply took too long. */
        internal fun of(error: PlayerError?, hasStation: Boolean): AlarmToneCause = when {
            !hasStation -> NOT_STARTED
            error == null || error is PlayerError.NetworkError || error is PlayerError.StreamBroken -> UNREACHABLE
            error is PlayerError.MobileDataBlocked -> WIFI_ONLY
            else -> NOT_STARTED
        }
    }
}
