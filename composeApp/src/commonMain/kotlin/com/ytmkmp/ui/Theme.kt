package com.ytmkmp.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val YtmDarkColors = darkColorScheme(
    primary = Color(0xFF2EE573),
    onPrimary = Color(0xFF06120B),
    primaryContainer = Color(0xFF0F3D24),
    onPrimaryContainer = Color(0xFF9BF5BD),
    secondary = Color(0xFF52EFA0),
    onSecondary = Color(0xFF06120B),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFF3F6FA),
    surface = Color(0xFF12171E),
    onSurface = Color(0xFFF3F6FA),
    surfaceVariant = Color(0xFF1A212B),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF232C38),
    error = Color(0xFFEF4444),
    onError = Color(0xFFFFFFFF),
)

private val YtmFlatShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(6.dp),
    extraLarge = RoundedCornerShape(6.dp),
)

@Composable
fun YtmAppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = YtmDarkColors,
        shapes = YtmFlatShapes,
        content = content,
    )
}
