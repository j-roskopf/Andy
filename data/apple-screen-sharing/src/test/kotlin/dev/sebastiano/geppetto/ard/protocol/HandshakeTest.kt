// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/HandshakeTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Nothing is left out.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.testing.toHex
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Bytes marked "captured" were sent by Screen Sharing on macOS 27.0. */
class HandshakeTest {
    @Test fun versionRoundTrip() {
        assertContentEquals("RFB 003.889\n".encodeToByteArray(), ProtocolVersion.apple.encoded)
        assertEquals(ProtocolVersion.apple, ProtocolVersion.parse(WireReader("RFB 003.889\n".encodeToByteArray())))
        assertEquals(ProtocolVersion(3, 8), ProtocolVersion.parse(WireReader("RFB 003.008\n".encodeToByteArray())))
    }

    @Test fun versionRejectsGarbage() {
        for (line in listOf("RFB 003.889 ", "HTTP/1.1 200", "RFB 3.889\n\n\n", "RFB 00a.889\n")) {
            assertFailsWith<WireException>(line) { ProtocolVersion.parse(WireReader(line.encodeToByteArray())) }
        }
    }

    @Test fun capturedSecurityOffer() {
        assertEquals(
            SecurityOffer.Types(listOf(SecurityType.diffieHellman, SecurityType.rsa, SecurityType.srp, SecurityType.kerberos)),
            SecurityOffer.parse(WireReader(hex("04 1e 21 24 23"))),
        )
    }

    @Test fun securityRefusalCarriesReason() {
        assertEquals(SecurityOffer.Refused("busy"), SecurityOffer.parse(WireReader(hex("00 00000004") + "busy".encodeToByteArray())))
        val error = assertFailsWith<WireException.Malformed> { SecurityOffer.parse(WireReader(hex("00 7fffffff"))) }
        assertEquals("refusal reason of 2147483647 bytes", error.reason)
    }

    @Test fun capturedExtendedServerInit() {
        val reader = WireReader(capturedServerInit)
        val initMessage = ServerInit.parse(reader, extended = true)
        assertTrue(reader.isAtEnd)
        assertEquals(2048, initMessage.framebufferWidth.toInt())
        assertEquals(1536, initMessage.framebufferHeight.toInt())
        assertEquals(PixelFormat.bgrx, initMessage.pixelFormat)
        assertEquals("Studio Mac", initMessage.name)
        val flags = assertNotNull(initMessage.flags)
        assertTrue(ServerInit.Flags.mayControl in flags)
        assertTrue(ServerInit.Flags.extended in flags)
        assertFalse(ServerInit.Flags.observeOnly in flags)
        assertFalse(ServerInit.Flags.sessionSelectFollows in flags)
        assertEquals(2, flags.maximumVirtualDisplays)
        val accepted = assertNotNull(initMessage.acceptedMessages)
        assertTrue(accepted.contains(ClientMessageType.setDisplayConfiguration))
        assertTrue(accepted.contains(ClientMessageType.mediaOffer))
        assertTrue(accepted.contains(ClientMessageType.event2))
        assertTrue(accepted.contains(ClientMessageType.setEncryption))
        assertTrue(accepted.contains(ClientMessageType.viewerInfo))
        assertFalse(accepted.contains(0x01u))
        assertEquals(29, accepted.types.size)
        assertTrue(initMessage.supportsHighPerformance)
    }

    @Test fun plainServerInitKeepsWholeName() {
        val writer = WireWriter()
        writer.u16(1024)
        writer.u16(768)
        PixelFormat.bgrx.write(writer)
        writer.u32(9)
        writer.bytes("Linux box".encodeToByteArray())
        val initMessage = ServerInit.parse(WireReader(writer.data), extended = true)
        assertEquals("Linux box", initMessage.name)
        assertNull(initMessage.flags)
        assertFalse(initMessage.supportsHighPerformance)
    }

    /**
     * wayshare's extended form: the zero word and the bitmap, but a flags word that is only the
     * display count, without the bit a Mac sets.
     */
    @Test fun wayshareServerInitIsTheExtendedForm() {
        val writer = WireWriter()
        writer.u16(1920)
        writer.u16(1080)
        PixelFormat.bgrx.write(writer)
        val field = WireWriter()
        field.u16(0)
        field.u32(1 shl 5)
        field.bytes(MessageBitmap(listOf(0, 2, 3, 4, 5, 6, 9, 33).map { it.toUByte() }, byteCount = 16).bytes)
        field.bytes("ubuntu".encodeToByteArray())
        writer.u32(field.count)
        writer.bytes(field.data)
        val initMessage = ServerInit.parse(WireReader(writer.data), extended = true)
        assertEquals("ubuntu", initMessage.name)
        assertEquals(1, initMessage.flags?.maximumVirtualDisplays)
        assertEquals(true, initMessage.acceptedMessages?.contains(33u))
        assertEquals(false, initMessage.acceptedMessages?.contains(ClientMessageType.setEncryption))
        assertFalse(initMessage.supportsHighPerformance)
    }

    @Test fun serverInitRejectsAbsurdName() {
        val writer = WireWriter()
        writer.u16(1)
        writer.u16(1)
        PixelFormat.bgrx.write(writer)
        writer.u32(0x4000_0000)
        val error = assertFailsWith<WireException.Malformed> { ServerInit.parse(WireReader(writer.data), extended = true) }
        assertEquals("ServerInit name of 1073741824 bytes", error.reason)
    }

    @Test fun messageBitmapIsMostSignificantBitFirst() {
        val bitmap = MessageBitmap(listOf(0, 9, 0x1d).map { it.toUByte() }, byteCount = 16)
        assertEquals(0x80.toByte(), bitmap.bytes[0])
        assertEquals(0x40.toByte(), bitmap.bytes[1])
        assertEquals(0x04.toByte(), bitmap.bytes[3])
        assertTrue(bitmap.contains(0x1du))
        assertFalse(bitmap.contains(0x1cu))
        assertFalse(bitmap.contains(200u))
        bitmap.insert(200u)
        assertEquals(listOf(0, 9, 0x1d).map { it.toUByte() }, bitmap.types)
    }

    companion object {
        val capturedServerInit = hex(
            """
            0800 0600 2018000100ff00ff00ff100800000000 00000020
            000000000052bff6e72fec000000000000000000000053747564696f204d6163
            """,
        )
    }
}

class ClientMessageTest {
    @Test fun viewerInfoMatchesAppleViewer() {
        val message = ClientMessage.viewerInfo()
        assertEquals(66, message.size)
        assertEquals(
            "2100003e" + "0001" + "00000002" + "00000006" + "00000001" + "00000000" +
                "0000001a" + "00000006" + "00000002" +
                "b0000c0390000000000040000000000000000000000000000000000000000000",
            message.toHex(),
        )
    }

    @Test fun fixedControlMessages() {
        assertEquals("120000010001000100000001", ClientMessage.startEncryption().toHex())
        assertEquals("1200000200010000", ClientMessage.enableInboundDecryption().toHex())
        assertEquals("0a000001", ClientMessage.setMode(ViewerMode.control).toHex())
        assertEquals("1500000100000000", ClientMessage.autoPasteboard(true).toHex())
        assertEquals("1500000200000000", ClientMessage.autoPasteboard(false).toHex())
        assertEquals("0b000000deadbeef", ClientMessage.pasteboardFetch(0xDEAD_BEEFu).toHex())
        assertEquals("0d01000000000000", ClientMessage.setDisplay(null).toHex())
        assertEquals("0d00000000000004", ClientMessage.setDisplay(4u).toHex())
        assertEquals("08003fe0000000000000", ClientMessage.setServerScaling(0.5).toHex())
        assertEquals("81", ClientMessage.clientInit(ClientInitFlags.shared + ClientInitFlags.extended).toHex())
    }

    @Test fun standardRFBMessages() {
        assertEquals("00000000" + "2018000100ff00ff00ff100800000000", ClientMessage.setPixelFormat(PixelFormat.bgrx).toHex())
        assertEquals(
            "02000003" + "00000006" + "00000451" + "ffffff20",
            ClientMessage.setEncodings(listOf(Encoding.zlib, Encoding.appleDisplayLayout, Encoding.lastRect)).toHex(),
        )
        assertEquals("03010001000200030004", ClientMessage.framebufferUpdateRequest(true, 1u, 2u, 3u, 4u).toHex())
        assertEquals("040100000000ff0d", ClientMessage.keyEvent(0xFF0Du, isDown = true).toHex())
        assertEquals("0502012c0005", ClientMessage.pointerEvent(0x02u, 300u, 5u).toHex())
    }

    @Test fun autoFramebufferUpdateIntervals() {
        assertEquals(
            "09000001" + "00000000" + "00000000" + "08000600",
            ClientMessage.autoFramebufferUpdate(Duration.ZERO, 2048u, 1536u).toHex(),
        )
        assertEquals("09000001" + "000f4240" + "00000000" + "00010001", ClientMessage.autoFramebufferUpdate(1.seconds, 1u, 1u).toHex())
        assertEquals("09000001" + "ffffffff" + "00000000" + "00010001", ClientMessage.autoFramebufferUpdate(null, 1u, 1u).toHex())
    }

    @Test fun scrollCarriesDistanceInEveryForm() {
        val message = ClientMessage.scroll(deltaX = 40, deltaY = -25, x = 640u, y = 480u)
        assertEquals(58, message.size)
        val reader = WireReader(message)
        assertEquals(0x17u, reader.u8())
        assertEquals(0u, reader.u8())
        assertEquals(54u, reader.u16())
        assertEquals(1u, reader.u16())
        assertEquals(11u, reader.u16())
        assertEquals(listOf<Short>(4, -2, 0), listOf(reader.i16(), reader.i16(), reader.i16()))
        assertEquals(listOf(4 * 65536, -25 * 65536 / 10, 0), listOf(reader.i32(), reader.i32(), reader.i32()))
        assertEquals(listOf(40, -25, 0), listOf(reader.i32(), reader.i32(), reader.i32()))
        assertEquals(listOf(0u, 0u, 0u), listOf(reader.u32(), reader.u32(), reader.u32()))
        assertEquals(2u, reader.u32())
        assertEquals(listOf<UShort>(640u, 480u), listOf(reader.u16(), reader.u16()))
        assertTrue(reader.isAtEnd)
    }

    @Test fun displayConfigurationLayout() {
        val mode = VirtualDisplayMode.fitting(pointWidth = 1440, pointHeight = 900, scale = 2)
        val message = ClientMessage.setDisplayConfiguration(listOf(mode, mode), dynamic = true)
        val descriptor = 0x9c + 5 * 0x1c
        assertEquals(4 + 8 + 2 * descriptor, message.size)
        val reader = WireReader(message)
        assertEquals(0x1du, reader.u8())
        assertEquals(0u, reader.u8())
        assertEquals((8 + 2 * descriptor).toUShort(), reader.u16())
        assertEquals(1u, reader.u16())
        assertEquals(2u, reader.u16())
        assertEquals(0u, reader.u32())
        for (index in 0 until 2) {
            val entry = reader.sub(descriptor)
            assertEquals(descriptor.toUShort(), entry.u16())
            val name = entry.take(120)
            val expected = if (index == 0) "Screen Sharing Virtual Display" else "Screen Sharing Virtual Display #2"
            assertEquals(expected, name.takeWhile { it != 0.toByte() }.toByteArray().decodeToString())
            assertEquals(1u, entry.u32()) // dynamic
            assertEquals(0u, entry.u32())
            val widthMM = Float.fromBits(entry.u32().toInt())
            val heightMM = Float.fromBits(entry.u32().toInt())
            assertTrue(abs(widthMM - 369.45f) < 0.01f)
            assertTrue(abs(heightMM - 207.82f) < 0.01f)
            assertEquals(listOf(3840u, 2160u), listOf(entry.u32(), entry.u32()))
            assertEquals(listOf<UShort>(0u, 0u), listOf(entry.u16(), entry.u16()))
            assertEquals(7u, entry.u32())
            assertEquals(5u, entry.u16())
            assertEquals(listOf(2880u, 1800u, 1440u, 900u), listOf(entry.u32(), entry.u32(), entry.u32(), entry.u32()))
            assertEquals(60.0, entry.f64())
            assertEquals(0u, entry.u32())
            assertEquals(4 * 0x1c, entry.remaining)
        }
        assertTrue(reader.isAtEnd)
    }

    @Test fun anHDRDisplayMarksEveryModeHDR() {
        val sdr = VirtualDisplayMode.fitting(pointWidth = 1440, pointHeight = 900, scale = 2)
        val hdr = VirtualDisplayMode.fitting(pointWidth = 1440, pointHeight = 900, scale = 2, isHDR = true)
        fun hdrWords(mode: VirtualDisplayMode): List<UInt> {
            val reader = WireReader(ClientMessage.setDisplayConfiguration(listOf(mode), dynamic = true))
            reader.skip(4 + 8 + 0x9c)
            return (0 until 5).map {
                reader.skip(4 * 4 + 8)
                reader.u32()
            }
        }
        assertEquals(listOf(0u, 0u, 0u, 0u, 0u), hdrWords(sdr))
        assertEquals(listOf(1u, 1u, 1u, 1u, 1u), hdrWords(hdr))
    }

    @Test fun virtualModeIsHeldWithinWhatAMacAccepts() {
        fun VirtualDisplayMode.all() = listOf(pointWidth, pointHeight, pixelWidth, pixelHeight).map { it.toInt() }
        // Too small for a 2x display: the same pixels at 1x, which a Mac does make.
        assertEquals(listOf(640, 400, 640, 400), VirtualDisplayMode.fitting(320, 200, scale = 2).all())
        assertEquals(listOf(804, 1748, 804, 1748), VirtualDisplayMode.fitting(402, 874, scale = 2).all())
        assertEquals(listOf(800, 1000, 1600, 2000), VirtualDisplayMode.fitting(800, 1000, scale = 2).all())
        // At 1x small sizes pass as they are, down to the least a Mac was seen to make.
        val tiny = VirtualDisplayMode.fitting(393, 852, scale = 1)
        assertEquals(listOf(392u, 852u), listOf(tiny.pixelWidth, tiny.pixelHeight), "sides are even")
        val speck = VirtualDisplayMode.fitting(10, 10, scale = 1)
        assertEquals(listOf(200u, 200u), listOf(speck.pixelWidth, speck.pixelHeight))
        // Over the pixel limit a Mac does not answer at all, so the limit holds at either scale.
        // The limits apply to the long and short sides (a change in this port), so a portrait
        // display may be 3840 pixels high and a portrait phone gets 2x.
        val tall = VirtualDisplayMode.fitting(1206, 2622, scale = 1)
        assertEquals(listOf(1206u, 2622u), listOf(tall.pixelWidth, tall.pixelHeight))
        val phone = VirtualDisplayMode.fitting(720, 1560, scale = 2)
        assertEquals(listOf(720, 1560, 1440, 3120), phone.all())
        val towering = VirtualDisplayMode.fitting(1500, 2500, scale = 2)
        assertEquals(listOf(2160u, 3840u), listOf(towering.pixelWidth, towering.pixelHeight))
        val large = VirtualDisplayMode.fitting(2560, 1600, scale = 2)
        assertEquals(listOf(3840u, 2160u, 1920u, 1080u), listOf(large.pixelWidth, large.pixelHeight, large.pointWidth, large.pointHeight))
        val fractional = VirtualDisplayMode.fitting(1000, 700, scale = 3)
        assertEquals(2u * fractional.pointWidth, fractional.pixelWidth)
        val oneX = VirtualDisplayMode.fitting(1000, 700, scale = 0)
        assertEquals(oneX.pointWidth, oneX.pixelWidth)
    }
}
