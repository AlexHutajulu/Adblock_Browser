package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import com.example.manager.AppAccentPreset

// ── Warm Alabaster Light Tonal Surfaces (2026 M3 Expressive) ─────────────────
val ChromeBlueLight = Color(0xFF1A56DB)
val ChromeOnBlueLight = Color(0xFFFFFFFF)
val ChromeBlueContainerLight = Color(0xFFDBEAFE)
val ChromeOnBlueContainerLight = Color(0xFF0A2463)

val ChromeBgLight = Color(0xFFF6F8FC)
val ChromeSurfaceLight = Color(0xFFFFFFFF)
val ChromeSurfaceContainerLowestLight = Color(0xFFFFFFFF)
val ChromeSurfaceContainerLight = Color(0xFFEDF1F8)
val ChromeOmniboxLight = Color(0xFFE4EAF3)
val ChromeSurfaceContainerHighLight = Color(0xFFDCE4F0)
val ChromeSurfaceContainerHighestLight = Color(0xFFD2DCEB)
val ChromeTabStripLight = Color(0xFFE8EEF7)
val ChromeOutlineLight = Color(0xFF6B7280)
val ChromeOutlineVariantLight = Color(0xFFCBD5E1)
val ChromeTextPrimaryLight = Color(0xFF0F172A)
val ChromeTextSecondaryLight = Color(0xFF475569)

// ── Deep Slate Obsidian Dark Tonal Surfaces (2026 M3 Expressive) ─────────────
val ChromeBlueDark = Color(0xFF93C5FD)
val ChromeOnBlueDark = Color(0xFF062559)
val ChromeBlueContainerDark = Color(0xFF1E3A8A)
val ChromeOnBlueContainerDark = Color(0xFFDBEAFE)

val ChromeBgDark = Color(0xFF0B0E14)
val ChromeSurfaceDark = Color(0xFF11151E)
val ChromeSurfaceContainerLowestDark = Color(0xFF0D1119)
val ChromeSurfaceContainerDark = Color(0xFF171C28)
val ChromeOmniboxDark = Color(0xFF202736)
val ChromeSurfaceContainerHighDark = Color(0xFF283143)
val ChromeSurfaceContainerHighestDark = Color(0xFF313C52)
val ChromeTabStripDark = Color(0xFF10141D)
val ChromeOutlineDark = Color(0xFF8B95A7)
val ChromeOutlineVariantDark = Color(0xFF333D52)
val ChromeTextPrimaryDark = Color(0xFFF1F5F9)
val ChromeTextSecondaryDark = Color(0xFF94A3B8)

// ── Obsidian-Violet Private / Incognito Palette ──────────────────────────────
val ChromeIncognitoBg = Color(0xFF0E0D16)
val ChromeIncognitoSurface = Color(0xFF1A1826)
val ChromeIncognitoOmnibox = Color(0xFF262338)
val ChromeIncognitoAccent = Color(0xFFC4B5FD)
val ChromeIncognitoAccentContainer = Color(0xFF3B2F63)
val ChromeIncognitoText = Color(0xFFF3F1FF)
val ChromeIncognitoSubtext = Color(0xFFA7A1C4)

// ── Semantic Status Tokens ───────────────────────────────────────────────────
val ChromeGreen = Color(0xFF0D7A5F)
val ChromeGreenDark = Color(0xFF6EE7B7)
val ChromeRed = Color(0xFFC81E1E)
val ChromeRedDark = Color(0xFFFCA5A5)
val ChromeYellow = Color(0xFFD97706)
val ChromeAmber = Color(0xFFFBBF24)

val GoogleBlue = Color(0xFF4285F4)
val GoogleRed = Color(0xFFEA4335)
val GoogleYellow = Color(0xFFFBBC05)
val GoogleGreen = Color(0xFF34A853)

// ── 6 Curated 2026 Accent Preset Tokens ──────────────────────────────────────
data class AccentPaletteSpec(
    val swatchPrimary: Color,
    val swatchSecondary: Color,
    val lightPrimary: Color,
    val lightOnPrimary: Color,
    val lightPrimaryContainer: Color,
    val lightOnPrimaryContainer: Color,
    val lightSecondary: Color,
    val lightOnSecondary: Color,
    val lightSecondaryContainer: Color,
    val lightOnSecondaryContainer: Color,
    val lightTertiary: Color,
    val lightOnTertiary: Color,
    val lightTertiaryContainer: Color,
    val lightOnTertiaryContainer: Color,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkPrimaryContainer: Color,
    val darkOnPrimaryContainer: Color,
    val darkSecondary: Color,
    val darkOnSecondary: Color,
    val darkSecondaryContainer: Color,
    val darkOnSecondaryContainer: Color,
    val darkTertiary: Color,
    val darkOnTertiary: Color,
    val darkTertiaryContainer: Color,
    val darkOnTertiaryContainer: Color
)

fun accentPaletteSpecOf(preset: AppAccentPreset): AccentPaletteSpec = when (preset) {
    AppAccentPreset.COBALT -> AccentPaletteSpec(
        swatchPrimary = Color(0xFF2563EB),
        swatchSecondary = Color(0xFF0EA5E9),
        lightPrimary = Color(0xFF1A56DB),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFDBEAFE),
        lightOnPrimaryContainer = Color(0xFF0A2463),
        lightSecondary = Color(0xFF0D7A5F),
        lightOnSecondary = Color(0xFFFFFFFF),
        lightSecondaryContainer = Color(0xFFD1FAE5),
        lightOnSecondaryContainer = Color(0xFF064E3B),
        lightTertiary = Color(0xFF6D28D9),
        lightOnTertiary = Color(0xFFFFFFFF),
        lightTertiaryContainer = Color(0xFFEDE9FE),
        lightOnTertiaryContainer = Color(0xFF3B0764),
        darkPrimary = Color(0xFF93C5FD),
        darkOnPrimary = Color(0xFF08245B),
        darkPrimaryContainer = Color(0xFF1E3A8A),
        darkOnPrimaryContainer = Color(0xFFDBEAFE),
        darkSecondary = Color(0xFF6EE7B7),
        darkOnSecondary = Color(0xFF043728),
        darkSecondaryContainer = Color(0xFF065F46),
        darkOnSecondaryContainer = Color(0xFFD1FAE5),
        darkTertiary = Color(0xFFC4B5FD),
        darkOnTertiary = Color(0xFF2E1065),
        darkTertiaryContainer = Color(0xFF4C1D95),
        darkOnTertiaryContainer = Color(0xFFEDE9FE)
    )
    AppAccentPreset.EMERALD -> AccentPaletteSpec(
        swatchPrimary = Color(0xFF10B981),
        swatchSecondary = Color(0xFF14B8A6),
        lightPrimary = Color(0xFF0D7A5F),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFD1FAE5),
        lightOnPrimaryContainer = Color(0xFF064E3B),
        lightSecondary = Color(0xFF0369A1),
        lightOnSecondary = Color(0xFFFFFFFF),
        lightSecondaryContainer = Color(0xFFE0F2FE),
        lightOnSecondaryContainer = Color(0xFF0C4A6E),
        lightTertiary = Color(0xFFB45309),
        lightOnTertiary = Color(0xFFFFFFFF),
        lightTertiaryContainer = Color(0xFFFEF3C7),
        lightOnTertiaryContainer = Color(0xFF78350F),
        darkPrimary = Color(0xFF6EE7B7),
        darkOnPrimary = Color(0xFF023828),
        darkPrimaryContainer = Color(0xFF065F46),
        darkOnPrimaryContainer = Color(0xFFD1FAE5),
        darkSecondary = Color(0xFF7DD3FC),
        darkOnSecondary = Color(0xFF082F49),
        darkSecondaryContainer = Color(0xFF075985),
        darkOnSecondaryContainer = Color(0xFFE0F2FE),
        darkTertiary = Color(0xFFFCD34D),
        darkOnTertiary = Color(0xFF451A03),
        darkTertiaryContainer = Color(0xFF78350F),
        darkOnTertiaryContainer = Color(0xFFFEF3C7)
    )
    AppAccentPreset.CORAL -> AccentPaletteSpec(
        swatchPrimary = Color(0xFFE14B3F),
        swatchSecondary = Color(0xFFF97316),
        lightPrimary = Color(0xFFD9483B),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFFEE2E2),
        lightOnPrimaryContainer = Color(0xFF7F1D1D),
        lightSecondary = Color(0xFF0D7A5F),
        lightOnSecondary = Color(0xFFFFFFFF),
        lightSecondaryContainer = Color(0xFFD1FAE5),
        lightOnSecondaryContainer = Color(0xFF064E3B),
        lightTertiary = Color(0xFF9333EA),
        lightOnTertiary = Color(0xFFFFFFFF),
        lightTertiaryContainer = Color(0xFFF3E8FF),
        lightOnTertiaryContainer = Color(0xFF581C87),
        darkPrimary = Color(0xFFFCA5A5),
        darkOnPrimary = Color(0xFF5F1313),
        darkPrimaryContainer = Color(0xFF991B1B),
        darkOnPrimaryContainer = Color(0xFFFEE2E2),
        darkSecondary = Color(0xFF6EE7B7),
        darkOnSecondary = Color(0xFF043728),
        darkSecondaryContainer = Color(0xFF065F46),
        darkOnSecondaryContainer = Color(0xFFD1FAE5),
        darkTertiary = Color(0xFFD8B4FE),
        darkOnTertiary = Color(0xFF3B0764),
        darkTertiaryContainer = Color(0xFF6B21A8),
        darkOnTertiaryContainer = Color(0xFFF3E8FF)
    )
    AppAccentPreset.VIOLET -> AccentPaletteSpec(
        swatchPrimary = Color(0xFF7C3AED),
        swatchSecondary = Color(0xFFEC4899),
        lightPrimary = Color(0xFF6D28D9),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFEDE9FE),
        lightOnPrimaryContainer = Color(0xFF3B0764),
        lightSecondary = Color(0xFF0D7A5F),
        lightOnSecondary = Color(0xFFFFFFFF),
        lightSecondaryContainer = Color(0xFFD1FAE5),
        lightOnSecondaryContainer = Color(0xFF064E3B),
        lightTertiary = Color(0xFFBE185D),
        lightOnTertiary = Color(0xFFFFFFFF),
        lightTertiaryContainer = Color(0xFFFCE7F3),
        lightOnTertiaryContainer = Color(0xFF831843),
        darkPrimary = Color(0xFFC4B5FD),
        darkOnPrimary = Color(0xFF2E1065),
        darkPrimaryContainer = Color(0xFF4C1D95),
        darkOnPrimaryContainer = Color(0xFFEDE9FE),
        darkSecondary = Color(0xFF6EE7B7),
        darkOnSecondary = Color(0xFF043728),
        darkSecondaryContainer = Color(0xFF065F46),
        darkOnSecondaryContainer = Color(0xFFD1FAE5),
        darkTertiary = Color(0xFFF9A8D4),
        darkOnTertiary = Color(0xFF500724),
        darkTertiaryContainer = Color(0xFF831843),
        darkOnTertiaryContainer = Color(0xFFFCE7F3)
    )
    AppAccentPreset.AMBER -> AccentPaletteSpec(
        swatchPrimary = Color(0xFFD97706),
        swatchSecondary = Color(0xFFF59E0B),
        lightPrimary = Color(0xFFB45309),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFFEF3C7),
        lightOnPrimaryContainer = Color(0xFF78350F),
        lightSecondary = Color(0xFF0F766E),
        lightOnSecondary = Color(0xFFFFFFFF),
        lightSecondaryContainer = Color(0xFFCCFBF1),
        lightOnSecondaryContainer = Color(0xFF134E4A),
        lightTertiary = Color(0xFF1D4ED8),
        lightOnTertiary = Color(0xFFFFFFFF),
        lightTertiaryContainer = Color(0xFFDBEAFE),
        lightOnTertiaryContainer = Color(0xFF1E3A8A),
        darkPrimary = Color(0xFFFCD34D),
        darkOnPrimary = Color(0xFF451A03),
        darkPrimaryContainer = Color(0xFF78350F),
        darkOnPrimaryContainer = Color(0xFFFEF3C7),
        darkSecondary = Color(0xFF5EEAD4),
        darkOnSecondary = Color(0xFF042F2E),
        darkSecondaryContainer = Color(0xFF115E59),
        darkOnSecondaryContainer = Color(0xFFCCFBF1),
        darkTertiary = Color(0xFF93C5FD),
        darkOnTertiary = Color(0xFF172554),
        darkTertiaryContainer = Color(0xFF1E3A8A),
        darkOnTertiaryContainer = Color(0xFFDBEAFE)
    )
    AppAccentPreset.MONOCHROME -> AccentPaletteSpec(
        swatchPrimary = Color(0xFF3F3F46),
        swatchSecondary = Color(0xFF71717A),
        lightPrimary = Color(0xFF27272A),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightPrimaryContainer = Color(0xFFE4E4E7),
        lightOnPrimaryContainer = Color(0xFF18181B),
        lightSecondary = Color(0xFF0D7A5F),
        lightOnSecondary = Color(0xFFFFFFFF),
        lightSecondaryContainer = Color(0xFFD1FAE5),
        lightOnSecondaryContainer = Color(0xFF064E3B),
        lightTertiary = Color(0xFF52525B),
        lightOnTertiary = Color(0xFFFFFFFF),
        lightTertiaryContainer = Color(0xFFF4F4F5),
        lightOnTertiaryContainer = Color(0xFF27272A),
        darkPrimary = Color(0xFFE4E4E7),
        darkOnPrimary = Color(0xFF18181B),
        darkPrimaryContainer = Color(0xFF3F3F46),
        darkOnPrimaryContainer = Color(0xFFF4F4F5),
        darkSecondary = Color(0xFF6EE7B7),
        darkOnSecondary = Color(0xFF043728),
        darkSecondaryContainer = Color(0xFF065F46),
        darkOnSecondaryContainer = Color(0xFFD1FAE5),
        darkTertiary = Color(0xFFA1A1AA),
        darkOnTertiary = Color(0xFF18181B),
        darkTertiaryContainer = Color(0xFF27272A),
        darkOnTertiaryContainer = Color(0xFFE4E4E7)
    )
}
