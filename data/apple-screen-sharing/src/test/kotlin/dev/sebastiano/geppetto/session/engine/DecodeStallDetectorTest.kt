// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopDecode/Tests/RemoteDesktopDecodeTests/VideoDecoderTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only DecodeStallDetectorTests; the decoder tests need
// VideoToolbox. Times come from a TestTimeSource. aDecoderHoldingOnePictureIsNoStall is new.
package dev.sebastiano.geppetto.session.engine

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class DecodeStallDetectorTest {
    private val clock = TestTimeSource()
    private val start = clock.markNow()

    @Test
    fun picturesInWithNothingOutForASecondIsAStall() {
        val detector = DecodeStallDetector(threshold = 1.seconds, cooldown = 2.seconds)
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start))
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 500.milliseconds))
        detector.noteSubmitted()
        assertTrue(detector.isStalled(start + 1000.milliseconds))
        // Once, and not again within the cooldown.
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 1100.milliseconds))
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 2500.milliseconds))
        detector.noteSubmitted()
        assertTrue(detector.isStalled(start + 3200.milliseconds))
    }

    @Test
    fun anyOutputOrNoInputIsNoStall() {
        val detector = DecodeStallDetector()
        for (step in 0 until 30) {
            detector.noteSubmitted()
            if (step % 5 == 0) detector.noteDelivered()
            assertFalse(detector.isStalled(start + (100 * step).milliseconds))
        }
        // A still screen: nothing goes in, nothing comes out.
        val still = DecodeStallDetector()
        still.noteSubmitted()
        still.noteDelivered()
        assertFalse(still.isStalled(start))
        assertFalse(still.isStalled(start + 10.seconds))
    }

    /**
     * Some decoders give a picture back only when the next goes in. On a nearly still screen,
     * pictures seconds apart then always have one in the decoder, which is no stall.
     */
    @Test
    fun aDecoderHoldingOnePictureIsNoStall() {
        val detector = DecodeStallDetector(threshold = 1.seconds, cooldown = 2.seconds)
        for (step in 0 until 10) {
            // The picture before this one comes out only after this one went in and was checked.
            detector.noteSubmitted()
            assertFalse(detector.isStalled(start + (1500 * step).milliseconds), "step $step")
            if (step > 0) detector.noteDelivered()
        }
    }

    @Test
    fun picturesThrownAwayWithTheDecoderAreNotWaitedFor() {
        val detector = DecodeStallDetector(threshold = 1.seconds, cooldown = 2.seconds)
        repeat(5) { detector.noteSubmitted() }
        assertFalse(detector.isStalled(start))
        detector.forgetPending()
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 100.milliseconds))
        assertFalse(detector.isStalled(start + 1500.milliseconds))
    }
}
