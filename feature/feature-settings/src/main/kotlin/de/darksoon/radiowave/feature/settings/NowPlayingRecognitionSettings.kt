// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.darksoon.radiowave.core.player.nowplaying.NowPlayingSupport

/** Shown only on phones with a Pixel "Now Playing" app, or while the opt-in is still on. */
internal fun nowPlayingSettingVisible(context: Context): Boolean =
    NowPlayingSupport.isSupported(context) || NowPlayingSupport.isEnabled(context)

/**
 * Opt-in for titles from Pixel "Now Playing": the switch enables the notification listener,
 * the access itself is granted (and can be revoked) on the system page.
 */
@Composable
internal fun NowPlayingRecognitionSettings() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(NowPlayingSupport.isEnabled(context)) }
    var hasAccess by remember { mutableStateOf(NowPlayingSupport.hasNotificationAccess(context)) }
    var supported by remember { mutableStateOf(NowPlayingSupport.isSupported(context)) }
    // Access is granted in system settings: re-check when the user comes back.
    LifecycleResumeEffect(Unit) {
        enabled = NowPlayingSupport.isEnabled(context)
        hasAccess = NowPlayingSupport.hasNotificationAccess(context)
        supported = NowPlayingSupport.isSupported(context)
        onPauseOrDispose { }
    }
    val openAccessSettings = {
        runCatching { context.startActivity(NowPlayingSupport.accessSettingsIntent(context)) }
            .recoverCatching { context.startActivity(NowPlayingSupport.accessListSettingsIntent()) }
        Unit
    }

    SettingToggleRow(
        title = stringResource(R.string.settings_now_playing_title),
        subtitle = stringResource(R.string.settings_now_playing_subtitle),
        checked = enabled,
        onCheckedChange = { checked ->
            NowPlayingSupport.setEnabled(context, checked)
            enabled = checked
            if (checked && !hasAccess) openAccessSettings()
        },
        // Can always be turned off; turning on needs a Now Playing app.
        enabled = supported || enabled,
        disabledHint = stringResource(R.string.settings_now_playing_unsupported),
    )

    when {
        enabled && !supported -> NoteText(stringResource(R.string.settings_now_playing_unsupported), isWarning = true)
        enabled && !hasAccess -> SettingActionRow(
            title = stringResource(R.string.settings_now_playing_access_title),
            subtitle = stringResource(R.string.settings_now_playing_access_missing),
            actionLabel = stringResource(R.string.settings_now_playing_grant_access),
            onActionClick = openAccessSettings,
        )
        enabled -> NoteText(stringResource(R.string.settings_now_playing_active), isWarning = false)
        hasAccess -> SettingActionRow(
            title = stringResource(R.string.settings_now_playing_access_title),
            subtitle = stringResource(R.string.settings_now_playing_access_unused),
            actionLabel = stringResource(R.string.settings_now_playing_revoke_access),
            onActionClick = openAccessSettings,
        )
    }
}

@Composable
private fun NoteText(text: String, isWarning: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
    )
}
