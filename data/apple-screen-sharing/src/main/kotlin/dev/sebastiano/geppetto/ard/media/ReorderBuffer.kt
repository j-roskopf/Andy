// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/ReorderBuffer.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Times are kotlin.time marks and durations instead of
// ContinuousClock.
//
// The start-up hold and the time-based gap hold follow rootshell-vnc's AppleMediaRTPIngress
// (MIT, © 2026 Rootshell LLC, Kit Knox).
package dev.sebastiano.geppetto.ard.media

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Puts packets that overtook each other on the way back into sending order.
 *
 * A network may deliver a packet some places late; over Wi-Fi a packet four or more places late
 * in a keyframe's burst of hundreds is common. Read in arrival order that looks like a loss, which
 * costs a restart of the picture stream; held for a moment, the straggler usually turns up. A
 * packet is kept back only while one before it is missing, and only for [hold] after it
 * arrived, so a real loss costs that much latency and no more. The first packets of a stream are
 * held for [startupHold] so that the stream starts at the lowest number among them, not at
 * whichever overtook the others.
 *
 * Call [release] by [deadline] for packets to go out when no more arrive.
 */
class RTPReorderBuffer(
    hold: Duration = 15.milliseconds,
    startupHold: Duration = 8.milliseconds,
    /** Packets held at most; past this the oldest gap is given up on at once. */
    capacity: Int = 4096,
) {
    val hold: Duration = hold.coerceAtLeast(Duration.ZERO)
    val startupHold: Duration = startupHold.coerceAtLeast(Duration.ZERO)
    val capacity: Int = maxOf(0, capacity)

    private class Held(val packet: RTPPacket, val arrival: ComparableTimeMark)

    private var ssrc: UInt? = null
    private var isStarted = false
    private var startupDeadline: ComparableTimeMark? = null

    /** Where order is counted from before the stream starts: its first packet. */
    private var origin: UShort = 0u
    private var next: UShort = 0u

    /** Packets waiting, in sending order. */
    private val held = ArrayList<Held>()

    /** Since when the packets after the current gap have waited. */
    private var gapSince: ComparableTimeMark? = null
    private var lastArrival: ComparableTimeMark? = null

    val isHolding: Boolean get() = held.isNotEmpty()

    /** When [release] next has something to let go, if anything is waiting. */
    val deadline: ComparableTimeMark?
        get() {
            if (held.isEmpty()) return null
            return if (isStarted) gapSince?.let { it + hold } else startupDeadline
        }

    /** Forgets the stream, for one that starts over (a new offer): nothing held goes out. */
    fun reset() {
        ssrc = null
        isStarted = false
        startupDeadline = null
        origin = 0u
        next = 0u
        held.clear()
        gapSince = null
        lastArrival = null
    }

    /**
     * Takes one packet as it arrived; returns those now ready, in sending order. A gap in what
     * comes back is a loss.
     */
    fun push(packet: RTPPacket, at: ComparableTimeMark): List<RTPPacket> {
        val now = at
        val ready = release(now).toMutableList()
        try {
            if (packet.ssrc != ssrc) {
                // A new stream numbers its packets afresh; what waited for the old one goes out as it is.
                held.mapTo(ready) { it.packet }
                reset()
                ssrc = packet.ssrc
                origin = packet.sequence
                held += Held(packet, now)
                startupDeadline = now + startupHold
                return ready + release(now)
            }
            if (!isStarted) {
                insert(packet, now, relativeTo = origin)
                if (held.size > capacity) startupDeadline = now
                return ready + release(now)
            }
            val ahead = distance(packet.sequence, next)
            val lastArrival = lastArrival
            if (ahead < -SequenceTracker.MAXIMUM_LATENESS ||
                (ahead < 0 && lastArrival != null && now - lastArrival >= DISCONTINUITY_SILENCE)
            ) {
                // Further behind than any straggler can be: the sender jumped ahead by more than half
                // the number space. Go on from here; the gap is a loss like any other.
                held.mapTo(ready) { it.packet }
                held.clear()
                gapSince = null
                next = (packet.sequence + 1u).toUShort()
                return ready + packet
            }
            // Older than what has gone out already: it was given up on, or it is a repeat.
            if (ahead < 0) return ready
            if (ahead == 0) {
                next = (packet.sequence + 1u).toUShort()
                return ready + packet + releaseRun(now)
            }
            insert(packet, now, relativeTo = next)
            if (gapSince == null) gapSince = now
            while (held.size > capacity) ready += skipGap(now)
            return ready
        } finally {
            lastArrival = now
        }
    }

    /**
     * Releases what has waited long enough: a stream's first packets after the start-up hold, and
     * packets held for longer than [hold] behind a gap, gap and all.
     */
    fun release(at: ComparableTimeMark): List<RTPPacket> {
        val now = at
        if (held.isEmpty()) return emptyList()
        val ready = ArrayList<RTPPacket>()
        if (!isStarted) {
            val startupDeadline = startupDeadline
            if (startupDeadline == null || now < startupDeadline) return emptyList()
            isStarted = true
            next = held[0].packet.sequence
            ready += releaseRun(now)
        }
        while (true) {
            val since = gapSince ?: break
            if (now < since + hold) break
            ready += skipGap(now)
        }
        return ready
    }

    /** Puts a packet among the waiting ones in sending order, dropping a repeat. */
    private fun insert(packet: RTPPacket, now: ComparableTimeMark, relativeTo: UShort) {
        val base = relativeTo
        val place = distance(packet.sequence, base)
        var position = held.indexOfFirst { distance(it.packet.sequence, base) >= place }
        if (position < 0) position = held.size
        if (position < held.size && held[position].packet.sequence == packet.sequence) return
        held.add(position, Held(packet, now))
    }

    /** Gives up on the packets missing before the nearest waiting one, and releases from there. */
    private fun skipGap(now: ComparableTimeMark): List<RTPPacket> {
        val nearest = held.firstOrNull() ?: return emptyList()
        next = nearest.packet.sequence
        return releaseRun(now)
    }

    /**
     * Releases the waiting packets that now follow on without a gap. Those left behind the next
     * gap have waited since the earliest of them arrived.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun releaseRun(now: ComparableTimeMark): List<RTPPacket> {
        var count = 0
        while (count < held.size && held[count].packet.sequence == next) {
            next = (next + 1u).toUShort()
            count += 1
        }
        val ready = held.subList(0, count).map { it.packet }
        held.subList(0, count).clear()
        if (count > 0 || held.isEmpty()) {
            gapSince = held.minOfOrNull { it.arrival }
        }
        return ready
    }

    companion object {
        /**
         * A packet that seems older than what has gone out, arriving after the stream was silent
         * this long, is the stream carrying on from further ahead, not a straggler.
         */
        val DISCONTINUITY_SILENCE: Duration = 1.seconds

        /** How far [sequence] is ahead of [base], as a signed 16-bit difference. */
        private fun distance(sequence: UShort, base: UShort): Int = (sequence.toInt() - base.toInt()).toShort().toInt()
    }
}
