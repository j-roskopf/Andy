// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/ServerParserTests.swift (upstream 854290c),
// with shortFieldInAFramedBodyDoesNotStallTheBuffer from WireTests.swift.
// Changed: translated from Swift to Kotlin. Random tests use kotlin.random.Random with upstream's seeds
// instead of upstream's SplitMix64 generator, so they draw other values. The parametrised tests loop
// over their arguments. Nothing is left out. Added, not upstream:
// transferMessagesAreFramedByTheirOwnLengths.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.ServerBytes
import dev.sebastiano.geppetto.ard.testing.ServerBytes.Edges
import dev.sebastiano.geppetto.ard.testing.ServerBytes.Screen
import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.testing.events
import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.testing.toHex
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import java.util.zip.Deflater
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerMessageParserTest {
    @Test fun parsesEveryKind() {
        val parsed = events(sampleStream, listOf(sampleStream.size))
        val summary = parsed.map { event ->
            when (event) {
                is ServerEvent.UpdateBegan -> "begin(${event.rectangleCount})"
                ServerEvent.UpdateEnded -> "end"
                ServerEvent.Bell -> "bell"
                is ServerEvent.CutText -> "cut(${event.text})"
                is ServerEvent.Status -> "status(${event.status.rawValue})"
                is ServerEvent.Pasteboard ->
                    "pasteboard(${event.data.token},${event.data.isPromisesOnly},${event.data.uncompressedLength},${event.data.compressed.size})"
                is ServerEvent.Drag -> "drag(${event.drag.token},${event.drag.compressed.size})"
                is ServerEvent.DropDestination -> "drop(${event.destination.token},${event.destination.path})"
                is ServerEvent.FileTransfer -> "file(${event.message.transferID},${event.message.command})"
                is ServerEvent.Notice -> when (val notice = event.notice) {
                    is ServerNotice.Accessibility ->
                        "accessibility(${notice.feature},${notice.message},${notice.replyTo},${notice.payload.toHex()})"
                    is ServerNotice.UserRequest ->
                        "request(${notice.version},${notice.request},${notice.first},${notice.second},${notice.extra.toHex()})"
                    is ServerNotice.SystemInfo ->
                        "system(${notice.version},${notice.senderToken},${notice.flags},${notice.inflatedLength},${notice.payload.size})"
                    is ServerNotice.Unusable -> "unusable(${notice.type})"
                }
                is ServerEvent.Rectangle -> {
                    val rectangle = event.rectangle
                    when (val body = rectangle.body) {
                        is RectangleBody.Raw -> "raw(${body.data.size})"
                        is RectangleBody.Zlib -> "zlib(${body.data.size})"
                        is RectangleBody.Zrle -> "zrle(${body.data.size})"
                        is RectangleBody.Adaptive -> "adaptive(${body.data.size})"
                        is RectangleBody.Rekey -> "rekey"
                        is RectangleBody.CursorImage -> "cursor(${body.cacheID},${body.deflated.size})@${rectangle.header.x},${rectangle.header.y}"
                        RectangleBody.CursorPosition -> "cursorPos(${rectangle.header.x},${rectangle.header.y})"
                        is RectangleBody.DisplayLayout -> "layout(${body.layout.screens.size})"
                        is RectangleBody.KeyboardSource -> "keyboard(${body.source.inputSourceID},${body.source.isSecureInputActive})"
                        is RectangleBody.MediaStream -> "media(${body.data.size})"
                        RectangleBody.DesktopSize -> "desktopSize(${rectangle.header.width}x${rectangle.header.height})"
                        RectangleBody.LastRectangle -> "last"
                        RectangleBody.Ignored -> "ignored"
                        is RectangleBody.Unusable -> "unusable"
                    }
                }
            }
        }
        assertEquals(
            listOf(
                "status(4)", "bell",
                "begin(1)", "layout(2)", "end",
                "begin(7)", "cursor(7,3)@2,1", "cursor(7,0)@0,0", "cursorPos(10,20)", "keyboard(com.apple.keylayout.ABC,true)",
                "ignored", "ignored", "media(3)", "end",
                "begin(5)", "raw(16)", "zlib(300)", "zrle(5)", "adaptive(2)", "desktopSize(800x600)", "end",
                "cut(hello)", "pasteboard(42,true,16,3)",
                "begin(0)", "end",
                "begin(65535)", "raw(4)", "last", "end",
                "status(2)",
                "accessibility(1,2,3,6178)", "request(1,7,1,2,0102030405060708)", "request(1,9,0,0,)",
                "system(1,9,1,${ServerBytes.systemInfoText.encodeToByteArray().size},${ServerBytes.systemInfoPayload.size})",
            ),
            summary,
        )
    }

    @Test fun noticesDescribeThemselves() {
        val parsed = events(ServerBytes.systemInfo, listOf(ServerBytes.systemInfo.size))
        val notice = assertIs<ServerEvent.Notice>(parsed.first()).notice
        // The payload is inflated for the diagnostic line.
        assertTrue(notice.description.contains(ServerBytes.systemInfoText))
    }

    @Test fun badSystemInfoIsSteppedOver() {
        // A payload length past the end of the message: the message's own length still frames it.
        val stream = hex("51 00 00000015 0001 00000009 00000000 00000000 00000099 aabbcc") + bytes(0x02)
        val parsed = events(stream, listOf(stream.size))
        assertEquals(2, parsed.size)
        assertEquals(ServerEvent.Bell, parsed.last())
        val notice = assertIs<ServerNotice.Unusable>(assertIs<ServerEvent.Notice>(parsed.first()).notice)
        assertEquals(0x51.toUByte(), notice.type)
    }

    @Test fun transferMessagesAreFramedByTheirOwnLengths() {
        // Not upstream: drag, drop and file-transfer messages, fed one byte at a time.
        val drop = hex("1e 000000 00000005 00000004") + "/tmp".encodeToByteArray()
        val drag = hex("20 000000 00000001 00000010 00000003 aabbcc")
        val file = hex("22 00 00000008 0001 0005 00000002")
        val stream = drop + drag + file + bytes(0x02)
        val parsed = events(stream, List(stream.size) { 1 })
        assertEquals(
            listOf(
                ServerEvent.DropDestination(DropDestination(5u, "/tmp")),
                ServerEvent.Drag(DragPasteboard(1u, 16u, hex("aabbcc"))),
                ServerEvent.FileTransfer(FileTransferMessage(2u, FileTransferMessage.Body.Stop)),
                ServerEvent.Bell,
            ),
            parsed,
        )
        assertFailsWith<WireException.Malformed> { events(hex("22 00 00100000"), listOf(6)) }
        assertFailsWith<WireException.Malformed> { events(hex("20 000000 00000001 00000010 7fffffff"), listOf(16)) }
        assertFailsWith<WireException.Malformed> { events(hex("1e 000000 00000005 7fffffff"), listOf(12)) }
    }

    @Test fun sameEventsAtEveryChunking() {
        val stream = sampleStream
        val reference = events(stream, listOf(stream.size))
        // One byte at a time: every possible split point at once.
        assertEquals(reference, events(stream, List(stream.size) { 1 }))
        for (split in 1 until stream.size) {
            assertEquals(reference, events(stream, listOf(split, stream.size - split)), "split at $split")
        }
        val random = Random(7)
        repeat(200) {
            val sizes = List(stream.size) { random.nextInt(1, 98) }
            assertEquals(reference, events(stream, sizes))
        }
    }

    @Test fun rekeyRectangleCarriesExactlyItsBody() {
        val body = ByteArray(36) { it.toByte() }
        val stream = ServerBytes.update(listOf(ServerBytes.rectangle(encoding = Encoding.appleRekey, body = body))) + bytes(0xEE, 0xEE, 0xEE)
        val parser = ServerMessageParser()
        val buffer = InboundBuffer()
        buffer.append(stream)
        assertEquals(ServerEvent.UpdateBegan(1), parser.next(buffer))
        val rectangle = assertIs<ServerEvent.Rectangle>(parser.next(buffer)).rectangle
        val rekey = assertIs<RectangleBody.Rekey>(rectangle.body)
        assertContentEquals(body, rekey.data)
        // What follows is ciphertext and must still be in the buffer, untouched.
        assertContentEquals(bytes(0xEE, 0xEE, 0xEE), buffer.drain())
        assertEquals(ServerEvent.UpdateEnded, parser.next(buffer))
        assertFalse(parser.isInsideUpdate)
    }

    @Test fun unknownMessageTypeIsFatal() {
        val error = assertFailsWith<WireException.Malformed> { events(bytes(0x7f, 0, 0, 0), listOf(4)) }
        assertEquals("server message type 0x7f", error.reason)
    }

    @Test fun unrequestedEncodingIsFatal() {
        val stream = ServerBytes.update(listOf(ServerBytes.rectangle(encoding = Encoding(5))))
        val error = assertFailsWith<WireException.Malformed> { events(stream, listOf(stream.size)) }
        assertEquals("rectangle encoding 0x5 was never requested", error.reason)
    }

    @Test fun oversizedPixelPayloadIsRefusedBeforeWaitingForIt() {
        for (encoding in listOf(Encoding.zlib, Encoding.zrle, Encoding.appleAdaptive)) {
            val stream = ServerBytes.update(listOf(ServerBytes.rectangle(width = 1, height = 1, encoding = encoding, body = hex("7fffffff"))))
            assertFailsWith<WireException> { events(stream, listOf(stream.size)) }
        }
    }

    @Test fun oversizedCursorAndPasteboardAreRefused() {
        val cursor = ServerBytes.update(listOf(ServerBytes.rectangle(encoding = Encoding.appleCursorImage, body = hex("00000001 40000000"))))
        assertFailsWith<WireException> { events(cursor, listOf(cursor.size)) }
        val pasteboard = hex("1f 00 00 00 00000000 00000010 7fffffff")
        assertFailsWith<WireException> { events(pasteboard, listOf(pasteboard.size)) }
        val inflated = hex("1f 00 00 00 00000000 7fffffff 00000000")
        assertFailsWith<WireException> { events(inflated, listOf(inflated.size)) }
    }

    @Test fun shortStatusIsSteppedOver() {
        val stream = hex("14 00 0002 0001") + ServerBytes.status(MiscStatus.heartbeat)
        assertEquals(
            listOf(ServerEvent.Notice(ServerNotice.Unusable(0x14u, "status of 2 bytes")), ServerEvent.Status(MiscStatus.heartbeat)),
            events(stream, listOf(stream.size)),
        )
    }

    @Test fun unusableLayoutIsSteppedOver() {
        val one = Edges(0, 0, 10, 10)
        val payloads = listOf(
            ServerBytes.layout(10 to 10, null, 0, emptyList()),
            ServerBytes.layout(0 to 0, null, 0, listOf(Screen(1, 1.0, points = one, pixels = one))),
            ServerBytes.layout(10 to 10, null, 0, listOf(Screen(1, 1.0, points = Edges(0, 0, 0, 0), pixels = Edges(0, 0, 0, 0)))),
            ServerBytes.layout(10 to 10, null, 0, listOf(Screen(1, 1.0, points = one, pixels = one)), declaredCount = 26),
        )
        for (payload in payloads) {
            // A headless Mac, a user switch or a display being torn down can produce these; the next
            // layout follows, and the session must still be there to read it.
            val stream = ServerBytes.update(
                listOf(
                    ServerBytes.rectangle(encoding = Encoding.appleDisplayLayout, body = ServerBytes.counted16(payload)),
                    ServerBytes.rectangle(encoding = Encoding.appleDisplayLayout, body = ServerBytes.counted16(layoutPayload)),
                ),
            )
            val parsed = events(stream, listOf(stream.size))
            assertEquals(4, parsed.size, "expected an unusable layout, then a usable one: $parsed")
            assertIs<RectangleBody.Unusable>(assertIs<ServerEvent.Rectangle>(parsed[1]).rectangle.body)
            val good = assertIs<RectangleBody.DisplayLayout>(assertIs<ServerEvent.Rectangle>(parsed[2]).rectangle.body)
            assertEquals(2, good.layout.screens.size)
        }
    }

    @Test fun survivesRandomMutationWithoutCrashing() {
        val random = Random(2026)
        repeat(3000) {
            val mutated = sampleStream.toMutableList()
            repeat(random.nextInt(1, 7)) {
                val index = random.nextInt(mutated.size)
                when (random.nextInt(3)) {
                    0 -> mutated[index] = random.nextInt(256).toByte()
                    1 -> mutated.removeAt(index)
                    else -> mutated.add(index, random.nextInt(256).toByte())
                }
            }
            val data = mutated.toByteArray()
            try {
                events(data, listOf(random.nextInt(1, 65), data.size))
            } catch (_: WireException) {
            }
        }
    }

    @Test fun shortFieldInAFramedBodyDoesNotStallTheBuffer() {
        // A 0x455 keyboard-source rectangle whose name length runs past its own 4-byte body, followed
        // by a bell. An unbounded sub-reader would wait for ever for the name.
        val buffer = InboundBuffer()
        val parser = ServerMessageParser()
        buffer.append(
            ServerBytes.update(
                listOf(ServerBytes.rectangle(encoding = Encoding.appleKeyboardSource, body = ServerBytes.counted16(hex("0001 0000")))),
            ) + bytes(0x02),
        )
        assertEquals(ServerEvent.UpdateBegan(1), parser.next(buffer))
        assertIs<RectangleBody.Unusable>(assertIs<ServerEvent.Rectangle>(parser.next(buffer)).rectangle.body)
        assertEquals(ServerEvent.UpdateEnded, parser.next(buffer))
        assertEquals(ServerEvent.Bell, parser.next(buffer))
        assertTrue(buffer.isEmpty)
    }

    companion object {
        val layoutPayload = ServerBytes.layout(
            framebuffer = 4480 to 1800, current = null, flags = 0x4,
            screens = listOf(
                Screen(id = 4, density = 2.0, points = Edges(0, 0, 900, 1600), pixels = Edges(0, 0, 1800, 3200)),
                Screen(id = 1, density = 1.0, points = Edges(0, 1600, 800, 2880), pixels = Edges(0, 3200, 800, 4480), flags = 0),
            ),
        )

        /** A stream touching every message and rectangle kind the parser knows. */
        val sampleStream: ByteArray = run {
            var stream = ByteArray(0)
            stream += ServerBytes.status(MiscStatus.heartbeat)
            stream += bytes(0x02) // bell
            stream += ServerBytes.update(
                listOf(ServerBytes.rectangle(encoding = Encoding.appleDisplayLayout, body = ServerBytes.counted16(layoutPayload))),
            )
            stream += ServerBytes.update(
                listOf(
                    ServerBytes.rectangle(
                        x = 2, y = 1, width = 16, height = 16, encoding = Encoding.appleCursorImage,
                        body = hex("00000007") + ServerBytes.counted32(bytes(1, 2, 3)),
                    ),
                    ServerBytes.rectangle(encoding = Encoding.appleCursorImage, body = hex("00000007 00000000")),
                    ServerBytes.rectangle(x = 10, y = 20, encoding = Encoding.appleCursorPosition),
                    ServerBytes.rectangle(
                        encoding = Encoding.appleKeyboardSource,
                        body = ServerBytes.counted16(hex("0001 00000001 0017") + "com.apple.keylayout.ABC".encodeToByteArray()),
                    ),
                    ServerBytes.rectangle(
                        encoding = Encoding.appleVendorKeysyms,
                        body = ServerBytes.counted16(hex("0001 0004 1008fd00 1008fd01 1008fd02 1008fd03")),
                    ),
                    ServerBytes.rectangle(encoding = Encoding.appleDisplayInfo, body = hex("0800 0600 00000000 0001") + ByteArray(0x1c)),
                    ServerBytes.rectangle(encoding = Encoding.appleMediaStream, body = ServerBytes.counted16(bytes(9, 8, 7))),
                ),
            )
            stream += ServerBytes.update(
                listOf(
                    ServerBytes.rectangle(x = 0, y = 0, width = 2, height = 2, encoding = Encoding.raw, body = ByteArray(16) { 0x55 }),
                    ServerBytes.rectangle(
                        x = 4, y = 4, width = 64, height = 64, encoding = Encoding.zlib,
                        body = ServerBytes.counted32(ByteArray(300) { 0xAB.toByte() }),
                    ),
                    ServerBytes.rectangle(
                        x = 4, y = 4, width = 64, height = 64, encoding = Encoding.zrle,
                        body = ServerBytes.counted32(ByteArray(5) { 0xCD.toByte() }),
                    ),
                    ServerBytes.rectangle(x = 8, y = 8, width = 8, height = 8, encoding = Encoding.appleAdaptive, body = ServerBytes.counted32(bytes(4, 4))),
                    ServerBytes.rectangle(width = 800, height = 600, encoding = Encoding.desktopSize),
                ),
            )
            stream += hex("03 000000 00000005") + "hello".encodeToByteArray()
            stream += hex("1f 00 01 00 0000002a 00000010 00000003 aabbcc")
            stream += ServerBytes.update(emptyList())
            // RFB's open-ended update: a count of 0xffff closed by a LastRect.
            stream += hex("00 00 ffff") +
                ServerBytes.rectangle(x = 1, y = 1, width = 1, height = 1, encoding = Encoding.raw, body = ByteArray(4)) +
                ServerBytes.rectangle(encoding = Encoding.lastRect)
            stream += ServerBytes.status(MiscStatus.pasteboardChanged)
            stream += ServerBytes.accessibility
            stream += ServerBytes.userRequest
            stream += ServerBytes.shortUserRequest
            stream += ServerBytes.systemInfo
            stream
        }
    }
}

class DisplayLayoutTest {
    @Test fun parsesMixedDensityCombinedLayout() {
        val layout = DisplayLayout.parse(WireReader(ServerMessageParserTest.layoutPayload))
        assertEquals(5u, layout.version)
        assertNull(layout.currentScreen)
        assertEquals(DisplayLayout.Flags.onConsole, layout.flags)
        assertEquals(listOf(4480, 1800), listOf(layout.framebufferWidth, layout.framebufferHeight))
        assertEquals(listOf(4u, 1u), layout.screens.map { it.id })
        val retina = layout.screens[0]
        assertEquals(2.0, retina.density)
        assertEquals(listOf(1600, 900, 3200, 1800), listOf(retina.pointWidth, retina.pointHeight, retina.pixelWidth, retina.pixelHeight))
        assertTrue(DisplayLayout.Screen.Flags.main in retina.flags)
        val standard = layout.screens[1]
        assertEquals(listOf(3200, 0, 1280, 800), listOf(standard.pixelLeft, standard.pixelTop, standard.pixelWidth, standard.pixelHeight))
        assertEquals(1600, standard.pointLeft)
    }

    @Test fun virtualDisplayAtLoginWindow() {
        val payload = ServerBytes.layout(
            framebuffer = 2880 to 1800, current = null, flags = 0x15,
            screens = listOf(Screen(id = 9, density = 2.0, points = Edges(0, 0, 900, 1440), pixels = Edges(0, 0, 1800, 2880), flags = 0x5)),
        )
        val layout = DisplayLayout.parse(WireReader(payload))
        assertTrue(DisplayLayout.Flags.onVirtualDisplay in layout.flags)
        assertTrue(DisplayLayout.Flags.loginWindow in layout.flags)
        assertTrue(DisplayLayout.Screen.Flags.dynamicVirtual in layout.screens[0].flags)
    }

    @Test fun derivesDensityWhenMacStatesNone() {
        val payload = ServerBytes.layout(
            framebuffer = 1440 to 900, current = 3, flags = 0x4,
            screens = listOf(Screen(id = 3, density = 0.0, scale = 0.5, points = Edges(0, 0, 900, 1440), pixels = Edges(0, 0, 900, 1440))),
        )
        val layout = DisplayLayout.parse(WireReader(payload))
        assertEquals(3u, layout.currentScreen)
        assertEquals(2.0, layout.screens[0].density)
        assertEquals(0.5, layout.screens[0].serverScale)
    }

    @Test fun keepsFirstOfAMirrorSetAndDropsUnusableRecords() {
        val payload = ServerBytes.layout(
            framebuffer = 1920 to 1080, current = null, flags = 0x4,
            screens = listOf(
                Screen(id = 1, density = 1.0, points = Edges(0, 0, 1080, 1920), pixels = Edges(0, 0, 1080, 1920), flags = 0x3),
                Screen(id = 2, density = 1.0, points = Edges(0, 0, 1080, 1920), pixels = Edges(0, 0, 1080, 1920), flags = 0x2),
                Screen(id = 3, density = 1.0, points = Edges(0, 0, 0, 0), pixels = Edges(0, 0, 0, 0)),
                Screen(id = 4, density = 9.0, points = Edges(0, 1920, 100, 2020), pixels = Edges(0, 1920, 100, 2020)),
            ),
        )
        val layout = DisplayLayout.parse(WireReader(payload))
        // 4 states an impossible density but its bounds give 1, so it stays.
        assertEquals(listOf(1u, 4u), layout.screens.map { it.id })
        assertEquals(1.0, layout.screens[1].density)
    }

    @Test fun flagsInEitherByteOrder() {
        fun flags(raw: Long): DisplayLayout.Flags {
            val one = Edges(0, 0, 10, 10)
            return DisplayLayout.parse(
                WireReader(ServerBytes.layout(10 to 10, null, raw, listOf(Screen(1, 1.0, points = one, pixels = one)))),
            ).flags
        }
        // macOS 27 writes big-endian.
        assertEquals(DisplayLayout.Flags.onVirtualDisplay + DisplayLayout.Flags.onConsole, flags(0x5))
        // A release that wrote them little-endian.
        assertEquals(DisplayLayout.Flags.onVirtualDisplay + DisplayLayout.Flags.onConsole, flags(0x0500_0000))
        assertEquals(DisplayLayout.Flags.loginWindow, flags(0x1000_0000))
        // A plausible big-endian reading is never reinterpreted, unknown high bits included.
        assertEquals(0x115u, flags(0x0000_0115).rawValue)
        assertEquals(0x0100_0001u, flags(0x0100_0001).rawValue)
    }

    @Test fun negativeEdgesAreSigned() {
        val payload = ServerBytes.layout(
            framebuffer = 1000 to 1000, current = null, flags = 0x4,
            screens = listOf(Screen(id = 1, density = 1.0, points = Edges(-500, -1000, 500, 0), pixels = Edges(0, 0, 1000, 1000))),
        )
        val screen = DisplayLayout.parse(WireReader(payload)).screens[0]
        assertEquals(listOf(-1000, -500, 1000, 1000), listOf(screen.pointLeft, screen.pointTop, screen.pointWidth, screen.pointHeight))
    }

    @Test fun rejectsBadCountsAndSizes() {
        fun parse(data: ByteArray) = DisplayLayout.parse(WireReader(data))
        val edges = Edges(0, 0, 10, 10)
        val one = Screen(id = 1, density = 1.0, points = edges, pixels = edges)
        assertFailsWith<WireException> { parse(ByteArray(10)) }
        assertFailsWith<WireException> { parse(ServerBytes.layout(10 to 10, null, 0, emptyList())) }
        assertFailsWith<WireException> { parse(ServerBytes.layout(10 to 10, null, 0, listOf(one), declaredCount = 26)) }
        assertFailsWith<WireException> { parse(ServerBytes.layout(10 to 10, null, 0, listOf(one), declaredCount = 2)) }
        assertFailsWith<WireException> { parse(ServerBytes.layout(0 to 10, null, 0, listOf(one))) }
        val unusable = Screen(id = 1, density = 1.0, points = Edges(0, 0, 0, 0), pixels = Edges(0, 0, 0, 0))
        val error = assertFailsWith<WireException.Malformed> { parse(ServerBytes.layout(10 to 10, null, 0, listOf(unusable))) }
        assertEquals("display layout lists no usable screen", error.reason)
    }
}

class CompressionTest {
    @Test fun persistentStreamDecodesChunksThatShareHistory() {
        val first = ByteArray(20_000) { (it / 7).toByte() }
        // The second chunk repeats the first, so it compresses to back-references into it.
        val chunks = deflateStream(listOf(first, first, "tail".encodeToByteArray()))
        assertTrue(chunks[1].size < chunks[0].size / 2)
        val inflater = InflateStream()
        assertContentEquals(first, inflater.inflateExactly(chunks[0], expecting = first.size))
        assertContentEquals(first, inflater.inflateExactly(chunks[1], expecting = first.size))
        assertContentEquals("tail".encodeToByteArray(), inflater.inflate(chunks[2], limit = 100))
    }

    @Test fun wrongExpectedSizeIsReported() {
        val chunk = deflateStream(listOf(ByteArray(1000)))[0]
        val error = assertFailsWith<CompressionException.TooShort> { InflateStream().inflateExactly(chunk, expecting = 2000) }
        assertEquals(2000, error.expected)
        assertEquals(1000, error.actual)
    }

    @Test fun limitStopsADecompressionBomb() {
        val bomb = Deflate.compress(ByteArray(50 shl 20))
        assertTrue(bomb.size < 100_000)
        val error = assertFailsWith<CompressionException.TooLarge> { InflateStream.inflateWhole(bomb, limit = 1 shl 20) }
        assertEquals(1 shl 20, error.limit)
    }

    @Test fun corruptInputThrowsAndStreamRecoversAfterReset() {
        val inflater = InflateStream()
        assertFailsWith<CompressionException> { inflater.inflate(bytes(0xFF, 0xFF, 0xFF, 0xFF, 0xFF), limit = 100) }
        // After a failure the stream starts over, so a fresh zlib stream decodes.
        assertContentEquals("ok".encodeToByteArray(), inflater.inflate(Deflate.compress("ok".encodeToByteArray()), limit = 100))
    }

    @Test fun wholeStreamRoundTrip() {
        val random = Random(1)
        val data = ByteArray(100_000) { random.nextInt(0, 4).toByte() }
        assertContentEquals(data, InflateStream.inflateWhole(Deflate.compress(data), limit = 200_000))
        assertContentEquals(ByteArray(0), InflateStream.inflateWhole(Deflate.compress(ByteArray(0)), limit = 10))
    }

    companion object {
        /** Deflates [chunks] as one zlib stream with a sync flush after each, as an RFB server does. */
        fun deflateStream(chunks: List<ByteArray>): List<ByteArray> {
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
            try {
                return chunks.map { chunk ->
                    deflater.setInput(chunk)
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(chunk.size + 1024)
                    while (true) {
                        val produced = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
                        output.write(buffer, 0, produced)
                        if (produced < buffer.size) break
                    }
                    output.toByteArray()
                }
            } finally {
                deflater.end()
            }
        }
    }
}
