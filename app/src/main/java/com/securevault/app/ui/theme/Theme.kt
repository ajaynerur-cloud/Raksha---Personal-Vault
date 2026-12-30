package com.securevault.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Raksha brand colours: deep maroon-plum and temple gold (matching the logo).
private val Maroon = Color(0xFF6B1E4A)
private val Plum = Color(0xFF2A0E3A)
private val Gold = Color(0xFFF0B84A)
private val DeepGold = Color(0xFF8A5A00)

private val LightColors = lightColorScheme(
    primary = Maroon,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD8E8),
    onPrimaryContainer = Color(0xFF3D0727),
    secondary = DeepGold,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDEA6),
    onSecondaryContainer = Color(0xFF2B1700),
    tertiary = DeepGold,
    background = Color(0xFFFFF8F6),
    surface = Color(0xFFFFF8F6),
)

private val DarkColors = darkColorScheme(
    primary = Gold,
    onPrimary = Color(0xFF452B00),
    primaryContainer = Color(0xFF5A1846),
    onPrimaryContainer = Color(0xFFFFE3A3),
    secondary = Color(0xFFF2B8D2),
    onSecondary = Color(0xFF4F1237),
    tertiary = Gold,
    background = Color(0xFF1A0B22),
    surface = Color(0xFF1A0B22),
    surfaceContainer = Plum,
    surfaceContainerLow = Color(0xFF22102D),
    surfaceContainerHigh = Color(0xFF341846),
)

@Composable
fun SecureVaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
