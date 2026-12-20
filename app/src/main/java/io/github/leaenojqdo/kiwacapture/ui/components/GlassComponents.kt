package io.github.leaenojqdo.kiwacapture.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight Frutiger Aero oceanic gradient backdrop with soft ambient radial glows.
 * Uses pure Canvas drawing rather than expensive blur shaders to stay smooth on ARM64.
 */
@Composable
fun AeroBackdrop(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val palette = LocalAeroPalette.current
    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(palette.backdropTop, palette.backdropMid, palette.backdropBottom)
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.orbAqua, Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.08f),
                    radius = size.maxDimension * 0.42f
                ),
                center = Offset(size.width * 0.14f, size.height * 0.08f),
                radius = size.maxDimension * 0.42f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.orbSky, Color.Transparent),
                    center = Offset(size.width * 0.92f, size.height * 0.34f),
                    radius = size.maxDimension * 0.38f
                ),
                center = Offset(size.width * 0.92f, size.height * 0.34f),
                radius = size.maxDimension * 0.38f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.orbMint, Color.Transparent),
                    center = Offset(size.width * 0.25f, size.height * 0.88f),
                    radius = size.maxDimension * 0.36f
                ),
                center = Offset(size.width * 0.25f, size.height * 0.88f),
                radius = size.maxDimension * 0.36f
            )
        }
        content()
    }
}

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    tintOverride: Color? = null,
    borderOverride: Color? = null,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalAeroPalette.current
    val shape = RoundedCornerShape(cornerRadius)
    val topColor = tintOverride ?: palette.glassSurfaceTop
    val bottomColor = tintOverride?.copy(alpha = (tintOverride.alpha * 0.45f).coerceAtLeast(0.08f))
        ?: palette.glassSurfaceBottom
    val borderBrush = if (borderOverride != null) {
        Brush.verticalGradient(listOf(borderOverride, borderOverride.copy(alpha = 0.35f)))
    } else {
        Brush.verticalGradient(listOf(palette.glassBorderTop, palette.glassBorderBottom))
    }

    var boxModifier = modifier
        .clip(shape)
        .background(brush = Brush.verticalGradient(listOf(topColor, bottomColor)))
        .border(width = 1.dp, brush = borderBrush, shape = shape)

    if (onClick != null) {
        boxModifier = boxModifier.clickable(role = Role.Button, onClick = onClick)
    }

    Column(
        modifier = boxModifier.padding(contentPadding),
        content = content
    )
}

@Composable
fun StatusPill(
    label: String,
    accent: Color,
    showDot: Boolean = true,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.18f))
            .border(1.dp, accent.copy(alpha = 0.48f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = accent
        )
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.2f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatEpochMillis(millis: Long): String {
    if (millis <= 0L) return "—"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
}

fun formatTimeOnly(millis: Long): String {
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
}
