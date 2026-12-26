// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/HostileInputTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Random tests use kotlin.random.Random with upstream's seeds.
// "Never trap" becomes "never throw anything but the parser's own exception".
// Left out, because their code is not in this file group: mediaRepliesAndPacketsSurviveDamage
// (MediaNegotiation, RTP) and fileTransferMessagesSurviveDamage (FileTransfer, not ported).
// anInflaterDoesNotBelieveTheClaimedSize claims Int.MAX_VALUE bytes, since Kotlin's Int cannot hold
// upstream's 65535 × 65535 × 4.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.ServerBytes
import dev.sebastiano.geppetto.ard.testing.ServerBytes.Edges
import dev.sebastiano.geppetto.ard.testing.ServerBytes.Screen
import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Damages a valid message as a broken or hostile peer would. */
private fun mutate(data: ByteArray, random: Random): ByteArray {
    val bytes = data.toMutableList()
    repeat(random.nextInt(1, 7)) {
        if (bytes.isEmpty()) return@repeat
        val index = random.nextInt(bytes.size)
        when (random.nextInt(5)) {
            0 -> bytes[index] = random.nextInt(256).toByte()
            1 -> bytes.removeAt(index)
            2 -> bytes.add(index, random.nextInt(256).toByte())
            3 -> while (bytes.size > index) bytes.removeAt(bytes.size - 1)
            else -> {
                // A length field at its largest.
                val end = minOf(bytes.size, index + random.nextInt(2, 5))
                for (offset in index until end) bytes[offset] = 0xff.toByte()
            }
        }
    }
    return bytes.toByteArray()
}

/** Runs [parse] over many mutations of each sample; every one must return or throw a WireException. */
private fun survives(samples: List<ByteArray>, rounds: Int = 2000, seed: Int, parse: (ByteArray) -> Unit) {
    val random = Random(seed)
    for (sample in samples) {
        parse(sample)
        repeat(rounds) { parse(mutate(sample, random)) }
    }
}

private inline fun <T> orNull(block: () -> T): T? = try {
    block()
} catch (_: WireException) {
    null
}

class HostileInputTest {
    // Claims of size

    /** A zlib header may claim any size; what is allocated follows what actually inflates. */
    @Test fun anInflaterDoesNotBelieveTheClaimedSize() {
        val stream = InflateStream()
        val chunk = Deflate.compressSyncFlushed(ByteArray(100) { 7 })
        assertFailsWith<CompressionException> { stream.inflateExactly(chunk, expecting = Int.MAX_VALUE) }
        val fresh = InflateStream()
        assertContentEquals(ByteArray(100) { 7 }, fresh.inflateExactly(Deflate.compressSyncFlushed(ByteArray(100) { 7 }), expecting = 100))
    }

    @Test fun aLayoutCannotAskForAnEnormousFramebuffer() {
        val giant = ServerBytes.layout(
            framebuffer = 65535 to 65535, current = null, flags = 0x4,
            screens = listOf(Screen(id = 1, density = 1.0, points = Edges(0, 0, 2000, 2000), pixels = Edges(0, 0, 2000, 2000), flags = 0x1)),
        )
        assertFailsWith<WireException> { DisplayLayout.parse(WireReader(giant)) }
        // Three 6K displays side by side still fit.
        val wide = ServerBytes.layout(
            framebuffer = 18048 to 3384, current = null, flags = 0x4,
            screens = listOf(Screen(id = 1, density = 2.0, points = Edges(0, 0, 1692, 9024), pixels = Edges(0, 0, 3384, 18048), flags = 0x1)),
        )
        DisplayLayout.parse(WireReader(wide))
    }

    // Mutation

    @Test fun handshakeParsersSurviveDamage() {
        survives(listOf("RFB 003.889\n".encodeToByteArray(), "RFB 003.008\n".encodeToByteArray()), seed = 1) { data ->
            orNull { ProtocolVersion.parse(WireReader(data)) }
        }
        survives(listOf(bytes(4, 30, 33, 36, 35), bytes(0, 0, 0, 0, 5) + "Nope.".encodeToByteArray()), seed = 2) { data ->
            orNull { SecurityOffer.parse(WireReader(data)) }
        }
        val name = bytes(0, 0, 0, 0, 0x52) + bytes(0xbf, 0xf6, 0xe7, 0x2f, 0xec) + ByteArray(11) + "Mac".encodeToByteArray()
        val serverInit = bytes(0x08, 0x00, 0x06, 0x00, 32, 24, 0, 1, 0, 255, 0, 255, 0, 255, 16, 8, 0, 0, 0, 0) +
            bytes(0, 0, 0, name.size) + name
        survives(listOf(serverInit), seed = 3) { data ->
            orNull { ServerInit.parse(WireReader(data), extended = true) }
        }
    }

    @Test fun layoutsSurviveDamage() {
        survives(listOf(ServerMessageParserTest.layoutPayload), rounds = 4000, seed = 4) { data ->
            val layout = orNull { DisplayLayout.parse(WireReader(data)) }
            if (layout != null) {
                assertTrue(layout.framebufferWidth.toLong() * layout.framebufferHeight <= DisplayLayout.maximumFramebufferPixels)
                assertTrue(layout.screens.isNotEmpty())
            }
        }
    }

    @Test fun inflatingDamagedStreamsFailsCleanly() {
        val original = Deflate.compressSyncFlushed(ByteArray(20_000) { (it * 31).toByte() })
        val random = Random(7)
        repeat(1500) {
            val damaged = mutate(original, random)
            val output = try {
                InflateStream().inflate(damaged, limit = 1 shl 20)
            } catch (_: CompressionException) {
                null
            }
            if (output != null) assertTrue(output.size <= 1 shl 20)
            try {
                InflateStream().inflateExactly(damaged, expecting = random.nextInt(0, (1 shl 22) + 1))
            } catch (_: CompressionException) {
            }
            try {
                InflateStream.inflateWhole(damaged, limit = 1 shl 20)
            } catch (_: CompressionException) {
            }
        }
    }

    @Test fun cursorShapesSurviveDamageAndAnySize() {
        val cache = CursorCache()
        val shape = Deflate.compress(ByteArray(32 * 32 * 4) + ByteArray(32 * 32) { 0xff.toByte() })
        val random = Random(8)
        for (round in 0 until 3000) {
            val width = random.nextInt(0, 65536).toUShort()
            val height = random.nextInt(0, 65536).toUShort()
            val deflated = if (round % 3 == 0) shape else mutate(shape, random)
            val update = cache.apply(
                cacheID = (round % 300).toUInt(), hotspotX = 0u, hotspotY = 0u,
                width = if (round % 2 == 0) 32u else width, height = if (round % 2 == 0) 32u else height, deflated = deflated,
            )
            if (update is CursorCache.Update.Shape) {
                assertEquals(update.image.pixelSize.width * update.image.pixelSize.height * 4, update.image.bgraPixels.size)
            }
        }
    }

    @Test fun sessionSelectSurvivesDamage() {
        val samples = listOf(
            SessionSelectTest.offer, SessionSelectTest.accepted, SessionSelectTest.declined, SessionSelectTest.askAnswer,
            SessionSelectAnswer(SessionSelectCommand.logInAsSelf, "x", ByteArray(128)).encoded,
        )
        survives(samples, seed = 9) { data ->
            orNull { SessionSelectOffer.parse(WireReader(data)) }
            orNull { SessionSelectResult.parse(WireReader(data)) }
            orNull { SessionSelectAnswer.parse(WireReader(data)) }
        }
    }
}
