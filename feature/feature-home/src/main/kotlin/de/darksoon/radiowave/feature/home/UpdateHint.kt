// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.data.update.AvailableUpdate
import de.darksoon.radiowave.core.data.update.AvailableUpdate.Phase

/** Bar on Home: there is a newer version. ✕ hides it for this version. */
@Composable
internal fun UpdateHint(
    update: AvailableUpdate,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        // Text above the button, so both have room with large text.
        Column(modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Filled.SystemUpdate, contentDescription = null)
                Text(
                    text = stringResource(
                        when (update.phase) {
                            Phase.AVAILABLE -> R.string.home_update_available
                            Phase.LOADING -> R.string.home_update_loading
                            Phase.READY -> R.string.home_update_ready
                        },
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.home_update_dismiss),
                    )
                }
            }
            if (update.phase == Phase.READY) {
                Text(
                    text = stringResource(R.string.home_update_ready_hint),
                    modifier = Modifier.padding(end = 12.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (update.phase != Phase.LOADING) {
                Button(
                    onClick = onUpdate,
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        stringResource(
                            if (update.phase == Phase.READY) R.string.home_update_restart else R.string.home_update_action,
                        ),
                    )
                }
            }
        }
    }
}
