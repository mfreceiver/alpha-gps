package com.sasch.cameragps.sharednew.ui.components.page

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.LocalOverlayPageOwner
import com.sasch.cameragps.sharednew.ui.components.glass.LocalPageDepthEligible
import com.sasch.cameragps.sharednew.ui.components.glass.OverlayPageScope
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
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
 * Glass page of the secondary screens (settings, help, about, licenses, privacy, logs):
 * a [GlassTopBar] with a back [GlassIconButton], the title and optional
 * [actions], and the content below. Both the bar and the content are limited to the readable width
 * on near-square / landscape windows ([ScreenContent]).
 *
 * Pass [collapsedState] from the actual scroll source, or use the content's
 * [isScrolledUnderTopBar] for [scrolled]. The expanded bar is transparent.
 *
 * Apply the padding received by [content] inside its scrollable area so the first item starts
 * below the bar and can scroll behind it. The window [GlassBackground] hosts the page’s overlays,
 * including [snackbar], above the scene layer.
 */
@Composable
fun GlassPageScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    scrolled: Boolean = false,
    collapsedState: State<Boolean>? = null,
    titleEndpoint: SceneTitleEndpoint? = null,
    snackbar: GlassSnackbarHostState? = null,
    snackbarModifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    val toolbarState = collapsedState ?: rememberUpdatedState(scrolled)
    OverlayPageScope {
        val host = LocalGlassOverlayHost.current
        val target = LocalGlassNavigationTarget.current
        val depthOwner = LocalOverlayPageOwner.current ?: remember { Any() }
        DisposableEffect(host, depthOwner, target) {
            if (target) host?.setPageDepthEligible(depthOwner, true)
            onDispose { host?.setPageDepthEligible(depthOwner, false) }
        }
        CompositionLocalProvider(LocalPageDepthEligible provides true) {
            Box(modifier.fillMaxSize()) {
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
                                titleModifier = Modifier.sceneTitleEndpoint(titleEndpoint),
                                titleOnTextLayout = titleEndpoint?.onTextLayout,
                                collapsedState = toolbarState,
                            )
                        }
                    },
                ) { padding ->
                    ScreenContent { content(padding) }
                }
                if (snackbar != null) GlassSnackbarHost(snackbar, snackbarModifier)
            }
        }
    }
}
