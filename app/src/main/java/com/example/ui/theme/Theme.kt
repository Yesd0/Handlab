package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val HandLabDarkColorScheme =
  darkColorScheme(
    primary = OpticalCyan,
    onPrimary = ObsidianVoid,
    primaryContainer = ObsidianContainer,
    onPrimaryContainer = OpticalCyan,
    secondary = PinchMagenta,
    onSecondary = ObsidianVoid,
    secondaryContainer = ObsidianContainer,
    onSecondaryContainer = IceWhite,
    tertiary = TwoHandViolet,
    onTertiary = ObsidianVoid,
    background = ObsidianVoid,
    onBackground = IceWhite,
    surface = ObsidianSurface,
    onSurface = IceWhite,
    surfaceVariant = ObsidianContainer,
    onSurfaceVariant = SlateSilver,
    outline = GlassBorder,
    error = ErrorCrimson,
    onError = ObsidianVoid,
  )

@Composable
fun HandLabTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = HandLabDarkColorScheme,
    typography = HandLabTypography,
    content = content,
  )
}
