// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashReportStore
import java.io.File
import java.net.URLEncoder
import java.text.DateFormat
import java.util.Date

data class LocalIssueReport(
    val title: String,
    val summary: String,
    val body: String,
    val timestampMs: Long,
    val sourceFile: File,
)

/**
 * Shares the latest stored crash report from the settings: with another app, or as the beginning
 * of a GitHub issue. The reports come from [de.darksoon.radiowave.core.data.crash.CrashReports];
 * once one is sent or declined there, it is gone here too.
 */
object LocalIssueReporter {
    private const val REPORT_DIR = "issue-reports"
    private const val REPORT_FILE = "last_crash_report.txt"
    private const val SHARE_FILE = "radiowave-crash-report.txt"
    private const val ISSUE_URL = "https://github.com/darksoon/RadioWave/issues/new"

    fun getLatestReport(context: Context): LocalIssueReport? {
        val latest = CrashReportStore(CrashRecorder.directoryOf(context)).reports().firstOrNull()
        val body = latest?.report?.text()
        // A report of 1.0.24 or older, which wrote its own text file.
        val sourceFile = latest?.file ?: File(getReportDirectory(context), REPORT_FILE).takeIf { it.exists() }
        if (sourceFile == null) return null
        val timestampMs = latest?.wallMs ?: sourceFile.lastModified()
        return LocalIssueReport(
            title = buildIssueTitle(timestampMs),
            summary = buildIssueSummary(context, timestampMs),
            body = body ?: sourceFile.readText(),
            timestampMs = timestampMs,
            sourceFile = sourceFile,
        )
    }

    /** The text file of 1.0.24 and older, and the copy made for sharing. */
    internal fun deleteOldReport(context: Context) {
        File(getReportDirectory(context), REPORT_FILE).delete()
        File(context.cacheDir, SHARE_FILE).delete()
    }

    fun buildIssueUrl(context: Context): String? {
        val report = getLatestReport(context) ?: return null
        val title = urlEncode(report.title)
        val body = urlEncode(buildIssueBody(report))
        return "$ISSUE_URL?title=$title&body=$body"
    }

    fun buildShareIntent(context: Context): Intent? {
        val report = getLatestReport(context) ?: return null
        val cacheFile = File(context.cacheDir, SHARE_FILE).apply {
            parentFile?.mkdirs()
            writeText(report.body)
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            cacheFile,
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, report.title)
            putExtra(Intent.EXTRA_TEXT, buildIssueBody(report))
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun buildIssueBody(report: LocalIssueReport): String {
        val excerpt = report.body
            .lineSequence()
            .take(30)
            .joinToString("\n")
        return buildString {
            appendLine("## Crash report")
            appendLine()
            appendLine("_Please review and remove anything you do not want to share before posting._")
            appendLine()
            appendLine("Summary: ${report.summary}")
            appendLine()
            appendLine("### Report excerpt")
            appendLine("```")
            appendLine(excerpt)
            appendLine("```")
            appendLine()
            appendLine("### Full report")
            appendLine("Attach the shared crash-report file from RadioWave if possible.")
        }.trim()
    }

    private fun buildIssueSummary(context: Context, timestampMs: Long): String {
        val formattedTime = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(timestampMs))
        return "Crash on ${Build.MANUFACTURER} ${Build.MODEL} running Android ${Build.VERSION.RELEASE} at $formattedTime"
    }

    private fun buildIssueTitle(timestampMs: Long): String {
        val formattedDate = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(timestampMs))
        return "Crash report: $formattedDate"
    }

    private fun getReportDirectory(context: Context): File {
        return File(context.filesDir, REPORT_DIR).apply { mkdirs() }
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, Charsets.UTF_8.name())
            .replace("+", "%20")
    }
}

