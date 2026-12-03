package dev.klee.driverinjector.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object InjectorColors {
    val Background = Color(0xFF090D16)
    val Surface = Color(0xFF101726)
    val Card = Color(0xFF141D30)
    val CardElevated = Color(0xFF1A253D)
    val Border = Color(0xFF26334D)

    val Primary = Color(0xFF00E5FF)
    val Vulkan = Color(0xFF9C6BFF)
    val Angle = Color(0xFF38BDF8)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val DarkScheme = darkColorScheme(
    primary = InjectorColors.Primary,
    onPrimary = Color.Black,
    secondary = InjectorColors.Vulkan,
    onSecondary = Color.White,
    background = InjectorColors.Background,
    surface = InjectorColors.Surface,
    surfaceVariant = InjectorColors.Card,
    onBackground = InjectorColors.TextPrimary,
    onSurface = InjectorColors.TextPrimary,
    onSurfaceVariant = InjectorColors.TextSecondary,
    outline = InjectorColors.Border,
    error = InjectorColors.Danger
)

private val AppTypography = Typography(
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 10.sp)
)

@Composable
fun DriverInjectorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = AppTypography,
        content = content
    )
}
