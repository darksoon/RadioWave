// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.model.update.AppVersion
import de.darksoon.radiowave.core.model.update.WhatsNewPolicy

/** One point of "What's new". */
internal class WhatsNewItem(
    /** Version that brought it to users. */
    version: String,
    val icon: ImageVector,
    @param:StringRes val titleRes: Int,
    @param:StringRes val textRes: Int,
) {
    val version: AppVersion = requireNotNull(AppVersion.parse(version))
}

/**
 * Newest version first, the most important point of a version first: someone who skipped
 * versions sees fewer points of the newest one ([WhatsNewPolicy.select]).
 */
internal val WHATS_NEW_ITEMS: List<WhatsNewItem> = listOf(
    WhatsNewItem("1.1.0", Icons.Filled.Home, R.string.whats_new_home_title, R.string.whats_new_home_text),
    WhatsNewItem("1.1.0", Icons.Filled.Replay10, R.string.whats_new_rewind_title, R.string.whats_new_rewind_text),
    WhatsNewItem(
        "1.1.0",
        Icons.AutoMirrored.Filled.QueueMusic,
        R.string.whats_new_up_next_title,
        R.string.whats_new_up_next_text,
    ),
    WhatsNewItem("1.1.0", Icons.Filled.Save, R.string.whats_new_backup_title, R.string.whats_new_backup_text),
    WhatsNewItem("1.1.0", Icons.Filled.CleaningServices, R.string.whats_new_cleanup_title, R.string.whats_new_cleanup_text),
    WhatsNewItem("1.0.25", Icons.Filled.Search, R.string.whats_new_search_title, R.string.whats_new_search_text),
    WhatsNewItem(
        "1.0.25",
        Icons.Filled.NotificationsActive,
        R.string.whats_new_reminders_title,
        R.string.whats_new_reminders_text,
    ),
    WhatsNewItem("1.0.25", Icons.Filled.Bookmark, R.string.whats_new_songs_title, R.string.whats_new_songs_text),
    WhatsNewItem("1.0.25", Icons.Filled.BarChart, R.string.whats_new_stats_title, R.string.whats_new_stats_text),
    WhatsNewItem("1.0.25", Icons.Filled.Wifi, R.string.whats_new_network_title, R.string.whats_new_network_text),
    // Built for 1.0.23, which hardly anyone got; 1.0.24 brought them to everyone.
    WhatsNewItem("1.0.24", Icons.Filled.Podcasts, R.string.whats_new_podcasts_title, R.string.whats_new_podcasts_text),
    WhatsNewItem("1.0.24", Icons.Filled.Alarm, R.string.whats_new_alarm_title, R.string.whats_new_alarm_text),
    WhatsNewItem("1.0.24", Icons.Filled.Mic, R.string.whats_new_voice_title, R.string.whats_new_voice_text),
)

/** Points for someone coming from [updatedFrom]; without anything newer those of the last version. */
internal fun whatsNewItems(updatedFrom: AppVersion?): List<WhatsNewItem> =
    WhatsNewPolicy.select(WHATS_NEW_ITEMS, updatedFrom) { it.version }
        .ifEmpty { WhatsNewPolicy.select(WHATS_NEW_ITEMS, null) { it.version } }

/** False for an update without points of its own: then nothing appears by itself. */
fun hasWhatsNewSince(updatedFrom: AppVersion?): Boolean =
    updatedFrom != null && WhatsNewPolicy.select(WHATS_NEW_ITEMS, updatedFrom) { it.version }.isNotEmpty()

@Composable
fun WhatsNewDialog(
    updatedFrom: AppVersion?,
    onDismiss: () -> Unit,
) {
    val items = remember(updatedFrom) { whatsNewItems(updatedFrom) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.whats_new_close)) }
        },
        title = { Text(stringResource(R.string.whats_new_title)) },
        text = {
            // The list scrolls, the button stays reachable in landscape and with large text.
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items.forEach { WhatsNewRow(it) }
                Text(
                    text = stringResource(R.string.whats_new_again_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun WhatsNewRow(item: WhatsNewItem) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(24.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(item.titleRes),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(item.textRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
