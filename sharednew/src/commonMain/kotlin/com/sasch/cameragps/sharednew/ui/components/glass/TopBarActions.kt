package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.more_horiz_24px
import cameragps.sharednew.generated.resources.top_bar_more
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * One top-bar action, described as data so a [TopBarActions] group can decide which buttons stay on
 * the bar and which move into the More menu.
 */
@Immutable
class TopBarAction(
    /** Also used as the label inside the More menu, so it must read like an action. */
    val contentDescription: String,
    val icon: Painter,
    val enabled: Boolean = true,
    val emphasis: IconEmphasis = IconEmphasis.Standard,
    val onClick: () -> Unit,
)

/**
 * Top-bar actions that keep the bar readable: at most [maxVisible] buttons stand next to the title
 * island, and anything beyond that collapses into a single More button whose menu lists the rest.
 *
 * The bar itself has no way to enumerate a composable action slot, so pages hand their actions here
 * as data. Prefer this over a growing `actions = { … }` row once a page needs more than one button.
 */
@Composable
fun TopBarActions(
    actions: List<TopBarAction>,
    modifier: Modifier = Modifier,
    maxVisible: Int = 2,
) {
    if (actions.isEmpty()) return
    require(maxVisible >= 1) { "maxVisible must leave room for the More button" }
    var expanded by remember { mutableStateOf(false) }
    val anchor = rememberGlassAnchor()
    val visible = if (actions.size <= maxVisible) actions else actions.take(maxVisible - 1)
    val hidden = actions.drop(visible.size)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        visible.forEach { action ->
            GlassIconButton(
                icon = action.icon,
                contentDescription = action.contentDescription,
                onClick = action.onClick,
                enabled = action.enabled,
                emphasis = action.emphasis,
            )
        }
        if (hidden.isNotEmpty()) {
            val moreLabel = stringResource(Res.string.top_bar_more)
            GlassIconButton(
                icon = painterResource(Res.drawable.more_horiz_24px),
                contentDescription = moreLabel,
                onClick = { expanded = true },
                modifier = Modifier.glassAnchor(anchor),
            )
            GlassMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                anchor = anchor,
                items = hidden.map { action ->
                    GlassMenuItem(
                        label = action.contentDescription,
                        onClick = action.onClick,
                        icon = action.icon,
                        enabled = action.enabled,
                    )
                },
                paneTitle = moreLabel,
            )
        }
    }
}
