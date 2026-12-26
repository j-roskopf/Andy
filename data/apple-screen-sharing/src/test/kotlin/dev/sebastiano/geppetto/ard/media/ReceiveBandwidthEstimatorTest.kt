// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/ReceiveBandwidthEstimatorTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Times come from a TestTimeSource.
//
// The cases follow rootshell-vnc's AppleMediaReceiveBandwidthEstimatorTests (MIT, © 2026
// Rootshell LLC, Kit Knox), whose vectors were recorded from Apple's own estimator.
package dev.sebastiano.geppetto.ard.media

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class ReceiveBandwidthEstimatorTest {
    private fun rows(vectors: String): List<List<String>> = vectors.split("\n").filter { it.isNotEmpty() }.map { it.split(",") }

    private fun expectMatchesApplesEstimator(vectors: String) {
        val estimator = ReceiveBandwidthEstimator()
        for ((index, row) in rows(vectors).withIndex()) {
            estimator.calculate(
                time = row[0].trim().toDouble(),
                rtpTimestamp = row[1].toUInt(),
                sizeBytes = row[2].toInt(),
                inTrain = true,
                endOfFrame = row[3] == "1",
            )
            val expected = row[4].toDouble()
            // Recorded arrival times carry nine decimals, so allow 1 ppm.
            assertTrue(abs(estimator.estimateBps - expected) <= maxOf(1.0, expected * 1e-6), "row $index")
            assertEquals(row[5].toInt(), estimator.state.rawValue, "row $index")
        }
    }

    @Test fun aStepDownFollowsApplesDivergenceRules() {
        expectMatchesApplesEstimator(BandwidthEstimatorVectors.step100To20To25)
    }

    @Test fun timestampWrapReorderingAndRepeatsMatchApples() {
        expectMatchesApplesEstimator(BandwidthEstimatorVectors.wrapReorderDuplicate)
    }

    @Test fun theProbingGateGivesApplesReportedFigures() {
        val estimator = ReceiveBandwidthEstimator()
        var checked = 0
        for ((index, row) in rows(BandwidthEstimatorVectors.gated40To15).withIndex()) {
            estimator.notePacket(
                arrivalSeconds = row[0].trim().toDouble(),
                rtpTimestamp = row[1].toUInt(),
                sizeBytes = row[2].toInt(),
                marker = row[3] == "1",
                startsProbe = row[4].toIntOrNull() in listOf(2, 3, 6),
            )
            val expected = row[5].toIntOrNull() ?: continue
            checked += 1
            // One 8 kbit/s packing step absorbs the recorded times' rounding.
            assertTrue(abs(estimator.rctlKbps.toInt() - expected) <= 8, "row $index")
        }
        assertEquals(120, checked)
    }

    @Test fun theEstimateIsCappedAndPackedWithTheStableBit() {
        val estimator = ReceiveBandwidthEstimator()
        // Three 300 Mbit/s trains of 20 packets: the first sets the estimate, the next smooth it
        // at the 60 Mbit/s cap.
        for (frame in 0 until 3) {
            val start = 10.0 + frame.toDouble() / 60
            for (packet in 0 until 20) {
                estimator.calculate(
                    time = start + packet.toDouble() * 1_200 * 8 / 300_000_000,
                    rtpTimestamp = 1_000u + frame.toUInt() * 400u,
                    sizeBytes = 1_200,
                    inTrain = true,
                    endOfFrame = packet == 19,
                )
            }
        }
        assertTrue(abs(estimator.estimateBps - 60_000_000) <= 1)
        assertEquals(60_001u.toUShort(), estimator.rctlKbps)
    }

    @Test fun aProbeStartsOnFragmentsAndSlices() {
        assertTrue(ReceiveBandwidthEstimator.startsProbe(payloadFirstByte = (49 shl 1).toUByte()))
        assertTrue(ReceiveBandwidthEstimator.startsProbe(payloadFirstByte = (1 shl 1).toUByte()))
        assertFalse(ReceiveBandwidthEstimator.startsProbe(payloadFirstByte = (48 shl 1).toUByte()))
        assertFalse(ReceiveBandwidthEstimator.startsProbe(payloadFirstByte = (33 shl 1).toUByte()))
    }

    /** Until the first measurement the report says the Mac's own ceiling; then the estimate. */
    @Test fun theRateReportCarriesTheEstimate() {
        val epoch = TestTimeSource().markNow()
        val feedback = RateFeedback(epoch)
        feedback.received(ssrc = 1u, timestamp = 100u, at = epoch, size = 1200, marker = false, startsProbe = true)
        val before = assertNotNull(feedback.report(ssrc = 9u, now = epoch))
        assertContentEquals(byteArrayOf(0xEA.toByte(), 0x60), before.copyOfRange(before.size - 2, before.size))
        // A 40-packet picture arriving at 20 Mbit/s.
        val start = epoch + 3.seconds
        for (packet in 0 until 40) {
            feedback.received(
                ssrc = 1u, timestamp = 900u, at = start + (packet * 480).microseconds,
                size = 1200, marker = packet == 39, startsProbe = true,
            )
        }
        val estimate = feedback.bandwidthEstimate.toInt()
        assertTrue(estimate in 19_000..21_000)
        val after = assertNotNull(feedback.report(ssrc = 9u, now = start + 30.milliseconds))
        val field = ((after[after.size - 2].toInt() and 0xFF) shl 8) or (after[after.size - 1].toInt() and 0xFF)
        assertEquals(estimate, field)
    }
}
