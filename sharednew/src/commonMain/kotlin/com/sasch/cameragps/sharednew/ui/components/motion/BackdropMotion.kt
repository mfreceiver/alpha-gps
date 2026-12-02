package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.MotionDurationScale

val LocalBackdropClock = compositionLocalOf<BackdropClock?> { null }
val LocalBackdropPhase = compositionLocalOf<State<Double>?> { null }

@Composable
fun ProvideBackdropMotion(clock: BackdropClock?, content: @Composable () -> Unit) {
    if (clock != null) {
        val durationScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
        val readScale: () -> Float = remember(clock, durationScale) {
            if (durationScale == null) clock.scaleFactor else ({ durationScale.scaleFactor })
        }
        LaunchedEffect(clock, readScale) {
            // Observe only the zero boundary so a stopped clock can wake without polling frames.
            snapshotFlow { readScale() > 0f }.collect { allowed ->
                clock.allow(BackdropClock.AnimatorScalePermission, allowed)
            }
        }
        val running = clock.playback.value.running
        LaunchedEffect(clock, running, clock.stopGeneration, readScale) {
            if (running) clock.runLoop(readScale)
        }
    }
    CompositionLocalProvider(
        LocalBackdropClock provides clock,
        LocalBackdropPhase provides clock?.phase,
        content = content,
    )
}

@Composable
fun BackdropPause(reason: String) {
    val clock = LocalBackdropClock.current ?: return
    DisposableEffect(clock, reason) {
        clock.pause(reason)
        onDispose { clock.resume(reason) }
    }
}
