package dev.klee.driverinjector.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object InjectorColors {
    // Deep OLED Obsidian Canvas & Layered Surfaces
    val Background = Color(0xFF060911)
    val Surface = Color(0xFF0C1220)
    val Card = Color(0xFF11192B)
    val CardTop = Color(0xFF162138)
    val CardElevated = Color(0xFF18233B)
    val ConsoleBg = Color(0xFF05080F)
    val Border = Color(0xFF22304C)
    val BorderSubtle = Color(0xFF1A253D)

    // Refined Neon GPU Accents
    val Primary = Color(0xFF22D3EE)      // Vivid Cyan
    val Vulkan = Color(0xFFA78BFA)       // Electric Violet
    val VulkanDeep = Color(0xFF7C3AED)   // Deep Violet CTA
    val Panvk = Color(0xFFFF7A2F)        // Panfrost Forge Ember Orange
    val PanvkBright = Color(0xFFFFA959)  // Molten Amber Highlight
    val Angle = Color(0xFF38BDF8)        // Sky Blue
    val Success = Color(0xFF10B981)      // Emerald
    val SuccessBright = Color(0xFF34D399)
    val Warning = Color(0xFFF59E0B)      // Amber
    val Danger = Color(0xFFF87171)       // Soft Coral Red

    // Typography Hierarchy
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    val CardSurfaceBrush = Brush.verticalGradient(
        colors = listOf(CardTop, Card)
    )

    val VulkanGradient = Brush.horizontalGradient(
        colors = listOf(Color(0xFF7C3AED), Color(0xFF9333EA))
    )

    val PanvkGradient = Brush.horizontalGradient(
        colors = listOf(Color(0xFFEA580C), Color(0xFFF97316), Color(0xFFF59E0B))
    )

    val SuccessGradient = Brush.horizontalGradient(
        colors = listOf(Color(0xFF10B981), Color(0xFF059669))
    )

    val PrimaryGradient = Brush.horizontalGradient(
        colors = listOf(Color(0xFF06B6D4), Color(0xFF3B82F6))
    )
}

private val DarkScheme = darkColorScheme(
    primary = InjectorColors.Primary,
    onPrimary = Color(0xFF041016),
    secondary = InjectorColors.Vulkan,
    onSecondary = Color.White,
    tertiary = InjectorColors.Success,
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
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        letterSpacing = 0.2.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        letterSpacing = 0.15.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        letterSpacing = 0.2.sp
    )
)

@Composable
fun DriverInjectorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = AppTypography,
        content = content
    )
}
