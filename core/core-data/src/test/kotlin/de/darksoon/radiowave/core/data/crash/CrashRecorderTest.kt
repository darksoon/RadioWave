// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** One test on purpose: like the process itself, the recorder is installed and crashes once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashRecorderTest {

    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @After fun tearDown() = Thread.setDefaultUncaughtExceptionHandler(before)

    @Test fun `writes steps while running, the crash at the end, and always hands over`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dir = CrashRecorder.directoryOf(context)
        val handedOver = ArrayList<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> handedOver += error }

        CrashRecorder.install(context)
        CrashRecorder.setPlaying(CrashRecorder.RADIO, true)
        CrashRecorder.setPlaying(CrashRecorder.RADIO, true)
        CrashRecorder.step(CrashStep.STOP)
        waitFor { steps(dir)?.steps?.lastOrNull()?.id == "STOP" }
        assertEquals(listOf("PROCESS_START", "SOUND_ON", "STOP"), steps(dir)!!.steps.map { it.id })
        assertTrue(steps(dir)!!.playing)

        CrashRecorder.setEnabled(false)
        waitFor { steps(dir) == null }
        CrashRecorder.step(CrashStep.PLAY)
        Thread.sleep(200)
        assertFalse(dir.list()!!.any { it.startsWith("steps-") })

        CrashRecorder.setEnabled(true)
        waitFor { steps(dir) != null }

        val handler = Thread.getDefaultUncaughtExceptionHandler()!!
        val first = IllegalStateException("first")
        val second = IllegalStateException("second")
        handler.uncaughtException(Thread.currentThread(), first)
        handler.uncaughtException(Thread.currentThread(), second)
        assertEquals(listOf<Throwable>(first, second), handedOver)

        val crash = CrashRecorder.leftovers(dir).crashes.single().second
        assertEquals("first", crash.errors.single().message)
        assertEquals("PLAY", crash.steps.last().id)
        assertTrue(crash.playing)
    }

    private fun steps(dir: File): CrashDump? =
        dir.listFiles { file -> file.name.startsWith("steps-") }?.singleOrNull()?.let { CrashDump.decode(it.readBytes()) }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            assertTrue("timed out", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }
}
