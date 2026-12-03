package com.sasch.cameragps.sharednew.ui.components.page

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.back
import com.sasch.cameragps.sharednew.ui.components.ScreenContent
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassScrollingScaffold
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * Glass page of the secondary screens (settings, help, about, licenses, privacy, logs): a
 * [GlassBackground] root, a [GlassTopBar] with a back [GlassIconButton], the title and optional
 * [actions], and the content below. Both the bar and the content are limited to the readable width
 * on near-square / landscape windows ([ScreenContent]).
 *
 * Pass [collapsedState] from the actual scroll source, or use the content's
 * [isScrolledUnderTopBar] for [scrolled]. The expanded bar is transparent.
 *
 * Apply the padding received by [content] inside its scrollable area so the first item starts
 * below the bar and can scroll behind it. The page lives inside [GlassBackground], so overlays (`GlassSnackbarHost`, `CapsuleDialog` …)
 * can be placed anywhere in it. The overload with an overlay slot also accepts overlays alongside the page content.
 */
@Composable
fun GlassPageScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    scrolled: Boolean = false,
    titleModifier: Modifier = Modifier,
    collapsedState: State<Boolean>? = null,
    content: @Composable (PaddingValues) -> Unit,
) = GlassPageScaffold(
    title, onBackClick, modifier, actions, scrolled, overlay = {},
    titleModifier = titleModifier, collapsedState = collapsedState, content = content,
)

@Composable
fun GlassPageScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    scrolled: Boolean = false,
    overlay: @Composable () -> Unit,
    titleModifier: Modifier = Modifier,
    collapsedState: State<Boolean>? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val toolbarState = collapsedState ?: rememberUpdatedState(scrolled)
    GlassBackground(modifier = modifier) {
        GlassScrollingScaffold(
            topBar = {
                ScreenContent {
                    GlassTopBar(
                        title = title,
                        navigationIcon = {
                            GlassIconButton(
                                icon = painterResource(Res.drawable.arrow_back_24px),
                                contentDescription = stringResource(Res.string.back),
                                onClick = onBackClick,
                            )
                        },
                        actions = actions,
                        titleModifier = titleModifier,
                        collapsedState = toolbarState,
                    )
                }
            },
        ) { padding ->
            ScreenContent { content(padding) }
        }
        overlay()
    }
}
