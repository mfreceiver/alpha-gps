package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.util.lerp

internal data class PhotoFlightRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val topLeft get() = Offset(left, top)

    fun interpolate(to: PhotoFlightRect, progress: Float) = PhotoFlightRect(
        lerp(left, to.left, progress),
        lerp(top, to.top, progress),
        lerp(width, to.width, progress),
        lerp(height, to.height, progress),
    )
}

internal fun fittedImageRect(containerSize: Size, imageAspect: Float): PhotoFlightRect {
    if (containerSize.isEmpty() || !containerSize.width.isFinite() || !containerSize.height.isFinite() ||
        !imageAspect.isFinite() || imageAspect <= 0f
    ) {
        return PhotoFlightRect(0f, 0f, 0f, 0f)
    }
    val width = minOf(containerSize.width, containerSize.height * imageAspect)
    val height = minOf(containerSize.height, containerSize.width / imageAspect)
    return PhotoFlightRect((containerSize.width - width) / 2f, (containerSize.height - height) / 2f, width, height)
}

/** A zero-sized or partially clipped image has no full-image flight endpoint. */
internal fun LayoutCoordinates.photoFlightRect(image: ImageBitmap): PhotoFlightRect? {
    if (!isAttached) return null
    val box = findRootCoordinates().localBoundingBoxOf(this, clipBounds = false)
    val fit = fittedImageRect(box.size, image.width.toFloat() / image.height)
    if (fit.width <= 0f || fit.height <= 0f) return null
    val left = box.left + fit.left
    val top = box.top + fit.top
    val visible = boundsInRoot()
    // Allow subpixel rounding at layout boundaries.
    if (left < visible.left - 0.5f || top < visible.top - 0.5f ||
        left + fit.width > visible.right + 0.5f || top + fit.height > visible.bottom + 0.5f
    ) return null
    return fit.copy(left = left, top = top)
}

internal fun ImageBitmap.hasSamePhotoAspect(other: ImageBitmap): Boolean =
    width.toLong() * other.height == height.toLong() * other.width
