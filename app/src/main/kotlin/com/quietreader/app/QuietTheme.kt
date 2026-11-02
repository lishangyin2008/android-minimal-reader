package com.quietreader.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import zed.rainxch.rikkaui.foundation.RikkaColors
import zed.rainxch.rikkaui.foundation.RikkaPalettes
import zed.rainxch.rikkaui.foundation.RikkaTheme

/**
 * Flat, solid, low-saturation colours shared by every Compose surface. No glass, no blur.
 * Internal because the constructor takes the package-private Java [Palette].
 */
internal class QuietColors(palette: Palette) {
    val dark: Boolean = palette.dark
    val background = Color(palette.background)
    val paper = Color(palette.paper)
    val ink = Color(palette.ink)
    val muted = Color(palette.muted)
    val accent = if (palette.dark) Color(0xFF9DB9A1) else Color(0xFF446B54)
    /** Text and icons that sit on [accent]. */
    val onAccent = if (palette.dark) Color(0xFF16201A) else Color(0xFFFBF7EE)
    val hairline = if (palette.dark) Color(0x33E7E5DE) else Color(0x29303731)
    val scrim = if (palette.dark) Color(0x99070D0B) else Color(0x66313B35)
    /** Quiet fill for secondary buttons and slider tracks: a step away from [paper] toward [ink]. */
    val field = lerp(paper, ink, if (palette.dark) 0.10f else 0.06f)
}

/**
 * One colour source for both libraries. RikkaUI is seeded from its Stone palette and every
 * token that a Button, Separator or Text reads is overwritten from [QuietColors]; Miuix gets a
 * scheme built from the same values, so neither library shows its own default blue or grey.
 */
@Composable
internal fun QuietTheme(colors: QuietColors, content: @Composable () -> Unit) {
    val rikka = remember(colors) { rikkaColors(colors) }
    val miuix = remember(colors) { miuixColors(colors) }
    RikkaTheme(colors = rikka) {
        MiuixTheme(colors = miuix, content = content)
    }
}

/** For Compose code that only knows the dark flag; uses the same built-in reading palette. */
@Composable
fun QuietTheme(dark: Boolean, content: @Composable () -> Unit) {
    QuietTheme(remember(dark) { QuietColors(Palette(dark)) }, content)
}

private fun rikkaColors(c: QuietColors): RikkaColors {
    val base = if (c.dark) RikkaPalettes.StoneDark else RikkaPalettes.StoneLight
    val pressed = lerp(c.accent, c.ink, 0.22f)
    return base.copy(
        background = c.background,
        onBackground = c.ink,
        surface = c.paper,
        onSurface = c.ink,
        primary = c.accent,
        onPrimary = c.onAccent,
        secondary = c.field,
        onSecondary = c.ink,
        muted = c.paper,
        onMuted = c.muted,
        border = c.hairline,
        borderSubtle = c.hairline.copy(alpha = c.hairline.alpha * 0.6f),
        ring = c.accent,
        scrim = c.scrim,
        inverseSurface = c.ink,
        onInverseSurface = c.background,
        primaryTinted = c.field,
        onPrimaryTinted = c.ink,
        primaryHover = lerp(c.accent, c.ink, 0.10f),
        primaryPressed = pressed,
        secondaryHover = lerp(c.field, c.ink, 0.06f),
        secondaryPressed = lerp(c.field, c.ink, 0.12f),
    )
}

private fun miuixColors(c: QuietColors) = if (c.dark) {
    darkColorScheme(
        primary = c.accent,
        onPrimary = c.onAccent,
        primaryVariant = c.accent,
        onPrimaryVariant = c.onAccent,
        disabledPrimary = c.accent.copy(alpha = 0.35f),
        disabledOnPrimary = c.onAccent.copy(alpha = 0.6f),
        disabledPrimaryButton = c.accent.copy(alpha = 0.35f),
        disabledOnPrimaryButton = c.onAccent.copy(alpha = 0.6f),
        disabledPrimarySlider = c.accent.copy(alpha = 0.4f),
        primaryContainer = c.field,
        onPrimaryContainer = c.ink,
        secondary = c.field,
        secondaryVariant = c.field,
        onSecondaryVariant = c.ink,
        secondaryContainer = c.field,
        onSecondaryContainer = c.muted,
        background = c.background,
        onBackground = c.ink,
        onBackgroundVariant = c.muted,
        surface = c.paper,
        onSurface = c.ink,
        surfaceVariant = c.paper,
        surfaceContainer = c.paper,
        onSurfaceContainer = c.ink,
        surfaceContainerHigh = c.field,
        outline = c.hairline,
        dividerLine = c.hairline,
        windowDimming = c.scrim,
        sliderKeyPoint = c.muted.copy(alpha = 0.5f),
        sliderKeyPointForeground = c.onAccent,
        sliderBackground = c.hairline,
    )
} else {
    lightColorScheme(
        primary = c.accent,
        onPrimary = c.onAccent,
        primaryVariant = c.accent,
        onPrimaryVariant = c.onAccent,
        disabledPrimary = c.accent.copy(alpha = 0.35f),
        disabledOnPrimary = c.onAccent.copy(alpha = 0.6f),
        disabledPrimaryButton = c.accent.copy(alpha = 0.35f),
        disabledOnPrimaryButton = c.onAccent.copy(alpha = 0.6f),
        disabledPrimarySlider = c.accent.copy(alpha = 0.4f),
        primaryContainer = c.field,
        onPrimaryContainer = c.ink,
        secondary = c.field,
        secondaryVariant = c.field,
        onSecondaryVariant = c.ink,
        secondaryContainer = c.field,
        onSecondaryContainer = c.muted,
        background = c.background,
        onBackground = c.ink,
        onBackgroundVariant = c.muted,
        surface = c.paper,
        onSurface = c.ink,
        surfaceVariant = c.paper,
        surfaceContainer = c.paper,
        onSurfaceContainer = c.ink,
        surfaceContainerHigh = c.field,
        outline = c.hairline,
        dividerLine = c.hairline,
        windowDimming = c.scrim,
        sliderKeyPoint = c.muted.copy(alpha = 0.5f),
        sliderKeyPointForeground = c.onAccent,
        sliderBackground = c.hairline,
    )
}
