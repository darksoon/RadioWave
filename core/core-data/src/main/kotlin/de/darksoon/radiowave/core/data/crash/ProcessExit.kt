// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Kind of a report, with the word that stands in it. */
enum class CrashKind(val id: String) {
    CRASH("crash"),
    NOT_RESPONDING("anr"),
    NATIVE("native"),
    LOW_MEMORY("low_memory"),

    /** Nothing ended: the user reports that something did not work. */
    PROBLEM("problem"),
}

/** How a process of this app ended, as Android remembers it (Android 11 and newer). */
internal class ProcessExit(
    val pid: Int,
    val wallMs: Long,
    val reason: Reason,
    /** The app was in front, or played as a foreground service; only for a process without steps. */
    val wasForeground: Boolean,
    val wasForegroundService: Boolean,
    val description: String?,
    /** Reads the trace of Android; slow. */
    val trace: () -> List<String> = { emptyList() },
) {
    enum class Reason {
        CRASH, NOT_RESPONDING, NATIVE, LOW_MEMORY,

        /** Killed without a reason on devices that cannot tell low memory apart. */
        KILLED_MAYBE_LOW_MEMORY,

        /** Closed by the user, updated, permission changed and so on: no error. */
        OTHER,
    }

    /**
     * What to report, null = nothing. [steps]: what the process itself left behind. Low memory
     * only counts if it interrupted something; clearing away an idle app is Android's normal work.
     */
    fun kind(steps: CrashDump?): CrashKind? {
        val playing = steps?.playing ?: wasForegroundService
        val visible = steps?.foreground ?: wasForeground
        return when (reason) {
            Reason.CRASH -> CrashKind.CRASH
            Reason.NOT_RESPONDING -> CrashKind.NOT_RESPONDING
            Reason.NATIVE -> CrashKind.NATIVE
            Reason.LOW_MEMORY -> CrashKind.LOW_MEMORY.takeIf { playing || visible }
            Reason.KILLED_MAYBE_LOW_MEMORY -> CrashKind.LOW_MEMORY.takeIf { playing && !swipedAway(steps) }
            Reason.OTHER -> null
        }
    }

    /** Closed by the user since the app was last visible: some phones then kill it without a reason. */
    private fun swipedAway(steps: CrashDump?): Boolean {
        val last = steps?.steps?.lastOrNull {
            it.id == CrashStep.APP_SWIPED_AWAY.id || it.id == CrashStep.APP_VISIBLE.id
        }
        return last?.id == CrashStep.APP_SWIPED_AWAY.id
    }

    /** This very process already wrote down its own crash. */
    fun isSameAs(crash: HandledCrash): Boolean =
        pid == crash.pid && wallMs - crash.wallMs in -CLOCK_TOLERANCE_MS..MAX_CRASH_DIALOG_MS

    companion object {
        private const val CLOCK_TOLERANCE_MS = 10_000L

        /** The process stays until Android's own crash dialog is closed. */
        private const val MAX_CRASH_DIALOG_MS = 24 * 60 * 60_000L
        private const val MAX_EXITS = 16
        private const val MAX_ANR_BYTES = 4 * 1024 * 1024
        private const val MAX_NATIVE_BYTES = 8 * 1024 * 1024
        private const val SIGKILL = 9

        fun readAll(context: Context): List<ProcessExit> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
            return readFromAndroid(context)
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun readFromAndroid(context: Context): List<ProcessExit> {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
            val knowsLowMemory = ActivityManager.isLowMemoryKillReportSupported()
            return manager.getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
                .filter { it.processName == context.packageName }
                .map { info ->
                    val reason = when (info.reason) {
                        ApplicationExitInfo.REASON_CRASH -> Reason.CRASH
                        ApplicationExitInfo.REASON_ANR -> Reason.NOT_RESPONDING
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> Reason.NATIVE
                        ApplicationExitInfo.REASON_LOW_MEMORY -> Reason.LOW_MEMORY
                        ApplicationExitInfo.REASON_SIGNALED ->
                            if (!knowsLowMemory && info.status == SIGKILL) {
                                Reason.KILLED_MAYBE_LOW_MEMORY
                            } else {
                                Reason.OTHER
                            }
                        else -> Reason.OTHER
                    }
                    ProcessExit(
                        pid = info.pid,
                        wallMs = info.timestamp,
                        reason = reason,
                        wasForeground = info.importance ==
                            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                        wasForegroundService = info.importance ==
                            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
                        description = info.description,
                        trace = { traceOf(info, reason) },
                    )
                }
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun traceOf(info: ApplicationExitInfo, reason: Reason): List<String> = runCatching {
            when (reason) {
                Reason.NOT_RESPONDING -> info.traceInputStream?.use { stream ->
                    AnrTrace.shorten(stream.readUpTo(MAX_ANR_BYTES).inputStream().bufferedReader().lineSequence())
                }
                // Up to Android 11 there is none for native crashes.
                Reason.NATIVE -> info.traceInputStream?.use { stream ->
                    NativeCrashTrace.read(stream.readUpTo(MAX_NATIVE_BYTES))
                }
                else -> null
            }
        }.getOrNull().orEmpty()

        private fun InputStream.readUpTo(limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (out.size() < limit) {
                val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}

/** A crash the app wrote down itself; remembered so that Android's entry isn't a second one. */
internal data class HandledCrash(val pid: Int, val wallMs: Long)
