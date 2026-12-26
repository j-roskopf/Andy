// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/Compression.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; zlib through java.util.zip.Inflater and Deflater.
package dev.sebastiano.geppetto.ard.protocol

import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

sealed class CompressionException(message: String) : Exception(message) {
    class Corrupt(val reason: String) : CompressionException(reason)

    /** The data inflates to more than the caller allowed. */
    class TooLarge(val limit: Int) : CompressionException("inflates to more than $limit bytes")

    /** The stream ended before producing the bytes the caller required. */
    class TooShort(val expected: Int, val actual: Int) :
        CompressionException("inflated to $actual bytes, expected $expected")
}

/**
 * A zlib inflater that lives as long as the stream it reads.
 *
 * RFB's zlib and ZRLE encodings each use one deflate stream for the whole session: every rectangle
 * is the next chunk, and later chunks refer back to earlier ones. Not thread-safe. [close] frees the
 * native stream early; otherwise the garbage collector does.
 */
class InflateStream : AutoCloseable {
    private val inflater = Inflater()

    /** Discards all history. The next chunk must start a new zlib stream. */
    fun reset() {
        inflater.reset()
    }

    override fun close() {
        inflater.end()
    }

    /**
     * Inflates the next chunk into exactly [expecting] bytes. (Upstream's `inflate(_:expecting:)`;
     * Kotlin cannot tell two overloads apart by their argument labels.)
     *
     * The output grows as data comes out rather than being allocated up front: [expecting] comes from
     * a header the peer wrote, and a small chunk must not make this allocate gigabytes.
     */
    fun inflateExactly(chunk: ByteArray, expecting: Int): ByteArray {
        if (expecting < 0) throw CompressionException.TooShort(expecting, 0)
        val initial = minOf(expecting.toLong(), maxOf(4096L, chunk.size * 8L)).toInt()
        val (output, written) = run(chunk, ByteArray(initial), expecting)
        if (written != expecting) throw CompressionException.TooShort(expecting, written)
        return output.copyOf(written)
    }

    /** Inflates the next chunk, however long it turns out to be, up to [limit] bytes. */
    fun inflate(chunk: ByteArray, limit: Int): ByteArray {
        val initial = minOf(limit.toLong(), maxOf(1024L, chunk.size * 4L)).toInt()
        val (output, written) = run(chunk, ByteArray(initial), limit)
        return output.copyOf(written)
    }

    private fun run(chunk: ByteArray, start: ByteArray, limit: Int): Pair<ByteArray, Int> {
        var output = start
        var written = 0
        inflater.setInput(chunk)
        try {
            while (true) {
                if (written == output.size) {
                    if (inflater.needsInput() || inflater.finished()) break
                    if (output.size >= limit) throw CompressionException.TooLarge(limit)
                    output = output.copyOf(minOf(limit.toLong(), maxOf(output.size * 2L, 4096L)).toInt())
                }
                val produced = inflater.inflate(output, written, output.size - written)
                written += produced
                // The end of a zlib stream: anything after it in this chunk is not ours to read.
                if (inflater.finished()) break
                if (inflater.needsDictionary()) throw CompressionException.Corrupt("zlib stream needs a preset dictionary")
                if (written < output.size) {
                    // Out of input with room to spare: this chunk is finished.
                    if (inflater.needsInput()) break
                    // No progress possible with input and room both left; zlib would report an error.
                    if (produced == 0) throw CompressionException.Corrupt("zlib made no progress")
                }
            }
        } catch (error: DataFormatException) {
            // A failed stream has no usable history; do not let later chunks decode against it.
            reset()
            throw CompressionException.Corrupt(error.message ?: "zlib data error")
        } catch (error: CompressionException) {
            reset()
            throw error
        } finally {
            if (!inflater.finished()) inflater.setInput(EMPTY)
        }
        return output to written
    }

    companion object {
        private val EMPTY = ByteArray(0)

        /** Inflates a complete, self-contained zlib stream. */
        fun inflateWhole(data: ByteArray, limit: Int): ByteArray = InflateStream().use { it.inflate(data, limit) }
    }
}

object Deflate {
    /**
     * Compresses [data] as a zlib stream that is flushed but not ended: no final block and no checksum
     * trailer. This is how a Mac frames pasteboard archives, and its inflater rejects a stream that ends.
     */
    fun compressSyncFlushed(data: ByteArray, level: Int = Deflater.BEST_COMPRESSION): ByteArray {
        val deflater = Deflater(level)
        try {
            deflater.setInput(data)
            // A sync flush is complete when it leaves room in the buffer.
            return drain({ produced, size -> produced < size }) { buffer ->
                deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
            }
        } finally {
            deflater.end()
        }
    }

    /** Compresses [data] as one complete zlib stream. */
    fun compress(data: ByteArray, level: Int = Deflater.BEST_COMPRESSION): ByteArray {
        val deflater = Deflater(level)
        try {
            deflater.setInput(data)
            deflater.finish()
            return drain({ _, _ -> deflater.finished() }) { buffer -> deflater.deflate(buffer) }
        } finally {
            deflater.end()
        }
    }

    /** Runs [step] until [isDone] says the deflater has nothing more. */
    private inline fun drain(isDone: (produced: Int, size: Int) -> Boolean, step: (ByteArray) -> Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val produced = step(buffer)
            output.write(buffer, 0, produced)
            if (isDone(produced, buffer.size)) break
        }
        return output.toByteArray()
    }
}
