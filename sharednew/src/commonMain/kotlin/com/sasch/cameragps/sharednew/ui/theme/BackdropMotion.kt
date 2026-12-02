package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.ui.graphics.Color

/** Spatial fractions and phase offsets in turns for one ribbon. */
class RibbonMotion(
    val waveAmplitude: Double,
    val waveLength: Double,
    val waveOffset: Double,
    val direction: Int,
    val breath: Double,
    val bend: Double,
    val axisShift: Double,
    val inkSeeds: List<Int>,
    val inkStep: Int,
    val bendOffset: Double = 0.0,
    val preserveJoinTangents: Boolean = false,
)

class OrbOrbit(val ax: Double, val ay: Double, val startTurns: Double)

internal object BackdropMotion {
    /**
     * One closed loop of the backdrop in seconds; phase 0 and phase 1 are the static master. The clock in
     * `BackdropClock` derives its period from this value. 48 s until v0.12.0; 32 s since the owner asked for a
     * 50 % faster playback.
     */
    const val PeriodSeconds = 32
    const val WaveTurns = 3
    const val OrbTurns = 3
    const val BreathTurns = 2
    const val BendTurns = 1
    const val GradientAxisTurns = 1
}

internal val shoulderMotion = RibbonMotion(
    waveAmplitude = 0.044, waveLength = 1.55, waveOffset = 0.0, direction = 1,
    breath = 0.08, bend = 0.065, axisShift = 0.090,
    inkSeeds = listOf(1, 2, 3), inkStep = 1, preserveJoinTangents = true,
)

internal val returnMotion = RibbonMotion(
    waveAmplitude = 0.039, waveLength = 1.85, waveOffset = 0.375, direction = -1,
    breath = -0.08, bend = -0.075, axisShift = -0.075,
    inkSeeds = listOf(0, 5, 4), inkStep = -1, preserveJoinTangents = true,
)

internal val middleMotion = RibbonMotion(
    waveAmplitude = 0.052, waveLength = 2.40, waveOffset = 0.125, direction = 1,
    breath = 0.06, bend = 0.100, bendOffset = -0.25, axisShift = 0.055,
    inkSeeds = listOf(3, 2, 0), inkStep = -1, preserveJoinTangents = true,
)

// Cyan, teal, violet, coral, magenta, violet. Violet bridges both cool-to-warm transitions.
internal val lightBackdropInkRing = listOf(
    Color(0xFF0CE8EA), Color(0xFF2AA9BD), Color(0xFF9066DF),
    Color(0xFFFD794E), Color(0xFFD94F88), Color(0xFF9066DF),
)

internal val darkBackdropInkRing = listOf(
    Color(0xFF38BCCB), Color(0xFF19748A), Color(0xFF9465E0),
    Color(0xFFA14A42), Color(0xFF8C3C70), Color(0xFF9465E0),
)

internal val backdropOrbOrbits = listOf(
    OrbOrbit(0.012, 0.008, 0.0),
    OrbOrbit(0.010, 0.007, 0.25),
    OrbOrbit(0.013, 0.008, 0.50),
    OrbOrbit(0.009, 0.006, 0.75),
)
