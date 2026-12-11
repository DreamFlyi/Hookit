package com.dreamfly.hookit.adapter.miuix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.dreamfly.hookit.core.HookitUiStyle
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

enum class Appearance(val title: String) { SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色") }

/** Semantic intent of a status; pages never pick raw colours. */
enum class Tone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }

/**
 * Hookit's neutral HyperOS palette. Page and card surfaces never change with the accent; the
 * accent only tints actions, selection and status, and is contrast-corrected for every surface.
 */
@Immutable
data class HookitPalette(
    val dark: Boolean,
    /** Page background (Miuix `surface`). */
    val background: Color,
    /** Grouped card surface (Miuix `surfaceContainer`). */
    val surface: Color,
    /** Fields, chips and secondary buttons inside a card. */
    val inset: Color,
    val ink: Color,
    val secondary: Color,
    val line: Color,
    /** Accent for text and icons; readable on every surface above. */
    val accent: Color,
    /** Low-emphasis accent container. */
    val softAccent: Color,
    /** Filled accent (primary buttons, selected switches). */
    val accentFill: Color,
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
)

val LocalHookitPalette = staticCompositionLocalOf { managerColors(false, AccentColor.DEFAULT).palette }
val LocalHookitReducedMotion = staticCompositionLocalOf { false }

object HStyle {
    val colors: HookitPalette @Composable get() = LocalHookitPalette.current
    val reducedMotion: Boolean @Composable get() = LocalHookitReducedMotion.current
}

@Composable
fun HookitTheme(
    appearance: Appearance = Appearance.SYSTEM,
    accentRgb: Int = AccentColor.DEFAULT,
    content: @Composable () -> Unit,
) {
    val dark = when (appearance) {
        Appearance.SYSTEM -> isSystemInDarkTheme()
        Appearance.DARK -> true
        Appearance.LIGHT -> false
    }
    val light = remember(accentRgb) { managerColors(false, accentRgb) }
    val night = remember(accentRgb) { managerColors(true, accentRgb) }
    val controller = remember(appearance, dark, light, night) {
        ThemeController(
            colorSchemeMode = when (appearance) {
                Appearance.SYSTEM -> ColorSchemeMode.System
                Appearance.LIGHT -> ColorSchemeMode.Light
                Appearance.DARK -> ColorSchemeMode.Dark
            },
            lightColors = light.miuix, darkColors = night.miuix, isDark = dark,
        )
    }
    CompositionLocalProvider(LocalHookitPalette provides (if (dark) night else light).palette) {
        MiuixTheme(controller = controller, content = content)
    }
}

@Composable
fun toneColor(tone: Tone): Color = HStyle.colors.let {
    when (tone) {
        Tone.NEUTRAL -> it.secondary
        Tone.ACCENT -> it.accent
        Tone.SUCCESS -> it.success
        Tone.WARNING -> it.warning
        Tone.DANGER -> it.danger
    }
}

/** A tinted card colour for large status surfaces. */
@Composable
fun toneContainer(tone: Tone): Color = HStyle.colors.let {
    if (tone == Tone.NEUTRAL) it.surface else lerp(it.surface, toneColor(tone), if (it.dark) .22f else .13f)
}

internal data class ManagerColors(val miuix: Colors, val palette: HookitPalette)

private val Color.rgb get() = toArgb() and 0xFFFFFF

internal fun managerColors(dark: Boolean, selection: Int): ManagerColors {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val stock = selection == AccentColor.DEFAULT || !AccentColor.valid(selection)
    val seed = if (stock) base.primary.rgb else selection
    val page = base.surface
    val card = base.surfaceContainer
    val inset = base.secondaryVariant
    val fill = if (stock) seed else AccentColor.tone(seed, dark, 3.0, page.rgb, card.rgb)
    val soft = if (stock) base.tertiaryContainer.rgb else AccentColor.mix(card.rgb, seed, if (dark) 0.17 else 0.09)
    val text = AccentColor.tone(seed, dark, 4.5, page.rgb, card.rgb, inset.rgb, soft)
    val softColor = AccentColor.swatch(soft)
    val accent = AccentColor.swatch(text)
    val primary = AccentColor.swatch(fill)
    val onPrimary = AccentColor.swatch(AccentColor.onColor(fill))
    val disabled = AccentColor.swatch(AccentColor.mix(card.rgb, fill, if (dark) 0.34 else 0.27))
    val colors = if (stock) base.copy(onTertiaryContainer = accent)
    else base.copy(
        primary = primary, onPrimary = onPrimary, primaryVariant = primary, onPrimaryVariant = onPrimary,
        primaryContainer = primary, onPrimaryContainer = onPrimary,
        disabledPrimary = disabled, disabledPrimaryButton = disabled, disabledPrimarySlider = disabled,
        disabledOnPrimary = base.disabledOnSurface, disabledOnPrimaryButton = base.disabledOnSurface,
        tertiaryContainer = softColor, onTertiaryContainer = accent, tertiaryContainerVariant = softColor,
        sliderKeyPoint = primary.copy(alpha = 0.3f), sliderKeyPointForeground = onPrimary,
    )
    val status = if (dark) HookitUiStyle.dark else HookitUiStyle.light
    val summary = base.onSurfaceVariantSummary.compositeOver(card).rgb
    return ManagerColors(colors, HookitPalette(
        dark = dark, background = page, surface = card, inset = inset, ink = base.onSurface,
        secondary = AccentColor.swatch(AccentColor.tone(summary, dark, 4.5, page.rgb, card.rgb, inset.rgb)),
        line = base.dividerLine, accent = accent, softAccent = softColor,
        accentFill = primary, onAccent = onPrimary,
        success = Color(status.success), warning = Color(status.warning), danger = Color(status.danger),
    ))
}
