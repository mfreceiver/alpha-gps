package com.sasch.cameragps.sharednew.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.ActivityIndicator
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.abs

@Composable
fun TransmissionDot(
    isRunning: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = if (isRunning) AlphaTheme.colors.success else AlphaTheme.colors.danger
    ActivityIndicator(modifier.size(12.dp), active = isRunning) { dotBounds, phase ->
        Box(dotBounds, contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(if (isRunning) 10.dp else 8.dp)
                    .graphicsLayer {
                        val cycle = phase?.value ?: 0f
                        val pulse = 1f - abs(cycle * 2f - 1f)
                        val scale = 1f + (MotionTokens.ActivityPeakScale - 1f) * pulse
                        scaleX = scale
                        scaleY = scale
                    }
                    .background(color, CircleShape),
            )
        }
    }
}
