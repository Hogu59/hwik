package io.github.hogu59.hwik.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF4B4ACF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2E1FF),
    onPrimaryContainer = Color(0xFF12106B),
    secondaryContainer = Color(0xFFE6E5F7),
    onSecondaryContainer = Color(0xFF1B1A2C),
    background = Color(0xFFFBFAFF),
    surface = Color(0xFFFBFAFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFC1C1FF),
    onPrimary = Color(0xFF1F1C94),
    primaryContainer = Color(0xFF3633B2),
    onPrimaryContainer = Color(0xFFE2E1FF),
    secondaryContainer = Color(0xFF34334A),
    onSecondaryContainer = Color(0xFFE6E5F7),
    background = Color(0xFF131318),
    surface = Color(0xFF131318),
)

@Composable
internal fun HwikTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}
