package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.ScreenContent
import com.sasch.cameragps.sharednew.ui.components.glass.GlassScrollingScaffold
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.rememberTopBarCollapsed

/**
 * Device list scaffold: transparent over the app's GlassBackground (design v3), with a
 * [GlassTopBar] (left-aligned title, [topBarActions] as glass icon buttons on the right).
 *
 * Keeps [GlassScrollingScaffold] mounted in both modes so flipping [scrollUnderTopBar] never
 * disposes the body subtree (e.g. `ScanForDevicesMenu` and its activity result launcher).
 */
@Composable
fun SharedDevicesScreen(
    title: String,
    topBarActions: @Composable () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    listState: LazyListState? = null,
    scrollUnderTopBar: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    val direction = LocalLayoutDirection.current
    GlassScrollingScaffold(
        contentIsBackdropSource = scrollUnderTopBar,
        snackbarHost = snackbarHost,
        topBar = {
            ScreenContent {
                GlassTopBar(
                    title = title,
                    actions = { topBarActions() },
                    collapsedState = listState?.let { rememberTopBarCollapsed(it) },
                    scrollEdge = scrollUnderTopBar,
                )
            }
        },
    ) { innerPadding ->
        val bodyPadding = if (scrollUnderTopBar) {
            PaddingValues(
                start = innerPadding.calculateStartPadding(direction),
                top = 0.dp,
                end = innerPadding.calculateEndPadding(direction),
                bottom = innerPadding.calculateBottomPadding(),
            )
        } else {
            innerPadding
        }
        ScreenContent(modifier = Modifier.padding(bodyPadding)) {
            content(innerPadding)
        }
    }
}
