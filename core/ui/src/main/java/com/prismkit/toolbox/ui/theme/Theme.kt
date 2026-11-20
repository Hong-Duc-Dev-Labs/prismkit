package com.prismkit.toolbox.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import com.prismkit.toolbox.utils.HapticUtil

private val DarkColorScheme =
    darkColorScheme(
        primary = Purple80,
        secondary = PurpleGrey80,
        tertiary = Pink80,
    )

private val LightColorScheme =
    lightColorScheme(
        primary = Purple40,
        secondary = PurpleGrey40,
        tertiary = Pink40,
    )

private fun ColorScheme.withPitchBlackSurfaces(): ColorScheme =
    copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceContainer = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color.Black,
    )

private fun ColorScheme.withSeedAccent(
    seedArgb: Int,
    darkTheme: Boolean,
): ColorScheme {
    val seed = Color(seedArgb)
    val primary =
        if (darkTheme) {
            if (seed.luminance() < 0.35f) lerp(seed, Color.White, 0.32f) else seed
        } else {
            if (seed.luminance() > 0.45f) lerp(seed, Color.Black, 0.25f) else seed
        }
    val onPrimary = if (primary.luminance() > 0.5f) Color.Black else Color.White
    val primaryContainer =
        if (darkTheme) {
            lerp(seed, Color.Black, 0.62f)
        } else {
            lerp(seed, Color.White, 0.78f)
        }
    val onPrimaryContainer =
        if (darkTheme) {
            lerp(seed, Color.White, 0.82f)
        } else {
            lerp(seed, Color.Black, 0.68f)
        }
    return copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = lerp(primary, secondary, 0.5f),
    )
}

@Composable
fun PrismKitTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    pitchBlackTheme: Boolean = true,
    dynamicColor: Boolean = true,
    accentSeed: Int? = null,
    content: @Composable () -> Unit,
) {
    val baseScheme =
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }

            darkTheme -> {
                if (accentSeed != null) {
                    DarkColorScheme.withSeedAccent(accentSeed, darkTheme = true)
                } else {
                    DarkColorScheme
                }
            }

            else -> {
                if (accentSeed != null) {
                    LightColorScheme.withSeedAccent(accentSeed, darkTheme = false)
                } else {
                    LightColorScheme
                }
            }
        }

    val colorScheme =
        if (darkTheme && pitchBlackTheme) {
            baseScheme.withPitchBlackSurfaces()
        } else {
            baseScheme
        }

    val context = LocalContext.current
    val currentHaptics = LocalHapticFeedback.current
    val gatedHaptics = remember(context, currentHaptics) { HapticUtil.gate(context, currentHaptics) }

    CompositionLocalProvider(LocalHapticFeedback provides gatedHaptics) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = PrismKitTypography,
            shapes = PrismKitShapes,
            content = content,
        )
    }
}
