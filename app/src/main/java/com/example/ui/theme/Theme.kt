package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.abs

val JarvisShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp)
)

fun hueShiftColor(base: Color, hueOffsetDegrees: Float): Color {
    if (abs(hueOffsetDegrees) < 0.5f) return base
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.argb(
            (base.alpha * 255).toInt(),
            (base.red * 255).toInt(),
            (base.green * 255).toInt(),
            (base.blue * 255).toInt()
        ),
        hsv
    )
    hsv[0] = ((hsv[0] + hueOffsetDegrees) % 360f + 360f) % 360f
    return Color(android.graphics.Color.HSVToColor((base.alpha * 255).toInt(), hsv))
}

@Composable
fun JarvisTheme(
    accentHueShift: Float = 0f,
    customBackgroundHex: Long? = null,
    content: @Composable () -> Unit
) {
    val accent = hueShiftColor(JarvisOrange, accentHueShift)
    val dimAccent = hueShiftColor(JarvisOrangeDim, accentHueShift)
    val bg = customBackgroundHex?.let { Color(it) } ?: JarvisBackground

    val colorScheme = darkColorScheme(
        primary = accent,
        onPrimary = JarvisBackground,
        primaryContainer = JarvisSurfaceElevated,
        onPrimaryContainer = accent,
        secondary = dimAccent,
        onSecondary = JarvisTextPrimary,
        secondaryContainer = JarvisSurface,
        onSecondaryContainer = JarvisTextPrimary,
        tertiary = hueShiftColor(JarvisOrangeBright, accentHueShift),
        background = bg,
        onBackground = JarvisTextPrimary,
        surface = JarvisSurface,
        onSurface = JarvisTextPrimary,
        surfaceVariant = JarvisSurfaceElevated,
        onSurfaceVariant = JarvisTextMuted,
        outline = accent.copy(alpha = 0.45f),
        outlineVariant = dimAccent.copy(alpha = 0.35f),
        error = JarvisDanger,
        onError = JarvisBackground
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = JarvisTypography,
        shapes = JarvisShapes,
        content = content
    )
}
