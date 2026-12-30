package com.mockingbird.location.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Offline-safe: no downloadable font provider.
private val Display = FontFamily.Serif
private val Body = FontFamily.SansSerif

private val DarkColors = darkColorScheme(
    primary = Color(0xFF34BDFF),
    onPrimary = Color(0xFF021622),
    secondary = Color(0xFF85DBFF),
    onSecondary = Color(0xFF071B2A),
    background = Color(0xFF080B11),
    onBackground = Color(0xFFEDF5FF),
    surface = Color(0xFF101722),
    onSurface = Color(0xFFEDF5FF),
    surfaceVariant = Color(0xFF1B2A3B),
    onSurfaceVariant = Color(0xFFB4C9DC),
    surfaceContainer = Color(0xFF101823),
    surfaceContainerHigh = Color(0xFF152230),
    surfaceContainerHighest = Color(0xFF1C2B3C),
    primaryContainer = Color(0xFF123349),
    onPrimaryContainer = Color(0xFFCBEAFF),
    secondaryContainer = Color(0xFF203246),
    onSecondaryContainer = Color(0xFFEDF5FF),
    outlineVariant = Color(0xFF293D52),
    tertiary = Color(0xFF8FB7D4)
)

private val Type = Typography(
    displaySmall = TextStyle(
        fontFamily = Display,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp
    ),
    titleLarge = TextStyle(
        fontFamily = Display,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp
    ),
    titleMedium = TextStyle(
        fontFamily = Body,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = Body,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = Body,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp
    ),
    labelLarge = TextStyle(
        fontFamily = Body,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp
    )
)

@Composable
fun MockingbirdTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = Type,
        content = content
    )
}
