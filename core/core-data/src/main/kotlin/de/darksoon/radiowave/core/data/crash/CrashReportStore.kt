// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import java.io.File
import java.util.Properties

/** Finished reports waiting for the user, and what has been dealt with. Plain files in [dir]. */
internal class CrashReportStore(private val dir: File) {

    class Stored(val file: File, val wallMs: Long, val report: CrashReport)

    /** Newest first. */
    fun reports(): List<Stored> = files()
        .mapNotNull { file ->
            val report = runCatching { CrashReport.parse(file.readText()) }.getOrNull() ?: return@mapNotNull null
            Stored(file, wallMsOf(file), report)
        }

    fun add(report: CrashReport, wallMs: Long) {
        dir.mkdirs()
        // Written under another name first: never half a report.
        val temporary = File(dir, "new-${report.id}")
        temporary.writeText(report.text())
        if (!temporary.renameTo(File(dir, "$PREFIX$wallMs-${report.id}$SUFFIX"))) temporary.delete()
    }

    fun delete(ids: Collection<String>) {
        files().filter { file -> ids.any { file.name.endsWith("-$it$SUFFIX") } }.forEach(File::delete)
    }

    /** Only the latest few, none older than a month, and none that cannot be read. */
    fun prune(nowMs: Long) {
        val readable = reports().filter { nowMs - it.wallMs < MAX_AGE_MS }.take(MAX_REPORTS).map { it.file.name }
        files().filter { it.name !in readable }.forEach(File::delete)
        dir.listFiles { file -> file.name.startsWith("new-") }?.forEach(File::delete)
    }

    fun clear() {
        files().forEach(File::delete)
    }

    /** What must outlast the process; no report contents. */
    data class State(
        /** Android's entries up to this time are dealt with; null before the first start. */
        val exitsSeenUpTo: Long? = null,
        val askedAt: Long = 0L,
        val handled: List<HandledCrash> = emptyList(),
    )

    fun readState(): State = runCatching {
        val values = Properties().apply { File(dir, STATE_FILE).inputStream().use(::load) }
        State(
            exitsSeenUpTo = values.getProperty("exits")?.toLongOrNull(),
            askedAt = values.getProperty("asked")?.toLongOrNull() ?: 0L,
            handled = values.getProperty("handled").orEmpty().split(',').mapNotNull { entry ->
                val pid = entry.substringBefore('@').toIntOrNull() ?: return@mapNotNull null
                HandledCrash(pid, entry.substringAfter('@').toLongOrNull() ?: return@mapNotNull null)
            },
        )
    }.getOrDefault(State())

    fun writeState(state: State) {
        dir.mkdirs()
        val values = Properties().apply {
            state.exitsSeenUpTo?.let { setProperty("exits", it.toString()) }
            setProperty("asked", state.askedAt.toString())
            setProperty("handled", state.handled.takeLast(MAX_HANDLED).joinToString(",") { "${it.pid}@${it.wallMs}" })
        }
        val temporary = File(dir, "$STATE_FILE.tmp")
        temporary.outputStream().use { values.store(it, null) }
        temporary.renameTo(File(dir, STATE_FILE))
    }

    private fun files(): List<File> =
        dir.listFiles { file -> file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX) }
            ?.sortedByDescending(::wallMsOf).orEmpty()

    private fun wallMsOf(file: File): Long =
        file.name.removePrefix(PREFIX).substringBefore('-').toLongOrNull() ?: 0L

    companion object {
        const val MAX_REPORTS = 3
        const val MAX_AGE_MS = 30L * 24 * 60 * 60_000
        const val ASK_EVERY_MS = 24L * 60 * 60_000
        private const val MAX_HANDLED = 10
        private const val PREFIX = "report-"
        private const val SUFFIX = ".json"
        private const val STATE_FILE = "state"

        /** At most once a day; a clock set back must not silence the question for good. */
        fun mayAsk(askedAt: Long, nowMs: Long): Boolean = nowMs < askedAt || nowMs - askedAt >= ASK_EVERY_MS
    }
}
