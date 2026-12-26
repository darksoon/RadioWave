// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import android.content.Context
import android.os.Process
import android.os.SystemClock
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/**
 * The part of the crash reports that runs all the time: remembers the last steps and writes down
 * an uncaught exception. Everything else ([CrashReports]) happens at the next start.
 *
 * One process serves the app, the widget, the radio alarm, the podcasts and Android Auto, so one
 * handler is enough, but it has to be there before any of them: [install] belongs in
 * `Application.attachBaseContext`, ahead of content providers and dependency injection.
 *
 * Two ways lead to the next process:
 *  - Exceptions, including those Android itself throws into the app ("did not then call
 *    Service.startForeground()"), pass [onCrash]. Android gives the process a few seconds at
 *    most, so it writes one small file and hands over.
 *  - "Not responding", native crashes and low memory end the process without a word. For those
 *    the steps are also kept in a file, written on a background thread after every step.
 *
 * With [setEnabled] false nothing is written at all.
 */
object CrashRecorder {
    const val RADIO = 1
    const val PODCAST = 2

    private const val STEPS_PREFIX = "steps-"
    private const val CRASH_PREFIX = "crash-"
    private const val DISABLED_FILE = "disabled"

    /** A crash loop before the app gets to read them must not fill the storage. */
    private const val MAX_CRASH_FILES = 3
    private const val MAX_STEP_FILES = 5
    private const val RESERVE_BYTES = 128 * 1024

    private val installed = AtomicBoolean(false)
    private val crashed = AtomicBoolean(false)
    private val ring = StepRing()
    private val playing = AtomicInteger()
    private val writePending = AtomicBoolean(false)

    @Volatile private var directory: File? = null
    @Volatile private var stepsFile: File? = null
    @Volatile private var enabled = true
    @Volatile private var foreground = false
    @Volatile private var versionCode = 0L
    @Volatile private var versionName = ""

    /** Given back when the memory has run out, so that there is some for the crash file. */
    @Volatile private var reserve: ByteArray? = null

    private val writer = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "crash-steps").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    /** [context]: the application itself; `applicationContext` is still null this early. */
    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                onCrash(throwable)
            } catch (_: Throwable) {
                // Nothing here may get in the way of the system's own handling.
            } finally {
                if (previous != null) {
                    previous.uncaughtException(thread, throwable)
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            }
        }
        try {
            reserve = ByteArray(RESERVE_BYTES)
            val dir = directoryOf(context)
            enabled = !File(dir, DISABLED_FILE).exists()
            stepsFile = File(dir, "$STEPS_PREFIX${System.currentTimeMillis()}-${Process.myPid()}")
            directory = dir
            writer.execute { readVersion(context) }
        } catch (_: Throwable) {
            // Without a place to write there are no reports, but the app starts.
        }
        step(CrashStep.PROCESS_START)
    }

    /** Not part of backups or of a move to a new phone. */
    internal fun directoryOf(context: Context): File = File(context.noBackupFilesDir, "crash")

    /** Cheap and safe from any thread; never throws. */
    fun step(step: CrashStep) {
        try {
            ring.add(step, SystemClock.elapsedRealtime())
            writeStepsSoon()
        } catch (_: Throwable) {
            // Also: plain unit tests without Android classes.
        }
    }

    /** [source]: [RADIO] or [PODCAST]. */
    fun setPlaying(source: Int, isPlaying: Boolean) {
        val before = if (isPlaying) {
            playing.getAndUpdate { it or source }
        } else {
            playing.getAndUpdate { it and source.inv() }
        }
        if ((before and source != 0) == isPlaying) return
        step(
            when {
                source == PODCAST -> if (isPlaying) CrashStep.PODCAST_SOUND_ON else CrashStep.PODCAST_SOUND_OFF
                isPlaying -> CrashStep.SOUND_ON
                else -> CrashStep.SOUND_OFF
            },
        )
    }

    /** Any screen of the app is visible. */
    fun setForeground(isForeground: Boolean) {
        if (foreground == isForeground) return
        foreground = isForeground
        step(if (isForeground) CrashStep.APP_VISIBLE else CrashStep.APP_HIDDEN)
    }

    /** False: writes nothing any more and deletes what is there. Remembered for the next start. */
    internal fun setEnabled(value: Boolean) {
        enabled = value
        val dir = directory ?: return
        onWriterThread {
            val marker = File(dir, DISABLED_FILE)
            if (value) {
                marker.delete()
            } else {
                dir.mkdirs()
                marker.createNewFile()
                files(dir).forEach(File::delete)
            }
        }
        if (value) writeStepsSoon()
    }

    /** What earlier processes left behind; the one running now is not included. */
    internal fun leftovers(dir: File): Leftovers {
        val own = stepsFile?.name
        val files = files(dir)
        return Leftovers(
            crashes = files.filter { it.name.startsWith(CRASH_PREFIX) }
                .mapNotNull { file -> read(file)?.let { file to it } },
            unreadable = files.filter { it.name.startsWith(CRASH_PREFIX) && read(it) == null },
            steps = files.filter { it.name.startsWith(STEPS_PREFIX) && it.name != own }.mapNotNull(::read),
        )
    }

    internal class Leftovers(
        val crashes: List<Pair<File, CrashDump>>,
        val unreadable: List<File>,
        val steps: List<CrashDump>,
    )

    /**
     * Keeps the step files of the last few processes: Android may report the end of one only
     * after the next has already started. None is kept longer than a report.
     */
    internal fun pruneSteps(dir: File, nowMs: Long) {
        val own = stepsFile?.name
        val old = files(dir).filter { it.name.startsWith(STEPS_PREFIX) && it.name != own }
            .sortedByDescending(::startedMsOf)
        old.filterIndexed { index, file ->
            index >= MAX_STEP_FILES || nowMs - startedMsOf(file) >= CrashReportStore.MAX_AGE_MS
        }.forEach(File::delete)
    }

    /** When its process started, from the name. */
    private fun startedMsOf(file: File): Long =
        file.name.removePrefix(STEPS_PREFIX).substringBefore('-').toLongOrNull() ?: 0L

    private fun files(dir: File): List<File> =
        dir.listFiles { file -> file.name.startsWith(STEPS_PREFIX) || file.name.startsWith(CRASH_PREFIX) }
            ?.toList().orEmpty()

    private fun read(file: File): CrashDump? =
        runCatching { CrashDump.decode(file.readBytes()) }.getOrNull()

    /** On the dying thread: one small file, no locks, no waiting for anything. */
    private fun onCrash(throwable: Throwable) {
        if (!crashed.compareAndSet(false, true) || !enabled) return
        reserve = null
        val dir = directory ?: return
        val dump = dump(CrashDump.errorsOf(throwable)).encode()
        dir.mkdirs()
        val old = files(dir).filter { it.name.startsWith(CRASH_PREFIX) }
        if (old.size >= MAX_CRASH_FILES) old.minByOrNull { it.name }?.delete()
        File(dir, "$CRASH_PREFIX${System.currentTimeMillis()}-${Process.myPid()}").writeBytes(dump)
    }

    /** The running process, for a report about a problem that did not end it. */
    internal fun current(): CrashDump = dump()

    private fun dump(errors: List<CrashDump.Error> = emptyList()) = CrashDump(
        pid = Process.myPid(),
        wallMs = System.currentTimeMillis(),
        elapsedMs = SystemClock.elapsedRealtime(),
        versionCode = versionCode,
        versionName = versionName,
        playing = playing.get() != 0,
        foreground = foreground,
        steps = ring.snapshot(),
        errors = errors,
    )

    private fun writeStepsSoon() {
        if (!enabled || stepsFile == null) return
        // One write covers all steps up to the moment it runs.
        if (!writePending.compareAndSet(false, true)) return
        try {
            onWriterThread {
                writePending.set(false)
                val file = stepsFile
                if (enabled && file != null) {
                    file.parentFile?.mkdirs()
                    val bytes = dump().encode()
                    // In place and in one go: there is never a moment without a file.
                    RandomAccessFile(file, "rw").use { it.write(bytes) }
                }
            }
        } catch (_: Throwable) {
            // No thread to be had right now; the next step tries again.
            writePending.set(false)
        }
    }

    private fun onWriterThread(task: () -> Unit) {
        writer.execute {
            try {
                task()
            } catch (_: Throwable) {
                // Storage full or gone: then there are no steps.
            }
        }
    }

    private fun readVersion(context: Context) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            versionName = info.versionName.orEmpty()
            versionCode = PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Throwable) {
            // Filled in at the next start, see CrashReports.
        }
    }
}
