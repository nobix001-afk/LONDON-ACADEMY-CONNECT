package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// =============================================================================
// OFFICIAL LONDON ACADEMY CONNECT COLOUR PALETTE
// Strictly Navy Blue + White + Royal Maroon. Zero Gold / Yellow / Amber.
// =============================================================================

val RoyalNavy = Color(0xFF071D49)        // Royal Navy Blue (Official Primary)
val DeepNavy = Color(0xFF0B2558)         // Deep Navy Blue (Header & Accents)
val RoyalMaroon = Color(0xFF850D2D)      // Royal Maroon (Official Action & Brand Accent)
val RoyalMaroonDark = Color(0xFF660922)  // Pressed / Deep Maroon
val RoyalMaroonSoft = Color(0xFFF9EBEE)  // Subtle Maroon Tint Surface

val PureWhite = Color(0xFFFFFFFF)        // Card & Content Background
val LightGreyBg = Color(0xFFF4F6FA)      // App Screen Background
val BorderGrey = Color(0xFFDCE3EF)       // Card Borders & Hairline Dividers
val DarkText = Color(0xFF17233D)         // Primary Body & Heading Text
val MutedText = Color(0xFF22304D)        // Secondary Dark Navy Copy (High Contrast)
val NavyTintSurface = Color(0xFFEEF2FA)  // Soft Navy Icon & Chip Container

// Meaningful Status Colours (Clarity only — no gold or yellow)
val SuccessGreen = Color(0xFF15803D)
val SuccessGreenTint = Color(0xFFE8F7EE)
val ErrorRed = RoyalMaroon
val ErrorRedTint = RoyalMaroonSoft
val HalfDayNavy = DeepNavy
val HalfDayNavyTint = NavyTintSurface

// =============================================================================
// Centralized Compatibility Aliases (ensures all existing screens inherit the
// official Royal Navy + White + Royal Maroon palette consistently with zero gold)
// =============================================================================
val Navy900 = RoyalNavy
val Navy800 = DeepNavy
val Navy700 = MutedText

val PrimaryBlue = RoyalNavy
val PrimaryBlueLight = DeepNavy
val RoyalDarkRed = RoyalMaroon
val RoyalDarkRedDeep = RoyalMaroonDark
val RoyalDarkRedLight = Color(0xFFA11A3D)
val CyanAccent = RoyalMaroon

val SecondaryTeal = RoyalMaroon
val SecondaryTealLight = RoyalDarkRedLight

// Strictly NO gold, yellow, or amber — mapped to official Royal Maroon / Deep Navy
val TertiaryAmber = RoyalMaroon
val WarningOrange = RoyalMaroon

val NeutralDark = DarkText
val NeutralLight = LightGreyBg
val SurfaceLight = PureWhite
val SurfaceVariantLight = LightGreyBg

// Dark Theme Tokens (Navy + White + Maroon only)
val PrimaryBlueDark = Color(0xFFDCE3EF)
val SecondaryRedDark = Color(0xFFF4B6C4)
val SurfaceDark = RoyalNavy
val SurfaceVariantDark = DeepNavy
