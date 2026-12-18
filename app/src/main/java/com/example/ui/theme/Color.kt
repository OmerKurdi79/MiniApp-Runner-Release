package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// =========================================================================
// UI CRAFT — EYE-RELAXING PITCH-BLACK AMOLED & MATTE CARBON PALETTE
// =========================================================================

// Pure Pitch-Black AMOLED Canvas & Matte Surfaces
val PitchBlack = Color(0xFF000000)
val CraftSurfaceTop = Color(0xFF10131C)       // Top-lit carbon gradient start
val CraftSurfaceBottom = Color(0xFF04050A)    // Pure matte carbon bottom
val CraftSurfaceSolid = Color(0xFF0A0C12)     // Sheet / modal solid carbon
val CraftDeepWell = Color(0xFF040507)         // Sunken inputs, badges, metric wells
val CraftSurfaceElevated = Color(0xFF141824)  // Subtle elevated tactile chip / handle

// Crystal Separation Borders & Top-Edge Sheen (19% border / 22% top sheen)
val CraftBorder = Color(0x30FFFFFF)           // ~19% crisp white border
val CraftTopSheen = Color(0x38FFFFFF)         // ~22% gentle top-edge sheen
val CraftBorderSubtle = Color(0x1FFFFFFF)     // ~12% subtle well border
val CraftDividerMid = Color(0x2BFFFFFF)       // ~17% fading divider peak

// Primary Accent — Locked Muted Sage (Low-glare, matte, zero neon)
val MutedSage = Color(0xFF6FCF97)
val MutedSageSatinTop = Color(0xFF214034)
val MutedSageSatinBottom = Color(0xFF10211A)
val MutedSageInk = Color(0xFF07140E)
val MutedSageTint = Color(0x246FCF97)

// Domain Utility Accent — Stealth Midnight Blue
val StealthBlue = Color(0xFF8FB3E8)
val StealthBlueSatinTop = Color(0xFF273D63)
val StealthBlueSatinBottom = Color(0xFF131E33)
val StealthBlueTint = Color(0x228FB3E8)

// Secondary Warm Satin Accents (Calm, matte, zero glare)
val ChampagneGold = Color(0xFFD9BE8A)
val ChampagneSatinTop = Color(0xFF4B3C23)
val ChampagneSatinBottom = Color(0xFF241C0F)

val BurntAmber = Color(0xFFE0A45C)
val BurntAmberSatinTop = Color(0xFF543519)
val BurntAmberSatinBottom = Color(0xFF2B1A0B)

val MatteCrimson = Color(0xFFE06C75)
val MatteCrimsonSurface = Color(0xFF231115)
val MatteCrimsonBorder = Color(0x66E06C75)

// High-Clarity Legible Text (Never muddy dim grey)
val CraftTextPrimary = Color(0xFFF5F7FA)
val CraftTextSecondary = Color(0xFFBEC6D4)
val CraftTextMuted = Color(0xFF8C97AA)

// =========================================================================
// SEMANTIC ALIASES FOR EXISTING REFERENCES
// =========================================================================
val CyberTeal = MutedSage
val CyberTealDark = MutedSageInk
val CyberTealContainer = MutedSageSatinTop
val OnCyberTealContainer = MutedSage

val ElectricIndigo = StealthBlue
val ElectricIndigoContainer = StealthBlueSatinTop
val OnElectricIndigoContainer = CraftTextPrimary

val SkyAccent = StealthBlue

val DarkBackground = PitchBlack
val DarkSurface = CraftSurfaceSolid
val DarkSurfaceVariant = CraftSurfaceElevated
val DarkSurfaceHighlight = CraftBorder

val DarkTextPrimary = CraftTextPrimary
val DarkTextSecondary = CraftTextSecondary
val DarkTextTertiary = CraftTextMuted

val AmberWarning = BurntAmber
val EmeraldSuccess = MutedSage
val CrimsonError = MatteCrimson
