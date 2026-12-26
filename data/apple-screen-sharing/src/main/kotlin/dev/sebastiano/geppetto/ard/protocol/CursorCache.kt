// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/CursorCache.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.core.CursorImage
import dev.sebastiano.geppetto.ard.core.PixelPoint
import dev.sebastiano.geppetto.ard.core.PixelSize

/**
 * A Mac's cursor shapes, which arrive as a cache: each shape is sent once with pixels and then
 * re-selected by id whenever the pointer changes back to it.
 */
class CursorCache {
    sealed interface Update {
        data class Shape(val image: CursorImage) : Update

        /**
         * A selection of an id that was never stored, or a shape that could not be read. The pointer
         * keeps the shape it has.
         */
        data object Unchanged : Update
    }

    private val shapes = HashMap<UInt, CursorImage>()

    /** Least recently used first. */
    private val order = ArrayList<UInt>()
    private var storedBytes = 0

    /**
     * Counts the shapes decoded. The Mac may send a new shape under a cache id it used before, and an
     * image's id must name its pixels (renderers keep a texture per id), so each decoded shape gets an
     * id of its own: this count above the Mac's cache id.
     */
    private var decodedShapes: ULong = 0uL

    /**
     * Applies a cursor rectangle. The rectangle header's position is the hotspot and its size the
     * shape's; [deflated] is empty for a selection.
     */
    fun apply(cacheID: UInt, hotspotX: UShort, hotspotY: UShort, width: UShort, height: UShort, deflated: ByteArray): Update {
        if (deflated.isEmpty()) {
            val image = shapes[cacheID] ?: return Update.Unchanged
            touch(cacheID)
            return Update.Shape(image)
        }
        val w = width.toInt()
        val h = height.toInt()
        if (w <= 0 || h <= 0 || w > maximumEdge || h > maximumEdge) return Update.Unchanged
        val pixelCount = w * h
        // Each shape is its own zlib stream: BGRX pixels, then a separate plane of alpha.
        val raw = try {
            InflateStream.inflateWhole(deflated, limit = pixelCount * 5)
        } catch (_: CompressionException) {
            return Update.Unchanged
        }
        if (raw.size != pixelCount * 5) return Update.Unchanged
        val premultiplied = ByteArray(pixelCount * 4)
        for (index in 0 until pixelCount) {
            val alpha = raw[pixelCount * 4 + index].toInt() and 0xFF
            // The fourth byte of each pixel is not alpha; the plane after the pixels is.
            for (channel in 0 until 3) {
                val value = raw[index * 4 + channel].toInt() and 0xFF
                premultiplied[index * 4 + channel] = ((value * alpha + 127) / 255).toByte()
            }
            premultiplied[index * 4 + 3] = alpha.toByte()
        }
        decodedShapes += 1u
        val image = CursorImage(
            id = (decodedShapes shl 32) or cacheID.toULong(),
            pixelSize = PixelSize(w, h),
            bgraPixels = premultiplied,
            hotspot = PixelPoint(hotspotX.toDouble(), hotspotY.toDouble()),
            // The Mac sends the same point-sized pixmap whatever the display's density.
            scale = 1.0,
        )
        val replaced = shapes.put(cacheID, image)
        if (replaced != null) storedBytes -= replaced.bgraPixels.size
        storedBytes += image.bgraPixels.size
        touch(cacheID)
        // The shape just stored is the newest, so it is never the one evicted.
        while ((order.size > maximumShapes || storedBytes > byteBudget) && order.size > 1) {
            val evicted = shapes.remove(order.removeAt(0))
            if (evicted != null) storedBytes -= evicted.bgraPixels.size
        }
        return Update.Shape(image)
    }

    /** Makes [cacheID] the most recently used. */
    private fun touch(cacheID: UInt) {
        val index = order.lastIndexOf(cacheID)
        if (index >= 0) order.removeAt(index)
        order.add(cacheID)
    }

    companion object {
        /**
         * Largest cursor edge accepted. The Mac sends shapes in points, and its largest accessibility
         * cursor is well under this.
         */
        internal const val maximumEdge = 256
        internal const val maximumShapes = 256

        /**
         * What the stored shapes may take together. A zeroed shape deflates to about a kilobyte, so
         * without a budget a few hundred kilobytes from the Mac could pin 256 MB here.
         */
        internal const val byteBudget = 16 shl 20
    }
}
