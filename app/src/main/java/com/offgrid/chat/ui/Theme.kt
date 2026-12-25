package com.offgrid.chat.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Every surface role is set: what is left out gets Material's purple tint in dialogs, menus and switches.
private val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    onPrimaryContainer = Color.White,
    secondary = Color(0xFF52525B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE4E4E7),
    onSecondaryContainer = Color(0xFF18181B),
    tertiary = Color(0xFF52525B),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0A0A0A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0A0A0A),
    surfaceVariant = Color(0xFFF4F4F5),
    onSurfaceVariant = Color(0xFF63636B),
    surfaceTint = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF6F6F7),
    surfaceContainerHigh = Color(0xFFF1F1F3),
    surfaceContainerHighest = Color(0xFFE9E9EC),
    outline = Color(0xFFE4E4E7),
    outlineVariant = Color(0xFFE4E4E7),
    error = Color(0xFFDC2626),
)

// Dark grey, not pure black; things that sit higher are a step lighter; text is off-white.
private val DarkColors = darkColorScheme(
    primary = Color(0xFF4A80E0),
    onPrimary = Color.White,
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFB4BAC4),
    onSecondary = Color(0xFF111318),
    secondaryContainer = Color(0xFF2C313B),
    onSecondaryContainer = Color(0xFFE6E8EC),
    tertiary = Color(0xFFB4BAC4),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE6E8EC),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE6E8EC),
    surfaceVariant = Color(0xFF1E2128),
    onSurfaceVariant = Color(0xFFA7ADB8),
    surfaceTint = Color(0xFF111318),
    surfaceContainerLowest = Color(0xFF0C0E12),
    surfaceContainerLow = Color(0xFF171A20),
    surfaceContainer = Color(0xFF1B1E25),
    surfaceContainerHigh = Color(0xFF222630),
    surfaceContainerHighest = Color(0xFF2B303B),
    outline = Color(0xFF2E333D),
    outlineVariant = Color(0xFF2E333D),
    error = Color(0xFFF07178),
)

/** The app's colours. primaryContainer fills your own message bubbles: deeper in dark mode. */
fun appScheme(dark: Boolean, accent: Accent): ColorScheme = if (dark) {
    DarkColors.copy(primary = accent.dark, primaryContainer = accent.darkBubble)
} else {
    LightColors.copy(primary = accent.light, primaryContainer = accent.light)
}

@Composable
fun OffgridTheme(content: @Composable () -> Unit) {
    val dark = Appearance.isDark(isSystemInDarkTheme())
    val accent = Appearance.accentColors()
    // the clock and battery icons must stay readable when the app and the phone differ
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(
        colorScheme = appScheme(dark, accent),
        content = content,
    )
}

/** Flat text field: grey fill, no underline. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun fieldColors(): TextFieldColors = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
    errorIndicatorColor = Color.Transparent,
)
