// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto / Marionette PlayoutCushion.kt (rootshell-vnc constants, MIT).
package com.joetr.andy.mobile.data.screen

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Adaptive jitter-buffer cushion for 10ms AAC-ELD audio packets from macOS Screen Sharing.
 */
class PlayoutCushion(private val floor: Duration = INITIAL) {
    sealed interface Decision {
        data class Play(val leadIn: Duration) : Decision
        data object Drop : Decision
    }

    var target: Duration = floor
        private set
    var underruns = 0
        private set
    private var isPlaying = false
    private var calmSince: Duration? = null
    private var overSince: Duration? = null
    private var isDraining = false

    fun admit(queued: Duration, now: Duration): Decision {
        if (!isPlaying || queued <= Duration.ZERO) {
            if (isPlaying) {
                underruns++
                target = minOf(target + GROWTH, MAXIMUM)
            }
            isPlaying = true
            calmSince = now
            overSince = null
            isDraining = false
            return Decision.Play(target)
        }
        calmSince?.let {
            if (now - it >= CALM) {
                target = maxOf(target - SHRINK, floor)
                calmSince = now
            }
        }
        if (queued > target + EXCESS) isDraining = true
        if (queued > target + MARGIN) {
            val since = overSince
            if (since == null) overSince = now else if (now - since >= SETTLE) isDraining = true
        } else {
            overSince = null
        }
        if (isDraining) {
            if (queued > target) return Decision.Drop
            isDraining = false
            overSince = null
        }
        return Decision.Play(Duration.ZERO)
    }

    fun restart() {
        isPlaying = false
    }

    companion object {
        val INITIAL = 60.milliseconds
        val GROWTH = 40.milliseconds
        val MAXIMUM = 240.milliseconds
        val SHRINK = 20.milliseconds
        val CALM = 30.seconds
        val EXCESS = 200.milliseconds
        val MARGIN = 40.milliseconds
        val SETTLE = 2.seconds
    }
}
