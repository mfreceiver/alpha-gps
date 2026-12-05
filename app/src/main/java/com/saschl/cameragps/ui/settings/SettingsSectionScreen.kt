package com.saschl.cameragps.ui.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneBodySettle
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen

internal val LocalSettingsSectionSceneKey = compositionLocalOf<SceneKey?> { null }

@Composable
internal fun SettingsSectionScreen(
    title: String,
    onBackClick: () -> Unit,
    sceneKey: SceneKey? = LocalSettingsSectionSceneKey.current,
    content: @Composable () -> Unit,
) {
    val scrollState = rememberScrollState()
    val scrolled = scrollState.isScrolledUnderTopBar
    val endpoint = rememberSceneTitleEndpoint(sceneKey, title, enabled = !scrolled)
    SharedSettingsScreen(
        title = title,
        onBackClick = onBackClick,
        scrolled = scrolled,
        titleModifier = Modifier.sceneTitleEndpoint(endpoint),
        titleOnTextLayout = endpoint?.onTextLayout,
    ) { paddingValues ->
        SharedSettingsColumn(
            modifier = Modifier.fillMaxSize().sceneBodySettle(sceneKey, entering = true),
            contentPadding = paddingValues,
            state = scrollState,
        ) {
            content()
        }
    }
}
