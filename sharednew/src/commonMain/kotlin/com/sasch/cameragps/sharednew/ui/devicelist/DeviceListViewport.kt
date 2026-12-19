package com.sasch.cameragps.sharednew.ui.devicelist

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pixel bottom edge (relative to the list viewport's top) of the pinned header while
 * `scrollUnderTopBar` is active; 0 when the list sits cleanly below the header.
 *
 * Rows that scroll completely above this edge keep drawing for top-bar glass sampling, while
 * hiding their semantics so screen readers do not visit items covered by the pinned header.
 */
internal val LocalDeviceListHeaderBottomPx = compositionLocalOf<() -> Int> { { 0 } }

/**
 * Pure policy deciding whether the device list scrolls behind the floating top bar with a
 * dedicated body backdrop source and scroll-edge veil.
 *
 * Empty lists, unreadable associations, missing permissions, and persistent Bluetooth/location
 * notices keep the fixed layout (`scrollEdge = false`) without faking scroll-under depth.
 */
fun shouldUseScrollingDeviceList(
    hasDevices: Boolean,
    missingPermissions: Boolean,
    associationsUnreadable: Boolean,
    isBluetoothEnabled: Boolean,
    isLocationEnabled: Boolean,
): Boolean =
    hasDevices &&
        !missingPermissions &&
        !associationsUnreadable &&
        isBluetoothEnabled &&
        isLocationEnabled

/** Vertical `contentPadding` values injected into the scrollable device list. */
internal data class DeviceListViewportPadding(
    val top: Dp,
    val bottom: Dp,
)

/**
 * Computes safe vertical `contentPadding` from the floating top bar [topInset] and measured fixed
 * [headerHeight] / [footerHeight].
 *
 * When the list viewport itself ends above the footer ([reserveFooterInPadding] = false), only
 * [listBottomGap] is added at the bottom so the last card stops cleanly above the footer without
 * double spacing.
 */
internal fun deviceListContentPadding(
    topInset: Dp,
    headerHeight: Dp,
    footerHeight: Dp,
    listTopGap: Dp = 8.dp,
    listBottomGap: Dp = 16.dp,
    reserveFooterInPadding: Boolean = true,
): DeviceListViewportPadding = DeviceListViewportPadding(
    top = topInset.coerceAtLeast(0.dp) + headerHeight.coerceAtLeast(0.dp) + listTopGap.coerceAtLeast(0.dp),
    bottom = (if (reserveFooterInPadding) footerHeight.coerceAtLeast(0.dp) else 0.dp) +
        listBottomGap.coerceAtLeast(0.dp),
)

/**
 * Measures fixed [header] and [footer] first, then lays out [list] in the same stable
 * [SubcomposeLayout] slots in both fixed and scroll-under-top-bar modes so toggling
 * [scrollUnderTopBar] never disposes [header] (keeping `ScanForDevicesMenu` and its
 * `ActivityResultLauncher` alive across state changes).
 *
 * When [scrollUnderTopBar] is true:
 * - [list] starts at y = 0 so scrolled items travel underneath the floating top bar for real
 *   backdrop sampling.
 * - [list] ends at `height - footerHeight` so cards never scroll behind the translucent footer.
 * - [header] stays pinned at `y = topInset`, absorbs taps outside its child buttons so
 *   scrolled-under cards cannot be clicked accidentally, and publishes its bottom edge through
 *   [LocalDeviceListHeaderBottomPx].
 * - [list] receives `contentPadding` reserving `topInset + headerHeight + listTopGap` so the first
 *   row rests cleanly below [header].
 */
@Composable
internal fun DeviceListViewport(
    topInset: Dp,
    header: @Composable () -> Unit,
    footer: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    scrollUnderTopBar: Boolean = true,
    listTopGap: Dp = 8.dp,
    listBottomGap: Dp = 16.dp,
    list: @Composable (PaddingValues) -> Unit,
) {
    val headerBottomPx = remember { mutableIntStateOf(0) }
    val readHeaderBottomPx = remember { { headerBottomPx.intValue } }

    CompositionLocalProvider(LocalDeviceListHeaderBottomPx provides readHeaderBottomPx) {
        SubcomposeLayout(modifier = modifier.fillMaxSize()) { constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val safeTop = if (scrollUnderTopBar) topInset.coerceAtLeast(0.dp).roundToPx() else 0

            // Measure footer first so the troubleshooting button stays visible even at 2x text.
            val footerPlaceable = subcompose(DeviceListSlot.Footer) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .semantics {
                            isTraversalGroup = true
                            traversalIndex = 1f
                        },
                ) {
                    footer()
                }
            }.single().measure(loose.copy(maxWidth = width))

            val availableAboveFooter = (height - footerPlaceable.height).coerceAtLeast(0)
            val maxHeaderHeight = (availableAboveFooter - safeTop).coerceAtLeast(0)
            val headerPlaceable = subcompose(DeviceListSlot.Header) {
                val touchBlocker = if (scrollUnderTopBar) {
                    // Consume taps in the empty header band without adding click semantics;
                    // clickable child controls (e.g. "Add camera") still handle their own taps.
                    Modifier.pointerInput(Unit) { detectTapGestures { } }
                } else {
                    Modifier
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(touchBlocker)
                        .semantics {
                            isTraversalGroup = true
                            traversalIndex = -1f
                        },
                ) {
                    header()
                }
            }.single().measure(loose.copy(maxWidth = width, maxHeight = maxHeaderHeight))

            val nextHeaderBottom = if (scrollUnderTopBar) {
                (safeTop + headerPlaceable.height).coerceAtMost(availableAboveFooter)
            } else {
                0
            }
            if (headerBottomPx.intValue != nextHeaderBottom) {
                headerBottomPx.intValue = nextHeaderBottom
            }

            val listY = if (scrollUnderTopBar) 0 else headerPlaceable.height
            val listHeight = if (scrollUnderTopBar) {
                availableAboveFooter
            } else {
                (availableAboveFooter - headerPlaceable.height).coerceAtLeast(0)
            }
            val listPadding = if (scrollUnderTopBar) {
                val padding = deviceListContentPadding(
                    topInset = topInset,
                    headerHeight = headerPlaceable.height.toDp(),
                    footerHeight = footerPlaceable.height.toDp(),
                    listTopGap = listTopGap,
                    listBottomGap = listBottomGap,
                    reserveFooterInPadding = false,
                )
                PaddingValues(top = padding.top, bottom = padding.bottom)
            } else {
                PaddingValues(top = listTopGap, bottom = listBottomGap)
            }

            val listPlaceable = subcompose(DeviceListSlot.List) {
                Box(Modifier.fillMaxWidth()) {
                    list(listPadding)
                }
            }.single().measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = width,
                    minHeight = listHeight,
                    maxHeight = listHeight,
                ),
            )

            val topBarGuardPlaceable = if (scrollUnderTopBar && safeTop > 0) {
                subcompose(DeviceListSlot.TopBarTouchGuard) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) { detectTapGestures { } },
                    )
                }.single().measure(Constraints.fixed(width, safeTop))
            } else {
                null
            }

            layout(width, height) {
                listPlaceable.placeRelative(0, listY)
                topBarGuardPlaceable?.placeRelative(0, 0)
                headerPlaceable.placeRelative(0, safeTop.coerceAtMost(availableAboveFooter))
                footerPlaceable.placeRelative(0, availableAboveFooter)
            }
        }
    }
}

private enum class DeviceListSlot { Footer, Header, List, TopBarTouchGuard }
