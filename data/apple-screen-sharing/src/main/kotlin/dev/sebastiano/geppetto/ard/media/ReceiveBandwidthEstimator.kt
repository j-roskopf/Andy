// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/ReceiveBandwidthEstimator.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
//
// A port of rootshell-vnc's AppleMediaReceiveBandwidthEstimator (MIT, © 2026 Rootshell LLC, Kit Knox), itself a
// port of the estimator in Apple's viewer; its test vectors were recorded from Apple's.
package dev.sebastiano.geppetto.ard.media

import kotlin.math.abs

/**
 * The bandwidth estimate Apple's own viewer reports in the rate report (`RCTL`), from its
 * feedback-only screen receiver (statistics-collector mode 8, not on a cellular radio).
 *
 * A Mac sends each picture as one burst at the speed of the path, so the time a picture's packets
 * take to arrive measures what the path can carry. One picture's train is measured at most every
 * two seconds. The figure is a ceiling for the Mac's rate controller: measured on macOS 27.0.1,
 * a report of 30 000 kbit/s held its target at 27.9 Mbit/s and 10 000 at its 20.8 Mbit/s floor,
 * where 60 000 let it rise to 58.4 Mbit/s.
 */
class ReceiveBandwidthEstimator {
    enum class State(val rawValue: Int) {
        INITIALIZED(0),
        STABLE(1),
        TRENDING_UP(2),
        TRENDING_DOWN(3),
        JUMPED_UP(4),
        JUMPED_DOWN(5),
        NO_SAMPLE(6),
    }

    var estimateBps: Double = 0.0
        private set
    var state: State = State.INITIALIZED
        private set

    private var isInitialized = false
    private var trainTimestamp: UInt = 0u
    private var trainFirstArrival = 0.0
    private var trainLastArrival = 0.0
    private var trainBytes = 0
    private var trainPackets = 0
    private var divergeCount = 0
    private var divergeSum = 0.0
    private var divergeStart = 0.0

    private var lastProbeEnd = 0.0
    private var isProbing = false
    private var probeTimestamp: UInt = 0u

    /** RCTL bytes 18-19: kbps rounded down to a multiple of 8, plus one when stable. */
    val rctlKbps: UShort
        get() {
            val bps = minOf(estimateBps, UInt.MAX_VALUE.toDouble()).toLong().toUInt()
            if (bps == 0u) return 0u
            val kbps = ((bps / 1_000u) and 0x7F_FFF8u) + (if (state == State.STABLE) 1u else 0u)
            return minOf(kbps, UShort.MAX_VALUE.toUInt()).toUShort()
        }

    /**
     * Feed every received video RTP packet in arrival order. The probing gate
     * admits one frame's packet train after each two-second interval.
     */
    fun notePacket(
        arrivalSeconds: Double,
        rtpTimestamp: UInt,
        sizeBytes: Int,
        marker: Boolean,
        startsProbe: Boolean,
    ) {
        if (arrivalSeconds - lastProbeEnd < PROBING_INTERVAL_SECONDS) return
        val inTrain: Boolean
        if (startsProbe) {
            probeTimestamp = rtpTimestamp
            isProbing = true
            inTrain = true
        } else if (rtpTimestamp == probeTimestamp) {
            isProbing = true
            inTrain = true
        } else if (isProbing) {
            isProbing = false
            probeTimestamp = 0u
            inTrain = false
        } else {
            return
        }
        calculate(
            time = arrivalSeconds,
            rtpTimestamp = rtpTimestamp,
            sizeBytes = sizeBytes,
            inTrain = inTrain,
            endOfFrame = marker,
        )
        if (marker || !isProbing) {
            lastProbeEnd = arrivalSeconds
        }
    }

    private class Sample(val bps: Double, val bytes: Int, val packets: Int, val duration: Double)

    /** Native estimator step, fed without the probing gate. */
    fun calculate(
        time: Double,
        rtpTimestamp: UInt,
        sizeBytes: Int,
        inTrain: Boolean,
        endOfFrame: Boolean,
    ) {
        if (!isInitialized) {
            isInitialized = true
            trainTimestamp = if (inTrain) rtpTimestamp - 1u else rtpTimestamp
            divergeStart = time
            divergeCount = 0
        }

        var sample: Sample? = null
        fun completedTrain(): Sample? {
            if (trainBytes <= MINIMUM_TRAIN_BYTES) return null
            val duration = trainLastArrival - trainFirstArrival
            return Sample(8 * trainBytes.toDouble() / duration, trainBytes, trainPackets, duration)
        }

        if (inTrain && rtpTimestamp == trainTimestamp) {
            // The train's first packet anchors time and is not counted.
            trainLastArrival = maxOf(trainLastArrival, time)
            trainBytes += sizeBytes
            trainPackets += 1
            if (endOfFrame) sample = completedTrain()
        } else {
            // A new train re-applies the previous one, as native does.
            sample = completedTrain()
            trainBytes = 0
            trainPackets = 0
            trainTimestamp = rtpTimestamp
            trainFirstArrival = time
            trainLastArrival = 0.0
        }

        if (sample == null || !(sample.bps > 0)) return
        val accepted = if (estimateBps == 0.0) {
            sample.bps
        } else if (sample.packets < 1 || sample.bytes < MINIMUM_TRAIN_BYTES) {
            0.0
        } else {
            // Short trains are accepted: fast sudden-bandwidth detection is on.
            sample.bps
        }
        update(accepted, time)
    }

    private fun update(sampleBps: Double, time: Double) {
        if (!(sampleBps > 0)) {
            state = State.NO_SAMPLE
            return
        }
        val sample = minOf(sampleBps, MAXIMUM_DETECTABLE_BPS)
        val lower = sample <= BAND_FRACTION * estimateBps ||
            estimateBps - sample > BAND_MARGIN_BPS
        val higher = sample >= (1 + BAND_FRACTION) * estimateBps ||
            sample - estimateBps > BAND_MARGIN_BPS
        if (estimateBps == 0.0) {
            estimateBps = maxOf(sample, INITIAL_MINIMUM_BPS)
            state = State.INITIALIZED
            return
        }
        if (!lower && !higher) {
            estimateBps = 0.9 * estimateBps + 0.1 * sample
            divergeCount = 0
            divergeSum = 0.0
            state = State.STABLE
            return
        }

        val sustained = time - divergeStart >= DIVERGENCE_DURATION_SECONDS
        if (lower) {
            if (divergeCount >= 0) {
                divergeSum = 0.0
                divergeStart = time
                divergeCount = -1
            } else {
                divergeCount -= 1
            }
            state = State.TRENDING_DOWN
        } else {
            if (divergeCount > 0) {
                divergeCount += 1
            } else {
                divergeSum = 0.0
                divergeStart = time
                divergeCount = 1
            }
            state = State.TRENDING_UP
        }
        divergeSum += sample
        val count = abs(divergeCount)
        if ((count >= MINIMUM_DIVERGENT_SAMPLES && sustained) || count >= FAST_DIVERGENT_SAMPLES) {
            estimateBps = divergeSum / count.toDouble()
            state = if (divergeCount < 0) State.JUMPED_DOWN else State.JUMPED_UP
            divergeCount = 0
            divergeSum = 0.0
        }
    }

    companion object {
        const val MAXIMUM_DETECTABLE_BPS: Double = 60_000_000.0
        private const val MINIMUM_TRAIN_BYTES = 250
        private const val INITIAL_MINIMUM_BPS: Double = 100_000.0
        private const val BAND_MARGIN_BPS: Double = 200_000.0
        private const val BAND_FRACTION = 0.5
        private const val MINIMUM_DIVERGENT_SAMPLES = 4
        private const val FAST_DIVERGENT_SAMPLES = 10
        private const val DIVERGENCE_DURATION_SECONDS = 4.0
        private const val PROBING_INTERVAL_SECONDS = 2.0

        /**
         * HEVC fragmentation units (RFC 7798 type 49) and single VCL NAL units
         * open a probe.
         */
        fun startsProbe(payloadFirstByte: UByte): Boolean {
            val nalType = (payloadFirstByte.toInt() shr 1) and 0x3F
            return nalType == 49 || nalType < 32
        }
    }
}
