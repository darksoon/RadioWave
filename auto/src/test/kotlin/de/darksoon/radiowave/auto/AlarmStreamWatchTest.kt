// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.auto.AlarmStreamWatch.Health
import de.darksoon.radiowave.auto.AlarmStreamWatch.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmStreamWatchTest {
    private val second = 1_000L

    /** Feeds [health] once per second from [fromS] to [toS] (inclusive), returns the last verdict. */
    private fun AlarmStreamWatch.Tracker.feed(health: Health, fromS: Int, toS: Int): Verdict {
        var verdict = Verdict.CONTINUE
        for (s in fromS..toS) {
            verdict = update(health, s * second)
            if (verdict != Verdict.CONTINUE) return verdict
        }
        return verdict
    }

    @Test fun `health from the player state`() {
        assertEquals(Health.PLAYING, AlarmStreamWatch.health(true, true, true, false))
        assertEquals(Health.FAILING, AlarmStreamWatch.health(false, false, false, true))
        assertEquals(Health.FAILING, AlarmStreamWatch.health(false, true, false, false))
        assertEquals(Health.FAILING, AlarmStreamWatch.health(false, false, true, false))
        assertEquals(Health.STOPPED, AlarmStreamWatch.health(false, false, false, false))
    }

    @Test fun `stream that keeps playing never ends the alarm`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.PLAYING, 0, 600))
    }

    @Test fun `stream lost right after the start rings the fallback tone after 30 s`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        tracker.feed(Health.PLAYING, 0, 18)
        // DNS gone: reconnect attempts (loading) and errors.
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.FAILING, 19, 48))
        assertEquals(Verdict.RING_TONE, tracker.update(Health.FAILING, 49 * second))
    }

    @Test fun `short gaps between reconnect attempts don't restart the count`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        tracker.feed(Health.PLAYING, 0, 10)
        tracker.feed(Health.FAILING, 11, 20)
        tracker.feed(Health.STOPPED, 21, 22)
        assertEquals(Verdict.RING_TONE, tracker.feed(Health.FAILING, 23, 45))
    }

    @Test fun `a short rebuffer is not a lost stream`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        tracker.feed(Health.PLAYING, 0, 60)
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.FAILING, 61, 80))
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.PLAYING, 81, 200))
        // The count starts over after the stream came back.
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.FAILING, 201, 220))
    }

    @Test fun `radio stopped by the user ends the alarm after 5 s`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        tracker.feed(Health.PLAYING, 0, 30)
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.STOPPED, 31, 35))
        assertEquals(Verdict.END_ALARM, tracker.update(Health.STOPPED, 36 * second))
    }

    @Test fun `a break-off after the watch window is left to the player`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        tracker.feed(Health.PLAYING, 0, 300)
        assertEquals(Verdict.CONTINUE, tracker.feed(Health.FAILING, 301, 600))
    }

    @Test fun `a break-off starting just inside the window still rings`() {
        val tracker = AlarmStreamWatch.Tracker(0)
        tracker.feed(Health.PLAYING, 0, 298)
        assertEquals(Verdict.RING_TONE, tracker.feed(Health.FAILING, 299, 340))
    }

    @Test fun `the tone service watches long enough for every ringing verdict`() {
        // Latest RING_TONE: failure starts just before WATCH_MS and lasts LOST_MS.
        val latest = AlarmStreamWatch.WATCH_MS + AlarmStreamWatch.LOST_MS + AlarmStreamWatch.POLL_MS
        org.junit.Assert.assertTrue(AlarmToneService.WATCH_SERVICE_MS > latest)
    }
}
