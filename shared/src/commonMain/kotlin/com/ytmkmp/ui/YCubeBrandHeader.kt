package com.ytmkmp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val CubeTopColor = Color(0xFF1FA6A0)
private val CubeLeftColor = Color(0xFF146E6A)
private val CubeRightColor = Color(0xFF0F5350)
private val CubeCutoutColor = Color(0xFF0B0F14)

/**
 * Renders the flat chamfered YCube geometric vector mark in pure solid tones without shadows or gradients.
 */
@Composable
fun YCubeFlatLogo(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = minOf(w, h) * 0.44f
        val dx = r * 0.8660254f
        val dy = r * 0.5f

        // Outer isometric hexagon vertices
        val t = Offset(cx, cy - r)
        val tr = Offset(cx + dx, cy - dy)
        val br = Offset(cx + dx, cy + dy)
        val b = Offset(cx, cy + r)
        val bl = Offset(cx - dx, cy + dy)
        val tl = Offset(cx - dx, cy - dy)

        // Chamfered inner Y-core vertices (k = 0.35)
        val k = 0.35f
        val vl = Offset(cx - dx * k, cy - dy * k)
        val vr = Offset(cx + dx * k, cy - dy * k)
        val vb = Offset(cx, cy + r * k)

        val topFace = Path().apply {
            moveTo(t.x, t.y)
            lineTo(tr.x, tr.y)
            lineTo(vr.x, vr.y)
            lineTo(vl.x, vl.y)
            lineTo(tl.x, tl.y)
            close()
        }
        val leftFace = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(vl.x, vl.y)
            lineTo(vb.x, vb.y)
            lineTo(b.x, b.y)
            lineTo(bl.x, bl.y)
            close()
        }
        val rightFace = Path().apply {
            moveTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(b.x, b.y)
            lineTo(vb.x, vb.y)
            lineTo(vr.x, vr.y)
            close()
        }
        val centerTriangle = Path().apply {
            moveTo(vl.x, vl.y)
            lineTo(vr.x, vr.y)
            lineTo(vb.x, vb.y)
            close()
        }

        drawPath(topFace, color = CubeTopColor, style = Fill)
        drawPath(leftFace, color = CubeLeftColor, style = Fill)
        drawPath(rightFace, color = CubeRightColor, style = Fill)
        drawPath(centerTriangle, color = CubeCutoutColor, style = Fill)

        val grooveStroke = (minOf(w, h) * 0.068f).coerceAtLeast(1.4f)
        drawLine(CubeCutoutColor, start = tl, end = vl, strokeWidth = grooveStroke, cap = StrokeCap.Butt)
        drawLine(CubeCutoutColor, start = tr, end = vr, strokeWidth = grooveStroke, cap = StrokeCap.Butt)
        drawLine(CubeCutoutColor, start = vb, end = b, strokeWidth = grooveStroke, cap = StrokeCap.Butt)
    }
}

/**
 * Displays the flat 24.dp YCube mark next to the "YCube Music" wordmark.
 */
@Composable
fun YCubeBrandTitle(
    modifier: Modifier = Modifier,
    logoSize: Dp = 24.dp,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        YCubeFlatLogo(size = logoSize)
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = LumenColors.Primary, fontWeight = FontWeight.Bold)) {
                    append("YCube")
                }
                withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold)) {
                    append(" Music")
                }
            },
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
