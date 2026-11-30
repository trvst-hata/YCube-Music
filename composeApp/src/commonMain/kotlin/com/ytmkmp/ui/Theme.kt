package com.ytmkmp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val YtmDarkColors = darkColorScheme(
    primary = Color(0xFF10B981),          // Emerald 500
    onPrimary = Color(0xFF09090B),
    primaryContainer = Color(0xFF064E3B),
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF09090B),
    background = Color(0xFF09090B),       // Zinc 950
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF18181B),          // Zinc 900
    onSurface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFF27272A),   // Zinc 800
    onSurfaceVariant = Color(0xFFA1A1AA),
    outline = Color(0xFF27272A),
    error = Color(0xFFEF4444),
    onError = Color(0xFFFFFFFF),
)

@Composable
fun YtmAppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = YtmDarkColors,
        content = content,
    )
}
