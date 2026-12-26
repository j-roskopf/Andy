// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/InputAndPasteboardTests.swift (upstream 854290c),
// the PasteboardArchiveTests suite.
// Changed: translated from Swift to Kotlin. Dynamic types are named "dyn.mime." and the MIME type,
// because Android has no UTType.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.testing.toHex
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PasteboardArchiveTest {
    @Test
    fun textRoundTrip() {
        val items = listOf(ClipboardItem("héllo wörld"))
        val archive = PasteboardArchive.encode(items)
        // One item, one flavor: name, reserved, no tags, data.
        assertEquals("00000001" + "00000016", archive.copyOf(8).toHex())
        assertEquals(items, PasteboardArchive.decode(archive))
    }

    @Test
    fun emptyClearsWithAnItemOfNoFlavors() {
        assertContentEquals(ByteArray(4), PasteboardArchive.encode(emptyList()))
        assertContentEquals(ByteArray(4), PasteboardArchive.encode(listOf(ClipboardItem(emptyMap()))))
        assertTrue(PasteboardArchive.decode(ByteArray(4)).isEmpty())
        assertTrue(PasteboardArchive.decode(ByteArray(0)).isEmpty())
    }

    @Test
    fun multipleItemsAndFlavorsWithTagsAndPromises() {
        val writer = WireWriter()
        fun counted(text: String) {
            val bytes = text.encodeToByteArray()
            writer.u32(bytes.size)
            writer.bytes(bytes)
        }
        // Item 1: text with one tag, and a promised flavor (no data).
        writer.u32(2)
        counted("public.utf8-plain-text")
        writer.u32(0)
        writer.u32(1)
        counted("key")
        counted("value")
        counted("first")
        counted("public.png")
        writer.u32(0)
        writer.u32(0)
        writer.u32(0)
        // Item 2: one binary flavor.
        writer.u32(1)
        counted("com.example.blob")
        writer.u32(0)
        writer.u32(0)
        writer.u32(3)
        writer.bytes(byteArrayOf(1, 2, 3))
        val items = PasteboardArchive.decode(writer.data)
        assertEquals(2, items.size)
        assertEquals("first", items[0].text)
        assertEquals(1, items[0].representations.size)
        assertEquals(ClipboardItem(mapOf("com.example.blob" to byteArrayOf(1, 2, 3))), items[1])
    }

    @Test
    fun messageFramesACompressedArchive() {
        val items = listOf(ClipboardItem("paste ".repeat(500)))
        val message = PasteboardArchive.message(items, token = 0x0A0B0C0Du)
        val reader = WireReader(message)
        assertEquals(0x1f000000u, reader.u32())
        assertEquals(0x0A0B0C0Du, reader.u32())
        val uncompressed = reader.u32()
        val compressed = reader.u32().toInt()
        assertEquals(compressed, reader.remaining)
        assertTrue(compressed < uncompressed.toInt() / 10)
        // Flushed, not ended: the stream closes on a sync marker, with no checksum trailer.
        assertEquals("0000ffff", message.copyOfRange(message.size - 4, message.size).toHex())
        val received = PasteboardData(isPromisesOnly = false, token = 0u, uncompressedLength = uncompressed, compressed = reader.take(compressed))
        assertEquals(items, PasteboardArchive.items(received))
    }

    @Test
    fun hostileArchivesAreRejected() {
        assertFailsWith<WireException> { PasteboardArchive.decode(hex("7fffffff")) }
        assertFailsWith<WireException> { PasteboardArchive.decode(hex("00000001 7fffffff")) }
        assertFailsWith<WireException> { PasteboardArchive.decode(hex("00000001 00000001 41 00000000 7fffffff")) }
        assertFailsWith<WireException> { PasteboardArchive.decode(hex("00000001 00000001 41 00000000 00000000 00000009 0102")) }
        val lying = PasteboardData(false, 0u, 4u, Deflate.compress(ByteArray(4000)))
        assertFailsWith<WireException> { PasteboardArchive.items(lying) }
        // What a Mac sends for an empty pasteboard: no length, and an empty flushed stream.
        val empty = PasteboardData(false, 0u, 0u, Deflate.compressSyncFlushed(ByteArray(0)))
        assertTrue(PasteboardArchive.items(empty).isEmpty())
        val promises = PasteboardData(true, 0u, 0u, ByteArray(0))
        assertTrue(PasteboardArchive.items(promises).isEmpty())
    }

    @Test
    fun dynamicTypesAreKeyedByTheirTag() {
        val writer = WireWriter()
        fun counted(text: String) {
            val bytes = text.encodeToByteArray()
            writer.u32(bytes.size)
            writer.bytes(bytes)
        }
        // One item with two nameless flavors told apart only by their MIME tags, and a named one.
        writer.u32(3)
        for ((mime, byte) in listOf("image/png" to 1, "text/x-made-up" to 2)) {
            counted("")
            writer.u32(0)
            writer.u32(1)
            counted("public.mime-type")
            counted(mime)
            writer.u32(1)
            writer.u8(byte)
        }
        counted("public.utf8-plain-text")
        writer.u32(0)
        writer.u32(0)
        counted("text")
        val representations = PasteboardArchive.decode(writer.data).first().representations
        assertEquals(3, representations.size)
        assertContentEquals(byteArrayOf(1), representations["public.png"])
        assertContentEquals(byteArrayOf(2), representations["dyn.mime.text/x-made-up"])
        assertEquals("text", representations["public.utf8-plain-text"]?.decodeToString())
    }

    @Test
    fun anOversizedPasteboardKeepsItsText() {
        // Random bytes do not compress, so 8 MiB of them cannot go; the text and the small image can.
        val noise = Random(11).nextBytes(8 shl 20)
        val items = listOf(
            ClipboardItem(mapOf("public.utf8-plain-text" to "caption".encodeToByteArray(), "public.tiff" to noise, "public.png" to ByteArray(100))),
        )
        val message = PasteboardArchive.message(items)
        assertTrue(message.size <= PasteboardArchive.maximumSentLength + 16)
        val reader = WireReader(message)
        reader.skip(8)
        val uncompressed = reader.u32()
        val compressed = reader.take(reader.u32().toInt())
        val sent = PasteboardArchive.items(PasteboardData(false, 0u, uncompressed, compressed))
        assertEquals(listOf(ClipboardItem(mapOf("public.utf8-plain-text" to "caption".encodeToByteArray(), "public.png" to ByteArray(100)))), sent)
        // An image alone that cannot fit is refused rather than sent as an empty pasteboard.
        assertFailsWith<PasteboardTooLargeException> { PasteboardArchive.message(listOf(ClipboardItem(mapOf("public.tiff" to noise)))) }
    }

    @Test
    fun survivesRandomMutation() {
        val original = PasteboardArchive.encode(
            listOf(ClipboardItem(mapOf("public.utf8-plain-text" to "abc".encodeToByteArray(), "public.rtf" to ByteArray(40)))),
        )
        val random = Random(5)
        repeat(5000) {
            val mutated = original.copyOf()
            mutated[random.nextInt(mutated.size)] = random.nextInt(256).toByte()
            try {
                PasteboardArchive.decode(mutated)
            } catch (_: WireException) {
                // Rejected cleanly: that is the point.
            }
        }
    }
}
