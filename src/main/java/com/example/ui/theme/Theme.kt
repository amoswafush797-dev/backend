package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

private val B5GDarkColorScheme =
  darkColorScheme(
    primary = PrimaryGreen,
    onPrimary = DarkBackground,
    primaryContainer = PrimaryGreenVariant,
    onPrimaryContainer = TextPrimary,
    secondary = AccentTeal,
    onSecondary = DarkBackground,
    background = DarkBackground,
    onBackground = TextPrimary,
    surface = DarkSurface,
    onSurface = TextPrimary,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    error = StatusRed,
    onError = TextPrimary,
  )

@Composable
fun MyApplicationTheme(
  appFont: String = "System",
  content: @Composable () -> Unit
) {
  val typography = remember(appFont) {
    createAppTypography(resolveAppFontFamily(appFont))
  }
  MaterialTheme(
    colorScheme = B5GDarkColorScheme,
    typography = typography,
    content = content,
  )
}
