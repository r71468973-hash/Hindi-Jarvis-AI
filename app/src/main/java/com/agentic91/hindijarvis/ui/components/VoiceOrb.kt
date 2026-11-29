package com.agentic91.hindijarvis.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.agentic91.hindijarvis.ui.theme.JarvisColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated circular HUD visualizer.
 * - idle: slow rotation, small bars
 * - listening: bars react to the microphone level (level is 0..1)
 * - speaking/thinking: bars pulse in the brighter accent color
 */
@Composable
fun VoiceOrb(
    level: Float,
    listening: Boolean,
    busy: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "orb")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteSpec(durationMillis = 14_000, easing = LinearEasing),
        label = "rotation"
    )
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteSpec(durationMillis = 1_600, easing = LinearEasing),
        label = "phase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(1_800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val smoothLevel by animateFloatAsState(targetValue = level, label = "level")

    val active = listening || busy
    val accent = if (busy) JarvisColors.Accent else JarvisColors.Primary

    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f * 0.95f

        // Outer glow
        val glowRadius = radius * pulse
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = if (active) 0.45f else 0.18f), Color.Transparent),
                center = center,
                radius = glowRadius
            ),
            radius = glowRadius,
            center = center
        )

        // Concentric HUD rings
        for (i in 0 until 3) {
            drawCircle(
                color = accent.copy(alpha = 0.55f - i * 0.15f),
                radius = radius * (0.55f + i * 0.16f),
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )
        }

        // Radial bars that react to voice level
        val barCount = 56
        val baseRadius = radius * 0.62f
        val rotationRad = rotation * (PI.toFloat() / 180f)
        for (i in 0 until barCount) {
            val angle = (2.0 * PI * i / barCount).toFloat() + rotationRad
            val wave = 0.5f + 0.5f * sin(phase + i * 0.55f)
            val amplitude = if (active) {
                0.12f + smoothLevel.coerceAtLeast(if (busy) 0.35f else 0f) * 0.88f * wave
            } else {
                0.12f + 0.18f * wave
            }
            val length = radius * 0.2f * amplitude + radius * 0.02f
            val dx = cos(angle)
            val dy = sin(angle)
            drawLine(
                color = accent.copy(alpha = 0.5f + 0.5f * wave),
                start = Offset(center.x + dx * baseRadius, center.y + dy * baseRadius),
                end = Offset(center.x + dx * (baseRadius + length), center.y + dy * (baseRadius + length)),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Glowing core
        val coreRadius = radius * 0.42f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(JarvisColors.PrimaryGlow, accent, Color.Transparent),
                center = center,
                radius = coreRadius
            ),
            radius = coreRadius,
            center = center
        )
    }
}

private fun infiniteSpec(durationMillis: Int, easing: androidx.compose.animation.core.Easing): InfiniteRepeatableSpec<Float> =
    infiniteRepeatable(animation = tween(durationMillis, easing = easing), repeatMode = RepeatMode.Restart)
