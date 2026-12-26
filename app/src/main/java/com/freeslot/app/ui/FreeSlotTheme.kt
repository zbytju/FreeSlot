package com.freeslot.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object FreeSlotColors {
    val Indigo = Color(0xFF5856D6)
    val Violet = Color(0xFF7C3AED)
    val Emerald = Color(0xFF10B981)
    val EmeraldDark = Color(0xFF047857)
    val Rose = Color(0xFFEF4444)
    val RoseDark = Color(0xFFB91C1C)
    val Amber = Color(0xFFF59E0B)
    val AmberDark = Color(0xFFB45309)
    val Slate = Color(0xFF64748B)
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF5856D6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFECEBFF),
    onPrimaryContainer = Color(0xFF1E1B5E),
    secondary = Color(0xFF10B981),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    background = Color(0xFFF6F7FB),
    onBackground = Color(0xFF111827),
    surface = Color.White,
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFEEF0F6),
    onSurfaceVariant = Color(0xFF4B5563),
    outline = Color(0xFFD1D5DB),
    error = Color(0xFFDC2626),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF818CF8),
    onPrimary = Color(0xFF111827),
    primaryContainer = Color(0xFF282664),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF052E16),
    secondaryContainer = Color(0xFF064E3B),
    onSecondaryContainer = Color(0xFFD1FAE5),
    background = Color(0xFF0E1117),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFF9CA3AF),
    outline = Color(0xFF30363D),
    error = Color(0xFFF87171),
)

@Composable
fun FreeSlotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
