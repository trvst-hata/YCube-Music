package com.ytmkmp.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object LumenColors {
    val Primary = Color(0xFF1FA6A0)
    val PrimaryPressed = Color(0xFF17827D)
    val PrimarySoft = Color(0xFF1FA6A0).copy(alpha = 0.14f)
    val OnPrimary = Color(0xFF041414)
    val Canvas = Color(0xFF090B0E)
    val Surface = Color(0xFF11151B)
    val SurfaceElevated = Color(0xFF161C24)
    val Border = Color(0xFF232B36)
    val TextPrimary = Color(0xFFF3F6FA)
    val TextMuted = Color(0xFF94A3B8)
    val Danger = Color(0xFFEF4444)
}

private val YtmDarkColors = darkColorScheme(
    primary = LumenColors.Primary,
    onPrimary = LumenColors.OnPrimary,
    primaryContainer = Color(0xFF0F2D2C),
    onPrimaryContainer = Color(0xFF8BE2DD),
    secondary = Color(0xFF2CC2BC),
    onSecondary = LumenColors.OnPrimary,
    background = LumenColors.Canvas,
    onBackground = LumenColors.TextPrimary,
    surface = LumenColors.Surface,
    onSurface = LumenColors.TextPrimary,
    surfaceVariant = LumenColors.SurfaceElevated,
    onSurfaceVariant = LumenColors.TextMuted,
    outline = LumenColors.Border,
    outlineVariant = Color(0xFF1C232D),
    error = LumenColors.Danger,
    onError = Color(0xFFFFFFFF),
)

private val YtmFlatShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(8.dp),
)

@Composable
fun YtmAppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = YtmDarkColors,
        shapes = YtmFlatShapes,
        content = content,
    )
}
