// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/GestureMessageTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Nothing is left out.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.toHex
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Trackpad gestures and scroll phases, byte for byte as Screen Sharing.app builds them
 * (`RFBPostGestureEvent*` and `RFBPostScrollWheelEvent` in ScreenSharing.framework, macOS 27.0.1).
 * Every message is an event message (0x17): type, padding, u16 length of what follows, u16 version,
 * u16 kind, then the kind's fields, all big-endian.
 */
class GestureMessageTest {
    private val x: UShort = 640u
    private val y: UShort = 480u

    private fun hex(vararg parts: String) = parts.joinToString("")

    @Test fun gestureSeriesBeginAndEnd() {
        assertEquals(hex("1700000c", "0001", "0001", "00000008", "028001e0"), ClientMessage.gestureBegin(8u, x, y).toHex())
        assertEquals(hex("1700000c", "0001", "0002", "00000008", "028001e0"), ClientMessage.gestureEnd(8u, x, y).toHex())
    }

    @Test fun magnifyCarriesADoubleThenThePositionThenPhaseAndMask() {
        val message = ClientMessage.gestureMagnify(0.25, phase = GesturePhase.changed.rawValue, x = x, y = y)
        assertEquals(36, message.size)
        assertEquals(
            hex("17000020", "0002", "0003", "3fd0000000000000", "028001e0", "0000000000000002", "0000000000000004"),
            message.toHex(),
        )
    }

    @Test fun rotateIsLaidOutLikeMagnify() {
        val message = ClientMessage.gestureRotate(degrees = -90.0, phase = GesturePhase.began.rawValue, x = x, y = y)
        assertEquals(
            hex("17000020", "0002", "0005", "c056800000000000", "028001e0", "0000000000000001", "0000000000000004"),
            message.toHex(),
        )
    }

    @Test fun smartMagnifyAndLookUpAreJustAPosition() {
        assertEquals(hex("17000008", "0001", "0004", "028001e0"), ClientMessage.gestureSmartMagnify(x, y).toHex())
        assertEquals(hex("17000008", "0001", "0007", "028001e0"), ClientMessage.gestureLookUp(x, y).toHex())
    }

    @Test fun gestureScrollHasFloatDeltasThenThreeWords() {
        val message = ClientMessage.gestureScroll(deltaX = 1.5f, deltaY = -2f, naturalScrolling = true, phase = 2u, mask = 0u, x = x, y = y)
        assertEquals(36, message.size)
        assertEquals(
            hex("17000020", "0001", "0008", "3fc00000", "c0000000", "00000000", "00000001", "00000002", "00000000", "028001e0"),
            message.toHex(),
        )
    }

    @Test fun pageSwipeHasMotionMaskSixFloatsFlagsAndFlavor() {
        val message = ClientMessage.gesturePageSwipe(PageSwipe(motion = 2u, swipeMask = 4u, progress = 0.5f, velocityX = -1f), x, y)
        assertEquals(52, message.size)
        assertEquals(
            hex(
                "17000030", "0001", "0006", "00000002", "00000004", "3f000000", "00000000", "00000000", "bf800000",
                "00000000", "00000000", "00000000", "00000000", "028001e0",
            ),
            message.toHex(),
        )
    }

    @Test fun scrollCarriesItsPhasesAndFlags() {
        val began = ClientMessage.scroll(
            deltaX = 0, deltaY = -30, x = x, y = y, phase = ScrollPhase.began.rawValue, momentumPhase = 0u, flags = ScrollFlags.continuous,
        )
        assertEquals(
            hex(
                "17000036", "0001", "000b", "0000", "fffd", "0000", "00000000", "fffd0000", "00000000", "00000000", "ffffffe2",
                "00000000", "00000001", "00000000", "00000000", "00000002", "028001e0",
            ),
            began.toHex(),
        )
        // Momentum after the fingers lift has no scroll phase of its own.
        val coasting = ClientMessage.scroll(deltaX = 5, deltaY = 0, x = x, y = y, phase = 0u, momentumPhase = MomentumPhase.`continue`.rawValue)
        assertEquals(hex("00000000", "00000002", "00000000", "00000002"), coasting.toHex().drop(76).take(32))
        // A mouse wheel's notches are not continuous: the Mac then scrolls by lines.
        val wheel = ClientMessage.scroll(deltaX = 0, deltaY = 10, x = x, y = y, flags = ScrollFlags.none)
        assertEquals(hex("00000000"), wheel.toHex().drop(100).take(8))
    }

    @Test fun flagBitsAreTheOnesTheMacReads() {
        assertEquals(1u, ScrollFlags.instantMouser.rawValue)
        assertEquals(2u, ScrollFlags.continuous.rawValue)
        assertEquals(4u, ScrollFlags.directionInvertedFromDevice.rawValue)
        assertEquals(128u, ScrollPhase.mayBegin.rawValue)
        assertEquals(3u, MomentumPhase.end.rawValue)
    }

    @Test fun nonFiniteValuesNeverReachTheWire() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val magnify = ClientMessage.gestureMagnify(value, phase = 2u, x = x, y = y)
            assertEquals(36, magnify.size)
            assertEquals(hex("0000000000000000"), magnify.toHex().drop(16).take(16))
            assertEquals(36, ClientMessage.gestureRotate(degrees = value, phase = 2u, x = x, y = y).size)
            val swipe = ClientMessage.gesturePageSwipe(PageSwipe(motion = 2u, swipeMask = 4u, progress = value.toFloat()), x, y)
            assertEquals(52, swipe.size)
            assertEquals(hex("00000000"), swipe.toHex().drop(32).take(8))
        }
    }

    @Test fun everyKindHasTheNumberTheMacDispatchesOn() {
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 11), EventMessageKind.entries.map { it.rawValue.toInt() })
    }
}
