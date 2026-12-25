// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.PlayerNotice
import de.darksoon.radiowave.core.model.PlayerState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmWakeRulesTest {
    private val playing = PlayerState(isPlaying = true)

    @Test fun `only an audible radio replaces the alarm`() {
        assertTrue(AlarmWakeRules.isAlreadyListening(playing, mediaVolume = 5, asleep = false))
        assertFalse(AlarmWakeRules.isAlreadyListening(playing, mediaVolume = 5, asleep = true))
    }

    @Test fun `a muted or silent radio does not replace the alarm`() {
        assertFalse(AlarmWakeRules.isAlreadyListening(playing.copy(isMuted = true), mediaVolume = 5, asleep = false))
        assertFalse(AlarmWakeRules.isAlreadyListening(playing, mediaVolume = 0, asleep = false))
        val silent = playing.copy(notice = PlayerNotice.SilentStream)
        assertFalse(AlarmWakeRules.isAlreadyListening(silent, mediaVolume = 5, asleep = false))
        assertFalse(AlarmWakeRules.canWakeWithRunningStation(silent))
    }

    @Test fun `a connecting radio neither replaces the alarm nor counts as started`() {
        val connecting = PlayerState(isLoading = true, isBuffering = true)
        assertFalse(AlarmWakeRules.isAlreadyListening(connecting, mediaVolume = 5, asleep = false))
        assertFalse(AlarmWakeRules.canWakeWithRunningStation(connecting))
    }

    @Test fun `a muted running station can wake after unmuting`() {
        assertTrue(AlarmWakeRules.canWakeWithRunningStation(playing.copy(isMuted = true)))
    }
}
