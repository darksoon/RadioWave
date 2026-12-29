// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.auto.AlarmRinging
import de.darksoon.radiowave.core.data.crash.CrashPrompt
import de.darksoon.radiowave.core.data.crash.CrashReports
import de.darksoon.radiowave.core.data.crash.CrashSendResult
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val MAX_COMMENT = 500

@HiltViewModel
class CrashReportViewModel @Inject constructor(private val crashReports: CrashReports) : ViewModel() {
    val prompt: StateFlow<CrashPrompt?> = crashReports.prompt

    var isSending by mutableStateOf(false)
        private set

    /** Why the last "Send" did not work; null = nothing to say. */
    var failure by mutableStateOf<CrashSendResult?>(null)
        private set

    /** The report the user asked for in the settings, while its dialog is open. */
    var problem by mutableStateOf<CrashPrompt?>(null)
        private set

    fun openProblem() = viewModelScope.launch {
        failure = null
        problem = crashReports.problem()
    }

    fun closeProblem() {
        failure = null
        problem = null
    }

    fun sendProblem(comment: String, onDone: (CrashSendResult) -> Unit) {
        val report = problem ?: return
        sending({ crashReports.sendProblem(report, comment) }) { result ->
            closeProblem()
            onDone(result)
        }
    }

    fun refresh() = viewModelScope.launch { crashReports.refresh() }
    fun onShown() = viewModelScope.launch { crashReports.onShown() }

    fun later() {
        failure = null
        crashReports.later()
    }

    fun discard() = viewModelScope.launch {
        failure = null
        crashReports.discard()
    }

    /** [onDone]: the reports are gone from the device, sent or useless to the server. */
    fun send(comment: String, onDone: (CrashSendResult) -> Unit) = sending({ crashReports.send(comment) }, onDone)

    private fun sending(send: suspend () -> CrashSendResult, onDone: (CrashSendResult) -> Unit) {
        if (isSending) return
        isSending = true
        failure = null
        viewModelScope.launch {
            val result = send()
            isSending = false
            if (result == CrashSendResult.SENT || result == CrashSendResult.REJECTED) onDone(result) else failure = result
        }
    }
}

/**
 * Asks whether to send a crash report, once after a crash and only in the app itself. [canShow]:
 * nothing more important is on the screen; a ringing alarm always is.
 */
@Composable
fun CrashReportPrompt(canShow: Boolean, viewModel: CrashReportViewModel = hiltViewModel()) {
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val prompt by viewModel.prompt.collectAsStateWithLifecycle()
    val alarm by AlarmRinging.state.collectAsStateWithLifecycle()
    // Before any return: a ringing alarm only hides the question, what was typed stays.
    var comment by rememberSaveable { mutableStateOf("") }
    var isViewing by rememberSaveable { mutableStateOf(false) }
    val current = prompt
    if (current == null) {
        LaunchedEffect(Unit) {
            comment = ""
            isViewing = false
        }
        return
    }
    if (!canShow || alarm != null) return

    LaunchedEffect(current) { viewModel.onShown() }

    val context = LocalContext.current
    val thanks = stringResource(R.string.crash_report_sent)
    val rejected = stringResource(R.string.crash_report_rejected)
    if (isViewing) {
        ReportTextDialog(texts = remember(current, comment) { current.texts(comment) }, onClose = { isViewing = false })
    } else {
        ReportQuestionDialog(
            title = stringResource(R.string.crash_report_title),
            body = stringResource(R.string.crash_report_body),
            commentLabel = stringResource(R.string.crash_report_comment),
            discardLabel = stringResource(R.string.crash_report_discard),
            count = current.count,
            comment = comment,
            onCommentChange = { comment = it.take(MAX_COMMENT) },
            isSending = viewModel.isSending,
            failure = viewModel.failure,
            onView = { isViewing = true },
            onSend = {
                viewModel.send(comment) { result ->
                    val message = if (result == CrashSendResult.SENT) thanks else rejected
                    Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
                }
            },
            onDiscard = { viewModel.discard() },
            onLater = viewModel::later,
        )
    }
}

/** "Report a problem" in the settings: the same report without a crash, sent once or not at all. */
@Composable
fun ProblemReportPrompt(viewModel: CrashReportViewModel = hiltViewModel()) {
    var comment by rememberSaveable { mutableStateOf("") }
    var isViewing by rememberSaveable { mutableStateOf(false) }
    val alarm by AlarmRinging.state.collectAsStateWithLifecycle()
    val current = viewModel.problem
    if (current == null) {
        LaunchedEffect(Unit) {
            comment = ""
            isViewing = false
        }
        return
    }
    if (alarm != null) return
    val context = LocalContext.current
    val thanks = stringResource(R.string.crash_report_sent)
    val rejected = stringResource(R.string.problem_report_rejected)
    if (isViewing) {
        ReportTextDialog(texts = remember(current, comment) { current.texts(comment) }, onClose = { isViewing = false })
    } else {
        ReportQuestionDialog(
            title = stringResource(R.string.problem_report_title),
            body = stringResource(R.string.problem_report_body),
            commentLabel = stringResource(R.string.problem_report_comment),
            discardLabel = stringResource(R.string.problem_report_cancel),
            failedText = R.string.problem_report_failed,
            fullText = R.string.problem_report_full,
            count = 1,
            comment = comment,
            onCommentChange = { comment = it.take(MAX_COMMENT) },
            isSending = viewModel.isSending,
            failure = viewModel.failure,
            onView = { isViewing = true },
            onSend = {
                viewModel.sendProblem(comment) { result ->
                    val message = if (result == CrashSendResult.SENT) thanks else rejected
                    Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
                }
            },
            onDiscard = viewModel::closeProblem,
            onLater = viewModel::closeProblem,
        )
    }
}

@Composable
private fun ReportQuestionDialog(
    title: String,
    body: String,
    commentLabel: String,
    discardLabel: String,
    count: Int,
    comment: String,
    onCommentChange: (String) -> Unit,
    isSending: Boolean,
    failure: CrashSendResult?,
    onView: () -> Unit,
    onSend: () -> Unit,
    onDiscard: () -> Unit,
    onLater: () -> Unit,
    @StringRes failedText: Int = R.string.crash_report_failed,
    @StringRes fullText: Int = R.string.crash_report_full,
) {
    AlertDialog(
        // Back key: no answer, the reports stay for another day.
        onDismissRequest = { if (!isSending) onLater() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(body)
                if (count > 1) Text(pluralStringResource(R.plurals.crash_report_several, count, count))
                TextButton(onClick = onView, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.crash_report_view))
                }
                OutlinedTextField(
                    value = comment,
                    onValueChange = onCommentChange,
                    enabled = !isSending,
                    label = { Text(commentLabel) },
                    supportingText = { Text(stringResource(R.string.crash_report_comment_hint, comment.length, MAX_COMMENT)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isSending) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (failure != null) {
                    Text(
                        text = stringResource(
                            if (failure == CrashSendResult.FULL) fullText else failedText,
                        ),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSend, enabled = !isSending, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.crash_report_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard, enabled = !isSending, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(discardLabel)
            }
        },
    )
}

/** The very text that is sent, with what has been typed so far. */
@Composable
private fun ReportTextDialog(texts: List<String>, onClose: () -> Unit) {
    val lines = remember(texts) { texts.flatMap { it.lines() + "" }.dropLast(1) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.crash_report_view_title)) },
        text = {
            SelectionContainer {
                LazyColumn {
                    items(lines) { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.crash_report_view_back))
            }
        },
    )
}
