package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.R

data class AppFontOption(
  val id: String,
  val displayName: String,
  val subtitle: String,
  val fontFamily: FontFamily
)

val PlusJakartaSansFontFamily = FontFamily(Font(R.font.plus_jakarta_sans, FontWeight.Normal))
val PoppinsFontFamily = FontFamily(Font(R.font.poppins, FontWeight.Normal))
val SpaceGroteskFontFamily = FontFamily(Font(R.font.space_grotesk, FontWeight.Normal))
val JetBrainsMonoFontFamily = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))
val PlayfairDisplayFontFamily = FontFamily(Font(R.font.playfair_display, FontWeight.Normal))

val AppFontOptions = listOf(
  AppFontOption(
    id = "System",
    displayName = "System Default",
    subtitle = "Classic Android sans",
    fontFamily = FontFamily.Default
  ),
  AppFontOption(
    id = "Plus Jakarta Sans",
    displayName = "Plus Jakarta Sans",
    subtitle = "Clean modern UI",
    fontFamily = PlusJakartaSansFontFamily
  ),
  AppFontOption(
    id = "Poppins",
    displayName = "Poppins",
    subtitle = "Friendly geometric",
    fontFamily = PoppinsFontFamily
  ),
  AppFontOption(
    id = "Space Grotesk",
    displayName = "Space Grotesk",
    subtitle = "Bold tech display",
    fontFamily = SpaceGroteskFontFamily
  ),
  AppFontOption(
    id = "JetBrains Mono",
    displayName = "JetBrains Mono",
    subtitle = "Crisp monospace",
    fontFamily = JetBrainsMonoFontFamily
  ),
  AppFontOption(
    id = "Playfair Display",
    displayName = "Playfair Display",
    subtitle = "Editorial serif",
    fontFamily = PlayfairDisplayFontFamily
  )
)

fun resolveAppFontFamily(fontKey: String?): FontFamily {
  val key = fontKey?.trim().orEmpty()
  if (key.isEmpty()) return FontFamily.Default
  return AppFontOptions.firstOrNull {
    it.id.equals(key, ignoreCase = true) || it.displayName.equals(key, ignoreCase = true)
  }?.fontFamily ?: FontFamily.Default
}

fun createAppTypography(fontFamily: FontFamily): Typography {
  val base = Typography()
  return base.copy(
    displayLarge = base.displayLarge.copy(fontFamily = fontFamily),
    displayMedium = base.displayMedium.copy(fontFamily = fontFamily),
    displaySmall = base.displaySmall.copy(fontFamily = fontFamily),
    headlineLarge = base.headlineLarge.copy(fontFamily = fontFamily),
    headlineMedium = base.headlineMedium.copy(fontFamily = fontFamily),
    headlineSmall = base.headlineSmall.copy(fontFamily = fontFamily),
    titleLarge = base.titleLarge.copy(fontFamily = fontFamily),
    titleMedium = base.titleMedium.copy(fontFamily = fontFamily),
    titleSmall = base.titleSmall.copy(fontFamily = fontFamily),
    bodyLarge = base.bodyLarge.copy(fontFamily = fontFamily),
    bodyMedium = base.bodyMedium.copy(fontFamily = fontFamily),
    bodySmall = base.bodySmall.copy(fontFamily = fontFamily),
    labelLarge = base.labelLarge.copy(fontFamily = fontFamily),
    labelMedium = base.labelMedium.copy(fontFamily = fontFamily),
    labelSmall = base.labelSmall.copy(fontFamily = fontFamily)
  )
}

val Typography = createAppTypography(FontFamily.Default)
