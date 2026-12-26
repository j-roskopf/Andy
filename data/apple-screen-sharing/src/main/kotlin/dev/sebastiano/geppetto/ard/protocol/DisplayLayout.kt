// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/DisplayLayout.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader

/**
 * Which screens a Mac has, which it is sending, and at what size. Sent whenever that changes,
 * including at every login, lock and user switch. It is authoritative: a display selection or resize
 * has happened only when a layout says so.
 */
data class DisplayLayout(
    val version: UShort,
    /** The whole desktop, in points. */
    val desktopPointWidth: Int,
    val desktopPointHeight: Int,
    /** The framebuffer being sent, in pixels. Changes with the selection. */
    val framebufferWidth: Int,
    val framebufferHeight: Int,
    /** The screen being sent, or `null` for all of them combined. */
    val currentScreen: UInt?,
    val flags: Flags,
    val screens: List<Screen>,
) {
    @JvmInline
    value class Flags(val rawValue: UInt) {
        operator fun plus(other: Flags) = Flags(rawValue or other.rawValue)

        operator fun contains(other: Flags): Boolean = rawValue and other.rawValue == other.rawValue

        companion object {
            val none = Flags(0u)

            /** The session is drawn on a virtual display, or off the console (curtained). */
            val onVirtualDisplay = Flags(0x01u)

            /** Curtain mode: may be turned on, or is on. */
            val curtain = Flags(0x02u)
            val onConsole = Flags(0x04u)
            val lockScreen = Flags(0x08u)
            val loginWindow = Flags(0x10u)
        }
    }

    data class Screen(
        val id: UInt,
        /** Native density, 1 or 2. Derived from the bounds when the Mac states none. */
        val density: Double,
        /** Server-side scaling in force, 1 unless the viewer asked for less. */
        val serverScale: Double,
        /** Bounds in points within the Mac's arrangement. */
        val pointLeft: Int,
        val pointTop: Int,
        val pointWidth: Int,
        val pointHeight: Int,
        /** Bounds in framebuffer pixels: where this screen sits in what is being sent. */
        val pixelLeft: Int,
        val pixelTop: Int,
        val pixelWidth: Int,
        val pixelHeight: Int,
        val flags: Flags,
    ) {
        @JvmInline
        value class Flags(val rawValue: UInt) {
            operator fun plus(other: Flags) = Flags(rawValue or other.rawValue)

            operator fun contains(other: Flags): Boolean = rawValue and other.rawValue == other.rawValue

            companion object {
                val none = Flags(0u)
                val main = Flags(0x01u)
                val inMirrorSet = Flags(0x02u)
                val dynamicVirtual = Flags(0x04u)
            }
        }
    }

    companion object {
        internal const val headerLength = 0x14
        internal const val recordLength = 0x38
        internal const val maximumScreens = 25

        /**
         * The most pixels a framebuffer may have: 64 M, 256 MB at four bytes each. Three 6K displays
         * side by side come to 61 M. The fields allow 65535 × 65535, which a device could not hold.
         */
        internal const val maximumFramebufferPixels = 1 shl 26

        /**
         * The session flags, which every other field's byte order (big-endian) gives. Rootshell found
         * macOS releases that wrote them little-endian; macOS 27 writes them big-endian (`0x5`). Every
         * defined flag is in the low byte, so a big-endian reading with bits only above it is taken as
         * the other order, and a reading that makes sense is never touched.
         */
        internal fun plausibleFlags(raw: UInt): UInt {
            val swapped = Integer.reverseBytes(raw.toInt()).toUInt()
            return if (raw and 0xffu.inv() != 0u && swapped and 0xffu.inv() == 0u) swapped else raw
        }

        /**
         * One physical screen filling a framebuffer of this size: what a server that sends no layout
         * of its own (an older Mac, or one only speaking DesktopSize) amounts to.
         */
        fun single(width: Int, height: Int): DisplayLayout = DisplayLayout(
            version = 0u, desktopPointWidth = width, desktopPointHeight = height,
            framebufferWidth = width, framebufferHeight = height, currentScreen = null, flags = Flags.none,
            screens = listOf(
                Screen(
                    id = 0u, density = 1.0, serverScale = 1.0, pointLeft = 0, pointTop = 0, pointWidth = width, pointHeight = height,
                    pixelLeft = 0, pixelTop = 0, pixelWidth = width, pixelHeight = height, flags = Screen.Flags.main,
                ),
            ),
        )

        /**
         * Parses a layout payload: what follows the `u16` length that leads the rectangle body.
         *
         * A layout that cannot be used (no screens, none usable, an empty framebuffer) is an error
         * here; the server-message parser steps over it, since its length still frames it, and the Mac
         * sends a fresh layout with every change.
         */
        fun parse(reader: WireReader): DisplayLayout {
            if (reader.remaining < headerLength) {
                throw WireException.Malformed("display layout of ${reader.remaining} bytes")
            }
            val version = reader.u16()
            val desktopWidth = reader.u16().toInt()
            val desktopHeight = reader.u16().toInt()
            val framebufferWidth = reader.u16().toInt()
            val framebufferHeight = reader.u16().toInt()
            val current = reader.u32()
            val flags = Flags(plausibleFlags(reader.u32()))
            val count = reader.u16().toInt()
            if (count !in 1..maximumScreens) throw WireException.Malformed("display layout lists $count screens")
            if (reader.remaining < count * recordLength) {
                throw WireException.Malformed("display layout lists $count screens in ${reader.remaining} bytes")
            }
            if (framebufferWidth <= 0 || framebufferHeight <= 0 ||
                framebufferWidth.toLong() * framebufferHeight > maximumFramebufferPixels
            ) {
                throw WireException.Malformed("display layout gives a ${framebufferWidth}x$framebufferHeight framebuffer")
            }

            val screens = ArrayList<Screen>()
            val mirrorOrigins = ArrayList<Pair<Int, Int>>()
            repeat(count) {
                val record = reader.sub(recordLength)
                val statedDensity = record.f64()
                var serverScale = record.f64()
                val id = record.u32()
                // Bounds are edges (top, left, bottom, right), signed: a screen left of or above the
                // main one has negative edges.
                val pointTop = record.i16().toInt()
                val pointLeft = record.i16().toInt()
                val pointBottom = record.i16().toInt()
                val pointRight = record.i16().toInt()
                val pixelTop = record.i16().toInt()
                val pixelLeft = record.i16().toInt()
                val pixelBottom = record.i16().toInt()
                val pixelRight = record.i16().toInt()
                val screenFlags = Screen.Flags(record.u32())

                val pointWidth = pointRight - pointLeft
                val pointHeight = pointBottom - pointTop
                val pixelWidth = pixelRight - pixelLeft
                val pixelHeight = pixelBottom - pixelTop
                // One unusable record must not cost the whole layout: one arrives at every login.
                if (pointWidth <= 0 || pointHeight <= 0 || pixelWidth <= 0 || pixelHeight <= 0) return@repeat
                // Members of a mirror set show the same picture; keep the first.
                if (Screen.Flags.inMirrorSet in screenFlags) {
                    val origin = pointLeft to pointTop
                    if (origin in mirrorOrigins) return@repeat
                    mirrorOrigins.add(origin)
                }
                if (!(serverScale.isFinite() && serverScale > 0 && serverScale <= 1)) serverScale = 1.0
                var density = statedDensity
                if (!(density.isFinite() && density >= 1 && density <= 4)) {
                    // The Mac writes 0 when it cannot look the mode up; the bounds still say.
                    // Swift's rounded() rounds half away from zero; the value here is positive.
                    density = Math.floor(pixelWidth.toDouble() / pointWidth.toDouble() / serverScale + 0.5)
                    if (density < 1 || density > 4) return@repeat
                }
                screens.add(
                    Screen(
                        id = id, density = density, serverScale = serverScale,
                        pointLeft = pointLeft, pointTop = pointTop, pointWidth = pointWidth, pointHeight = pointHeight,
                        pixelLeft = pixelLeft, pixelTop = pixelTop, pixelWidth = pixelWidth, pixelHeight = pixelHeight,
                        flags = screenFlags,
                    ),
                )
            }
            if (screens.isEmpty()) throw WireException.Malformed("display layout lists no usable screen")
            return DisplayLayout(
                version = version,
                desktopPointWidth = desktopWidth, desktopPointHeight = desktopHeight,
                framebufferWidth = framebufferWidth, framebufferHeight = framebufferHeight,
                currentScreen = if (current == UInt.MAX_VALUE) null else current,
                flags = flags, screens = screens,
            )
        }
    }
}
