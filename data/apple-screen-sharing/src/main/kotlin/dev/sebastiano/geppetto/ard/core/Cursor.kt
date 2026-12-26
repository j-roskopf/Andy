// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Cursor.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.core

/** A cursor shape sent by the remote machine. Two images are equal when their ids are. */
class CursorImage(
    /** Identity assigned by the back end; two images with the same id have identical pixels. */
    val id: ULong,
    val pixelSize: PixelSize,
    /** Tightly packed 32-bit BGRA, premultiplied alpha, `pixelSize.width * 4` bytes per row. */
    val bgraPixels: ByteArray,
    /** The pixel within the image that sits on the pointer position. */
    val hotspot: PixelPoint,
    /** Backing scale of the image (2 for a HiDPI cursor). */
    val scale: Double = 1.0,
) {
    override fun equals(other: Any?): Boolean = other is CursorImage && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "CursorImage(id=$id, size=$pixelSize, hotspot=$hotspot, scale=$scale)"
}

/** Everything a renderer needs to draw the remote pointer. Delivered latest-wins. */
data class CursorState(
    /** `null` when the remote has not sent a shape; draw a default arrow. */
    val image: CursorImage? = null,
    /**
     * Desktop position reported by the remote, if it reports one. Clients that drive the pointer
     * themselves may draw at their own last position and use this only to correct drift.
     */
    val position: PixelPoint? = null,
    val isVisible: Boolean = true,
    /** True when the pointer is already painted into the display frames, so it must not be drawn again. */
    val isCompositedInFrames: Boolean = false,
    /**
     * Counts the times the pointer was moved at the remote machine (its own mouse, or a program)
     * rather than by this client. A client that drives the pointer itself takes [position] as the
     * pointer's new place whenever this changes.
     */
    val remoteMoves: ULong = 0uL,
)
