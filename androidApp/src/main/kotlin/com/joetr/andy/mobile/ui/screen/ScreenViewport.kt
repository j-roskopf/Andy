// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) Viewport.kt.
package com.joetr.andy.mobile.ui.screen

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * Viewport transform for High Performance video playback: fits the virtual display at zoom = 1,
 * supports pinch-zoom up to [maxZoom] anchored on centroid, and pans to reveal focused fields
 * or the pointer above the soft keyboard without resizing the picture.
 */
@Stable
class ScreenViewport(private val maxZoom: Float = 8f) {
    var container by mutableStateOf(Size.Zero)
    var content by mutableStateOf(Size(16f, 10f))
    var obscuredBottom by mutableFloatStateOf(0f)

    private val visibleHeight: Float get() = (container.height - obscuredBottom).coerceAtLeast(1f)

    var zoom by mutableFloatStateOf(1f)
        private set

    private var origin by mutableStateOf(Offset.Zero)

    val isZoomed: Boolean get() = zoom > 1.01f

    /** True when the picture overflows the visible container on either axis and can be panned. */
    val canPan: Boolean
        get() {
            val b = bounds
            return b.width > container.width + 0.5f || b.height > visibleHeight + 0.5f
        }

    /** Zoom factor that fills (covers) the container without letterboxing. */
    val fillZoom: Float
        get() {
            val fit = fitted()
            if (fit.width <= 0f || fit.height <= 0f || container.width <= 0f || visibleHeight <= 0f) return 1f
            return maxOf(container.width / fit.width, visibleHeight / fit.height).coerceIn(1f, maxZoom)
        }

    val bounds: Rect
        get() {
            val fitted = fitted()
            val width = fitted.width * zoom
            val height = fitted.height * zoom
            return Rect(
                Offset(axis(origin.x, width, container.width), axis(origin.y, height, visibleHeight)),
                Size(width, height),
            )
        }

    fun panBy(delta: Offset) {
        if (!canPan || delta == Offset.Zero) return
        origin = bounds.topLeft + delta
        origin = bounds.topLeft
    }

    fun transform(centroid: Offset, pan: Offset, factor: Float) {
        val before = bounds
        val newZoom = (zoom * factor).coerceIn(1f, maxZoom)
        val scale = newZoom / zoom
        zoom = newZoom
        origin = centroid + pan - (centroid - before.topLeft) * scale
        origin = bounds.topLeft
    }

    fun zoomToFill() {
        val target = fillZoom
        zoom = target
        val fit = fitted()
        val width = fit.width * target
        val height = fit.height * target
        origin = Offset((container.width - width) / 2f, (visibleHeight - height) / 2f)
        origin = bounds.topLeft
    }

    fun fit() {
        zoom = 1f
        origin = Offset.Zero
    }

    fun toContent(position: Offset): Offset {
        val shown = bounds
        if (shown.width <= 0f || shown.height <= 0f) return Offset.Zero
        return Offset(
            (position.x - shown.left) / shown.width * content.width,
            (position.y - shown.top) / shown.height * content.height,
        )
    }

    fun fromContent(contentPoint: Offset): Offset {
        val shown = bounds
        if (content.width <= 0f || content.height <= 0f) return shown.topLeft
        return Offset(
            shown.left + contentPoint.x / content.width * shown.width,
            shown.top + contentPoint.y / content.height * shown.height,
        )
    }

    val contentPerScreenPixel: Float
        get() {
            val shown = bounds
            return if (shown.width > 0f) content.width / shown.width else 1f
        }

    fun reveal(contentPoint: Offset, margin: Float) = reveal(Rect(contentPoint, Size.Zero), margin)

    fun reveal(contentRect: Rect, margin: Float) {
        val topLeft = fromContent(contentRect.topLeft)
        val bottomRight = fromContent(contentRect.bottomRight)
        val dx = shift(topLeft.x, bottomRight.x, container.width, margin)
        val dy = shift(topLeft.y, bottomRight.y, visibleHeight, margin)
        if (dx == 0f && dy == 0f) return
        origin = bounds.topLeft + Offset(dx, dy)
        origin = bounds.topLeft
    }

    private fun shift(start: Float, end: Float, available: Float, wanted: Float): Float {
        val margin = minOf(wanted, available / 4f)
        val room = (available - 2 * margin).coerceAtLeast(0f)
        return when {
            end - start > room -> margin - start
            start < margin -> margin - start
            end > available - margin -> available - margin - end
            else -> 0f
        }
    }

    private fun fitted(): Size {
        if (container.width <= 0f || container.height <= 0f || content.width <= 0f || content.height <= 0f) {
            return Size.Zero
        }
        val scale = minOf(container.width / content.width, container.height / content.height)
        return Size(content.width * scale, content.height * scale)
    }

    private fun axis(start: Float, length: Float, available: Float): Float =
        if (length <= available) (available - length) / 2f else start.coerceIn(available - length, 0f)
}
