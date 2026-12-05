package com.sasch.cameragps.sharednew.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.keyboard_arrow_right_24px
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSwitch
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKind
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import org.jetbrains.compose.resources.painterResource

/**
 * A settings group: one G1 glass card with a title and its rows. Rows are separated by space, never
 * by dividers (design v3).
 */
@Composable
fun SharedSettingsCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = AlphaType.Heading,
            color = AlphaTheme.colors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

/**
 * A titled group of the settings overview: a small section label (Caption, secondary colour, a
 * heading for screen readers) above one G1 glass card holding the group's rows. Rows are separated by
 * space, never by dividers.
 */
@Composable
fun SharedSettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = AlphaType.Caption,
            color = AlphaTheme.colors.textSecondary,
            modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() },
        )
        GlassCard(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * A labelled toggle row (title + optional description + [GlassSwitch]) for use inside a settings card.
 * Without [trailing] the whole row is one ≥ 48 dp switch target whose merged node reads the title
 * and the description once, exactly as they are written.
 */
@Composable
fun SharedToggleRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val rowModifier = if (trailing == null) {
        // toggleable merges the row: the texts below are the node's own text. A joined
        // contentDescription on top of them made screen readers announce everything twice.
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        )
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = AlphaDimens.minTouchTarget)
            .then(rowModifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = AlphaType.Label,
                color = AlphaTheme.colors.textPrimary,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = AlphaType.Caption,
                    color = AlphaTheme.colors.textSecondary,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        if (trailing != null) {
            trailing()
        } else {
            // The row handles the click; the switch only reflects state.
            GlassSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

/**
 * A tappable settings row that opens a sub-page or a picker: one glass row (radius 24, ≥ 72 dp)
 * with title, optional [description] / current [value] and a trailing chevron.
 * [sceneTitleMinTop] is the bottom of the overlaid top bar in root pixels, when this row can scroll
 * behind it. The row stays clickable when its title cannot participate in a handoff.
 */
@Composable
fun SharedSettingsNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    value: String? = null,
    sceneKey: Any? = null,
    sceneTitleMinTop: (() -> Float)? = null,
    sceneFallback: FallbackMotion = FallbackMotion.PushSlide,
) {
    val secondary = value ?: description
    val endpoint = rememberSceneTitleEndpoint(sceneKey, title)
    val host = LocalSceneTransitionHost.current
    val titleTop = if (endpoint != null && sceneTitleMinTop != null) {
        remember(endpoint) { mutableFloatStateOf(Float.NEGATIVE_INFINITY) }
    } else null
    val endpointModifier = Modifier.sceneTitleEndpoint(endpoint)
    val titleModifier = if (titleTop != null && sceneTitleMinTop != null) {
        endpointModifier.onGloballyPositioned { coordinates ->
            titleTop.floatValue = coordinates.positionInRoot().y
            if (titleTop.floatValue < sceneTitleMinTop()) {
                val flight = host?.active?.value
                val request = host?.pending?.value
                if ((flight?.kind == SceneKind.Title && flight.key == sceneKey && flight.returning) ||
                    (request?.kind == SceneKind.Title && request.key == sceneKey && request.returning)
                ) {
                    host.cancel(sceneKey)
                }
            }
        }
    } else endpointModifier
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = AlphaShapes.row,
        onClick = {
            if (sceneKey != null && host != null) {
                val flight = host.active.value
                val request = host.pending.value
                val reversing = (flight?.kind == SceneKind.Title && flight.key == sceneKey && flight.returning) ||
                    (request?.kind == SceneKind.Title && request.key == sceneKey && request.returning)
                // Keep the reverse scene until navigation snaps to and installs the new page.
                val visible = titleTop == null || sceneTitleMinTop == null || titleTop.floatValue >= sceneTitleMinTop()
                if (!reversing && visible) host.captureTitle(sceneKey, fallback = sceneFallback)
            }
            onClick()
        },
        contentPadding = PaddingValues(horizontal = AlphaDimens.cardPadding, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = AlphaDimens.rowMinHeight - 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = AlphaType.Label,
                    color = AlphaTheme.colors.textPrimary,
                    modifier = titleModifier,
                    onTextLayout = endpoint?.onTextLayout,
                )
                if (!secondary.isNullOrBlank()) {
                    Text(
                        text = secondary,
                        style = AlphaType.Caption,
                        color = AlphaTheme.colors.textSecondary,
                        modifier = Modifier.motionReplacement(value),
                    )
                }
            }
            Icon(
                painter = painterResource(Res.drawable.keyboard_arrow_right_24px),
                contentDescription = null,
                tint = AlphaTheme.colors.textSecondary,
            )
        }
    }
}
