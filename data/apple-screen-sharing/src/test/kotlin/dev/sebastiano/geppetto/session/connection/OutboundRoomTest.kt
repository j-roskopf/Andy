// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/FileTransferLocalTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only OutboundRoomTests is ported; the file-transfer
// tests are left out. A cancelled wait ends with the coroutine's CancellationException.
package dev.sebastiano.geppetto.session.connection

import dev.sebastiano.geppetto.session.transport.ByteStream
import dev.sebastiano.geppetto.session.transport.TransportException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.async
import kotlinx.coroutines.delay

/** The outbound queue's room waits, which an upload makes before each piece. */
class OutboundRoomTest {
    /** Takes no bytes at all, as a peer advertising a zero window does, or fails every write. */
    private class StuckStream(val fails: Boolean = false) : ByteStream {
        override suspend fun read(maxLength: Int): ByteArray? {
            delay(1.hours)
            return null
        }

        override suspend fun write(data: ByteArray) {
            if (fails) throw TransportException.Closed()
            delay(1.hours)
        }

        override suspend fun close() {}
    }

    private suspend fun waitOutcome(outbound: ARDOutbound, limit: Int = 1): Throwable? =
        try {
            outbound.waitForRoom(limit)
            null
        } catch (error: CancellationException) {
            error
        } catch (error: ARDException) {
            error
        }

    @Test
    fun aWaitEndsWhenItsTaskIsCancelled() = scripted {
        val outbound = ARDOutbound(StuckStream()) {}
        try {
            outbound.send(ByteArray(1000))
            val waiter = async { outbound.waitForRoom(1) }
            delay(100.milliseconds)
            waiter.cancel()
            assertTrue(runCatching { waiter.await() }.exceptionOrNull() is CancellationException)
        } finally {
            outbound.cancel()
        }
    }

    @Test
    fun aWaitGivesUpWhenNothingIsWritten() = scripted {
        val outbound = ARDOutbound(StuckStream(), stallTimeout = 300.milliseconds) {}
        try {
            outbound.send(ByteArray(1000))
            val started = TimeSource.Monotonic.markNow()
            val error = waitOutcome(outbound)
            assertEquals(ARDException.Transport(TransportException.TimedOut()), error)
            assertTrue(started.elapsedNow() < 5.seconds)
        } finally {
            outbound.cancel()
        }
    }

    @Test
    fun aWriteFailureEndsEveryWaitNowAndLater() = scripted {
        val failures = AtomicInteger(0)
        val outbound = ARDOutbound(StuckStream(fails = true)) { failures.incrementAndGet() }
        try {
            outbound.send(ByteArray(1000))
            assertEquals(ARDException.ClosedByPeer, waitOutcome(outbound))
            assertEquals(1, failures.get())
            outbound.send(ByteArray(1000))
            assertEquals(ARDException.ClosedByPeer, waitOutcome(outbound))
        } finally {
            outbound.cancel()
        }
    }

    @Test
    fun finishingEndsWaits() = scripted {
        val outbound = ARDOutbound(StuckStream()) {}
        try {
            outbound.send(ByteArray(1000))
            val waiter = async { waitOutcome(outbound) }
            delay(100.milliseconds)
            outbound.finish()
            assertIs<ARDException.ClosedByPeer>(waiter.await())
        } finally {
            outbound.cancel()
        }
    }
}
