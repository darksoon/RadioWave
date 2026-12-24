// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform

// Drawing area; scaled to the height it gets and centered.
private const val ART_WIDTH = 260f
private const val ART_HEIGHT = 150f

/** Small radio with waves for the welcome card, in the colours of the theme. Decorative. */
@Composable
internal fun WelcomeArt(modifier: Modifier = Modifier) {
    val body = MaterialTheme.colorScheme.primary
    val detail = MaterialTheme.colorScheme.onPrimary
    val soft = body.copy(alpha = 0.25f)
    val wave = body.copy(alpha = 0.6f)
    Canvas(modifier = modifier) {
        val factor = minOf(size.width / ART_WIDTH, size.height / ART_HEIGHT)
        withTransform({
            translate(left = (size.width - ART_WIDTH * factor) / 2, top = (size.height - ART_HEIGHT * factor) / 2)
            scale(factor, factor, pivot = Offset.Zero)
        }) {
            // Shadow, feet, antenna, case
            drawOval(soft, topLeft = Offset(30f, 128f), size = Size(200f, 20f))
            drawRoundRect(body, Offset(82f, 126f), Size(18f, 12f), CornerRadius(4f))
            drawRoundRect(body, Offset(160f, 126f), Size(18f, 12f), CornerRadius(4f))
            drawLine(body, Offset(92f, 48f), Offset(168f, 12f), strokeWidth = 5f, cap = StrokeCap.Round)
            drawCircle(body, radius = 6f, center = Offset(168f, 12f))
            drawRoundRect(body, Offset(60f, 44f), Size(140f, 88f), CornerRadius(16f))
            // Speaker and dial
            listOf(72f, 84f, 96f, 108f).forEach { y ->
                drawLine(detail, Offset(78f, y), Offset(126f, y), strokeWidth = 5f, cap = StrokeCap.Round)
            }
            drawCircle(detail, radius = 22f, center = Offset(164f, 88f))
            drawCircle(body, radius = 12f, center = Offset(164f, 88f))
            drawLine(detail, Offset(164f, 88f), Offset(164f, 79f), strokeWidth = 3f, cap = StrokeCap.Round)
            // Waves on both sides
            listOf(14f, 26f, 38f).forEach { radius ->
                val arc = Size(radius * 2, radius * 2)
                val stroke = Stroke(width = 5f, cap = StrokeCap.Round)
                drawArc(wave, -45f, 90f, false, Offset(206f - radius, 88f - radius), arc, style = stroke)
                drawArc(wave, 135f, 90f, false, Offset(54f - radius, 88f - radius), arc, style = stroke)
            }
            drawCircle(wave, radius = 7f, center = Offset(56f, 24f))
            drawCircle(wave, radius = 5f, center = Offset(222f, 36f))
            drawCircle(wave, radius = 5f, center = Offset(20f, 118f))
        }
    }
}
