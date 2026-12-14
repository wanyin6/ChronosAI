package com.chronos.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 品牌主色：深邃靛蓝 + 学术青绿 + 红线警示红
val IndigoPrimary = Color(0xFF5545BC)
val IndigoLight = Color(0xFFC6BCFF)
val IndigoContainer = Color(0xFFEBE6FF)
val TealSecondary = Color(0xFF006B60)
val TealContainer = Color(0xFFCBF4E8)
val RedlineColor = Color(0xFFD32F2F)
val RedlineContainer = Color(0xFFFFEBEE)
val AmberHigh = Color(0xFFF57C00)
val CourseCardBgLight = Color(0xFFEFF4FF)
val CourseCardBgDark = Color(0xFF232337)

private val LightColorScheme = lightColorScheme(
    primary = IndigoPrimary,
    onPrimary = Color.White,
    primaryContainer = IndigoContainer,
    onPrimaryContainer = Color(0xFF2C2168),
    secondary = TealSecondary,
    onSecondary = Color.White,
    secondaryContainer = TealContainer,
    onSecondaryContainer = Color(0xFF004D40),
    error = RedlineColor,
    errorContainer = RedlineContainer,
    onErrorContainer = Color(0xFFB71C1C),
    background = Color(0xFFF8F8FC),
    surface = Color.White,
    surfaceContainer = Color(0xFFF0EFF8),
    surfaceContainerHighest = Color(0xFFEFEFF8),
    onSurfaceVariant = Color(0xFF555368),
    surfaceVariant = Color(0xFFEDECF4)
)

private val DarkColorScheme = darkColorScheme(
    primary = IndigoLight,
    onPrimary = Color(0xFF0D1333),
    primaryContainer = Color(0xFF413582),
    onPrimaryContainer = IndigoContainer,
    secondary = Color(0xFF4DB6AC),
    onSecondary = Color(0xFF00251A),
    secondaryContainer = Color(0xFF004D40),
    onSecondaryContainer = TealContainer,
    error = Color(0xFFEF5350),
    errorContainer = Color(0xFF5F1414),
    onErrorContainer = RedlineContainer,
    background = Color(0xFF13131E),
    surface = Color(0xFF1E293B),
    surfaceVariant = Color(0xFF333346)
)

@Composable
fun ChronosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        content = content
    )
}
