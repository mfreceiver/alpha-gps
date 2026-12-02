package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens

/** Records the first composition of a page whose branches are owned by the platform host. */
@Composable
fun rememberHostedPageSettled(): Boolean = rememberCompositionSettled()

/** Runs the shared entrance on the committed branch of a platform-hosted page. */
@Composable
fun HostedPageEnter(
    settled: Boolean,
    modifier: Modifier = Modifier,
    shiftFromEnd: Boolean = false,
    shiftY: Dp = MotionTokens.AnchorShift,
    content: @Composable () -> Unit,
) {
    val endShift = when {
        !shiftFromEnd -> 0.dp
        LocalLayoutDirection.current == LayoutDirection.Rtl -> -MotionTokens.AnchorShift
        else -> MotionTokens.AnchorShift
    }
    MotionEnter(settled, modifier, shiftX = endShift, shiftY = shiftY, content = content)
}

/** Applies the shared in-place replacement to content supplied by a platform host. */
@Composable
fun Modifier.hostedContentReplacement(contentKey: Any?): Modifier = motionReplacement(contentKey)
