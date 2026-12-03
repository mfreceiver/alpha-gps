package com.sasch.cameragps.sharednew.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLayoutResult
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.components.glass.LocalTopBarTitleOnTextLayout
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
    titleModifier: Modifier = Modifier,
    titleOnTextLayout: ((TextLayoutResult) -> Unit)? = null,
    content: @Composable (innerPadding: PaddingValues) -> Unit,
) {
    CompositionLocalProvider(LocalTopBarTitleOnTextLayout provides titleOnTextLayout) {
        GlassPageScaffold(
            title = title,
            onBackClick = onBackClick,
            scrolled = scrolled,
            titleModifier = titleModifier,
        ) { paddingValues ->
            NavigationBackHandler(
                state = rememberNavigationEventState(NavigationEventInfo.None),
                isBackEnabled = true,
                onBackCompleted = { onBackClick() },
            )
            content(paddingValues)
        }
    }
}
