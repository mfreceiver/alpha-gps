package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.indication
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.m0_button_loading
import com.sasch.cameragps.sharednew.ui.components.motion.glassPressFeedback
import com.sasch.cameragps.sharednew.ui.components.motion.motionPress
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaSpacing
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.GlassHighlight
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassTintRole
import com.sasch.cameragps.sharednew.ui.theme.GlassTints
import com.sasch.cameragps.sharednew.ui.theme.primaryGradientTop
import kotlin.math.round
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

/**
 * Role of an operation capsule (design page 7, "按钮规则表"):
 * - [Primary]: the one main action of a screen (下载 / 照片传输 / 添加相机 / 搜索相机), icon + text,
 *   at the bottom; the confirm button of a dialog.
 * - [Secondary]: pale glass capsule — the cancel / left button of a dialog.
 * - [Tonal]: secondary operations in a card (连接 / 配对 / 重新读取 / 去授权).
 * - [Danger]: filled red — confirm of a destructive dialog (移除 / 断开 / 删除).
 * - [DangerOutlined]: red outline — the destructive entry point on a page (移除相机).
 * - [GlassPrimary]: the primary action floating over photos or the photo grid (下载 N 张 / 下载).
 *   Kept for existing call sites; it is exactly `Primary` with `glass = true`.
 *
 * Every role also has a **glass variant** (`CapsuleButton(glass = true)`, N12): a frosted capsule
 * ([Modifier.glass], level [GlassLevel.Float] or [GlassLevel.Viewer]) tinted with the role's
 * tint — accent for Primary, danger for Danger / DangerOutlined, a faint accent cast for
 * Tonal, untinted for Secondary. Glass labels use the tint's high-contrast content colour.
 */
enum class CapsuleRole { Primary, Secondary, Tonal, Danger, DangerOutlined, GlassPrimary }

/**
 * Height / padding of a capsule — **never** the text size (the label is always [AlphaType.Label]):
 * 32 dp chip inside a dense row ([Small] — the touch target is still padded to 48 dp), 48 dp
 * (dialogs, inline), 52 dp (bottom action of the device page), 56 dp (screen primary), 68 dp (hero).
 * Filled capsules use a vertical gradient; [raised] primary sizes add a soft accent glow.
 */
enum class CapsuleSize(val height: Dp, val iconSize: Dp, val horizontalPadding: Dp, val raised: Boolean) {
    Small(32.dp, 16.dp, 14.dp, raised = false),
    Regular(48.dp, 20.dp, 20.dp, raised = false),
    Medium(52.dp, 22.dp, 22.dp, raised = true),
    Large(56.dp, 22.dp, 24.dp, raised = true),
    Hero(68.dp, 24.dp, 28.dp, raised = true);

    internal val spinnerSize: Dp get() = iconSize - 2.dp
}

/**
 * Resolved colours of a capsule. [containerTop]/[containerBottom] form a vertical gradient (equal for
 * flat roles; for [glass] both are the translucent tint laid over the frosted base); [rimAlpha] is
 * the white 1 dp rim of opaque capsules (glass draws its own edge light); [glow] is the soft accent
 * shadow of a raised opaque primary (null = none, never black); [border] is the outline of
 * [CapsuleRole.DangerOutlined].
 */
@Immutable
data class CapsuleColors(
    val containerTop: Color,
    val containerBottom: Color,
    val content: Color,
    val rimAlpha: Float,
    val glow: Color?,
    val border: Color?,
    val glass: Boolean = false,
)

/** The glass tint role of [role]'s glass variant. */
fun capsuleGlassTintRole(role: CapsuleRole): GlassTintRole = when (role) {
    CapsuleRole.Primary, CapsuleRole.GlassPrimary -> GlassTintRole.Accent
    CapsuleRole.Danger, CapsuleRole.DangerOutlined -> GlassTintRole.Danger
    CapsuleRole.Tonal -> GlassTintRole.AccentSoft
    CapsuleRole.Secondary -> GlassTintRole.Neutral
}

/**
 * Pure colour resolution for [role] (design `lib3.primary_btn` / `pill_btn` / `tonal_btn`).
 * [raised] adds the primary accent glow (operation buttons ≥ 52 dp, not dialog
 * capsules); [glass] resolves the glass variant ([CapsuleRole.GlassPrimary] is always glass).
 */
fun capsuleColors(
    role: CapsuleRole,
    enabled: Boolean,
    colors: AlphaColors,
    raised: Boolean = false,
    glass: Boolean = false,
    glassLevel: GlassLevel = GlassLevel.Float,
): CapsuleColors {
    val isGlass = glass || role == CapsuleRole.GlassPrimary
    val onViewer = isGlass && glassLevel == GlassLevel.Viewer
    if (!enabled) {
        // Keep the dark GV fill as the backdrop for the muted photo label and icon.
        val fill = if (onViewer) Color.Transparent else colors.textPrimary.copy(alpha = 0.12f)
        return CapsuleColors(
            containerTop = fill,
            containerBottom = fill,
            content = if (onViewer) colors.onPhotoMuted else colors.textMuted,
            rimAlpha = 0f,
            glow = null,
            border = null,
            glass = isGlass,
        )
    }
    if (isGlass) {
        val t = GlassTints.of(capsuleGlassTintRole(role), if (onViewer) DarkAlphaColors else colors)
        return CapsuleColors(t.tint, t.tint, if (onViewer) colors.onPhoto else t.content, 0f, null, null, glass = true)
    }
    return when (role) {
        CapsuleRole.Primary, CapsuleRole.GlassPrimary -> CapsuleColors(
            containerTop = primaryGradientTop(colors.isDark),
            containerBottom = colors.accent,
            content = colors.onAccentFill,
            rimAlpha = if (raised) (if (colors.isDark) 0.5f else 0.35f) else 0.3f,
            // Soft accent glow only — the old dark (black 50 %) ring of Large / Hero is gone.
            glow = if (raised) colors.accent.copy(alpha = if (colors.isDark) 0.18f else 0.24f) else null,
            border = null,
        )
        CapsuleRole.Secondary -> {
            val fill = colors.textPrimary.copy(alpha = if (colors.isDark) 0.13f else 0.07f)
            CapsuleColors(
                interpolateCapsuleSrgb(fill, GlassHighlight.copy(alpha = fill.alpha), 0.20f), fill, colors.textPrimary,
                if (colors.isDark) 0.35f else 0.7f, null, null,
            )
        }
        CapsuleRole.Tonal -> CapsuleColors(
            interpolateCapsuleSrgb(colors.accentTonalFill, GlassHighlight, if (colors.isDark) 0.25f else 0.16f),
            colors.accentTonalFill, colors.onAccentTonalFill, if (colors.isDark) 0.5f else 0.35f, null, null,
        )
        CapsuleRole.Danger -> CapsuleColors(
            interpolateCapsuleSrgb(colors.danger, GlassHighlight, if (colors.isDark) 0.25f else 0.16f),
            colors.danger, colors.onDangerFill, if (colors.isDark) 0.5f else 0.35f, null, null,
        )
        CapsuleRole.DangerOutlined -> CapsuleColors(
            Color.Transparent, Color.Transparent, colors.danger, 0f, null, colors.danger,
        )
    }
}

/** Interpolate encoded sRGB channels, including alpha for the translucent Secondary fill. */
internal fun interpolateCapsuleSrgb(top: Color, bottom: Color, fraction: Float): Color {
    val start = top.convert(ColorSpaces.Srgb)
    val end = bottom.convert(ColorSpaces.Srgb)
    fun interpolate(a: Float, b: Float): Int {
        val first = (a * 255).roundToInt()
        val last = (b * 255).roundToInt()
        return round(first + (last - first) * fraction).toInt()
    }
    return Color(
        red = interpolate(start.red, end.red),
        green = interpolate(start.green, end.green),
        blue = interpolate(start.blue, end.blue),
        alpha = interpolate(start.alpha, end.alpha),
    )
}

private fun Modifier.capsuleFill(top: Color, bottom: Color): Modifier {
    if (top == bottom) return background(bottom)
    return drawWithCache {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width <= 0 || height <= 0) return@drawWithCache onDrawBehind { }
        // Cache one sRGB sample per pixel row so the destination surface cannot change the
        // interpolation. Only a single column is stored, then stretched across the capsule.
        val ramp = ImageBitmap(1, height, colorSpace = ColorSpaces.Srgb)
        val canvas = Canvas(ramp)
        val paint = Paint().apply { isAntiAlias = false }
        for (row in 0 until height) {
            paint.color = interpolateCapsuleSrgb(top, bottom, (row + 0.5f) / height)
            canvas.drawRect(Rect(0f, row.toFloat(), 1f, row + 1f), paint)
        }
        onDrawBehind {
            drawImage(ramp, dstSize = IntSize(width, height), filterQuality = FilterQuality.None)
        }
    }
}

private object LoadingIcon

/**
 * Operation capsule button (≥ 48 dp touch). Text is required — icon-only actions use
 * [GlassIconButton]. [loading] keeps the label, swaps the icon for a spinner and ignores clicks;
 * TalkBack hears the loading state. The label wraps rather than truncating, so a large font keeps
 * the whole action; a caller that needs a single line passes [maxLines] = 1.
 */
@Composable
fun CapsuleButton(
    text: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    role: CapsuleRole = CapsuleRole.Primary,
    size: CapsuleSize = CapsuleSize.Regular,
    icon: Painter? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    glass: Boolean = false,
    glassLevel: GlassLevel = GlassLevel.Float,
    maxLines: Int = Int.MAX_VALUE,
    verticalPadding: Dp = 0.dp,
) {
    val alpha = AlphaTheme.colors
    val raised = (role == CapsuleRole.Primary || role == CapsuleRole.GlassPrimary) && size.raised
    val c = capsuleColors(role, enabled, alpha, raised, glass, glassLevel)
    val shape = AlphaShapes.capsule
    val interaction = remember { MutableInteractionSource() }
    val clickable = onClick != null && enabled && !loading
    val fill = remember(c.containerTop, c.containerBottom) {
        Modifier.capsuleFill(c.containerTop, c.containerBottom)
    }
    val loadingLabel = stringResource(Res.string.m0_button_loading)
    val glowModifier = c.glow?.let {
        Modifier.dropShadow(shape, Shadow(radius = 14.dp, color = it, offset = DpOffset(0.dp, 4.dp)))
    } ?: Modifier
    val borderModifier = when {
        c.border != null -> Modifier.border(1.dp, c.border, shape)
        c.rimAlpha > 0f -> Modifier.border(1.dp, GlassHighlight.copy(alpha = c.rimAlpha), shape)
        else -> Modifier
    }
    Row(
        modifier = modifier
            // A chip keeps a 48 dp touch target around its 32 dp capsule.
            .then(if (size == CapsuleSize.Small) Modifier.minimumInteractiveComponentSize() else Modifier)
            .defaultMinSize(minWidth = size.height, minHeight = size.height)
            .then(if (onClick == null) Modifier else Modifier.clickable(
                interactionSource = interaction,
                indication = null,
                enabled = clickable,
                role = Role.Button,
                onClick = onClick,
            ))
            .then(if (loading) Modifier.semantics { stateDescription = loadingLabel } else Modifier)
            .motionPress(interaction, clickable)
            .then(glowModifier)
            // Glass variant: frosted base (blur when a backdrop is reachable, else the near-solid
            // fallback) with the role tint folded into the fill; opaque roles paint their gradient.
            .then(
                if (c.glass) {
                    Modifier.glass(glassLevel, shape, tint = c.containerBottom)
                } else {
                    Modifier.clip(shape).then(fill)
                },
            )
            .then(borderModifier)
            .glassPressFeedback(interaction, clickable, viewer = glassLevel == GlassLevel.Viewer)
            .then(if (onClick != null) Modifier.indication(interaction, ripple(color = c.content)) else Modifier)
            .padding(horizontal = size.horizontalPadding, vertical = verticalPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val iconMotion = Modifier.motionReplacement(if (loading) LoadingIcon else icon)
        if (loading) {
            GlassProgressCircle(
                modifier = iconMotion.size(size.spinnerSize),
                color = c.content,
            )
            Spacer(Modifier.width(AlphaSpacing.capsuleIconGap))
        } else if (icon != null) {
            // Decorative: the label already names the action.
            Image(
                painter = icon,
                contentDescription = null,
                modifier = iconMotion.size(size.iconSize),
                colorFilter = ColorFilter.tint(c.content),
            )
            Spacer(Modifier.width(AlphaSpacing.capsuleIconGap))
        }
        Text(
            text = text,
            style = AlphaType.Label,
            color = c.content,
            modifier = Modifier.motionReplacement(text),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            // A wrapped label fills the available width; keep its lines centred in the capsule.
            textAlign = TextAlign.Center,
        )
    }
}
