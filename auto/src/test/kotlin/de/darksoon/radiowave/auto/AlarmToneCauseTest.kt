// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.PlayerError
import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmToneCauseTest {
    @Test fun `not reachable is only said when that is true`() {
        assertEquals(AlarmToneCause.UNREACHABLE, AlarmToneCause.of(PlayerError.NetworkError, hasStation = true))
        assertEquals(AlarmToneCause.UNREACHABLE, AlarmToneCause.of(PlayerError.StreamBroken, hasStation = true))
        // No answer within the waiting time.
        assertEquals(AlarmToneCause.UNREACHABLE, AlarmToneCause.of(null, hasStation = true))

        assertEquals(AlarmToneCause.WIFI_ONLY, AlarmToneCause.of(PlayerError.MobileDataBlocked, hasStation = true))
        // Audio focus refused, e.g. by Android 17.
        assertEquals(AlarmToneCause.NOT_STARTED, AlarmToneCause.of(PlayerError.Unknown("focus"), hasStation = true))
        assertEquals(AlarmToneCause.NOT_STARTED, AlarmToneCause.of(null, hasStation = false))
    }
}
