package com.sasch.cameragps.sharednew.ui.theme

import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class MotionTokensTest {
    @Test
    fun pacesUseTheNominalDurations() {
        assertEquals(120, Pace.Short.ms)
        assertEquals(200, Pace.Medium.ms)
        assertEquals(280, Pace.Long.ms)
    }

    @Test
    fun easingCurvesPreserveEndpointsAndShape() {
        for (easing in listOf(MotionTokens.Regular, MotionTokens.Leaving, MotionTokens.Linear)) {
            assertEquals(0f, easing.transform(0f))
            assertEquals(1f, easing.transform(1f))
        }
        assertEquals(0.77556f, MotionTokens.Regular.transform(0.5f), absoluteTolerance = 0.001f)
        assertEquals(0.32481f, MotionTokens.Leaving.transform(0.5f), absoluteTolerance = 0.001f)
        assertEquals(0.5f, MotionTokens.Linear.transform(0.5f))
    }

    @Test
    fun specClampsRemainingDistanceAndRoundsUp() {
        assertEquals(140, MotionTokens.spec<Float>(Pace.Long, remaining = 0.5f).durationMillis)
        assertEquals(141, MotionTokens.spec<Float>(Pace.Long, remaining = 0.501f).durationMillis)
        assertEquals(280, MotionTokens.spec<Float>(Pace.Long, remaining = 1.5f).durationMillis)
        assertEquals(0, MotionTokens.spec<Float>(Pace.Long, remaining = -0.5f).durationMillis)
        assertEquals(0, MotionTokens.spec<Float>(Pace.Long, remaining = 0f).durationMillis)
        val short = MotionTokens.spec<Float>(Pace.Short)
        assertEquals(120, short.durationMillis)
        assertEquals(0, short.delay)
        assertSame(MotionTokens.Regular, short.easing)
        assertSame(MotionTokens.Leaving, MotionTokens.spec<Float>(Pace.Medium, MotionTokens.Leaving).easing)
    }
}
