package com.snowgemm.nexora.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val NexoraDarkColors = darkColorScheme(
    primary = Color(0xFFFFC96A),
    onPrimary = Color(0xFF382500),
    secondary = Color(0xFF9DC8C0),
    onSecondary = Color(0xFF102B27),
    background = Color(0xFF10151E),
    onBackground = Color(0xFFE7EAF0),
    surface = Color(0xFF171F2B),
    onSurface = Color(0xFFE7EAF0),
    surfaceVariant = Color(0xFF242E3D),
    onSurfaceVariant = Color(0xFFBBC5D2),
    outline = Color(0xFF465365)
)

private val NexoraLightColors = lightColorScheme(
    primary = Color(0xFF825300),
    onPrimary = Color.White,
    secondary = Color(0xFF416B64),
    onSecondary = Color.White,
    background = Color(0xFFF5F2EB),
    onBackground = Color(0xFF1D232B),
    surface = Color(0xFFFFFCF6),
    onSurface = Color(0xFF1D232B),
    surfaceVariant = Color(0xFFE9E4DA),
    onSurfaceVariant = Color(0xFF4F5965),
    outline = Color(0xFF858D96)
)

@Composable
fun NexoraTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) NexoraDarkColors else NexoraLightColors,
        content = content
    )
}
