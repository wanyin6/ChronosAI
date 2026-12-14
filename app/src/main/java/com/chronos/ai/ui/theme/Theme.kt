package com.chronos.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 品牌主色：海松绿 + 杏色 + 红线警示红
val IndigoPrimary = Color(0xFF126461)
val IndigoLight = Color(0xFF96DAD1)
val IndigoContainer = Color(0xFFD7EFE9)
val TealSecondary = Color(0xFF845022)
val TealContainer = Color(0xFFFFE6CB)
val RedlineColor = Color(0xFFD32F2F)
val RedlineContainer = Color(0xFFFFEBEE)
val AmberHigh = Color(0xFFF57C00)
val CourseCardBgLight = Color(0xFFE2F2EE)
val CourseCardBgDark = Color(0xFF203A3B)

private val LightColorScheme = lightColorScheme(
    primary = IndigoPrimary,
    onPrimary = Color.White,
    primaryContainer = IndigoContainer,
    onPrimaryContainer = Color(0xFF103C3B),
    secondary = TealSecondary,
    onSecondary = Color.White,
    secondaryContainer = TealContainer,
    onSecondaryContainer = Color(0xFF4E321D),
    error = RedlineColor,
    errorContainer = RedlineContainer,
    onErrorContainer = Color(0xFFB71C1C),
    background = Color(0xFFF6F7F3),
    surface = Color.White,
    onBackground = Color(0xFF152D2D),
    onSurface = Color(0xFF152D2D),
    outline = Color(0xFF738885),
    outlineVariant = Color(0xFFD4E1DA),
    surfaceContainer = Color(0xFFF0F3ED),
    surfaceContainerHighest = Color(0xFFE9EFEA),
    onSurfaceVariant = Color(0xFF465B58),
    surfaceVariant = Color(0xFFE6EEE9)
)

private val DarkColorScheme = darkColorScheme(
    primary = IndigoLight,
    onPrimary = Color(0xFF053533),
    primaryContainer = Color(0xFF154E4D),
    onPrimaryContainer = IndigoContainer,
    secondary = Color(0xFF4DB6AC),
    onSecondary = Color(0xFF00251A),

    error = Color(0xFFEF5350),
    errorContainer = Color(0xFF5F1414),
    onErrorContainer = RedlineContainer,
    background = Color(0xFF101B1C),
    surface = Color(0xFF172628),
    surfaceContainer = Color(0xFF172628),
    surfaceContainerHighest = Color(0xFF203434),
    secondaryContainer = Color(0xFF564023),
    onSecondaryContainer = Color(0xFFFFE6CB),
    surfaceVariant = Color(0xFF263A3A)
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
