// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import de.darksoon.radiowave.core.backup.sync.SyncResult
import de.darksoon.radiowave.core.backup.sync.SyncStatus

/** Subtitle and action of the "Sync devices" row. */
internal class SyncRow(val subtitle: String, val action: String, val open: () -> Unit)

/** Dialogs of the sync; called at the top of the settings screen like [rememberFullBackup]. */
@Composable
internal fun rememberSync(viewModel: SyncViewModel = hiltViewModel()): SyncRow {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val dialog by viewModel.dialog.collectAsStateWithLifecycle()
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(viewModel::join) }
    val scanPrompt = stringResource(R.string.settings_sync_scan_prompt)
    val close = { viewModel.show(null) }

    when (val current = dialog) {
        null -> Unit
        SyncDialog.Start -> SyncAlert(
            title = R.string.settings_sync_title,
            confirm = R.string.settings_sync_new to viewModel::create,
            dismiss = R.string.settings_sync_join to { viewModel.show(SyncDialog.EnterCode()) },
            onClose = close,
        ) {
            Text(stringResource(R.string.settings_sync_intro))
            Text(stringResource(R.string.settings_sync_intro_privacy), style = MaterialTheme.typography.bodySmall)
        }
        is SyncDialog.EnterCode -> EnterCodeDialog(
            isWrong = current.wrong != null,
            onJoin = viewModel::join,
            onScan = {
                scanner.launch(
                    ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(scanPrompt)
                        .setBeepEnabled(false).setOrientationLocked(false)
                        .setCaptureActivity(SyncScanActivity::class.java),
                )
            },
            onClose = close,
        )
        SyncDialog.Working -> AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.settings_sync_working))
                }
            },
        )
        is SyncDialog.ShowCode -> SyncAlert(
            title = if (current.isNew) R.string.settings_sync_on_title else R.string.settings_sync_add_device,
            confirm = R.string.settings_ok to close,
            onClose = close,
            properties = SecretDialog,
        ) {
            Text(stringResource(R.string.settings_sync_code_hint))
            QrCode(current.code, Modifier.align(Alignment.CenterHorizontally))
            Text(
                // Lines may only end between the groups.
                text = current.code.replace("-", "-\u200B"),
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.settings_sync_code_warning), style = MaterialTheme.typography.bodySmall)
        }
        SyncDialog.Manage -> SyncAlert(
            title = R.string.settings_sync_title,
            confirm = R.string.settings_ok to close,
            onClose = close,
        ) {
            Text(statusText(status))
            TextButton(onClick = viewModel::syncNow) { Text(stringResource(R.string.settings_sync_now)) }
            TextButton(onClick = viewModel::showCode) { Text(stringResource(R.string.settings_sync_add_device)) }
            TextButton(onClick = viewModel::leave) { Text(stringResource(R.string.settings_sync_leave)) }
            TextButton(onClick = { viewModel.show(SyncDialog.ConfirmDelete) }) {
                Text(stringResource(R.string.settings_sync_delete), color = MaterialTheme.colorScheme.error)
            }
        }
        SyncDialog.ConfirmDelete -> SyncAlert(
            title = R.string.settings_sync_delete,
            confirm = R.string.settings_sync_delete_confirm to viewModel::deleteEverywhere,
            dismiss = R.string.settings_cancel to close,
            onClose = close,
        ) { Text(stringResource(R.string.settings_sync_delete_body)) }
        is SyncDialog.Failed -> Message(R.string.settings_sync_title, failure(current.result), close)
        SyncDialog.DeleteFailed -> Message(R.string.settings_sync_delete, R.string.settings_sync_delete_failed, close)
        SyncDialog.Joined -> Message(R.string.settings_sync_on_title, R.string.settings_sync_joined, close)
    }

    val isOn = status is SyncStatus.On
    return SyncRow(
        subtitle = if (isOn) statusText(status) else stringResource(R.string.settings_sync_subtitle),
        action = stringResource(if (isOn) R.string.settings_sync_manage else R.string.settings_sync_set_up),
        open = viewModel::open,
    )
}

@Composable
private fun statusText(status: SyncStatus): String {
    val on = status as? SyncStatus.On ?: return stringResource(R.string.settings_sync_subtitle)
    val problem = on.lastResult?.takeIf { it != SyncResult.OK }
    return when {
        on.isRunning -> stringResource(R.string.settings_sync_working)
        problem != null -> stringResource(failure(problem))
        on.syncedAtMs == 0L -> stringResource(R.string.settings_sync_not_yet)
        System.currentTimeMillis() - on.syncedAtMs in 0 until DateUtils.MINUTE_IN_MILLIS -> stringResource(R.string.settings_sync_just_now)
        else -> stringResource(
            R.string.settings_sync_last,
            DateUtils.getRelativeTimeSpanString(on.syncedAtMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
        )
    }
}

@StringRes
private fun failure(result: SyncResult): Int = when (result) {
    SyncResult.BUSY -> R.string.settings_sync_failed_busy
    SyncResult.TOO_LARGE -> R.string.settings_sync_failed_too_large
    SyncResult.NEEDS_UPDATE -> R.string.settings_sync_failed_update
    SyncResult.NOT_TRUSTED -> R.string.settings_sync_failed_not_trusted
    SyncResult.ENDED, SyncResult.OFF -> R.string.settings_sync_ended
    else -> R.string.settings_sync_failed
}

@Composable
private fun SyncAlert(
    @StringRes title: Int,
    confirm: Pair<Int, () -> Unit>,
    onClose: () -> Unit,
    dismiss: Pair<Int, () -> Unit>? = null,
    properties: DialogProperties = DialogProperties(),
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        },
        confirmButton = { TextButton(onClick = confirm.second) { Text(stringResource(confirm.first)) } },
        dismissButton = dismiss?.let { { TextButton(onClick = it.second) { Text(stringResource(it.first)) } } },
        properties = properties,
    )
}

@Composable
private fun Message(@StringRes title: Int, @StringRes text: Int, onClose: () -> Unit) =
    SyncAlert(title, confirm = R.string.settings_ok to onClose, onClose = onClose) { Text(stringResource(text)) }

@Composable
private fun EnterCodeDialog(isWrong: Boolean, onJoin: (String) -> Unit, onScan: () -> Unit, onClose: () -> Unit) {
    // Not saveable: the code must not end up in the saved state of the system.
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.settings_sync_join)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_sync_join_hint))
                TextButton(onClick = onScan) { Text(stringResource(R.string.settings_sync_scan)) }
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.take(60) },
                    label = { Text(stringResource(R.string.settings_sync_code_label)) },
                    isError = isWrong,
                    supportingText = if (isWrong) ({ Text(stringResource(R.string.settings_sync_code_unknown)) }) else null,
                    // Password type: keyboards neither learn it nor correct it.
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onJoin(code) }, enabled = code.isNotBlank()) { Text(stringResource(R.string.settings_sync_connect)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.settings_cancel)) } },
        properties = SecretDialog,
    )
}

/** Whoever has the code can read everything: no screenshots, no preview in the recent apps. */
private val SecretDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    }
    val description = stringResource(R.string.settings_sync_qr_description)
    // Always dark on white: many scanners can't read it the other way round.
    Canvas(modifier.size(220.dp).background(Color.White).semantics { contentDescription = description }) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            // A little larger than the cell, else thin lines show between them.
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
