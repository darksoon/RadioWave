// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.theme

import androidx.compose.ui.graphics.Color

// Dark purple / white brand palette
val DarkBackground = Color(0xFF14111D)
val DarkSurface = Color(0xFF1C1730)
val DarkSurfaceVariant = Color(0xFF27203D)
val DarkCardBackground = Color(0xFF221B35)

// Purple / soft-white accent colors
val RadioAccent = Color(0xFFB388FF)
val RadioAccentLight = Color(0xFFD6BDFF)

// Second colour of the RadioAccentLight gradient; tertiary in the light scheme.
val RadioAccentDeep = Color(0xFF7C4DFF)

val MintAccent = Color(0xFFF3EEFF)
val MintLight = Color(0xFFFFFFFF)

// Additional UI Colors
val DarkOnSurface = Color(0xFFF6F3FF)
val DarkOnSurfaceVariant = Color(0xFFD0C9E3)
val DarkOverlay = Color(0x99000000)
val DarkBorder = Color(0xFF4B4462)

val LightBackground = Color(0xFFFCFAFF)
val LightSurface = Color(0xFFF5F1FB)
val LightSurfaceVariant = Color(0xFFEEE8F8)
val LightCardBackground = Color(0xFFFFFFFF)
val LightOnSurface = Color(0xFF1F1A2B)
val LightOnSurfaceVariant = Color(0xFF665F78)
val LightBorder = Color(0xFFD9D0EA)

// Status colours.

/** LIVE-Badge/-Punkt. */
val LiveRed = Color(0xFFFF6B7D)

/** Fehler-/„Getrennt“-Text (LiveStatus.Disconnected, player_error_retry). */
val ErrorSoft = Color(0xFFFF8A8A)

/** Warnung (LiveStatus.WifiRequired). */
val WarningAmber = Color(0xFFFFC266)

/**
 * Gemeinsamer Verlauf aller Genre-Kacheln.
 */
val GenreGradient = listOf(Color(0xFF6C4BD6), Color(0xFF3A2A6B))
