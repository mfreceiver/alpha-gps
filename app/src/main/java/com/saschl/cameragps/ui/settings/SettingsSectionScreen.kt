package com.saschl.cameragps.ui.settings

import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen

@Composable
internal fun SettingsSectionScreen(
    title: String,
    onBackClick: () -> Unit,
    snackbar: GlassSnackbarHostState? = null,
    content: @Composable () -> Unit,
) {
    val scrollState = rememberScrollState()
    SharedSettingsScreen(
        title = title,
        onBackClick = onBackClick,
        scrolled = scrollState.isScrolledUnderTopBar,
        snackbar = snackbar,
    ) { paddingValues ->
        SharedSettingsColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = paddingValues,
            state = scrollState,
        ) {
            content()
        }
    }
}
