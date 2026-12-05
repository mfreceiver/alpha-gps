package com.sasch.cameragps.sharednew.ui.components.feedback

import androidx.compose.runtime.staticCompositionLocalOf

enum class HapticCue { RemoteAction, Tick }

fun interface AlphaHaptics {
    fun perform(cue: HapticCue)
}

val LocalAlphaHaptics = staticCompositionLocalOf<AlphaHaptics> { AlphaHaptics {} }
