// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/WireTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The keyboard-source stall test moved to the server parser tests.
package dev.sebastiano.geppetto.ard.wire

import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.testing.hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireReaderTest {
    @Test fun readsBigEndianFields() {
        val reader = WireReader(hex("01 0203 04050607 08090a0b0c0d0e0f fffe 4000000000000000"))
        assertEquals(0x01u, reader.u8())
        assertEquals(0x0203u, reader.u16())
        assertEquals(0x0405_0607u, reader.u32())
        assertEquals(0x0809_0a0b_0c0d_0e0fuL, reader.u64())
        assertEquals((-2).toShort(), reader.i16())
        assertEquals(2.0, reader.f64())
        assertTrue(reader.isAtEnd)
    }

    @Test fun truncationReportsTotalNeededFromStart() {
        val reader = WireReader(bytes(1, 2, 3))
        assertEquals(4, assertFailsWith<WireException.Truncated> { reader.u32() }.needed)
        assertEquals(0, reader.offset)
        val second = WireReader(bytes(1, 2, 3))
        second.u16()
        assertEquals(2 + 100, assertFailsWith<WireException.Truncated> { second.take(100) }.needed)
    }

    @Test fun worksOnRangesWithNonZeroStart() {
        val reader = WireReader(bytes(0xAA, 0xBB, 0x00, 0x2A, 0xCC), from = 2)
        assertEquals(42u, reader.u16())
        assertContentEquals(bytes(0xCC), reader.take(1))
        assertTrue(reader.isAtEnd)
    }

    @Test fun subReaderIsBoundedToItsLength() {
        val reader = WireReader(bytes(0, 2, 0xAA, 0xBB, 0xCC))
        val inner = reader.sub(reader.u16().toInt())
        assertTrue(inner.isBounded)
        assertEquals(0xAABBu, inner.u16())
        // The field's end is final: no amount of further input can make this read succeed.
        val error = assertFailsWith<WireException.Malformed> { inner.u8() }
        assertEquals("a field runs 1 bytes past the end of its 2-byte message", error.reason)
        assertEquals(0xCCu, reader.u8())
    }

    @Test fun writerMirrorsReader() {
        val writer = WireWriter()
        writer.u8(7)
        writer.u16(0xBEEF)
        writer.i32(-5)
        writer.f64(1.5)
        writer.padTo(20)
        val reader = WireReader(writer.data)
        assertEquals(7u, reader.u8())
        assertEquals(0xBEEFu, reader.u16())
        assertEquals(-5, reader.i32())
        assertEquals(1.5, reader.f64())
        assertEquals(5, reader.remaining)
    }
}

class InboundBufferTest {
    @Test fun consumesOnlyOnSuccess() {
        val buffer = InboundBuffer()
        buffer.append(bytes(0x00))
        assertNull(buffer.parse { it.u16() })
        assertEquals(1, buffer.count)
        buffer.append(bytes(0x05, 0xFF))
        assertEquals(5u.toUShort(), buffer.parse { it.u16() })
        assertEquals(1, buffer.count)
    }

    @Test fun doesNotRetryUntilEnoughBytesArrive() {
        val buffer = InboundBuffer()
        var attempts = 0
        fun attempt(): ByteArray? = buffer.parse { reader ->
            attempts += 1
            reader.take(reader.u32().toInt())
        }
        buffer.append(bytes(0, 0, 0, 100))
        assertNull(attempt())
        assertEquals(1, attempts)
        repeat(99) {
            buffer.append(bytes(1))
            assertNull(attempt())
        }
        assertEquals(1, attempts)
        buffer.append(bytes(1))
        assertEquals(100, attempt()?.size)
        assertEquals(2, attempts)
        assertTrue(buffer.isEmpty)
    }

    @Test fun malformedPropagatesAndConsumesNothing() {
        val buffer = InboundBuffer()
        buffer.append(bytes(9, 9))
        val error = assertFailsWith<WireException.Malformed> {
            buffer.parse<Int> { throw WireException.Malformed("bad") }
        }
        assertEquals("bad", error.reason)
        assertEquals(2, buffer.count)
    }

    @Test fun drainReturnsUnconsumedBytes() {
        val buffer = InboundBuffer()
        buffer.append(bytes(1, 2, 3, 4))
        buffer.parse { it.u8() }
        assertContentEquals(bytes(2, 3, 4), buffer.drain())
        assertTrue(buffer.isEmpty)
    }

    @Test fun survivesManyMessagesInOneLargeAppend() {
        val buffer = InboundBuffer()
        val writer = WireWriter()
        for (index in 0 until 50_000) {
            writer.u16(2)
            writer.u8(index and 0xff)
            writer.u8(index shr 8 and 0xff)
        }
        buffer.append(writer.data)
        var count = 0
        while (true) {
            val payload = buffer.parse { it.take(it.u16().toInt()) } ?: break
            assertContentEquals(bytes(count and 0xff, count shr 8 and 0xff), payload)
            count += 1
        }
        assertEquals(50_000, count)
    }
}
