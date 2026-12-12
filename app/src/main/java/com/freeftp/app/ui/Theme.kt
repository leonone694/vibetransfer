package com.freeftp.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.freeftp.app.settings.AppTheme

private val LightColors = lightColorScheme(
    primary = Color(0xFF3456B9),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDEE6FF),
    onPrimaryContainer = Color(0xFF182B64),
    background = Color(0xFFF8F9FD),
    surface = Color(0xFFF8F9FD),
    surfaceContainer = Color(0xFFEDF0F8),
    surfaceContainerHigh = Color(0xFFE7EBF5),
    onSurface = Color(0xFF191D2A),
    onSurfaceVariant = Color(0xFF4A5267),
    outline = Color(0xFF777F94),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFBCCAFF),
    onPrimary = Color(0xFF142E78),
    primaryContainer = Color(0xFF2C4392),
    onPrimaryContainer = Color(0xFFE0E7FF),
    background = Color(0xFF141721),
    surface = Color(0xFF141721),
    surfaceContainer = Color(0xFF202534),
    surfaceContainerHigh = Color(0xFF282E3F),
    onSurface = Color(0xFFE7E9F3),
    onSurfaceVariant = Color(0xFFC0C6D9),
    outline = Color(0xFF8A93AD),
)

@Composable
fun VibetransferTheme(theme: AppTheme, content: @Composable () -> Unit) {
    val dark = when (theme) {
        AppTheme.SYSTEM -> isSystemInDarkTheme()
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        content = content,
    )
}
