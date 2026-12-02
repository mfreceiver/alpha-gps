package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.ui.graphics.Color

/** Closed path in window fractions: an initial x/y pair and six coordinates per cubic segment. */
class BackdropRibbon(val path: DoubleArray, val stops: List<RibbonStop>)

class RibbonStop(val position: Float, val color: Color, val alpha: Float)

private val shoulderPath = doubleArrayOf(
    -0.16, 0.16,
    0.125, 0.127, 0.245, -0.083, 0.54, -0.011,
    0.725, 0.01, 0.885, 0.161, 1.15, 0.011,
    1.225, 0.057, 0.985, 0.25, 0.54, 0.065,
    0.265, 0.009, 0.145, 0.219, -0.16, 0.28,
)

private val returnPath = doubleArrayOf(
    -0.19, 0.76,
    0.095, 0.97, 0.43, 0.958, 0.71, 0.8065,
    0.89, 0.7235, 1.08, 0.66, 1.22, 0.72,
    1.0, 0.74, 0.93, 0.7855, 0.71, 0.9005,
    0.43, 1.046, 0.115, 1.05, -0.19, 0.84,
)

internal val lightBackdropRibbons = listOf(
    BackdropRibbon(shoulderPath, listOf(
        RibbonStop(0f, Color(0xFF2AA9BD), 0.090f),
        RibbonStop(0.48f, Color(0xFF9066DF), 0.090f),
        RibbonStop(1f, Color(0xFFFD794E), 0.090f),
    )),
    BackdropRibbon(returnPath, listOf(
        RibbonStop(0f, Color(0xFF0CE8EA), 0.082f),
        RibbonStop(0.54f, Color(0xFF9066DF), 0.082f),
        RibbonStop(1f, Color(0xFFD94F88), 0.082f),
    )),
)

internal val darkBackdropRibbons = listOf(
    BackdropRibbon(shoulderPath, listOf(
        RibbonStop(0f, Color(0xFF19748A), 0.080f),
        RibbonStop(0.48f, Color(0xFF9465E0), 0.080f),
        RibbonStop(1f, Color(0xFFA14A42), 0.080f),
    )),
    BackdropRibbon(returnPath, listOf(
        RibbonStop(0f, Color(0xFF38BCCB), 0.068f),
        RibbonStop(0.54f, Color(0xFF9465E0), 0.068f),
        RibbonStop(1f, Color(0xFF8C3C70), 0.068f),
    )),
)
