package com.saschl.cameragps

import android.view.HapticFeedbackConstants
import com.sasch.cameragps.sharednew.ui.components.feedback.HapticCue
import org.junit.Assert.assertEquals
import org.junit.Test

class AlphaHapticsTest {
    @Test
    fun mapsCuesToTheirExistingAndroidFeedback() {
        val received = mutableListOf<Int>()
        val haptics = androidAlphaHaptics(isEnabled = { true }, performFeedback = { received.add(it) })

        haptics.perform(HapticCue.RemoteAction)
        haptics.perform(HapticCue.Tick)

        assertEquals(
            listOf(HapticFeedbackConstants.LONG_PRESS, HapticFeedbackConstants.TEXT_HANDLE_MOVE),
            received,
        )
    }

    @Test
    fun readsTheCurrentPreferenceBeforeDispatchingEachCue() {
        var enabled = true
        val received = mutableListOf<Int>()
        val haptics = androidAlphaHaptics(isEnabled = { enabled }, performFeedback = { received.add(it) })

        haptics.perform(HapticCue.Tick)
        enabled = false
        HapticCue.entries.forEach(haptics::perform)
        enabled = true
        haptics.perform(HapticCue.RemoteAction)

        assertEquals(
            listOf(HapticFeedbackConstants.TEXT_HANDLE_MOVE, HapticFeedbackConstants.LONG_PRESS),
            received,
        )
    }
}
