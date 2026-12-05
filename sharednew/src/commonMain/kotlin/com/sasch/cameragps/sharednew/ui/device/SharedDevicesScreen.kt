package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.ScreenContent
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.rememberTopBarCollapsed
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens

/** Enters the device list from the start side when the return has no title flight. */
@Composable
fun DeviceListPageEnter(
    animate: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shiftFromStart = if (LocalLayoutDirection.current == LayoutDirection.Ltr) {
        -MotionTokens.AnchorShift
    } else {
        MotionTokens.AnchorShift
    }
    MotionEnter(animate, modifier, shiftX = shiftFromStart, shiftY = 0.dp, content = content)
}

/**
 * Device list scaffold: transparent over the app's GlassBackground (design v3), with a
 * [GlassTopBar] (left-aligned title, [topBarActions] as glass icon buttons on the right).
 */
@Composable
fun SharedDevicesScreen(
    title: String,
    topBarActions: @Composable () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    listState: LazyListState? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = snackbarHost,
        topBar = {
            ScreenContent {
                GlassTopBar(
                    title = title,
                    actions = { topBarActions() },
                    collapsedState = listState?.let { rememberTopBarCollapsed(it) },
                    // The list starts below the bar instead of scrolling under it.
                    scrollEdge = false,
                )
            }
        },
    ) { innerPadding ->
        ScreenContent(modifier = Modifier.padding(innerPadding)) {
            content(innerPadding)
        }
    }
}
