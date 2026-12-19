package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Glass levels of design v3 (page 4). Pick by role, not by look:
 * - [Card] G1: cards, list rows, settings groups.
 * - [Float] G2: floating bars / pills over scrolling content (bottom action bar, progress pill),
 *   inset glass inside a card (text field, icon tile, segmented control).
 * - [Modal] G3: dialogs, popovers, bottom sheets, snackbars, the connection overlay.
 * - [Viewer] GV: chrome over a full-screen photo; always dark, independent of the theme.
 *
 * At most three blurred layers may be stacked on one screen. Glass nested inside glass does not
 * blur again — it is drawn as a translucent layer over its parent (see `Modifier.glass`).
 */
enum class GlassLevel { Card, Float, Modal, Viewer }

/** How glass renders. [Solid] = no backdrop blur, near-opaque fill (fallback / tests / perf). */
enum class GlassRenderMode { Blur, Solid }

/** Colour of every glass highlight (edge light, sheen, inner highlight); alpha comes from the token. */
val GlassHighlight: Color = Color.White

/** One drop shadow layer; [color] includes its alpha. */
@Immutable
data class GlassShadowToken(val offsetY: Dp, val blur: Dp, val color: Color)

/**
 * Visual tokens of one glass level in one theme. The "liquid glass" look is the sum of six parts
 * (audit §2-9(c) 1–6); every value and the reason for it is documented in
 * `docs/glass-material-notes.md` for on-device tuning.
 *
 * @param fill tint drawn over the blurred backdrop (alpha included).
 * @param solidFill near-opaque fill used when blur is not active.
 * @param rimTop / [rimBottom] alpha of the white edge light at the top-start corner → middle.
 * @param rimShade dark edge at the bottom-end corner (alpha included) — the "bi-directional" rim.
 * @param rimWidth edge-light stroke width.
 * @param sheen alpha of the white highlight that fades vertically to transparent at 55 % of the surface height.
 * @param innerHighlight bright band along the top inner edge (alpha included).
 * @param innerShadow dark band along the bottom inner edge (alpha included).
 * @param bandHeight height over which the inner bands fade out.
 * @param noise Haze `noiseFactor` (grain on the blurred backdrop; 0 = off).
 * @param ambientShadow large, soft, low-alpha shadow (elevation).
 * @param keyShadow small, close, slightly darker shadow (contact).
 */
@Immutable
data class GlassToken(
    val blurRadius: Dp,
    val fill: Color,
    val solidFill: Color,
    val rimTop: Float,
    val rimBottom: Float,
    val rimShade: Color,
    val rimWidth: Dp,
    val sheen: Float,
    val innerHighlight: Color,
    val innerShadow: Color,
    val bandHeight: Dp,
    val noise: Float,
    val ambientShadow: GlassShadowToken,
    val keyShadow: GlassShadowToken,
)

object GlassTokens {
    private val LightShadow = Color(0xFF403054)
    private val White = Color.White
    private val Black = Color.Black

    val LightCard = GlassToken(
        blurRadius = 20.dp,
        fill = Color(0xFFFFFCFF).copy(alpha = 0.53f),
        solidFill = Color(0xFFF8F5FC).copy(alpha = 0.95f),
        rimTop = 0.95f, rimBottom = 0.30f, rimShade = LightShadow.copy(alpha = 0.08f), rimWidth = 1.5.dp,
        sheen = 0.15f,
        innerHighlight = White.copy(alpha = 0.70f), innerShadow = LightShadow.copy(alpha = 0.05f), bandHeight = 6.dp,
        noise = 0.04f,
        ambientShadow = GlassShadowToken(8.dp, 24.dp, LightShadow.copy(alpha = 0.09f)),
        keyShadow = GlassShadowToken(1.dp, 4.dp, LightShadow.copy(alpha = 0.08f)),
    )
    val LightFloat = GlassToken(
        blurRadius = 28.dp,
        fill = Color(0xFFFAF8FE).copy(alpha = 0.74f),
        solidFill = Color(0xFFF8F6FD).copy(alpha = 0.97f),
        rimTop = 0.95f, rimBottom = 0.36f, rimShade = LightShadow.copy(alpha = 0.10f), rimWidth = 1.5.dp,
        sheen = 0.11f,
        innerHighlight = White.copy(alpha = 0.80f), innerShadow = LightShadow.copy(alpha = 0.06f), bandHeight = 6.dp,
        noise = 0.05f,
        ambientShadow = GlassShadowToken(10.dp, 28.dp, LightShadow.copy(alpha = 0.14f)),
        keyShadow = GlassShadowToken(2.dp, 6.dp, LightShadow.copy(alpha = 0.10f)),
    )
    val LightModal = GlassToken(
        blurRadius = 32.dp,
        fill = Color(0xFFFFFDFF).copy(alpha = 0.89f),
        solidFill = Color(0xFFFEFCFF).copy(alpha = 0.985f),
        rimTop = 1.0f, rimBottom = 0.42f, rimShade = LightShadow.copy(alpha = 0.10f), rimWidth = 1.5.dp,
        sheen = 0.09f,
        innerHighlight = White.copy(alpha = 0.85f), innerShadow = LightShadow.copy(alpha = 0.05f), bandHeight = 8.dp,
        noise = 0.05f,
        ambientShadow = GlassShadowToken(16.dp, 40.dp, LightShadow.copy(alpha = 0.20f)),
        keyShadow = GlassShadowToken(3.dp, 8.dp, LightShadow.copy(alpha = 0.12f)),
    )
    val DarkCard = GlassToken(
        blurRadius = 20.dp,
        fill = Color(0xFFDCD3FF).copy(alpha = 0.06f),
        solidFill = Color(0xFF222230).copy(alpha = 0.95f),
        rimTop = 0.34f, rimBottom = 0.08f, rimShade = Black.copy(alpha = 0.30f), rimWidth = 1.5.dp,
        sheen = 0.032f,
        innerHighlight = White.copy(alpha = 0.14f), innerShadow = Black.copy(alpha = 0.22f), bandHeight = 6.dp,
        noise = 0.05f,
        ambientShadow = GlassShadowToken(8.dp, 24.dp, Black.copy(alpha = 0.34f)),
        keyShadow = GlassShadowToken(1.dp, 4.dp, Black.copy(alpha = 0.30f)),
    )
    val DarkFloat = GlassToken(
        blurRadius = 28.dp,
        fill = Color(0xFF252432).copy(alpha = 0.77f),
        solidFill = Color(0xFF242432).copy(alpha = 0.97f),
        rimTop = 0.38f, rimBottom = 0.10f, rimShade = Black.copy(alpha = 0.35f), rimWidth = 1.5.dp,
        sheen = 0.05f,
        innerHighlight = White.copy(alpha = 0.16f), innerShadow = Black.copy(alpha = 0.26f), bandHeight = 6.dp,
        noise = 0.05f,
        ambientShadow = GlassShadowToken(10.dp, 28.dp, Black.copy(alpha = 0.42f)),
        keyShadow = GlassShadowToken(2.dp, 6.dp, Black.copy(alpha = 0.30f)),
    )
    val DarkModal = GlassToken(
        blurRadius = 32.dp,
        fill = Color(0xFF2A2838).copy(alpha = 0.89f),
        solidFill = Color(0xFF2A2838).copy(alpha = 0.985f),
        rimTop = 0.40f, rimBottom = 0.12f, rimShade = Black.copy(alpha = 0.40f), rimWidth = 1.5.dp,
        sheen = 0.055f,
        innerHighlight = White.copy(alpha = 0.18f), innerShadow = Black.copy(alpha = 0.28f), bandHeight = 8.dp,
        noise = 0.05f,
        ambientShadow = GlassShadowToken(16.dp, 40.dp, Black.copy(alpha = 0.55f)),
        keyShadow = GlassShadowToken(3.dp, 8.dp, Black.copy(alpha = 0.30f)),
    )
    val Viewer = GlassToken(
        blurRadius = 24.dp,
        fill = Color(0xFF11131B).copy(alpha = 0.77f),
        solidFill = Color(0xFF11131B).copy(alpha = 0.95f),
        rimTop = 0.34f, rimBottom = 0.10f, rimShade = Black.copy(alpha = 0.30f), rimWidth = 1.5.dp,
        sheen = 0.04f,
        innerHighlight = White.copy(alpha = 0.16f), innerShadow = Black.copy(alpha = 0.24f), bandHeight = 6.dp,
        noise = 0.03f,
        ambientShadow = GlassShadowToken(6.dp, 20.dp, Black.copy(alpha = 0.40f)),
        keyShadow = GlassShadowToken(1.dp, 4.dp, Black.copy(alpha = 0.30f)),
    )

    /** Token for [level] in the light or dark theme ([GlassLevel.Viewer] ignores [dark]). */
    fun of(level: GlassLevel, dark: Boolean): GlassToken = when (level) {
        GlassLevel.Card -> if (dark) DarkCard else LightCard
        GlassLevel.Float -> if (dark) DarkFloat else LightFloat
        GlassLevel.Modal -> if (dark) DarkModal else LightModal
        GlassLevel.Viewer -> Viewer
    }

    /** Scroll edge transition gradient parameters shared across scrolling containers. */
    val scrollEdge: GlassScrollEdgeToken = GlassScrollEdgeToken(
        peakAlpha = 0.68f,
        midAlphaFactor = 0.92f,
        lowAlphaFactor = 0.78f,
    )

    /** Backdrop blur radius applied to the page layer beneath a modal surface. */
    val modalDepth: GlassDepthToken = GlassDepthToken(radius = 6.dp)

    /**
     * Optical refraction / highlight token for [role] in the given theme, or null for
     * [GlassOpticalRole.None]. Dark mode scales [GlassOpticsToken.specular] by `0.75f`;
     * [GlassOpticalRole.ViewerChrome] is always dark and keeps saturation neutral (`1.0f`).
     */
    fun optics(role: GlassOpticalRole, dark: Boolean): GlassOpticsToken? = when (role) {
        GlassOpticalRole.None -> null
        GlassOpticalRole.TopBar -> opticsToken(
            rim = 8.dp, bend = 6.dp, preBlur = 10.dp,
            saturation = 1.10f, fresnel = 0.065f, specular = 0.075f,
            dark = dark, existingRimScale = 0.65f,
        )
        GlassOpticalRole.FloatingBar -> opticsToken(
            rim = 9.dp, bend = 7.dp, preBlur = 12.dp,
            saturation = 1.08f, fresnel = 0.055f, specular = 0.065f,
            dark = dark, existingRimScale = 0.65f,
        )
        GlassOpticalRole.IconButton -> opticsToken(
            rim = 7.dp, bend = 5.dp, preBlur = 8.dp,
            saturation = 1.08f, fresnel = 0.060f, specular = 0.080f,
            dark = dark, existingRimScale = 0.65f,
        )
        GlassOpticalRole.SegmentedThumb -> opticsToken(
            rim = 6.dp, bend = 4.dp, preBlur = 8.dp,
            saturation = 1.06f, fresnel = 0.045f, specular = 0.055f,
            dark = dark, existingRimScale = 0.65f,
        )
        GlassOpticalRole.ViewerChrome -> opticsToken(
            rim = 8.dp, bend = 5.dp, preBlur = 14.dp,
            saturation = 1.00f, fresnel = 0.035f, specular = 0.045f,
            dark = true, existingRimScale = 0.65f,
        )
    }

    private fun opticsToken(
        rim: Dp,
        bend: Dp,
        preBlur: Dp,
        saturation: Float,
        fresnel: Float,
        specular: Float,
        dark: Boolean,
        existingRimScale: Float,
    ): GlassOpticsToken = GlassOpticsToken(
        rim = rim,
        bend = bend,
        preBlur = preBlur,
        saturation = saturation,
        fresnel = fresnel,
        specular = if (dark) specular * 0.75f else specular,
        existingRimScale = existingRimScale,
    )
}

/** Semantic optical role opting a glass surface into API 33+ edge refraction and highlight. */
enum class GlassOpticalRole { None, TopBar, FloatingBar, IconButton, SegmentedThumb, ViewerChrome }

/**
 * Optical lens and highlight parameters for a single glass role.
 *
 * @param rim edge band width where refraction and fresnel ramp in.
 * @param bend maximum inward refraction displacement before geometry clamping.
 * @param preBlur Haze backdrop blur radius used underneath the optical shader.
 * @param saturation local saturation multiplier inside the rim (with highlight protection).
 * @param fresnel edge fresnel intensity.
 * @param specular directional highlight intensity.
 * @param existingRimScale multiplier applied to the existing vector rim while enhanced is active.
 */
@Immutable
data class GlassOpticsToken(
    val rim: Dp,
    val bend: Dp,
    val preBlur: Dp,
    val saturation: Float,
    val fresnel: Float,
    val specular: Float,
    val existingRimScale: Float,
)

/** Scroll edge fade parameters for surfaces floating above scrolling content. */
@Immutable
data class GlassScrollEdgeToken(
    val peakAlpha: Float,
    val midAlphaFactor: Float,
    val lowAlphaFactor: Float,
)

/** Depth blur token applied behind modal overlays. */
@Immutable
data class GlassDepthToken(val radius: Dp)

/**
 * Semantic tint laid over a glass fill (glass buttons, the switch "on" track, the segmented
 * slider, the checkbox) together with the content colour that stays readable on it.
 */
enum class GlassTintRole { Neutral, AccentSoft, Accent, Danger }

/** A tint colour (alpha included, [Color.Transparent] = none) and its text / icon colour. */
@Immutable
data class GlassTint(val tint: Color, val content: Color)

object GlassTints {
    fun of(role: GlassTintRole, colors: AlphaColors): GlassTint {
        val neutral = if (colors.isDark) colors.backdropBase.copy(alpha = 0.30f) else Color.Transparent
        return when (role) {
            GlassTintRole.Neutral -> GlassTint(neutral, colors.textPrimary)
            GlassTintRole.AccentSoft ->
                if (colors.isDark) {
                    GlassTint(tintOver(colors.accentTonalFill.copy(alpha = 0.24f), neutral), colors.textPrimary)
                } else {
                    GlassTint(colors.accent.copy(alpha = 0.14f), colors.onAccentTonalFill)
                }
            GlassTintRole.Accent ->
                if (colors.isDark) GlassTint(colors.accentTonalFill.copy(alpha = 0.46f), colors.textPrimary)
                else GlassTint(colors.accent.copy(alpha = 0.30f), colors.onAccentTonalFill)
            GlassTintRole.Danger ->
                if (colors.isDark) GlassTint(colors.dangerGlassTint.copy(alpha = 0.46f), colors.onDangerGlassTint)
                else GlassTint(colors.danger.copy(alpha = 0.18f), colors.onDangerGlassTint)
        }
    }
}

/** Accent fills and their contrasting glyphs for selection controls. */
object GlassControlColors {
    /** "On" switch track, checked checkbox. */
    fun accentFill(colors: AlphaColors): Color = colors.accent

    /** Glyph / thumb colour drawn on [accentFill]. */
    fun glyph(colors: AlphaColors): Color = colors.onAccentFill
}

/**
 * Whether a glass surface actually blurs: only in [GlassRenderMode.Blur] and only when a backdrop
 * source is reachable in the same Compose tree. Otherwise it falls back to [GlassToken.solidFill].
 */
fun glassBlurActive(mode: GlassRenderMode, hasBackdrop: Boolean): Boolean =
    mode == GlassRenderMode.Blur && hasBackdrop

/** The fill a surface paints for its current render state (pure, for tests and custom drawing). */
fun GlassToken.resolvedFill(blurActive: Boolean): Color = if (blurActive) fill else solidFill

/**
 * Source-over of two **translucent** colours into one translucent colour (non-premultiplied):
 * drawing the result once looks the same as drawing [bottom] then [top]. Used to fold a semantic
 * [GlassTint] into the level fill so Haze can keep its single-pass noise + tint shader.
 */
fun tintOver(top: Color, bottom: Color): Color {
    val a = top.alpha + bottom.alpha * (1f - top.alpha)
    if (a <= 0f) return Color.Transparent
    fun ch(t: Float, b: Float) = ((t * top.alpha + b * bottom.alpha * (1f - top.alpha)) / a).coerceIn(0f, 1f)
    return Color(ch(top.red, bottom.red), ch(top.green, bottom.green), ch(top.blue, bottom.blue), a.coerceIn(0f, 1f))
}
