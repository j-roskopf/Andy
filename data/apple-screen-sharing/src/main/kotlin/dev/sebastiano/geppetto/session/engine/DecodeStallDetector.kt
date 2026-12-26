// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopDecode/Sources/RemoteDesktopDecode/DecodeStallDetector.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Times are kotlin.time marks passed in by the caller.
// A stall also needs [minimumPending] pictures without a result, and [forgetPending] is new.
//
// Adapted from rootshell-vnc's DecodeOutputStallDetector (MIT, © 2026 Rootshell LLC, Kit Knox).
package dev.sebastiano.geppetto.session.engine

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Notices a decoder that takes pictures in and gives nothing back.
 *
 * A hardware decoder can wedge with no error: pictures go in, no output or failure ever comes out,
 * and the picture freezes while every packet arrives fine. Only the counts tell. A still screen
 * sends no pictures, so silence alone is no stall. Not thread-safe: the caller serialises calls.
 */
class DecodeStallDetector(
    /** How long pictures may go in with nothing out before it is a stall. */
    val threshold: Duration = 1.seconds,
    /** How long after one recovery before another may be called for. */
    val cooldown: Duration = 2.seconds,
    /**
     * How many pictures must be in the decoder with no result before it can be a stall. Some
     * decoders hold one picture until the next one comes; on a nearly still screen that picture
     * waits for seconds, and is no stall.
     */
    val minimumPending: Int = 3,
) {
    private var submittedCount = 0
    private var deliveredCount = 0
    private var lastSubmitted = 0
    private var lastDelivered = 0
    private var stalledSince: ComparableTimeMark? = null
    private var lastRecovery: ComparableTimeMark? = null

    fun noteSubmitted() {
        submittedCount += 1
    }

    /** A picture noted as submitted was turned away by the decoder after all. */
    fun noteRefused() {
        if (submittedCount > deliveredCount) submittedCount -= 1
    }

    /** The decoder gave a result for a picture: an image, or a failure, either way a sign of life. */
    fun noteDelivered() {
        // A late result for a picture already forgotten counts for nothing.
        if (deliveredCount < submittedCount) deliveredCount += 1
    }

    /** The pictures in the decoder were thrown away with it: none of them can give a result now. */
    fun forgetPending() {
        deliveredCount = submittedCount
        lastDelivered = deliveredCount
        stalledSince = null
    }

    /**
     * Whether the decoder has stalled and should be rebuilt now. Says so once per stall, and not
     * again within the cooldown.
     */
    fun isStalled(now: ComparableTimeMark): Boolean {
        val newInput = submittedCount > lastSubmitted
        val newOutput = deliveredCount > lastDelivered
        lastSubmitted = submittedCount
        lastDelivered = deliveredCount
        if (newOutput) {
            stalledSince = null
            return false
        }
        if (!newInput) return false
        val since = stalledSince
        if (since == null) {
            stalledSince = now
            return false
        }
        val recovered = lastRecovery
        if (now - since < threshold || (recovered != null && now - recovered < cooldown)) return false
        if (submittedCount - deliveredCount < minimumPending) return false
        lastRecovery = now
        // The recovery throws the decoder's pictures away.
        forgetPending()
        return true
    }
}
