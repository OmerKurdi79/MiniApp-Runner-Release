package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val MiniAppCraftDarkColorScheme = darkColorScheme(
    primary = MutedSage,
    onPrimary = MutedSageInk,
    primaryContainer = MutedSageSatinTop,
    onPrimaryContainer = MutedSage,
    secondary = StealthBlue,
    onSecondary = PitchBlack,
    secondaryContainer = StealthBlueSatinTop,
    onSecondaryContainer = CraftTextPrimary,
    tertiary = ChampagneGold,
    onTertiary = PitchBlack,
    background = PitchBlack,
    onBackground = CraftTextPrimary,
    surface = CraftSurfaceSolid,
    onSurface = CraftTextPrimary,
    surfaceVariant = CraftSurfaceElevated,
    onSurfaceVariant = CraftTextSecondary,
    outline = CraftBorder,
    outlineVariant = CraftBorderSubtle,
    error = MatteCrimson,
    onError = PitchBlack
)

val CraftShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(25.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    // Non-negotiable eye-relaxing pitch-black AMOLED dark comfort
    MaterialTheme(
        colorScheme = MiniAppCraftDarkColorScheme,
        typography = Typography,
        shapes = CraftShapes,
        content = content
    )
}
