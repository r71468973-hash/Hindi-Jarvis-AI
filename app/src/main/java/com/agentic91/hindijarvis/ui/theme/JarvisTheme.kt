package com.agentic91.hindijarvis.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Iron Man-inspired HUD palette: deep navy background with glowing blue accents. */
object JarvisColors {
    val Background = Color(0xFF040A12)
    val Surface = Color(0xFF0A1826)
    val SurfaceVariant = Color(0xFF0F2236)
    val Primary = Color(0xFF2FA8FF)
    val PrimaryGlow = Color(0xFF7CD4FF)
    val Accent = Color(0xFF45E0FF)
    val Dim = Color(0xFF1B4D7A)
    val Text = Color(0xFFD7ECFF)
    val TextDim = Color(0xFF7FA6C6)
    val Error = Color(0xFFFF5C6C)
    val Online = Color(0xFF3DFFB0)
    val Offline = Color(0xFFFFB35C)
}

private val JarvisColorScheme = darkColorScheme(
    primary = JarvisColors.Primary,
    onPrimary = JarvisColors.Background,
    secondary = JarvisColors.PrimaryGlow,
    background = JarvisColors.Background,
    onBackground = JarvisColors.Text,
    surface = JarvisColors.Surface,
    onSurface = JarvisColors.Text,
    surfaceVariant = JarvisColors.SurfaceVariant,
    onSurfaceVariant = JarvisColors.TextDim,
    outline = JarvisColors.Dim,
    error = JarvisColors.Error
)

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = JarvisColorScheme, content = content)
}
