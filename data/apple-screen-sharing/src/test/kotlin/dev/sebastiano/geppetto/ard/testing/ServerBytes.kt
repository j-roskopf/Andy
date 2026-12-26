// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/TestSupport.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.testing

import dev.sebastiano.geppetto.ard.protocol.Deflate
import dev.sebastiano.geppetto.ard.protocol.Encoding
import dev.sebastiano.geppetto.ard.protocol.MiscStatus
import dev.sebastiano.geppetto.ard.protocol.PixelFormat
import dev.sebastiano.geppetto.ard.protocol.ServerEvent
import dev.sebastiano.geppetto.ard.protocol.ServerMessageParser
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireWriter

/** Parses every event out of [stream] when it arrives in the given chunk sizes. */
fun events(stream: ByteArray, chunkSizes: Iterable<Int>): List<ServerEvent> {
    val parser = ServerMessageParser()
    val buffer = InboundBuffer()
    val result = ArrayList<ServerEvent>()
    var offset = 0
    val sizes = chunkSizes.iterator()
    while (true) {
        while (true) result.add(parser.next(buffer) ?: break)
        if (offset >= stream.size) break
        val size = maxOf(1, if (sizes.hasNext()) sizes.next() else stream.size)
        val end = minOf(stream.size, offset + size)
        buffer.append(stream, offset, end)
        offset = end
    }
    return result
}

/** Builders for server-side bytes, used only to exercise the parser. */
object ServerBytes {
    fun update(rectangles: List<ByteArray>): ByteArray {
        val writer = WireWriter()
        writer.u8(0)
        writer.u8(0)
        writer.u16(rectangles.size)
        for (rectangle in rectangles) writer.bytes(rectangle)
        return writer.data
    }

    fun rectangle(x: Int = 0, y: Int = 0, width: Int = 0, height: Int = 0, encoding: Encoding, body: ByteArray = ByteArray(0)): ByteArray {
        val writer = WireWriter()
        writer.u16(x)
        writer.u16(y)
        writer.u16(width)
        writer.u16(height)
        writer.i32(encoding.rawValue)
        writer.bytes(body)
        return writer.data
    }

    fun counted32(payload: ByteArray): ByteArray {
        val writer = WireWriter()
        writer.u32(payload.size)
        writer.bytes(payload)
        return writer.data
    }

    fun counted16(payload: ByteArray): ByteArray {
        val writer = WireWriter()
        writer.u16(payload.size)
        writer.bytes(payload)
        return writer.data
    }

    fun status(status: MiscStatus): ByteArray {
        val raw = status.rawValue.toInt()
        return bytes(0x14, 0x00, 0x00, 0x04, 0x00, 0x01, raw shr 8, raw and 0xff)
    }

    /** `0x15`, whose fields are little-endian: feature 1, message 2, reply to 3, payload "ax". */
    val accessibility = hex("15 01000000 02000000 03000000 0200 6178")

    /** `0x23` with eight bytes after the fixed part. */
    val userRequest = hex("23 00 0016 0001 00000007 00000001 00000002 0102030405060708")

    /** `0x23` whose length is under the fixed part, which is read anyway. */
    val shortUserRequest = hex("23 00 0004 0001 00000009 00000000 00000000")
    const val systemInfoText = "<plist><dict><key>model</key><string>Mac</string></dict></plist>"
    val systemInfoPayload: ByteArray = Deflate.compress(systemInfoText.encodeToByteArray())

    /** `0x51` with a compressed payload. */
    val systemInfo: ByteArray = WireWriter().run {
        u8(0x51)
        u8(0)
        u32(18 + systemInfoPayload.size)
        u16(1)
        u32(9)
        u32(1)
        u32(systemInfoText.encodeToByteArray().size)
        u32(systemInfoPayload.size)
        bytes(systemInfoPayload)
        data
    }

    /** Screen edges in the order the layout writes them. */
    data class Edges(val top: Int, val left: Int, val bottom: Int, val right: Int)

    data class Screen(
        val id: Int,
        val density: Double,
        val scale: Double = 1.0,
        val points: Edges,
        val pixels: Edges,
        val flags: Int = 1,
    )

    fun layout(
        framebuffer: Pair<Int, Int>,
        current: Int?,
        flags: Long,
        screens: List<Screen>,
        declaredCount: Int? = null,
    ): ByteArray {
        val writer = WireWriter()
        writer.u16(5)
        writer.u16(screens.sumOf { it.points.right - it.points.left })
        writer.u16(screens.maxOfOrNull { it.points.bottom - it.points.top } ?: 0)
        writer.u16(framebuffer.first)
        writer.u16(framebuffer.second)
        writer.u32(current ?: -1)
        writer.u32(flags.toInt())
        writer.u16(declaredCount ?: screens.size)
        for (screen in screens) {
            writer.f64(screen.density)
            writer.f64(screen.scale)
            writer.u32(screen.id)
            for (edge in listOf(screen.points.top, screen.points.left, screen.points.bottom, screen.points.right)) writer.i16(edge.toShort())
            for (edge in listOf(screen.pixels.top, screen.pixels.left, screen.pixels.bottom, screen.pixels.right)) writer.i16(edge.toShort())
            writer.u32(screen.flags)
            PixelFormat.bgrx.write(writer)
        }
        return writer.data
    }
}
