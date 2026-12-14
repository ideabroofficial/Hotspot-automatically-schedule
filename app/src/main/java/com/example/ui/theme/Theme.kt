package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val LinkGuardColorScheme = darkColorScheme(
    primary = GuardEmerald,
    onPrimary = GuardBackground,
    primaryContainer = GuardEmeraldMuted,
    onPrimaryContainer = GuardEmerald,
    secondary = GuardTextSecondary,
    onSecondary = GuardBackground,
    background = GuardBackground,
    onBackground = GuardTextPrimary,
    surface = GuardSurface,
    onSurface = GuardTextPrimary,
    surfaceVariant = GuardSurfaceElevated,
    onSurfaceVariant = GuardTextSecondary,
    outline = GuardBorder,
    error = GuardRed,
    onError = GuardTextPrimary
)

@Composable
fun LinkGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LinkGuardColorScheme,
        typography = LinkGuardTypography,
        content = content
    )
}
