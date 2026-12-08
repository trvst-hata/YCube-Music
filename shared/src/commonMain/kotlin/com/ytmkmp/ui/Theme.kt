@file:OptIn(ExperimentalFoundationStyleApi::class)

package com.ytmkmp.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.foundation.style.Style
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import io.github.ronjunevaldoz.shadcncompose.theme.ShadcnTheme
import io.github.ronjunevaldoz.shadcncompose.tokens.ShadcnAccent
import io.github.ronjunevaldoz.shadcncompose.tokens.ShadcnBaseColor
import io.github.ronjunevaldoz.shadcncompose.tokens.ShadcnRadius
import io.github.ronjunevaldoz.shadcncompose.tokens.ShadcnStylePreset

object LumenColors {
    val Primary = Color(0xFF1FA6A0)
    val PrimaryPressed = Color(0xFF17827D)
    val PrimarySoft = Color(0xFF1FA6A0).copy(alpha = 0.14f)
    val OnPrimary = Color(0xFF041414)
    val Canvas = Color(0xFF0B0F14)
    val Surface = Color(0xFF10151C)
    val SurfaceElevated = Color(0xFF151B23)
    val Border = Color(0xFF232B36)
    val TextPrimary = Color(0xFFF3F6FA)
    val TextMuted = Color(0xFF94A3B8)
    val Danger = Color(0xFFEF4444)
}

object YtmShadcnStyles {
    val primaryButton: Style = Style {
        background(LumenColors.Primary)
        contentColor(LumenColors.OnPrimary)
        borderWidth(0.dp)
        shape(RoundedCornerShape(6.dp))
    }

    val primaryPlayButton: Style = Style {
        background(LumenColors.Primary)
        contentColor(LumenColors.OnPrimary)
        borderWidth(0.dp)
        shape(RoundedCornerShape(8.dp))
    }

    val secondaryButton: Style = Style {
        background(LumenColors.SurfaceElevated)
        contentColor(LumenColors.TextPrimary)
        borderWidth(0.5.dp)
        borderColor(LumenColors.Border)
        shape(RoundedCornerShape(6.dp))
    }

    val destructiveButton: Style = Style {
        background(LumenColors.Danger)
        contentColor(Color.White)
        borderWidth(0.dp)
        shape(RoundedCornerShape(6.dp))
    }

    val ghostIconButton: Style = Style {
        background(Color.Transparent)
        contentColor(LumenColors.TextPrimary)
        borderWidth(0.dp)
        shape(RoundedCornerShape(6.dp))
    }

    val flatInput: Style = Style {
        background(LumenColors.SurfaceElevated)
        contentColor(LumenColors.TextPrimary)
        borderWidth(0.5.dp)
        borderColor(LumenColors.Border)
        shape(RoundedCornerShape(6.dp))
    }

    val chipSelected: Style = Style {
        background(Color(0xFF1FA6A0).copy(alpha = 0.18f))
        contentColor(Color(0xFFFFFFFF))
        borderWidth(1.dp)
        borderColor(LumenColors.Primary)
        shape(RoundedCornerShape(6.dp))
    }

    val chipUnselected: Style = Style {
        background(Color(0xFF151B23))
        contentColor(Color(0xFFB0BAC5))
        borderWidth(0.5.dp)
        borderColor(Color(0xFF232D3B))
        shape(RoundedCornerShape(6.dp))
    }

    val badgeFlatAccent: Style = Style {
        background(LumenColors.PrimarySoft)
        contentColor(LumenColors.Primary)
        borderWidth(0.5.dp)
        borderColor(LumenColors.Primary)
        shape(RoundedCornerShape(6.dp))
    }

    val badgeFlatMuted: Style = Style {
        background(LumenColors.SurfaceElevated)
        contentColor(LumenColors.TextMuted)
        borderWidth(0.5.dp)
        borderColor(LumenColors.Border)
        shape(RoundedCornerShape(6.dp))
    }

    val switchTeal: Style = Style {
        shape(RoundedCornerShape(6.dp))
    }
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
fun YtmSelectChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable (Color) -> Unit)? = null,
) {
    val contentCol = if (selected) Color(0xFFFFFFFF) else Color(0xFFB0BAC5)
    ShadcnButton(
        onClick = onClick,
        enabled = enabled,
        variant = ButtonVariant.Outline,
        size = ButtonSize.Sm,
        style = if (selected) YtmShadcnStyles.chipSelected else YtmShadcnStyles.chipUnselected,
        modifier = modifier,
    ) {
        if (leadingIcon != null) {
            leadingIcon(contentCol)
            Spacer(modifier = Modifier.width(6.dp))
        }
        ShadcnText(
            text = label,
            style = ShadcnTextStyle.LabelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentCol,
            maxLines = 1,
        )
    }
}

@Composable
fun YtmAppTheme(content: @Composable () -> Unit) {
    ShadcnTheme(
        preset = ShadcnStylePreset.Nova,
        baseColor = ShadcnBaseColor.Zinc,
        accent = ShadcnAccent.Teal,
        isDark = true,
        baseRadius = ShadcnRadius(6.dp),
    ) {
        MaterialTheme(
            colorScheme = YtmDarkColors,
            shapes = YtmFlatShapes,
            content = content,
        )
    }
}
