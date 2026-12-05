package com.sasch.cameragps.sharednew.ui.settings

import com.sasch.cameragps.sharednew.ui.components.motion.SceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold

/**
 * Settings page frame: glass page with back button; system Back also calls [onBackClick].
 * [scrolled]: the content's `isScrolledUnderTopBar` (fades in the top bar's glass).
 */
@Composable
fun SharedSettingsScreen(
    title: String,
    onBackClick: () -> Unit,
    scrolled: Boolean = false,
    titleEndpoint: SceneTitleEndpoint? = null,
    snackbar: GlassSnackbarHostState? = null,
    content: @Composable (innerPadding: PaddingValues) -> Unit,
) {
    GlassPageScaffold(
        title = title,
        onBackClick = onBackClick,
        scrolled = scrolled,
        titleEndpoint = titleEndpoint,
        snackbar = snackbar,
    ) { paddingValues ->
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = { onBackClick() },
        )
        content(paddingValues)
    }
}
