package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType

/**
 * Semantic tone of a status (dot, icon, short status word). [Accent] is the secondary teal accent
 * for informational data (not a state).
 */
enum class StatusTone { Neutral, Active, Success, Warning, Error, Accent }

/**
 * Pure tone → colour role. [forText] true = words (≥ 4.5:1: warning uses `warningText`); false =
 * icons / dots (≥ 3:1: warning uses `warningIcon`).
 */
fun statusToneColor(tone: StatusTone, colors: AlphaColors, forText: Boolean = true): Color = when (tone) {
    StatusTone.Neutral -> colors.textSecondary
    StatusTone.Active -> colors.accent
    StatusTone.Success -> colors.success
    StatusTone.Warning -> if (forText) colors.warningText else colors.warningIcon
    StatusTone.Error -> colors.danger
    StatusTone.Accent -> colors.accentTeal
}

/**
 * Tint of a status icon (N11): the icon / non-text colour of the semantic tone ([StatusTone.Warning]
 * → `warningIcon`, ≥ 3:1 on glass); [StatusTone.Neutral] stays textSecondary.
 */
fun statusIconColor(tone: StatusTone, colors: AlphaColors): Color = statusToneColor(tone, colors, forText = false)

/**
 * Pure colour of a [StatusItem]'s value text (N11): its own [StatusItem.valueTone] if set, else
 * [StatusItem.tone]; Neutral values read in textPrimary.
 */
fun statusValueColor(item: StatusItem, colors: AlphaColors): Color {
    val tone = item.valueTone ?: item.tone
    return if (tone == StatusTone.Neutral) colors.textPrimary else statusToneColor(tone, colors, forText = true)
}

/** Pure colour of a [StatusItem]'s icon (N11): [StatusItem.iconTone] if set, else [StatusItem.tone]. */
fun statusItemIconColor(item: StatusItem, colors: AlphaColors): Color = statusIconColor(item.iconTone ?: item.tone, colors)

/**
 * Status dot: 9 dp, with a 22 % halo for [StatusTone.Success] only (design `lib3.dot`). Decorative:
 * the adjacent text carries the state.
 */
@Composable
fun StatusDot(tone: StatusTone, modifier: Modifier = Modifier) {
    val color = statusToneColor(tone, AlphaTheme.colors, forText = false)
    val halo = tone == StatusTone.Success
    Canvas(modifier.size(16.dp)) {
        val r = 4.5.dp.toPx()
        if (halo) drawCircle(color.copy(alpha = 0.22f), radius = r + 3.5.dp.toPx())
        drawCircle(color, radius = r)
    }
}

/**
 * Headline status line: dot + title (+ optional supporting line), e.g. "● GPS 已定位 / 31.23° N …".
 * Read as one node by TalkBack. [compact] shows a single caption and adds no semantics of its own,
 * so a clickable parent (a device card) still reads the caption together with its own text; the
 * replacement motion is left to the caller so updates within the same status can stay instant.
 * [supportingText] belongs to the headline form only.
 */
@Composable
fun StatusLine(
    title: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    compact: Boolean = false,
) {
    require(!compact || supportingText == null) { "a compact StatusLine has no supporting line" }
    Row(
        // A child that merges is a boundary for its parent's merge, so compact stays out of it.
        modifier = if (compact) modifier else modifier.semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(tone)
        Spacer(Modifier.width(if (compact) 4.dp else 8.dp))
        if (compact) {
            Text(
                title,
                modifier = Modifier.weight(1f, fill = false),
                style = AlphaType.Caption,
                color = statusToneColor(tone, AlphaTheme.colors, forText = true),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    modifier = Modifier.motionReplacement(title),
                    style = AlphaType.Heading,
                    color = AlphaTheme.colors.textPrimary,
                )
                if (supportingText != null) {
                    Text(
                        supportingText,
                        modifier = Modifier.motionReplacement(supportingText),
                        style = AlphaType.Caption,
                        color = AlphaTheme.colors.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * One cell of a [StatusRow]: optional icon, the changing [value], and a **fixed** item name
 * [label] (已写入 / 失败 / 最近 …). [tone] is the semantic tone of the item; [valueTone] and
 * [iconTone] override it for the value text and the icon separately (N11) — e.g. a "tinted metric"
 * keeps a neutral value (`valueTone = Neutral`) under a green icon. null = follow [tone].
 */
@Immutable
data class StatusItem(
    val label: String,
    val value: String,
    val icon: Painter? = null,
    val tone: StatusTone = StatusTone.Neutral,
    val iconTone: StatusTone? = null,
    val valueTone: StatusTone? = null,
)

/**
 * Status row: equal-width inset cells (normally three) — icon / value / fixed item name. Each cell
 * is announced as "label: value". No dividers between cells. Value and label wrap to at most two
 * lines (narrow screens, large font scale) before they ellipsize.
 */
@Composable
fun StatusRow(items: List<StatusItem>, modifier: Modifier = Modifier) {
    val colors = AlphaTheme.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEach { item ->
            val valueColor = statusValueColor(item, colors)
            GlassInsetBlock(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 72.dp)
                    .clearAndSetSemantics { contentDescription = "${item.label}: ${item.value}" },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (item.icon != null) {
                        Image(
                            item.icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            colorFilter = ColorFilter.tint(statusItemIconColor(item, colors)),
                        )
                    }
                    Text(
                        item.value,
                        style = AlphaType.Label,
                        color = valueColor,
                        textAlign = TextAlign.Center,
                        // Two lines so a large font scale wraps instead of cutting the value.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        item.label,
                        style = AlphaType.Caption,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
