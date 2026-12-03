package com.saschl.cameragps.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.guide_title
import com.sasch.cameragps.sharednew.ui.components.glass.LocalTopBarTitleOnTextLayout
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPause
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneBodySettle
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.help.TroubleshootingGuideContent
import org.jetbrains.compose.resources.stringResource

/** Connection troubleshooting guide page: glass page with the shared step-by-step guide. */
@Composable
fun TroubleshootingScreen(
    onBackClick: () -> Unit,
    topic: GuideTopic? = null,
    sceneKey: Any? = null,
) {
    BackdropPause("troubleshooting")
    val listState = rememberLazyListState()
    val title = stringResource(Res.string.guide_title)
    val scrolled = listState.isScrolledUnderTopBar
    val key = sceneKey.takeIf { topic == null }
    val endpoint = rememberSceneTitleEndpoint(key, title, enabled = !scrolled)
    CompositionLocalProvider(LocalTopBarTitleOnTextLayout provides endpoint?.onTextLayout) {
        GlassPageScaffold(
            title = title,
            onBackClick = onBackClick,
            scrolled = scrolled,
            titleModifier = Modifier.sceneTitleEndpoint(endpoint),
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().sceneBodySettle(key, entering = true)) {
                TroubleshootingGuideContent(innerPadding, listState, topic)
            }
        }
    }
}
