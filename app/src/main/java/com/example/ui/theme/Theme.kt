package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.util.LocalIsAndroidTv
import com.example.util.isAndroidTv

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

private val MiniAppTvDarkColorScheme = MiniAppCraftDarkColorScheme.copy(
    background = Color(0xFF10131B),
    surface = Color(0xFF1A1F2B),
    surfaceVariant = Color(0xFF232A38),
    outline = Color(0x45FFFFFF)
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
    val context = LocalContext.current
    val isTv = remember(context) { isAndroidTv(context) }
    // Keep pitch-black AMOLED comfort on phones; slightly lift dark surfaces on Android TV
    CompositionLocalProvider(LocalIsAndroidTv provides isTv) {
        MaterialTheme(
            colorScheme = if (isTv) MiniAppTvDarkColorScheme else MiniAppCraftDarkColorScheme,
            typography = Typography,
            shapes = CraftShapes,
            content = content
        )
    }
}
