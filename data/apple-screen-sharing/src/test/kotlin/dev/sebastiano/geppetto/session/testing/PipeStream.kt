// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/ScriptedMac.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only PipeHalf, PipeStream and DeflateStream are in
// this file; the actor is a lock with a signal that wakes waiting coroutines, and DeflateStream
// uses java.util.zip.Deflater.
package dev.sebastiano.geppetto.session.testing

import dev.sebastiano.geppetto.session.transport.ByteStream
import java.util.zip.Deflater
import kotlinx.coroutines.CompletableDeferred

/** One direction of an in-memory byte pipe. */
class PipeHalf {
    private val lock = Any()
    private var buffer = ByteArray(0)
    private var isClosed = false

    /** While set, writes wait, as on a path whose window is shut. */
    private var isStalled = false

    /** Completed, and replaced, whenever anything changes. */
    private var changed = CompletableDeferred<Unit>()

    private fun signal() {
        changed.complete(Unit)
        changed = CompletableDeferred()
    }

    fun setStalled(stalled: Boolean) = synchronized(lock) {
        isStalled = stalled
        signal()
    }

    suspend fun append(data: ByteArray) {
        while (true) {
            val wait = synchronized(lock) {
                if (isStalled && !isClosed) {
                    changed
                } else {
                    if (!isClosed) {
                        buffer += data
                        signal()
                    }
                    null
                }
            } ?: return
            wait.await()
        }
    }

    fun close() = synchronized(lock) {
        isClosed = true
        signal()
    }

    val availableCount: Int get() = synchronized(lock) { buffer.size }

    val isClosedNow: Boolean get() = synchronized(lock) { isClosed }

    val firstAvailableByte: Byte? get() = synchronized(lock) { buffer.firstOrNull() }

    fun takeAvailable(): ByteArray = synchronized(lock) {
        val taken = buffer
        buffer = ByteArray(0)
        taken
    }

    suspend fun read(maxLength: Int): ByteArray? {
        while (true) {
            val wait = synchronized(lock) {
                if (buffer.isNotEmpty()) {
                    val count = minOf(maxLength, buffer.size)
                    val chunk = buffer.copyOf(count)
                    buffer = buffer.copyOfRange(count, buffer.size)
                    return chunk
                }
                if (isClosed) return null
                changed
            }
            wait.await()
        }
    }
}

/**
 * One end of an in-memory connection. [chunkLimit] caps how much a read returns, to show the
 * reader every way a stream can be split.
 */
class PipeStream(
    private val incoming: PipeHalf,
    private val outgoing: PipeHalf,
    private val chunkLimit: Int = Int.MAX_VALUE,
) : ByteStream {
    companion object {
        fun pair(clientChunkLimit: Int = Int.MAX_VALUE): Pair<PipeStream, PipeStream> {
            val a = PipeHalf()
            val b = PipeHalf()
            return PipeStream(a, b, clientChunkLimit) to PipeStream(b, a)
        }
    }

    override suspend fun read(maxLength: Int): ByteArray? = incoming.read(maxOf(1, minOf(maxLength, chunkLimit)))

    override suspend fun write(data: ByteArray) {
        outgoing.append(data)
    }

    fun readAvailable(): ByteArray = incoming.takeAvailable()

    fun availableCount(): Int = incoming.availableCount

    /** The next byte to be read, if it has arrived, without reading it. */
    fun peekFirstByte(): Byte? = incoming.firstAvailableByte

    override suspend fun close() {
        outgoing.close()
        incoming.close()
    }

    fun stallIncoming(stalled: Boolean) {
        incoming.setStalled(stalled)
    }

    /**
     * The other end has closed the connection (or this one has), whether or not what it wrote
     * before has been read.
     */
    val isIncomingClosed: Boolean get() = incoming.isClosedNow

    suspend fun readExactly(count: Int): ByteArray {
        var collected = ByteArray(0)
        while (collected.size < count) {
            val chunk = read(count - collected.size) ?: throw ScriptedMac.Failure.ViewerHungUp()
            collected += chunk
        }
        return collected
    }
}

/** A deflate stream kept open across rectangles and flushed at the end of each, as a Mac's is. */
class DeflateStream(level: Int = 6) {
    private val deflater = Deflater(level)

    fun chunk(data: ByteArray): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        deflater.setInput(data)
        while (true) {
            val produced = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
            output.write(buffer, 0, produced)
            if (produced < buffer.size) break
        }
        return output.toByteArray()
    }
}
