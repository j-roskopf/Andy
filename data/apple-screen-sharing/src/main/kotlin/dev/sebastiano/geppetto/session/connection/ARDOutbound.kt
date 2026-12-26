// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDOutbound.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The AsyncStream is an unlimited Channel drained by a
// writer coroutine, Swift's Mutex is a JVM lock, room waiters are CompletableDeferreds, and a
// cancelled room wait ends with the coroutine's CancellationException.
package dev.sebastiano.geppetto.session.connection

import dev.sebastiano.geppetto.ard.crypto.RecordKeys
import dev.sebastiano.geppetto.ard.crypto.RecordSealer
import dev.sebastiano.geppetto.session.transport.ByteStream
import dev.sebastiano.geppetto.session.transport.TransportException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The single ordered path for everything the viewer sends.
 *
 * [send] never blocks and may be called from any thread. Sealing and queueing happen in one
 * critical section, so records reach the wire in the order they were sealed — the only order in
 * which the Mac can open them.
 */
internal class ARDOutbound(
    stream: ByteStream,
    /**
     * How long a room waiter waits while nothing at all is written before giving up: a peer that
     * advertises a zero window would otherwise hold it for ever.
     */
    private val stallTimeout: Duration = 30.seconds,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onFailure: (ARDException) -> Unit,
) {
    private class RoomWaiter(val id: Long, val limit: Int, val deferred: CompletableDeferred<Unit>)

    private val lock = Any()
    private var sealer: RecordSealer? = null
    private val queue = Channel<ByteArray>(Channel.UNLIMITED)
    private var isOpen = true
    private var failure: ARDException? = null

    /** Bytes handed to [send] and not yet written. */
    private var queued = 0

    /**
     * When the transport last took a chunk, or when the queue was last empty: the clock a room
     * waiter's patience runs on.
     */
    private var lastProgress = TimeSource.Monotonic.markNow()
    private val roomWaiters = mutableListOf<RoomWaiter>()
    private var nextWaiterID = 0L

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val writer: Job = scope.launch {
        for (chunk in queue) {
            try {
                stream.write(chunk)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val failure = ARDException.from(error)
                // Nothing queued will be written now: say so to everyone waiting and later.
                synchronized(lock) {
                    this@ARDOutbound.failure = this@ARDOutbound.failure ?: failure
                    isOpen = false
                    queue.close()
                }
                onFailure(failure)
                releaseWaiters()
                return@launch
            }
            val ready = synchronized(lock) {
                queued -= chunk.size
                lastProgress = TimeSource.Monotonic.markNow()
                val ready = roomWaiters.filter { queued < it.limit }
                roomWaiters.removeAll { queued < it.limit }
                ready
            }
            for (waiter in ready) waiter.deferred.complete(Unit)
        }
        releaseWaiters()
    }

    /** Ends every room wait: each then finds the connection failed or finished, and throws. */
    private fun releaseWaiters() {
        val (waiters, failure) = synchronized(lock) {
            val waiters = roomWaiters.toList()
            roomWaiters.clear()
            waiters to (failure ?: ARDException.ClosedByPeer)
        }
        for (waiter in waiters) waiter.deferred.completeExceptionally(failure)
    }

    /**
     * Takes a waiter out, if it is waiting, and ends its wait with [error]. False if it is not
     * waiting (yet, or any more).
     */
    private fun fail(id: Long, error: ARDException): Boolean {
        val waiter = synchronized(lock) {
            val index = roomWaiters.indexOfFirst { it.id == id }
            if (index < 0) null else roomWaiters.removeAt(index)
        }
        waiter?.deferred?.completeExceptionally(error)
        return waiter != null
    }

    /** Bytes handed to [send] and not yet written. */
    val queuedBytes: Int get() = synchronized(lock) { queued }

    /**
     * Waits until fewer than [limit] bytes are queued, so a bulk sender (a file transfer) keeps the
     * queue short: input queued behind it then waits milliseconds, not the length of the file.
     *
     * Throws the connection's failure (or [ARDException.ClosedByPeer] once it has finished), and
     * [ARDException.Transport] with [TransportException.TimedOut] after the stall timeout passes
     * with the transport taking nothing. Cancelling the caller ends the wait.
     */
    suspend fun waitForRoom(limit: Int) {
        val waiter: RoomWaiter
        synchronized(lock) {
            failure?.let { throw it }
            if (!isOpen) throw ARDException.ClosedByPeer
            if (queued < limit) return
            nextWaiterID += 1
            waiter = RoomWaiter(nextWaiterID, limit, CompletableDeferred())
            roomWaiters += waiter
        }
        try {
            coroutineScope {
                val watchdog = launch {
                    while (true) {
                        val idle = synchronized(lock) { lastProgress.elapsedNow() }
                        if (idle >= stallTimeout && fail(waiter.id, ARDException.Transport(TransportException.TimedOut()))) return@launch
                        delay(maxOf(stallTimeout - idle, 100.milliseconds))
                    }
                }
                try {
                    waiter.deferred.await()
                } finally {
                    watchdog.cancel()
                }
            }
        } finally {
            synchronized(lock) { roomWaiters.removeAll { it.id == waiter.id } }
        }
    }

    /** Queues one complete message. */
    fun send(message: ByteArray) {
        val failed = synchronized(lock) {
            if (failure != null || !isOpen) return
            // Waiting starts now if nothing was queued: an idle connection has made no progress to wait on.
            if (queued == 0) lastProgress = TimeSource.Monotonic.markNow()
            val sealer = sealer
            if (sealer != null) {
                try {
                    val sealed = sealer.seal(message)
                    queued += sealed.size
                    queue.trySend(sealed)
                    null
                } catch (error: Exception) {
                    // A message that cannot be sealed cannot be skipped either: the records after it
                    // would be out of sequence. The connection is over, as for a failed write.
                    ARDException.from(error).also {
                        failure = it
                        isOpen = false
                        queue.close()
                    }
                }
            } else {
                queued += message.size
                queue.trySend(message)
                null
            }
        } ?: return
        onFailure(failed)
        releaseWaiters()
    }

    /** From now on every message is sealed in records under [keys]. */
    fun startSealing(keys: RecordKeys) {
        try {
            val sealer = RecordSealer(keys)
            synchronized(lock) { this.sealer = sealer }
        } catch (error: Exception) {
            throw ARDException.from(error)
        }
    }

    /** Stops accepting messages. Already queued ones are still written; nobody waits for room any more. */
    fun finish() {
        synchronized(lock) {
            isOpen = false
            queue.close()
        }
        releaseWaiters()
    }

    /** Waits until everything queued before [finish] has been handed to the transport. */
    suspend fun drained() {
        writer.join()
    }

    fun cancel() {
        finish()
        scope.coroutineContext[Job]?.cancel()
    }
}
