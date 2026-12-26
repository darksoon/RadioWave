// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.update.LocalIssueReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The reports the user is asked about, newest first. */
class CrashPrompt internal constructor(internal val reports: List<CrashReport>) {
    val count: Int get() = reports.size

    /** Exactly what "Send" sends; the user's words go with the latest report. */
    fun texts(comment: String): List<String> =
        reports.mapIndexed { index, report -> report.text(if (index == 0) comment else "") }
}

enum class CrashSendResult {
    SENT,

    /** No connection, or the server refused; the reports are kept. */
    FAILED,

    /** The server takes no more reports today; the reports are kept. */
    FULL,

    /** The server cannot use the report and never will; it is deleted. */
    REJECTED,
}

/**
 * Voluntary crash reports. At the start of a process this turns what an earlier one left behind
 * ([CrashRecorder], and Android's own record from Android 11 on) into reports and decides whether
 * to ask about them. Nothing leaves the device before [send], and that is only called by a tap.
 */
@Singleton
class CrashReports internal constructor(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    okHttpClient: OkHttpClient,
    private val url: String,
    private val nowMs: () -> Long,
    private val readExits: () -> List<ProcessExit>,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        settingsRepository: SettingsRepository,
        okHttpClient: OkHttpClient,
    ) : this(context, settingsRepository, okHttpClient, URL, System::currentTimeMillis, { ProcessExit.readAll(context) })

    private val client by lazy {
        okHttpClient.newBuilder()
            .callTimeout(SEND_TIMEOUT_S, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    private val dir: File get() = CrashRecorder.directoryOf(context)
    private val store by lazy { CrashReportStore(dir) }
    private val lock = Mutex()
    private var enabled = false
    private var edition = ""

    private val mutablePrompt = MutableStateFlow<CrashPrompt?>(null)

    /** Set while the question waits for the user or is on the screen. */
    val prompt: StateFlow<CrashPrompt?> = mutablePrompt.asStateFlow()

    private val mutablePending = MutableStateFlow(true)

    /**
     * For other dialogs at the start: they wait while this is true. It is true from the
     * beginning until the check for reports is through (a moment), and as long as [prompt] is set.
     */
    val pending: StateFlow<Boolean> = mutablePending.asStateFlow()

    /** Once per process. [edition]: `play` or `github`, the build this is. */
    fun start(scope: CoroutineScope, edition: String) {
        this.edition = edition
        scope.launch(Dispatchers.IO) {
            try {
                settingsRepository.data.map { it.askAfterCrash }.distinctUntilChanged().collect { onSetting(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(LOG_TAG, "Crash reports unavailable", error)
                show(emptyList())
            }
        }
    }

    internal suspend fun onSetting(isEnabled: Boolean) = lock.withLock {
        enabled = isEnabled
        CrashRecorder.setEnabled(isEnabled)
        try {
            LocalIssueReporter.deleteOldReport(context)
            if (isEnabled) {
                collect()
                updatePrompt()
            } else {
                store.clear()
                LocalIssueReporter.deleteSharedCopy(context)
                // What ends the app while this is off stays unreported when it is on again.
                store.writeState(store.readState().copy(exitsSeenUpTo = nowMs()))
                show(emptyList())
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.w(LOG_TAG, "Could not read what the last process left", error)
            show(emptyList())
        }
    }

    /** The app came to the front: a day may have passed since the last question. */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (enabled && mutablePrompt.value == null) runCatching { updatePrompt() }
        }
    }

    /** The question is on the screen now; the next one comes tomorrow at the earliest. */
    suspend fun onShown() = withContext(Dispatchers.IO) {
        lock.withLock { runCatching { store.writeState(store.readState().copy(askedAt = nowMs())) } }
    }

    /** Closed without an answer: the reports stay, the question comes back another day. */
    fun later() = show(emptyList())

    /** "Don't send". */
    suspend fun discard() {
        val reports = mutablePrompt.value?.reports.orEmpty()
        show(emptyList())
        // Also if the screen closes meanwhile: "Don't send" deletes.
        withContext(Dispatchers.IO + NonCancellable) {
            lock.withLock {
                store.delete(reports.map { it.id })
                LocalIssueReporter.deleteSharedCopy(context)
            }
        }
    }

    /** Sends the reports of [prompt]. Only after a tap; no retry by itself. */
    suspend fun send(comment: String): CrashSendResult = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = mutablePrompt.value ?: return@withLock CrashSendResult.SENT
            val texts = current.texts(comment)
            var outcome = CrashSendResult.SENT
            current.reports.forEachIndexed { index, report ->
                val result = post(texts[index])
                if (result == CrashSendResult.REJECTED) {
                    outcome = result
                } else if (result != CrashSendResult.SENT) {
                    // Some may have arrived: another tap is only about the rest.
                    if (index > 0) show(current.reports.drop(index))
                    return@withLock result
                }
                store.delete(listOf(report.id))
                LocalIssueReporter.deleteSharedCopy(context)
            }
            show(emptyList())
            outcome
        }
    }

    /** What the user can send when something went wrong without a crash. Nothing is stored. */
    suspend fun problem(): CrashPrompt = withContext(Dispatchers.IO) {
        val now = nowMs()
        val current = CrashRecorder.current()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val earlier = runCatching { CrashRecorder.leftovers(dir).steps }.getOrDefault(emptyList())
        CrashPrompt(
            listOf(
                CrashReport.create(
                    environment = environment(),
                    kind = CrashKind.PROBLEM,
                    versionName = info.versionName.orEmpty(),
                    versionCode = PackageInfoCompat.getLongVersionCode(info),
                    wallMs = now,
                    playing = current.playing,
                    foreground = current.foreground,
                    trace = emptyList(),
                    steps = CrashReport.stepsOfAll(earlier + current, now),
                ),
            ),
        )
    }

    /** Sends what [problem] returned. Only after a tap; no retry by itself. */
    suspend fun sendProblem(problem: CrashPrompt, comment: String): CrashSendResult =
        withContext(Dispatchers.IO) { post(problem.texts(comment).single()) }

    private fun post(text: String): CrashSendResult {
        val request = Request.Builder()
            .url(url)
            // The same for every version: the report already says which one it is.
            .header("User-Agent", USER_AGENT)
            .post(text.toRequestBody(JSON))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    in 200..299 -> CrashSendResult.SENT
                    HTTP_TOO_MANY -> CrashSendResult.FULL
                    HTTP_BAD_REQUEST, HTTP_TOO_LARGE -> CrashSendResult.REJECTED
                    else -> CrashSendResult.FAILED
                }
            }
        } catch (error: Exception) {
            // Not only IOException: without the network permission (some Android variants let the
            // user take it away) there is a SecurityException.
            Log.i(LOG_TAG, "Crash report not sent", error)
            CrashSendResult.FAILED
        }
    }

    private fun updatePrompt() {
        val now = nowMs()
        store.prune(now)
        val reports = store.reports().map { it.report }
        LocalIssueReporter.deleteSharedCopy(context, olderThanMs = if (reports.isEmpty()) 0 else SHARED_COPY_MS)
        show(if (CrashReportStore.mayAsk(store.readState().askedAt, now)) reports else emptyList())
    }

    private fun show(reports: List<CrashReport>) {
        mutablePrompt.value = if (reports.isEmpty()) null else CrashPrompt(reports)
        mutablePending.value = reports.isNotEmpty()
    }

    private fun collect() {
        val now = nowMs()
        val state = store.readState()
        val left = CrashRecorder.leftovers(dir)
        val handled = state.handled + left.crashes.map { (_, dump) -> HandledCrash(dump.pid, dump.wallMs) }
        val exits = readExits()
        // Before the first start with this feature: whatever Android remembers is from before it.
        val newExits = state.exitsSeenUpTo?.let { seen -> exits.filter { it.wallMs > seen } }.orEmpty()
            .filter { exit -> handled.none(exit::isSameAs) }

        // First remember, then evaluate: if the evaluation fails, it must not fail at every start.
        store.writeState(
            state.copy(
                exitsSeenUpTo = maxOf(state.exitsSeenUpTo ?: now, exits.maxOfOrNull { it.wallMs } ?: 0L),
                handled = handled,
            ),
        )
        left.crashes.forEach { (file, _) -> file.delete() }
        left.unreadable.forEach(File::delete)

        left.crashes.forEach { (_, dump) ->
            add(CrashKind.CRASH, dump.wallMs, dump, dump.elapsedMs, CrashReport.traceOf(dump.errors))
        }
        newExits.forEach { exit ->
            val steps = left.steps
                .filter { it.pid == exit.pid && it.wallMs <= exit.wallMs + CLOCK_TOLERANCE_MS }
                .maxByOrNull { it.wallMs }
            val kind = exit.kind(steps) ?: return@forEach
            val reason = exit.description?.let(CrashTextFilter::clean)?.takeIf { it.isNotEmpty() }
            val endElapsedMs = steps?.let { it.elapsedMs + (exit.wallMs - it.wallMs) } ?: 0L
            add(kind, exit.wallMs, steps, endElapsedMs, listOfNotNull(reason) + exit.trace(), exit)
        }
        CrashRecorder.pruneSteps(dir, now)
    }

    private fun add(
        kind: CrashKind,
        wallMs: Long,
        dump: CrashDump?,
        endElapsedMs: Long,
        trace: List<String>,
        exit: ProcessExit? = null,
    ) {
        val (versionName, versionCode) = versionOf(dump, wallMs) ?: return
        store.add(
            CrashReport.create(
                environment = environment(),
                kind = kind,
                versionName = versionName,
                versionCode = versionCode,
                wallMs = wallMs,
                playing = dump?.playing ?: (exit?.wasForegroundService == true),
                foreground = dump?.foreground ?: (exit?.wasForeground == true),
                trace = trace,
                steps = CrashReport.stepsOf(dump?.steps.orEmpty(), endElapsedMs),
            ),
            wallMs,
        )
    }

    /** The version that crashed; it may have been updated since. Null: unknown, no report then. */
    private fun versionOf(dump: CrashDump?, wallMs: Long): Pair<String, Long>? {
        if (dump != null && dump.versionCode > 0) return dump.versionName to dump.versionCode
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (info.lastUpdateTime > wallMs) return null
        return info.versionName.orEmpty() to PackageInfoCompat.getLongVersionCode(info)
    }

    private fun environment() = CrashEnvironment(
        edition = edition,
        androidVersion = Build.VERSION.RELEASE.orEmpty(),
        androidApi = Build.VERSION.SDK_INT,
        manufacturer = Build.MANUFACTURER.orEmpty(),
        model = Build.MODEL.orEmpty(),
    )

    private companion object {
        const val LOG_TAG = "CrashReports"
        const val URL = "https://radiowave.sven-neurath.de/crash"
        const val USER_AGENT = "RadioWave/1.0"
        const val SEND_TIMEOUT_S = 20L
        const val SHARED_COPY_MS = 24L * 60 * 60_000
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_TOO_LARGE = 413
        const val HTTP_TOO_MANY = 429
        const val CLOCK_TOLERANCE_MS = 10_000L
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
