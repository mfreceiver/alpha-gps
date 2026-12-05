package com.sasch.cameragps.sharednew.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/** Corner shapes of design v3 (page 4). */
object AlphaShapes {
    /** G1 card / settings group. */
    val card = RoundedCornerShape(28.dp)
    /** List row (device row, settings row). */
    val row = RoundedCornerShape(24.dp)
    /** Inset block inside a card (status cells, detail panes). */
    val inset = RoundedCornerShape(18.dp)
    /** G3 dialog. */
    val dialog = RoundedCornerShape(28.dp)
    /** Popover / menu. */
    val popover = RoundedCornerShape(24.dp)
    /** Bottom sheet (top corners only). */
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    /** Information tag: small square-ish corners — never a capsule (capsules are buttons). */
    val tag = RoundedCornerShape(4.dp)
    /** Operation buttons and floating bars. */
    val capsule = CircleShape
}

/** Component sizes and layout thresholds of design v3 (page 4). */
object AlphaDimens {
    // Spacing accessors for existing callers. Use AlphaSpacing in new code.
    val screenMargin get() = AlphaSpacing.screenMargin
    val cardPadding get() = AlphaSpacing.cardPadding
    val cardGap get() = AlphaSpacing.cardGap
    val dialogPadding get() = AlphaSpacing.dialogPadding
    val dialogButtonGap get() = AlphaSpacing.dialogButtonGap
    val deviceStatusPaddingHorizontal get() = AlphaSpacing.deviceStatusPaddingHorizontal
    val deviceStatusPaddingVertical get() = AlphaSpacing.deviceStatusPaddingVertical
    val deviceMetricPadding get() = AlphaSpacing.deviceMetricPadding

    val rowMinHeight = 72.dp
    /** Minimum touch target of any tappable element. */
    val minTouchTarget = 48.dp
    /** Hard floor for dense icon buttons (toolbars inside a card); prefer [minTouchTarget]. */
    val minDenseTouchTarget = 40.dp
    val dialogWidth = 318.dp
    val iconSize = 24.dp

    /** Width from which the metric strip keeps its recovery button on the same row. */
    val deviceMetricsInlineWithActionMinWidth = 340.dp
    /** Width from which the metric strip lays its cells out on one row (no recovery button). */
    val deviceMetricsInlineMinWidth = 304.dp
}

/** Semantic gaps and padding. Equal values can vary independently when their roles differ. */
object AlphaSpacing {
    val screenMargin = 16.dp
    val cardPadding = 20.dp
    val cardGap = 12.dp
    val dialogPadding = 24.dp
    val dialogButtonGap = 10.dp
    val sheetContentPadding = 20.dp
    /** Gap between a capsule label and its icon or progress indicator. */
    val capsuleIconGap = 8.dp

    // Device page (dense by design): the status card and the metric strip are the two cards
    // that sit below the camera body, so they use a tighter padding than [cardPadding].
    /** Horizontal padding of the device status card. */
    val deviceStatusPaddingHorizontal = 12.dp
    /** Vertical padding of the device status card. */
    val deviceStatusPaddingVertical = 10.dp
    /** Padding of the device metric strip. */
    val deviceMetricPadding = 10.dp
}
