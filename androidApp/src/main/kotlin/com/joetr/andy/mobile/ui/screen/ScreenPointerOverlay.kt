// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) PointerOverlay.kt.
package com.joetr.andy.mobile.ui.screen

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.geppetto.ard.core.CursorImage
import dev.sebastiano.geppetto.ard.core.CursorState
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@Stable
class PictureSurfaceHolder {
    var view: SurfaceView? = null
}

/**
 * Renders the Mac's cursor shape over the High Performance HEVC SurfaceView
 * (macOS omits the cursor from the HEVC video when `OMIT_CURSOR` is negotiated).
 */
@Composable
fun ScreenPointerOverlay(
    cursor: CursorState,
    viewport: ScreenViewport,
    modifier: Modifier = Modifier,
) {
    val shape = rememberCursorBitmap(cursor.image)
    val position = cursor.position ?: return
    if (!cursor.isVisible || cursor.isCompositedInFrames) return
    Canvas(modifier.fillMaxSize()) {
        val at = viewport.fromContent(Offset(position.x.toFloat(), position.y.toFloat()))
        drawCursor(shape, cursor.image, at, 1f / viewport.contentPerScreenPixel)
    }
}

/**
 * Precise-mode magnifier loupe rendered above the user's finger using [PixelCopy].
 */
@Composable
fun PreciseLoupeOverlay(
    pointer: ScreenPointerState,
    cursor: CursorState,
    viewport: ScreenViewport,
    surfaceHolder: PictureSurfaceHolder,
    modifier: Modifier = Modifier,
) {
    if (!pointer.precise) return
    val currentCursor by rememberUpdatedState(cursor)
    var copy by remember { mutableStateOf<LoupeSnapshot?>(null) }
    val shape = rememberCursorBitmap(cursor.image)
    val density = LocalDensity.current
    val sizePx = with(density) { LOUPE_SIZE.toPx() }
    val gapPx = with(density) { LOUPE_GAP.toPx() }

    LaunchedEffect(Unit) {
        while (true) {
            val view = surfaceHolder.view
            val pos = currentCursor.position
            val content = viewport.content
            if (view != null && pos != null && content.width > 0f) {
                val span = (sizePx / MAGNIFICATION * viewport.contentPerScreenPixel)
                    .toInt()
                    .coerceAtLeast(8)
                val left = (pos.x.toInt() - span / 2).coerceIn(0, maxOf(0, content.width.toInt() - span))
                val top = (pos.y.toInt() - span / 2).coerceIn(0, maxOf(0, content.height.toInt() - span))
                val src = Rect(left, top, left + span, top + span)
                copySurfaceRegion(view, src)?.let {
                    copy = LoupeSnapshot(it.asImageBitmap(), IntOffset(left, top), span)
                }
            }
            delay(LOUPE_REFRESH_MS)
        }
    }

    Canvas(modifier.fillMaxSize()) {
        val loupe = copy ?: return@Canvas
        val finger = pointer.finger
        val above = finger.y - gapPx - sizePx / 2f
        val centreY = if (above - sizePx / 2f >= 0f) above else finger.y + gapPx + sizePx / 2f
        val centreX = finger.x.coerceIn(sizePx / 2f, size.width - sizePx / 2f)
        val topLeft = Offset(centreX - sizePx / 2f, centreY - sizePx / 2f)
        val circle = Path().apply { addOval(androidx.compose.ui.geometry.Rect(topLeft, Size(sizePx, sizePx))) }
        clipPath(circle) {
            drawRect(Color.Black, topLeft, Size(sizePx, sizePx))
            drawImage(
                loupe.image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(loupe.image.width, loupe.image.height),
                dstOffset = IntOffset(topLeft.x.toInt(), topLeft.y.toInt()),
                dstSize = IntSize(sizePx.toInt(), sizePx.toInt()),
            )
            val pos = currentCursor.position
            if (pos != null) {
                val scale = sizePx / loupe.span
                val at = topLeft + Offset(
                    (pos.x.toFloat() - loupe.origin.x) * scale,
                    (pos.y.toFloat() - loupe.origin.y) * scale,
                )
                drawCursor(shape, currentCursor.image, at, scale)
            }
        }
        drawPath(circle, Color.White, style = Stroke(width = 3.dp.toPx()))
        drawPath(circle, Color.Black.copy(alpha = 0.4f), style = Stroke(width = 1.dp.toPx()))
    }
}

private class LoupeSnapshot(val image: ImageBitmap, val origin: IntOffset, val span: Int)

private suspend fun copySurfaceRegion(view: SurfaceView, source: Rect): Bitmap? {
    if (!view.holder.surface.isValid) return null
    val bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { continuation ->
        try {
            PixelCopy.request(
                view,
                source,
                bitmap,
                { result ->
                    if (continuation.isActive) {
                        continuation.resume(if (result == PixelCopy.SUCCESS) bitmap else null)
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (_: IllegalArgumentException) {
            continuation.resume(null)
        }
    }
}

@Composable
private fun rememberCursorBitmap(image: CursorImage?): ImageBitmap? =
    remember(image?.id) { image?.toImageBitmap() }

private fun CursorImage.toImageBitmap(): ImageBitmap? {
    val w = pixelSize.width
    val h = pixelSize.height
    if (w <= 0 || h <= 0 || bgraPixels.size < w * h * 4) return null
    val colours = IntArray(w * h) { index ->
        val b = bgraPixels[index * 4].toInt() and 0xff
        val g = bgraPixels[index * 4 + 1].toInt() and 0xff
        val r = bgraPixels[index * 4 + 2].toInt() and 0xff
        val a = bgraPixels[index * 4 + 3].toInt() and 0xff
        if (a == 0) {
            0
        } else {
            (a shl 24) or (minOf(255, r * 255 / a) shl 16) or (minOf(255, g * 255 / a) shl 8) or minOf(255, b * 255 / a)
        }
    }
    return Bitmap.createBitmap(colours, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private fun DrawScope.drawCursor(bitmap: ImageBitmap?, image: CursorImage?, at: Offset, scale: Float) {
    if (bitmap == null || image == null) {
        drawDefaultArrow(at, scale)
        return
    }
    val perImagePixel = scale * (DISPLAY_SCALE / image.scale.toFloat().coerceAtLeast(0.5f))
    val width = (bitmap.width * perImagePixel).coerceAtLeast(MIN_CURSOR_PX)
    val factor = width / bitmap.width
    val topLeft = at - Offset(image.hotspot.x.toFloat() * factor, image.hotspot.y.toFloat() * factor)
    drawImage(
        bitmap,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(bitmap.width, bitmap.height),
        dstOffset = IntOffset(topLeft.x.toInt(), topLeft.y.toInt()),
        dstSize = IntSize(width.toInt(), (bitmap.height * factor).toInt()),
    )
}

private fun DrawScope.drawDefaultArrow(at: Offset, scale: Float) {
    val unit = maxOf(scale * DISPLAY_SCALE, MIN_CURSOR_PX / 18f)
    val arrow = Path().apply {
        moveTo(at.x, at.y)
        lineTo(at.x, at.y + 16 * unit)
        lineTo(at.x + 4 * unit, at.y + 12 * unit)
        lineTo(at.x + 7 * unit, at.y + 18 * unit)
        lineTo(at.x + 9 * unit, at.y + 17 * unit)
        lineTo(at.x + 6 * unit, at.y + 11 * unit)
        lineTo(at.x + 11 * unit, at.y + 11 * unit)
        close()
    }
    drawPath(arrow, Color.Black)
    drawPath(arrow, Color.White, style = Stroke(width = maxOf(1f, unit)))
}

private const val DISPLAY_SCALE = 2f
private const val MIN_CURSOR_PX = 36f
private val LOUPE_SIZE = 128.dp
private val LOUPE_GAP = 72.dp
private const val MAGNIFICATION = 2.5f
private const val LOUPE_REFRESH_MS = 33L
