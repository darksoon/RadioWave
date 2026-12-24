// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

@Composable
fun StreamQualityBadge(
    codec: String?,
    bitrate: Int?,
    modifier: Modifier = Modifier,
) {
    val label = formatStreamQualityLabel(codec, bitrate) ?: return
    val isHighQuality = (bitrate ?: 0) >= 128
    val badgeColor = if (isHighQuality) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val textColor = if (isHighQuality) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = textColor,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(badgeColor)
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

/** Radio Browser says "UNKNOWN" when it could not tell the format; better show nothing then. */
fun codecLabel(codec: String?): String? =
    codec?.trim()?.uppercase()?.takeUnless { it.isEmpty() || it == "UNKNOWN" }

fun formatStreamQualityLabel(codec: String?, bitrate: Int?): String? {
    val normalizedCodec = codecLabel(codec)
    val normalizedBitrate = bitrate?.takeIf { it > 0 }
    return when {
        normalizedCodec != null && normalizedBitrate != null -> "$normalizedCodec $normalizedBitrate kbps"
        normalizedCodec != null -> normalizedCodec
        normalizedBitrate != null -> "$normalizedBitrate kbps"
        else -> null
    }
}
