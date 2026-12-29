// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class CrashReportTest {

    @get:Rule val folder = TemporaryFolder()

    private val day = 24L * 60 * 60_000

    private fun report(
        trace: List<String> = listOf("a.B: x", "    at a.b(SourceFile:1)"),
        steps: List<String> = listOf("-3s PLAY"),
    ) = CrashReport.create(
        environment = CrashEnvironment("play", "16", 36, "Google", "Pixel 9"),
        kind = CrashKind.CRASH,
        versionName = "1.0.25",
        versionCode = 43,
        wallMs = 1_798_110_123_456,
        playing = true,
        foreground = false,
        trace = trace,
        steps = steps,
    )

    @Test fun `contains exactly the agreed fields`() {
        val json = Json.parseToJsonElement(report().text("  hello\u0000 ")).jsonObject
        assertEquals(
            setOf(
                "schema", "id", "versionName", "versionCode", "edition", "android", "api", "manufacturer",
                "model", "kind", "hour", "playing", "foreground", "trace", "steps", "comment",
            ),
            json.keys,
        )
        assertEquals("hello", json.getValue("comment").jsonPrimitive.content)
        assertTrue(json.getValue("hour").jsonPrimitive.content.endsWith(":00:00Z"))
        assertFalse("comment" in Json.parseToJsonElement(report().text(" \n ")).jsonObject)
    }

    @Test fun `every report has its own id`() = assertFalse(report().id == report().id)

    @Test fun `never larger than the server accepts`() {
        for (piece in listOf("x", "\"", "\\", "ü", "€", "\u0001")) {
            val large = report(
                trace = List(5_000) { piece.repeat(5_000) },
                steps = List(500) { "-999999s RADIO_SERVICE_START_MEDIA_BUTTON" },
            )
            val text = large.text("\"".repeat(5_000))
            assertTrue(piece, text.encodeToByteArray().size <= CrashReport.MAX_BYTES)
            assertEquals(150, large.json.getValue("steps").jsonArray.size)
        }
    }

    @Test fun `steps of several processes are put in order, across a restart of the phone`() {
        fun dump(wallMs: Long, elapsedMs: Long, vararg steps: Pair<String, Long>) = CrashDump(
            1, wallMs, elapsedMs, 43, "1.0.25", playing = false, foreground = false,
            steps = steps.map { (id, at) -> CrashDump.Step(id, at) },
        )
        val hour = 60 * 60_000L
        val now = 100 * hour
        val current = dump(now, 10_000, "PLAY" to 4_000)
        val beforeRestart = dump(now - hour, 50 * hour, "STOP" to 50 * hour, "PAUSE" to hour)
        // PAUSE was 50 hours ago: too old to say anything about today.
        assertEquals(listOf("-3600s STOP", "-6s PLAY"), CrashReport.stepsOfAll(listOf(current, beforeRestart), now))
    }

    @Test fun `steps say how long before the end they were`() = assertEquals(
        listOf("-12s PLAY", "-0s STOP", "-0s PAUSE"),
        CrashReport.stepsOf(
            listOf(CrashDump.Step("PLAY", 8_000), CrashDump.Step("STOP", 19_500), CrashDump.Step("PAUSE", 25_000)),
            endElapsedMs = 20_000,
        ),
    )

    @Test fun `store keeps the latest three for thirty days`() {
        val store = CrashReportStore(File(folder.root, "crash"))
        val now = 100 * day
        val reports = (1..5).map { age -> report().also { store.add(it, now - age * day) } }
        val old = report().also { store.add(it, now - 31 * day) }
        store.prune(now)
        assertEquals(reports.take(3).map { it.id }, store.reports().map { it.report.id })
        assertFalse(old.id in store.reports().map { it.report.id })

        store.prune(now + 29 * day)
        assertTrue(store.reports().isEmpty())
    }

    @Test fun `store returns the same text and deletes by id`() {
        val store = CrashReportStore(folder.root)
        val report = report()
        store.add(report, 5)
        assertEquals(report.text("x"), store.reports().single().report.text("x"))
        store.delete(listOf(UUID.randomUUID().toString()))
        assertEquals(1, store.reports().size)
        store.delete(listOf(report.id))
        assertTrue(store.reports().isEmpty())
    }

    @Test fun `unreadable files disappear`() {
        File(folder.root, "report-5-x.json").writeText("{")
        val store = CrashReportStore(folder.root)
        assertTrue(store.reports().isEmpty())
        store.prune(6)
        assertEquals(0, folder.root.list().orEmpty().size)
        assertNull(CrashReport.parse("{\"schema\":2}"))
    }

    @Test fun `state survives`() {
        val store = CrashReportStore(folder.root)
        assertEquals(CrashReportStore.State(), store.readState())
        val state = CrashReportStore.State(5, 6, listOf(HandledCrash(1, 2), HandledCrash(3, 4)))
        store.writeState(state)
        assertEquals(state, store.readState())
    }

    @Test fun `asks once a day, also after the clock was set back`() {
        assertTrue(CrashReportStore.mayAsk(askedAt = 0, nowMs = 100 * day))
        assertFalse(CrashReportStore.mayAsk(askedAt = 100 * day, nowMs = 101 * day - 1))
        assertTrue(CrashReportStore.mayAsk(askedAt = 100 * day, nowMs = 101 * day))
        assertTrue(CrashReportStore.mayAsk(askedAt = 100 * day, nowMs = 50 * day))
    }
}
