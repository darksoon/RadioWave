// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.update

import de.darksoon.radiowave.core.data.update.UpdateState
import de.darksoon.radiowave.core.data.update.UpdateStore
import de.darksoon.radiowave.core.model.update.AppVersion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubUpdateSourceTest {
    private class MemoryStore : UpdateStore {
        override val state = MutableStateFlow(UpdateState())
        override suspend fun update(change: (UpdateState) -> UpdateState) = state.updateAndGet(change)
    }

    private val store = MemoryStore()
    private var day = 20_000L
    private var online = true
    private var answer: String? = "1.0.10"
    private var requests = 0

    private fun source(installed: String = "1.0.9", fromPlayStore: Boolean = false) = GitHubUpdateSource(
        store = store,
        installed = AppVersion.parse(installed),
        fromPlayStore = fromPlayStore,
        isOnline = { online },
        today = { day },
        latest = {
            requests++
            AppVersion.parse(answer)
        },
    )

    @Test fun `1_0_10 is newer than 1_0_9`() = runTest {
        val source = source()
        assertNull(source.update.first())
        source.refresh()
        assertEquals("1.0.10", source.update.first()?.id)
    }

    @Test fun `the same or an older release is no update`() = runTest {
        answer = "1.0.9"
        source(installed = "1.0.9").run { refresh(); assertNull(update.first()) }
        day++
        source(installed = "1.0.10").run { refresh(); assertNull(update.first()) }
        assertEquals(2, requests)
    }

    @Test fun `asks once a day, however often the app is opened`() = runTest {
        repeat(5) { source().refresh() }
        assertEquals(1, requests)
        day++
        repeat(5) { source().refresh() }
        assertEquals(2, requests)
    }

    @Test fun `a clock set back does not block the check`() = runTest {
        source().refresh()
        day -= 400
        source().refresh()
        assertEquals(2, requests)
    }

    @Test fun `a failed request counts for the day and keeps what is known`() = runTest {
        source().refresh()
        day++
        answer = null
        repeat(2) { source().refresh() }
        assertEquals(2, requests)
        assertEquals("1.0.10", source().update.first()?.id)
    }

    @Test fun `without a connection nothing is asked and the day stays free`() = runTest {
        online = false
        source().refresh()
        assertEquals(0, requests)
        online = true
        source().refresh()
        assertEquals(1, requests)
    }

    @Test fun `the hint is gone once the version is installed`() = runTest {
        source().refresh()
        assertNull(source(installed = "1.0.10").update.first())
    }

    @Test fun `installed from Google Play - never asks and never points to GitHub`() = runTest {
        store.update { it.copy(knownVersion = "2.0.0") }
        val source = source(fromPlayStore = true)
        source.refresh()
        assertEquals(0, requests)
        assertNull(source.update.first())
    }

    @Test fun `an installed version without a number never asks`() = runTest {
        source(installed = "test").refresh()
        assertEquals(0, requests)
    }
}
