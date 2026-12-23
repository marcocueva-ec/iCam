package com.icam.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val ICamColorScheme = darkColorScheme(
    primary = Color(0xFFFFD60A),
    onPrimary = Color.Black,
    secondary = Color(0xFF0A84FF),
    background = Color.Black,
    surface = Color(0xFF1C1C1E),
    onBackground = Color.White,
    onSurface = Color.White
)

private val CleanFont = FontFamily.SansSerif

private val ICamTypography = Typography(
    displayLarge = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.Light, fontSize = 57.sp),
    titleLarge = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = (-0.1).sp),
    bodyLarge = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.Normal, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.Normal, fontSize = 13.sp),
    labelLarge = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontFamily = CleanFont, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 0.3.sp)
)

@Composable
fun ICamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ICamColorScheme,
        typography = ICamTypography,
        content = content
    )
}