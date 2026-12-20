package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.manager.AppAccentPreset

val LocalIsDarkTheme = compositionLocalOf { false }
val LocalAccentPreset = compositionLocalOf { AppAccentPreset.COBALT }
val LocalDynamicColorEnabled = compositionLocalOf { false }

@Composable
fun isAppInDarkTheme(): Boolean {
    return LocalIsDarkTheme.current || MaterialTheme.colorScheme.background.luminance() < 0.5f
}

object AdBlockSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object AdBlockRadius {
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 22.dp
    val xl = 28.dp
    val pill = 100.dp
}

val AdBlockShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Stable
data class WindowLayoutProfile(
    val maxWidth: Dp,
    val maxHeight: Dp
) {
    val isExtraSmallWidth: Boolean get() = maxWidth < 340.dp
    val isCompactWidth: Boolean get() = maxWidth < 360.dp
    val isFloatingOrCompactHeight: Boolean get() = maxHeight < 560.dp || maxWidth < 360.dp
    val isTabletOrWide: Boolean get() = maxWidth >= 600.dp && maxHeight >= 480.dp
    val isMediumSplit: Boolean get() = maxWidth in 600.dp..839.dp
    val isExpandedWidth: Boolean get() = maxWidth >= 840.dp
    val horizontalPadding: Dp get() = when {
        maxWidth < 340.dp -> 12.dp
        maxWidth < 400.dp -> 16.dp
        maxWidth < 600.dp -> 20.dp
        maxWidth < 840.dp -> 24.dp
        else -> 28.dp
    }
    val speedDialColumns: Int get() = when {
        maxWidth < 340.dp -> 3
        maxWidth < 840.dp -> 4
        else -> 8
    }
    val adaptiveSidebarWidth: Dp get() = when {
        maxWidth < 600.dp -> maxWidth
        maxWidth < 840.dp -> 236.dp
        else -> 288.dp
    }
}

/** Solid Material 3 Expressive surface modifier for browser chrome, floating docks, pills, and Bento cards. */
@Composable
fun Modifier.browserSurface(
    isActive: Boolean = false,
    shape: Shape = RoundedCornerShape(AdBlockRadius.lg),
    isIncognito: Boolean = false,
    elevation: Dp = 0.dp
): Modifier {
    val colorScheme = MaterialTheme.colorScheme
    val backgroundColor = when {
        isActive && isIncognito -> ChromeIncognitoAccentContainer
        isActive -> colorScheme.primaryContainer
        isIncognito -> ChromeIncognitoSurface
        elevation > 0.dp -> colorScheme.surfaceContainerHigh
        else -> colorScheme.surfaceContainerLow
    }
    val borderColor = when {
        isActive && isIncognito -> ChromeIncognitoAccent.copy(alpha = 0.72f)
        isActive -> colorScheme.primary.copy(alpha = 0.55f)
        isIncognito -> ChromeIncognitoAccent.copy(alpha = 0.22f)
        else -> colorScheme.outlineVariant.copy(alpha = 0.48f)
    }
    return this
        .then(if (elevation > 0.dp) Modifier.shadow(elevation = elevation, shape = shape) else Modifier)
        .clip(shape)
        .background(color = backgroundColor, shape = shape)
        .border(width = 1.dp, color = borderColor, shape = shape)
}

fun buildExpressiveColorScheme(
    darkTheme: Boolean,
    accentPreset: AppAccentPreset
): ColorScheme {
    val spec = accentPaletteSpecOf(accentPreset)
    return if (darkTheme) {
        darkColorScheme(
            primary = spec.darkPrimary,
            onPrimary = spec.darkOnPrimary,
            primaryContainer = spec.darkPrimaryContainer,
            onPrimaryContainer = spec.darkOnPrimaryContainer,
            secondary = spec.darkSecondary,
            onSecondary = spec.darkOnSecondary,
            secondaryContainer = spec.darkSecondaryContainer,
            onSecondaryContainer = spec.darkOnSecondaryContainer,
            tertiary = spec.darkTertiary,
            onTertiary = spec.darkOnTertiary,
            tertiaryContainer = spec.darkTertiaryContainer,
            onTertiaryContainer = spec.darkOnTertiaryContainer,
            background = ChromeBgDark,
            onBackground = ChromeTextPrimaryDark,
            surface = ChromeSurfaceDark,
            onSurface = ChromeTextPrimaryDark,
            surfaceVariant = ChromeSurfaceContainerDark,
            onSurfaceVariant = ChromeTextSecondaryDark,
            surfaceContainerLowest = ChromeSurfaceContainerLowestDark,
            surfaceContainerLow = ChromeSurfaceContainerDark,
            surfaceContainer = ChromeOmniboxDark,
            surfaceContainerHigh = ChromeSurfaceContainerHighDark,
            surfaceContainerHighest = ChromeSurfaceContainerHighestDark,
            outline = ChromeOutlineDark,
            outlineVariant = ChromeOutlineVariantDark,
            error = ChromeRedDark,
            onError = Color(0xFF601410)
        )
    } else {
        lightColorScheme(
            primary = spec.lightPrimary,
            onPrimary = spec.lightOnPrimary,
            primaryContainer = spec.lightPrimaryContainer,
            onPrimaryContainer = spec.lightOnPrimaryContainer,
            secondary = spec.lightSecondary,
            onSecondary = spec.lightOnSecondary,
            secondaryContainer = spec.lightSecondaryContainer,
            onSecondaryContainer = spec.lightOnSecondaryContainer,
            tertiary = spec.lightTertiary,
            onTertiary = spec.lightOnTertiary,
            tertiaryContainer = spec.lightTertiaryContainer,
            onTertiaryContainer = spec.lightOnTertiaryContainer,
            background = ChromeBgLight,
            onBackground = ChromeTextPrimaryLight,
            surface = ChromeSurfaceLight,
            onSurface = ChromeTextPrimaryLight,
            surfaceVariant = ChromeSurfaceContainerLight,
            onSurfaceVariant = ChromeTextSecondaryLight,
            surfaceContainerLowest = ChromeSurfaceContainerLowestLight,
            surfaceContainerLow = ChromeSurfaceContainerLight,
            surfaceContainer = ChromeOmniboxLight,
            surfaceContainerHigh = ChromeSurfaceContainerHighLight,
            surfaceContainerHighest = ChromeSurfaceContainerHighestLight,
            outline = ChromeOutlineLight,
            outlineVariant = ChromeOutlineVariantLight,
            error = ChromeRed,
            onError = Color.White
        )
    }
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accentPreset: AppAccentPreset = AppAccentPreset.COBALT,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> buildExpressiveColorScheme(darkTheme = darkTheme, accentPreset = accentPreset)
    }

    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
        LocalAccentPreset provides accentPreset,
        LocalDynamicColorEnabled provides (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = AdBlockShapes,
            content = content
        )
    }
}
