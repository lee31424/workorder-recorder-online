package com.heating.repair.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.heating.repair.model.ThemeMode

private val WarmOrange = Color(0xFFB34722)
private val WarmOrangeLight = Color(0xFFFFDBCF)
private val WarmOrangeDark = Color(0xFF5B1A00)

private val LightColors = lightColorScheme(
    primary = WarmOrange,
    onPrimary = Color.White,
    primaryContainer = WarmOrangeLight,
    onPrimaryContainer = WarmOrangeDark,
    secondary = Color(0xFF6B5A50),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0DFD5),
    onSecondaryContainer = Color(0xFF261A14),
    tertiary = Color(0xFF3F6B4F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC3EBD0),
    onTertiaryContainer = Color(0xFF07351E),
    onSurfaceVariant = Color(0xFF52433A),
    outline = Color(0xFF85736A),
    outlineVariant = Color(0xFFD8C3B8),
    background = Color(0xFFFBF8F3),
    surface = Color(0xFFFBF8F3),
    surfaceVariant = Color(0xFFF0E6DC)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB59B),
    onPrimary = Color(0xFF5F1600),
    primaryContainer = Color(0xFF8A3A1B),
    onPrimaryContainer = Color(0xFFFFDBCF),
    secondary = Color(0xFFD8C2B5),
    onSecondary = Color(0xFF3C2D25),
    secondaryContainer = Color(0xFF54433A),
    onSecondaryContainer = Color(0xFFF4DED2),
    tertiary = Color(0xFFA7D3B4),
    onTertiary = Color(0xFF0B3A20),
    tertiaryContainer = Color(0xFF28513A),
    onTertiaryContainer = Color(0xFFC3EBD0),
    background = Color(0xFF121212),
    surface = Color(0xFF121212),
    surfaceVariant = Color(0xFF2B2622),
    onSurfaceVariant = Color(0xFFD6C6BC),
    outline = Color(0xFFA08E84),
    outlineVariant = Color(0xFF54433A)
)

@Composable
fun HeatingRepairTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        content = content
    )
}
