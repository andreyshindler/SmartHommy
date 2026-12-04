package com.smarthommy.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Palette from the mockups (docs/PLAN.md, "Design language"). */
object Palette {
    val Ground = Color(0xFF0D1015)
    val Surface = Color(0xFF161A21)
    val Surface2 = Color(0xFF1E232C)
    val NavBar = Color(0xFF12151B)
    val Border = Color(0xFF262C36)
    val Track = Color(0xFF2C333F)
    val Text = Color(0xFFF2F4F7)
    val TextSoft = Color(0xFFC9CFD9)
    val Muted = Color(0xFF9AA3B2)
    val OnLight = Color(0xFF4A5260)
    val Amber = Color(0xFFF7B538)
    val Blue = Color(0xFF5B9BFF)
    val Teal = Color(0xFF3DD6A3)
    val Coral = Color(0xFFFF7A59)
}

private val Colors = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Palette.Ground,
    secondary = Palette.Blue,
    onSecondary = Palette.Ground,
    tertiary = Palette.Teal,
    background = Palette.Ground,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Surface2,
    onSurfaceVariant = Palette.Muted,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.Surface2,
    surfaceContainerHighest = Palette.Surface2,
    outline = Palette.Border,
    outlineVariant = Palette.Border,
    error = Palette.Coral,
    onError = Palette.Ground,
)

private val Type = Typography(
    displaySmall = TextStyle(fontSize = 56.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-2).sp),
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp),
)

@Composable
fun SmartHommyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type) {
        // Text without an explicit colour is light on the dark ground, also outside a Surface.
        CompositionLocalProvider(LocalContentColor provides Palette.Text, content = content)
    }
}
