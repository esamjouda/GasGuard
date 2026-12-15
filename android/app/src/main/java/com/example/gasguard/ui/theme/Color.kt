package com.example.gasguard.ui.theme

import androidx.compose.ui.graphics.Color

// --- Brand Colors (Modern Safety Palette) ---
val GasSafe = Color(0xFF00C853)    // Vibrant Mint Green
val GasSafeBg = Color(0xFFE8F5E9)  // Light Mint Background

val GasWarn = Color(0xFFFFAB00)    // Amber
val GasWarnBg = Color(0xFFFFF8E1)

val GasAlert = Color(0xFFD50000)   // Deep Red
val GasAlertBg = Color(0xFFFFEBEE)

val GasNeutral = Color(0xFF2196F3) // Tech Blue
val GasNeutralBg = Color(0xFFE3F2FD)

val DarkSurface = Color(0xFF1E1E1E)
val LightSurface = Color(0xFFFFFFFF)
val TextPrimary = Color(0xFF121212)
val TextSecondary = Color(0xFF757575)

// --- BACKWARD COMPATIBILITY (Fixes "Unresolved Reference" errors) ---
val GasGreen = GasSafe
val GasAmber = GasWarn
val GasRed = GasAlert
val GasBlue = GasNeutral

// --- Theme Mapping ---
val PrimaryLight = GasSafe
val OnPrimaryLight = Color.White
val ContainerLight = GasSafeBg
val BackgroundLight = Color(0xFFF7F9FB)
val SurfaceLight = Color.White

val PrimaryDark = Color(0xFF69F0AE)
val OnPrimaryDark = Color(0xFF003300)
val ContainerDark = Color(0xFF005026)
val BackgroundDark = Color(0xFF121212)
val SurfaceDark = Color(0xFF2C2C2C)