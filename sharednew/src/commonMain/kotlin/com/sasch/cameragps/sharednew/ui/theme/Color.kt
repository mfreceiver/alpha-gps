package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * AlphaGPS fixed ribbon palette, shared by Compose and the native window.
 *
 * Material roles are exposed through [toColorScheme]; the extra roles the Material scheme has no
 * slot for (status colours, the G0 backdrop glow, the scrim strength) live here and are read with
 * [AlphaTheme.colors].
 *
 * Status colours are for icons, dots and short status words only — never for whole surfaces
 * (except the permission / attention strips, which use the *Container* variants).
 */
@Immutable
data class AlphaColors(
    val isDark: Boolean,
    // Core
    /** Role accent: emphasis, links, selection, primary buttons. */
    val accent: Color,
    /** Foreground on a solid accent fill: primary capsule label, checkmark or switch thumb. */
    internal val onAccentFill: Color,
    /** Opaque tonal capsule fill and the source of the dark accent glass tint. */
    internal val accentTonalFill: Color,
    /** Foreground on a tonal capsule or on accent-tinted glass in the light theme. */
    internal val onAccentTonalFill: Color,
    internal val secondary: Color,
    internal val onSecondary: Color,
    internal val secondaryContainer: Color,
    internal val onSecondaryContainer: Color,
    internal val tertiary: Color,
    internal val onTertiary: Color,
    internal val tertiaryContainer: Color,
    internal val onTertiaryContainer: Color,
    /** G0 base colour under the backdrop glow. */
    internal val backdropBase: Color,
    internal val surface: Color,
    internal val surfaceDim: Color,
    internal val surfaceBright: Color,
    internal val surfaceContainerLowest: Color,
    internal val surfaceContainerLow: Color,
    internal val surfaceContainer: Color,
    internal val surfaceContainerHigh: Color,
    internal val surfaceContainerHighest: Color,
    /** Role textPrimary: main text and titles. */
    val textPrimary: Color,
    /** Role textSecondary: descriptions and default icon tint. */
    val textSecondary: Color,
    internal val outline: Color,
    internal val outlineVariant: Color,
    internal val inverseSurface: Color,
    internal val inverseOnSurface: Color,
    internal val inversePrimary: Color,
    /** Role danger: errors and destructive actions. */
    val danger: Color,
    /** Foreground on the solid destructive capsule fill. */
    internal val onDangerFill: Color,
    /** Source of the destructive glass tint in the dark theme. */
    internal val dangerGlassTint: Color,
    /** Foreground on destructive glass in either theme. */
    internal val onDangerGlassTint: Color,
    // Status
    /** Success / OK: connected, corrected, located, saved. */
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    /**
     * Decorative amber. Use
     * [warningIcon] for icons / dots and [warningText] for words.
     */
    val warning: Color,
    /** Warning words (role `warning`, text): ≥ 4.5:1 on every glass level. */
    val warningText: Color,
    /** Warning icons / dots (role `warning`, non-text): ≥ 3:1 on every glass level. */
    val warningIcon: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    /**
     * Secondary accent (teal / cyan) for informational icons that should read as "data", not as a
     * state — e.g. the "last write" metric of the device page. Text-safe on G1/G3 glass.
     */
    val accentTeal: Color,
    /**
     * Bluetooth blue for the device status glyph. Non-text: ≥ 3:1 on G1 card glass (PaletteContrastTest).
     */
    val bluetoothBlue: Color,
    // Text roles that have no Material slot
    /** Role `textMuted`: disabled / placeholder / auxiliary counts. Opaque, ≥ 3:1 on every glass level. */
    val textMuted: Color,
    /** Role `onPhoto`: text / icons on Viewer glass or directly over a photo (always white). */
    val onPhoto: Color,
    /** Secondary text over a photo that must still meet 4.5:1 (white 85 %). */
    val onPhotoSecondary: Color,
    /** De-emphasised marks over a photo, ≥ 3:1 only (white 72 %). */
    val onPhotoMuted: Color,
    /**
     * Warning text / icons on Viewer glass or over a photo (e.g. "no JPG"). The Viewer is dark in
     * both themes, so this is a light amber in both — the light theme's [warningText] (dark brown)
     * falls to ~1:1 on Viewer glass over a white photo. ≥ 4.5:1 on every Viewer background.
     */
    val onPhotoWarning: Color,
    /** Error text / destructive icons on Viewer glass or over a photo; light red in both themes (see [onPhotoWarning]). */
    val onPhotoDanger: Color,
    // Backdrop G0
    /** Scrim behind G3 surfaces, alpha included (light 32 % / dark 52 %). */
    val scrim: Color,
    /**
     * Opaque sheet of the photo viewer's portrait details drawer (the Viewer is dark in both themes,
     * so the same near-black in both). Every onPhoto* role reads on it (PaletteContrastTest).
     */
    val viewerSheet: Color,
    /** Page background of the photo viewer (the Viewer is dark in both themes): pure black. */
    val viewerBackground: Color,
    /** Low-contrast coloured light orbs of the G0 backdrop (D1), drawn in order over [backdropBase]. */
    val orbs: List<BackdropOrb>,
    // Thumbnails
    /**
     * Fill of a photo tile / filmstrip cell, visible around a fitted camera thumbnail. Deliberately
     * near-black in both themes so the camera's baked-in letterbox bars blend into the frame instead
     * of reading as borders (the decision against trimming them is recorded in docs/todo.md).
     */
    val thumbnailFrame: Color,
    /** Scrim behind an unselected corner badge on a near-black thumbnail frame. */
    val thumbnailBadgeScrim: Color,
    /** Stroke of an unselected corner badge and of the filmstrip's current frame (on dark frames). */
    val thumbnailBadgeStroke: Color,
    /** Gradient bands of the G0 backdrop, drawn in order over [orbs]. */
    val ribbons: List<BackdropRibbon> = emptyList(),
    val inkRing: List<Color> = emptyList(),
    val orbOrbits: List<OrbOrbit> = emptyList(),
)

/**
 * One soft radial light of the G0 backdrop: centre ([x], [y]) as fractions of the canvas width /
 * height, [radius] as a fraction of the canvas' **shorter** side (so landscape does not blow the
 * orbs up), peak [color] opacity [alpha] fading to transparent at the radius.
 */
@Immutable
data class BackdropOrb(val x: Float, val y: Float, val radius: Float, val color: Color, val alpha: Float)

val LightAlphaColors = AlphaColors(
    isDark = false,
    accent = Color(0xFF5533AB),
    onAccentFill = Color(0xFFFFFFFF),
    accentTonalFill = Color(0xFFE9DEFF),
    onAccentTonalFill = Color(0xFF301351),
    secondary = Color(0xFF545366),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7E4EF),
    onSecondaryContainer = Color(0xFF242232),
    tertiary = Color(0xFF006574),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC3EDF0),
    onTertiaryContainer = Color(0xFF063B43),
    backdropBase = Color(0xFFF6F5FB),
    surface = Color(0xFFFAF9FD),
    surfaceDim = Color(0xFFDCD9E5),
    surfaceBright = Color(0xFFFCFBFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F2F9),
    surfaceContainer = Color(0xFFEEEBF5),
    surfaceContainerHigh = Color(0xFFE8E5F0),
    surfaceContainerHighest = Color(0xFFE1DDEB),
    textPrimary = Color(0xFF222032),
    textSecondary = Color(0xFF504D62),
    outline = Color(0xFF716D82),
    outlineVariant = Color(0xFFC9C4D5),
    inverseSurface = Color(0xFF322F42),
    inverseOnSurface = Color(0xFFF5F1FC),
    inversePrimary = Color(0xFFC8B9FF),
    danger = Color(0xFFA82930),
    onDangerFill = Color(0xFFFFFFFF),
    dangerGlassTint = Color(0xFFFFDFDB),
    onDangerGlassTint = Color(0xFF531419),
    success = Color(0xFF19603F),
    successContainer = Color(0xFFD4F2DF),
    onSuccessContainer = Color(0xFF123D26),
    warning = Color(0xFFEFAE42),
    warningText = Color(0xFF794900),
    warningIcon = Color(0xFF915800),
    warningContainer = Color(0xFFFFECCB),
    onWarningContainer = Color(0xFF482B00),
    accentTeal = Color(0xFF006071),
    bluetoothBlue = Color(0xFF006BC6),
    textMuted = Color(0xFF686377),
    onPhoto = Color(0xFFFFFFFF),
    onPhotoSecondary = Color(0xD9FFFFFF),
    onPhotoMuted = Color(0xB8FFFFFF),
    onPhotoWarning = Color(0xFFFFE08A),
    onPhotoDanger = Color(0xFFFFDAD6),
    scrim = Color(0x52000000),
    viewerSheet = Color(0xFF20202B),
    viewerBackground = Color(0xFF000000),
    orbs = listOf(
        BackdropOrb(0.09f, 0.12f, 0.87f, Color(0xFFD6C7FF), 0.40f),
        BackdropOrb(1.01f, 0.32f, 0.72f, Color(0xFFFFB98D), 0.24f),
        BackdropOrb(0.05f, 0.86f, 0.82f, Color(0xFF9ADDE8), 0.315f),
        BackdropOrb(0.93f, 0.80f, 0.62f, Color(0xFFEAA5CB), 0.235f),
    ),
    thumbnailFrame = Color(0xFF0E0E10),
    thumbnailBadgeScrim = Color(0x40000000),
    thumbnailBadgeStroke = Color(0xFFFFFFFF),
    ribbons = lightBackdropRibbons,
    inkRing = lightBackdropInkRing,
    orbOrbits = backdropOrbOrbits,
)

val DarkAlphaColors = AlphaColors(
    isDark = true,
    accent = Color(0xFFC8B9FF),
    onAccentFill = Color(0xFF28164D),
    accentTonalFill = Color(0xFF413263),
    onAccentTonalFill = Color(0xFFF9F3FF),
    secondary = Color(0xFFC8C5D8),
    onSecondary = Color(0xFF2D2A3C),
    secondaryContainer = Color(0xFF393747),
    onSecondaryContainer = Color(0xFFE9E5F3),
    tertiary = Color(0xFF80D7DF),
    onTertiary = Color(0xFF00343D),
    tertiaryContainer = Color(0xFF17444E),
    onTertiaryContainer = Color(0xFFC5F0F1),
    backdropBase = Color(0xFF101320),
    surface = Color(0xFF141623),
    surfaceDim = Color(0xFF121420),
    surfaceBright = Color(0xFF373747),
    surfaceContainerLowest = Color(0xFF0D0F18),
    surfaceContainerLow = Color(0xFF1A1B2A),
    surfaceContainer = Color(0xFF202130),
    surfaceContainerHigh = Color(0xFF2A293A),
    surfaceContainerHighest = Color(0xFF343343),
    textPrimary = Color(0xFFEDECF6),
    textSecondary = Color(0xFFD9D4E5),
    outline = Color(0xFFA8A3B5),
    outlineVariant = Color(0xFF484758),
    inverseSurface = Color(0xFFEBE7F3),
    inverseOnSurface = Color(0xFF292637),
    inversePrimary = Color(0xFF5533AB),
    danger = Color(0xFFFFB8AF),
    onDangerFill = Color(0xFF4F1018),
    dangerGlassTint = Color(0xFF672029),
    onDangerGlassTint = Color(0xFFFFDEDB),
    success = Color(0xFF82DCA2),
    successContainer = Color(0xFF193F2C),
    onSuccessContainer = Color(0xFFCFF3DA),
    warning = Color(0xFFFFD387),
    warningText = Color(0xFFFFD387),
    warningIcon = Color(0xFFFFC369),
    warningContainer = Color(0xFF513A17),
    onWarningContainer = Color(0xFFFFECCA),
    accentTeal = Color(0xFF80D7DF),
    bluetoothBlue = Color(0xFF73C5FF),
    textMuted = Color(0xFFB4AEC4),
    onPhoto = Color(0xFFFFFFFF),
    onPhotoSecondary = Color(0xD9FFFFFF),
    onPhotoMuted = Color(0xB8FFFFFF),
    onPhotoWarning = Color(0xFFFFE08A),
    onPhotoDanger = Color(0xFFFFDAD6),
    scrim = Color(0x85000000),
    viewerSheet = Color(0xFF20202B),
    viewerBackground = Color(0xFF000000),
    orbs = listOf(
        BackdropOrb(0.09f, 0.12f, 0.87f, Color(0xFF634397), 0.19f),
        BackdropOrb(1.01f, 0.32f, 0.72f, Color(0xFFA14A42), 0.12f),
        BackdropOrb(0.05f, 0.86f, 0.82f, Color(0xFF19748A), 0.15f),
        BackdropOrb(0.93f, 0.80f, 0.62f, Color(0xFF8C3C70), 0.12f),
    ),
    thumbnailFrame = Color(0xFF0E0E10),
    thumbnailBadgeScrim = Color(0x40000000),
    thumbnailBadgeStroke = Color(0xFFFFFFFF),
    ribbons = darkBackdropRibbons,
    inkRing = darkBackdropInkRing,
    orbOrbits = backdropOrbOrbits,
)

/** Material 3 scheme for this palette; every role is set so no M3 baseline (purple) leaks through. */
internal fun AlphaColors.toColorScheme(): ColorScheme =
    if (isDark) {
        darkColorScheme(
            primary = accent, onPrimary = onAccentFill,
            primaryContainer = accentTonalFill, onPrimaryContainer = onAccentTonalFill,
            inversePrimary = inversePrimary,
            secondary = secondary, onSecondary = onSecondary,
            secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
            tertiary = tertiary, onTertiary = onTertiary,
            tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
            background = backdropBase, onBackground = textPrimary,
            surface = surface, onSurface = textPrimary,
            surfaceVariant = surfaceContainerHighest, onSurfaceVariant = textSecondary,
            surfaceTint = accent,
            inverseSurface = inverseSurface, inverseOnSurface = inverseOnSurface,
            error = danger, onError = onDangerFill,
            errorContainer = dangerGlassTint, onErrorContainer = onDangerGlassTint,
            outline = outline, outlineVariant = outlineVariant,
            scrim = Color.Black,
            surfaceBright = surfaceBright, surfaceDim = surfaceDim,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceContainerHigh,
            surfaceContainerHighest = surfaceContainerHighest,
            surfaceContainerLow = surfaceContainerLow,
            surfaceContainerLowest = surfaceContainerLowest,
        )
    } else {
        lightColorScheme(
            primary = accent, onPrimary = onAccentFill,
            primaryContainer = accentTonalFill, onPrimaryContainer = onAccentTonalFill,
            inversePrimary = inversePrimary,
            secondary = secondary, onSecondary = onSecondary,
            secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
            tertiary = tertiary, onTertiary = onTertiary,
            tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
            background = backdropBase, onBackground = textPrimary,
            surface = surface, onSurface = textPrimary,
            surfaceVariant = surfaceContainerHighest, onSurfaceVariant = textSecondary,
            surfaceTint = accent,
            inverseSurface = inverseSurface, inverseOnSurface = inverseOnSurface,
            error = danger, onError = onDangerFill,
            errorContainer = dangerGlassTint, onErrorContainer = onDangerGlassTint,
            outline = outline, outlineVariant = outlineVariant,
            scrim = Color.Black,
            surfaceBright = surfaceBright, surfaceDim = surfaceDim,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceContainerHigh,
            surfaceContainerHighest = surfaceContainerHighest,
            surfaceContainerLow = surfaceContainerLow,
            surfaceContainerLowest = surfaceContainerLowest,
        )
    }

/** Upper stop of the opaque Primary capsule. Its lower stop is the theme accent. */
internal fun primaryGradientTop(dark: Boolean): Color =
    if (dark) Color(0xFFD7C8FF) else Color(0xFF6D42AF)

// Data encoding colours for RGB image histograms, not UI status or text roles.
internal val HistogramRed = Color(0xFFFF6666)
internal val HistogramGreen = Color(0xFF67E58B)
internal val HistogramBlue = Color(0xFF6DAEFF)

/** Decorative dark-mode light behind the ribbon camera. */
internal val cameraBodyGlow = Color(0xFF6C648D).copy(alpha = 0.31f)
