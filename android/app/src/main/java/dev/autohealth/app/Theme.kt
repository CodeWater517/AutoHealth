package dev.autohealth.app

import androidx.compose.foundation.background
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// AutoHealth 晴空蓝，与三屏实验的 A 方案对应。
val Ink = Color(0xFF1E2A3A)
val Muted = Color(0xFF586B82)
val Wash = Color(0xFFE8F2FE)
val Rule = Color(0xFFDCE5F0)
internal val Accent = Color(0xFF235FA5)
internal val Active = Color(0xFF215CA0)
internal val Selected = Color(0xFFDFEEFF)
internal val CanvasColor = Color(0xFFF4F7FB)
internal val appBackground = Modifier.background(Brush.linearGradient(
    0f to Color(0xFFE2EFFF), .36f to CanvasColor, .79f to Color(0xFFF1F4F8), 1f to Color(0xFFE9EFF7)
))

internal val healthColors = lightColorScheme(
    primary = Accent, onPrimary = Color.White, primaryContainer = Selected, onPrimaryContainer = Active,
    secondary = Muted, onSecondary = Color.White, secondaryContainer = Wash, onSecondaryContainer = Ink,
    surface = Color.White, onSurface = Ink, surfaceTint = Accent, surfaceVariant = Wash,
    surfaceContainerLowest = Color.White, surfaceContainerLow = CanvasColor,
    surfaceContainer = Color(0xFFEFF3F9), surfaceContainerHigh = Color(0xFFE9EFF7),
    surfaceContainerHighest = Rule, onSurfaceVariant = Muted, background = CanvasColor,
    onBackground = Ink, outline = Muted, outlineVariant = Rule
)

internal object Series {
    val steps = Color(0xFF2888DF)
    val duration = Color(0xFF7961CF)
    val energy = Color(0xFFFF793C)
    val load = Color(0xFF3287D2)

    fun health(metric: String) = when (metric) {
        "步数" -> steps
        "睡眠时长" -> Color(0xFF806FC7)
        "静息心率", "心率", "心率变异性" -> Color(0xFFED606C)
        "体脂率" -> Color(0xFFE99036)
        else -> load
    }
}
