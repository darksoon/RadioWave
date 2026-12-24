// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val PremiumDarkColorScheme = darkColorScheme(
    primary = RadioAccent,
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF3E285F), // 1.0.19: RadioAccentLight
    onPrimaryContainer = Color(0xFFECDDFF), // 1.0.19: Color.Black
    secondary = MintAccent,
    onSecondary = Color.Black,
    secondaryContainer = DarkSurfaceVariant, // 1.0.19: MintLight
    onSecondaryContainer = DarkOnSurface, // 1.0.19: Color.Black
    tertiary = RadioAccent,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkBorder,
    outlineVariant = DarkBorder,
)

// Light scheme with its own accents (Light/System can be chosen in the settings).
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF6A3FD6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE9DDFF),
    onPrimaryContainer = Color(0xFF2A1B4D),
    secondary = Color(0xFF5B4B8A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDE7F6),
    onSecondaryContainer = Color(0xFF1F1A2B), // = LightOnSurface
    tertiary = Color(0xFF7C4DFF), // = RadioAccentDeep
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightBorder,
    outlineVariant = LightBorder,
)

/** Brand schemes for surfaces outside the Compose UI tree (home-screen widget's GlanceTheme). */
val RadioWaveDarkColorScheme: ColorScheme get() = PremiumDarkColorScheme
val RadioWaveLightColorScheme: ColorScheme get() = LightColorScheme

/**
 * Dark colours for screens that are dark in every theme (player, car mode, introduction),
 * including the dialogs and sheets they open. A theme that is dark already stays as it is.
 */
@Composable
fun AlwaysDarkTheme(content: @Composable () -> Unit) {
    val current = MaterialTheme.colorScheme
    val scheme = if (current.background.luminance() < 0.5f) current else PremiumDarkColorScheme
    MaterialTheme(colorScheme = scheme, typography = Typography) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
    }
}

@Composable
fun RadioWaveTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> PremiumDarkColorScheme
        else -> LightColorScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity ?: return@SideEffect
            val window = activity.window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}

