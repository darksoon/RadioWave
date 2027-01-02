// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.update.LocalIssueReporter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashReportsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dir = CrashRecorder.directoryOf(context)
    private val server = MockWebServer()
    private var now = 1_798_110_000_000L
    private var exits = emptyList<ProcessExit>()

    @Before fun setUp() {
        dir.deleteRecursively()
        dir.mkdirs()
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    /** A new process: nothing in memory. */
    private fun reports() = CrashReports(
        context,
        SettingsRepository(context),
        OkHttpClient(),
        server.url("/crash").toString(),
        { now },
        { exits },
    )

    private fun dump(pid: Int, wallMs: Long, playing: Boolean = false, errors: List<CrashDump.Error> = emptyList()) =
        CrashDump(
            pid, wallMs, 60_000, 43, "1.0.25", playing, false,
            listOf(CrashDump.Step("PLAY", 50_000)), errors,
        )

    private fun leaveCrash(pid: Int, wallMs: Long = now - 60_000) {
        val error = CrashDump.Error("a.B", "at http://a.example/x", listOf("a.b(SourceFile:1)"), 0)
        File(dir, "crash-$wallMs-$pid").writeBytes(dump(pid, wallMs, errors = listOf(error)).encode())
    }

    private fun leaveSteps(pid: Int, wallMs: Long, playing: Boolean) =
        File(dir, "steps-$wallMs-$pid").writeBytes(dump(pid, wallMs, playing).encode())

    private fun exit(pid: Int, wallMs: Long, reason: ProcessExit.Reason) =
        ProcessExit(pid, wallMs, reason, false, false, "hang at http://a.example/x", { listOf("    at a.b(SourceFile:1)") })

    private suspend fun started() = reports().also { it.onSetting(true) }

    @Test fun `others wait until the check is through`() = runTest {
        val reports = reports()
        assertTrue(reports.pending.value)
        reports.onSetting(true)
        assertFalse(reports.pending.value)
        assertNull(reports.prompt.value)
    }

    @Test fun `a crash is asked about once, and Android's entry for it is no second one`() = runTest {
        started()
        now += 100_000
        leaveCrash(pid = 7)
        val reports = started()
        assertTrue(reports.pending.value)
        val text = reports.prompt.value!!.texts("").single()
        assertTrue(text, "\"a.B\"" in text && "example" !in text && "-10s PLAY" in text && "\"kind\": \"crash\"" in text)
        assertTrue(dir.list()!!.none { it.startsWith("crash-") })

        // Android's entry may turn up only at the start after next.
        reports.discard()
        exits = listOf(exit(7, now - 59_000, ProcessExit.Reason.CRASH))
        now += 25L * 60 * 60_000
        assertNull(started().prompt.value)
    }

    @Test fun `a problem can be reported without a crash, and nothing of it is stored`() = runTest {
        val reports = started()
        leaveSteps(pid = 8, wallMs = now - 50_000, playing = true)
        val problem = reports.problem()
        val text = problem.texts("no sound").single()
        assertTrue(text, "\"kind\": \"problem\"" in text && "-60s PLAY" in text && "no sound" in text)
        assertNull(reports.prompt.value)
        assertTrue(CrashReportStore(dir).reports().isEmpty())
        assertEquals(0, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(CrashSendResult.FAILED, reports.sendProblem(problem, "no sound"))
        server.enqueue(MockResponse().setResponseCode(201))
        assertEquals(CrashSendResult.SENT, reports.sendProblem(problem, "no sound"))
        server.takeRequest()
        assertEquals(text, server.takeRequest().body.readUtf8())
    }

    @Test fun `what Android remembers from before the first start does not count`() = runTest {
        exits = listOf(exit(3, now - 1_000, ProcessExit.Reason.NOT_RESPONDING))
        assertNull(started().prompt.value)
        assertNull(started().prompt.value)
    }

    @Test fun `not responding becomes a report with the steps of that process, only once`() = runTest {
        started()
        now += 100_000
        leaveSteps(pid = 8, wallMs = now - 50_000, playing = true)
        leaveSteps(pid = 9, wallMs = now - 5_000, playing = false)
        exits = listOf(exit(8, now - 40_000, ProcessExit.Reason.NOT_RESPONDING))
        val reports = started()
        val text = reports.prompt.value!!.texts("").single()
        assertTrue(text, "\"kind\": \"anr\"" in text && "hang at <url>" in text)
        assertTrue(text, "-20s PLAY" in text && "\"playing\": true" in text)
        reports.discard()
        now += 25L * 60 * 60_000
        assertNull(started().prompt.value)
    }

    @Test fun `low memory while idle is not even stored`() = runTest {
        started()
        now += 100_000
        leaveSteps(pid = 8, wallMs = now - 50_000, playing = false)
        exits = listOf(exit(8, now - 40_000, ProcessExit.Reason.LOW_MEMORY))
        assertNull(started().prompt.value)
        assertTrue(CrashReportStore(dir).reports().isEmpty())
    }

    @Test fun `a crash loop asks once a day and keeps three reports`() = runTest {
        started()
        repeat(6) { round ->
            now += 60_000
            leaveCrash(pid = 100 + round, wallMs = now - 1_000)
            val reports = started()
            if (round == 0) {
                assertEquals(1, reports.prompt.value!!.count)
                reports.onShown()
            } else {
                assertNull(reports.prompt.value)
                assertFalse(reports.pending.value)
            }
        }
        val reports = started()
        now += 25L * 60 * 60_000
        reports.refresh()
        assertEquals(3, reports.prompt.value!!.count)
        reports.later()
        assertFalse(reports.pending.value)
        assertEquals(3, CrashReportStore(dir).reports().size)
    }

    @Test fun `sends exactly the text that was shown and then deletes it`() = runTest {
        started()
        leaveCrash(pid = 7)
        val reports = started()
        val shown = reports.prompt.value!!.texts("I pressed play").single()
        server.enqueue(MockResponse().setResponseCode(201))
        assertEquals(CrashSendResult.SENT, reports.send("I pressed play"))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals(shown, request.body.readUtf8())
        assertNull(reports.prompt.value)
        assertFalse(reports.pending.value)
        assertTrue(CrashReportStore(dir).reports().isEmpty())
    }

    @Test fun `a failure keeps the report and does not try again by itself`() = runTest {
        started()
        leaveCrash(pid = 7)
        val reports = started()
        server.enqueue(MockResponse().setResponseCode(500))
        assertEquals(CrashSendResult.FAILED, reports.send(""))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/elsewhere"))
        assertEquals(CrashSendResult.FAILED, reports.send(""))
        server.enqueue(MockResponse().setResponseCode(429))
        assertEquals(CrashSendResult.FULL, reports.send(""))
        assertEquals(3, server.requestCount)
        assertTrue(reports.pending.value)
        assertEquals(1, CrashReportStore(dir).reports().size)
    }

    @Test fun `of several reports only the unsent ones stay`() = runTest {
        started()
        leaveCrash(pid = 7, wallMs = now - 60_000)
        leaveCrash(pid = 8, wallMs = now - 30_000)
        val reports = started()
        val newest = CrashReportStore(dir).reports().first().report.id
        server.enqueue(MockResponse().setResponseCode(201))
        server.enqueue(MockResponse().setResponseCode(500))
        assertEquals(CrashSendResult.FAILED, reports.send("words"))
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertTrue("comment" in first && "comment" !in second)
        assertFalse(newest in CrashReportStore(dir).reports().map { it.report.id })
        // Another tap sends only what is left.
        assertEquals(1, reports.prompt.value!!.count)
    }

    @Test fun `switched off deletes everything and forgets what happens meanwhile`() = runTest {
        started()
        leaveCrash(pid = 7)
        val reports = started()
        reports.onSetting(false)
        assertNull(reports.prompt.value)
        assertFalse(reports.pending.value)
        assertTrue(CrashReportStore(dir).reports().isEmpty())

        now += 100_000
        exits = listOf(exit(8, now - 1_000, ProcessExit.Reason.NOT_RESPONDING))
        reports().onSetting(false)
        assertNull(started().prompt.value)
    }

    @Test fun `what the server can never use is deleted, the rest is still sent`() = runTest {
        started()
        leaveCrash(pid = 7, wallMs = now - 60_000)
        leaveCrash(pid = 8, wallMs = now - 30_000)
        val reports = started()
        server.enqueue(MockResponse().setResponseCode(400))
        server.enqueue(MockResponse().setResponseCode(201))
        assertEquals(CrashSendResult.REJECTED, reports.send(""))
        assertEquals(2, server.requestCount)
        assertNull(reports.prompt.value)
        assertTrue(CrashReportStore(dir).reports().isEmpty())
    }

    @Test fun `without the network permission sending fails, not the app`() = runTest {
        started()
        leaveCrash(pid = 7)
        val refusing = OkHttpClient.Builder().addInterceptor { throw SecurityException("INTERNET") }.build()
        val reports = CrashReports(context, SettingsRepository(context), refusing, "http://localhost/", { now }, { exits })
        reports.onSetting(true)
        assertEquals(CrashSendResult.FAILED, reports.send(""))
        assertEquals(1, CrashReportStore(dir).reports().size)
    }

    @Test fun `the old report goes at once, the shared copy with its report`() = runTest {
        val old = File(context.filesDir, "issue-reports/last_crash_report.txt")
        old.parentFile!!.mkdirs()
        old.writeText("Radio Paloma")
        val copy = LocalIssueReporter.sharedCopy(context)
        copy.parentFile!!.mkdirs()
        val copyOf1025 = File(context.cacheDir, "radiowave-crash-report.txt")
        copyOf1025.writeText("report")
        started()
        assertFalse(copyOf1025.exists())
        assertFalse(old.exists())
        assertNull(LocalIssueReporter.getLatestReport(context))

        leaveCrash(pid = 7)
        copy.writeText("report")
        val reports = started()
        assertTrue(copy.exists())
        reports.discard()
        assertFalse(copy.exists())

        leaveCrash(pid = 8)
        now += 25L * 60 * 60_000
        val next = started()
        copy.writeText("report")
        server.enqueue(MockResponse().setResponseCode(201))
        assertEquals(CrashSendResult.SENT, next.send(""))
        assertFalse(copy.exists())

        leaveCrash(pid = 9)
        copy.writeText("report")
        copy.setLastModified(System.currentTimeMillis() - 25L * 60 * 60_000)
        started()
        assertFalse(copy.exists())
    }

    @Test fun `step files go after thirty days`() = runTest {
        leaveSteps(pid = 1, wallMs = now - 31L * 24 * 60 * 60_000, playing = false)
        leaveSteps(pid = 2, wallMs = now - 60_000, playing = false)
        started()
        assertEquals(listOf("steps-${now - 60_000}-2"), dir.list()!!.filter { it.startsWith("steps-") })
    }
}
