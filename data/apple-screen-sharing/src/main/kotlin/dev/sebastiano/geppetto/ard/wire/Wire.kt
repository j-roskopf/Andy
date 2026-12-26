// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/Wire.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.wire

/** Why bytes from the peer could not be read as a message. */
sealed class WireException(message: String) : Exception(message) {
    /**
     * More bytes are required. [needed] is the smallest total length, counted from where parsing of
     * this message began, at which another attempt can make progress.
     */
    class Truncated(val needed: Int) : WireException("truncated: need $needed bytes")

    /** The bytes can never be a valid message, however many more arrive. */
    class Malformed(val reason: String) : WireException(reason)
}

/**
 * Reads big-endian fields from a byte range, refusing to read past its end.
 *
 * Every length taken from the wire goes through [take] or [skip], which bound it against what is
 * actually present. A claim that exceeds the bytes at hand is [WireException.Truncated].
 *
 * A reader made by [sub] is *bounded*: its end is the end of a length-framed field, so reading past
 * it is [WireException.Malformed]. Were it `Truncated`, the inbound buffer would wait for bytes that
 * can never change the outcome.
 */
class WireReader private constructor(
    private val bytes: ByteArray,
    /** Index of the first byte of this reader's view within [bytes]. */
    private val start: Int,
    private val end: Int,
    /** True when [end] is the end of a framed field rather than of the bytes received. */
    val isBounded: Boolean,
) {
    constructor(bytes: ByteArray, from: Int = 0, to: Int = bytes.size) : this(bytes, from, to, false)

    /** Bytes consumed so far, relative to the start of this reader's view. */
    var offset: Int = 0
        private set

    val remaining: Int get() = end - start - offset
    val isAtEnd: Boolean get() = remaining == 0

    private fun require(count: Int) {
        if (count < 0) throw WireException.Malformed("negative length")
        if (count > remaining) {
            if (isBounded) {
                throw WireException.Malformed(
                    "a field runs ${count - remaining} bytes past the end of its ${end - start}-byte message",
                )
            }
            throw WireException.Truncated(offset + count)
        }
    }

    private fun at(index: Int): Int = bytes[start + offset + index].toInt() and 0xFF

    fun u8(): UByte {
        require(1)
        val value = at(0)
        offset += 1
        return value.toUByte()
    }

    fun u16(): UShort {
        require(2)
        val value = (at(0) shl 8) or at(1)
        offset += 2
        return value.toUShort()
    }

    fun u32(): UInt {
        require(4)
        val value = (at(0) shl 24) or (at(1) shl 16) or (at(2) shl 8) or at(3)
        offset += 4
        return value.toUInt()
    }

    fun u64(): ULong {
        val high = u32()
        val low = u32()
        return (high.toULong() shl 32) or low.toULong()
    }

    fun i16(): Short = u16().toShort()

    fun i32(): Int = u32().toInt()

    fun f64(): Double = Double.fromBits(u64().toLong())

    /** The next [count] bytes, copied out. */
    fun take(count: Int): ByteArray {
        require(count)
        val base = start + offset
        offset += count
        return bytes.copyOfRange(base, base + count)
    }

    fun skip(count: Int) {
        require(count)
        offset += count
    }

    /** A bounded reader over the next [count] bytes, which are consumed from this one. */
    fun sub(count: Int): WireReader {
        require(count)
        val base = start + offset
        offset += count
        return WireReader(bytes, base, base + count, true)
    }

    /** Everything left, copied out. */
    fun rest(): ByteArray = take(remaining)
}

/** Builds a message from big-endian fields. */
class WireWriter(capacity: Int = 64) {
    private var buffer = ByteArray(maxOf(capacity, 16))

    var count: Int = 0
        private set

    /** The bytes written so far, copied out. */
    val data: ByteArray get() = buffer.copyOf(count)

    private fun ensure(extra: Int) {
        if (count + extra > buffer.size) {
            buffer = buffer.copyOf(maxOf(buffer.size * 2, count + extra))
        }
    }

    fun u8(value: UByte) = u8(value.toInt())

    fun u8(value: Int) {
        ensure(1)
        buffer[count++] = value.toByte()
    }

    fun u16(value: UShort) = u16(value.toInt())

    fun u16(value: Int) {
        ensure(2)
        buffer[count++] = (value ushr 8).toByte()
        buffer[count++] = value.toByte()
    }

    fun u32(value: UInt) = u32(value.toInt())

    fun u32(value: Int) {
        u16(value ushr 16)
        u16(value and 0xFFFF)
    }

    fun u64(value: ULong) = u64(value.toLong())

    fun u64(value: Long) {
        u32((value ushr 32).toInt())
        u32(value.toInt())
    }

    fun i16(value: Short) = u16(value.toInt() and 0xFFFF)

    fun i32(value: Int) = u32(value)

    fun f32(value: Float) = u32(value.toRawBits())

    fun f64(value: Double) = u64(value.toRawBits())

    fun bytes(value: ByteArray, from: Int = 0, to: Int = value.size) {
        val length = to - from
        ensure(length)
        value.copyInto(buffer, count, from, to)
        count += length
    }

    fun zeros(length: Int) {
        ensure(length)
        buffer.fill(0, count, count + length)
        count += length
    }

    /** Pads with zeros up to [length] total bytes. Does nothing if already that long. */
    fun padTo(length: Int) {
        if (count < length) zeros(length - count)
    }
}

/** Accumulates bytes from the transport and lets a parser consume whole messages from the front. */
class InboundBuffer {
    private var storage = ByteArray(4096)
    private var stored = 0
    private var consumed = 0

    /** Do not retry parsing until at least this many unconsumed bytes are present. */
    private var wanted = 0

    val count: Int get() = stored - consumed
    val isEmpty: Boolean get() = count == 0

    fun append(data: ByteArray, from: Int = 0, to: Int = data.size) {
        val length = to - from
        if (stored + length > storage.size) {
            if (consumed > 0) {
                storage.copyInto(storage, 0, consumed, stored)
                stored -= consumed
                consumed = 0
            }
            if (stored + length > storage.size) storage = storage.copyOf(maxOf(storage.size * 2, stored + length))
        }
        data.copyInto(storage, stored, from, to)
        stored += length
    }

    /**
     * Runs [parse] on the unconsumed bytes. On success the bytes it read are consumed. If it needs more
     * bytes, nothing is consumed and `null` is returned; the attempt is not repeated until enough have
     * arrived, so a message that trickles in is not re-parsed for every chunk.
     */
    fun <T : Any> parse(parse: (WireReader) -> T): T? {
        if (count < wanted) return null
        val reader = WireReader(storage, consumed, stored)
        return try {
            val value = parse(reader)
            consumed += reader.offset
            wanted = 0
            if (consumed == stored) {
                consumed = 0
                stored = 0
            }
            value
        } catch (truncated: WireException.Truncated) {
            wanted = maxOf(truncated.needed, count + 1)
            null
        }
    }

    /** Removes and returns every unconsumed byte. */
    fun drain(): ByteArray {
        val bytes = storage.copyOfRange(consumed, stored)
        consumed = 0
        stored = 0
        wanted = 0
        return bytes
    }
}
