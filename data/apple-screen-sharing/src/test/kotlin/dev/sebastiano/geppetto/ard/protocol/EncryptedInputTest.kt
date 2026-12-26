// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/EncryptedInputTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The check that ClientMessageType.encryptedInputEvent is
// 0x10 is left out (ClientMessageType is ported separately); the message test still checks the byte.
// The check on a Data slice with a non-zero start index is dropped: Kotlin byte arrays have no slices.
// The random blocks come from kotlin.random.Random(16) instead of upstream's SplitMix64 generator.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.testing.hex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The blocks inside `EncryptedInputEvent` messages, against two that Screen Sharing.app sent to
 * macOS 27.0.1 (decrypted with the session's record key by `marionettectl proxy`).
 */
class EncryptedInputEventTest {
    companion object {
        /** A press of the left button at (1914, 140), 159,218 µs after the event before it. */
        val recordedPointer = hex("00 00 00 00 00 00 00 02 6d f2 ff 01 07 7a 00 8c")

        /** "c" going down 1,595,257 µs after the event before it, from keyboard type 0x5b, key code 8. */
        val recordedKey = hex("ff 01 00 00 00 63 00 18 57 79 00 00 00 5b 00 08")
    }

    private fun elapsed(block: ByteArray): UInt {
        var value = 0u
        for (index in 6 until 10) value = (value shl 8) or (block[index].toUInt() and 0xFFu)
        return value
    }

    @Test fun aPointerBlockIsLaidOutAsScreenSharingLaysItOut() {
        val block = EncryptedInputEvent.pointerBlock(buttonMask = 1u, x = 1914u, y = 140u, elapsedMicroseconds = 159_218u)
        assertContentEquals(recordedPointer, block)
        assertEquals(EncryptedInputEvent.Event.Pointer(1u, 1914u, 140u), EncryptedInputEvent.parse(recordedPointer))
    }

    /**
     * This client names a key by its keysym alone: the six bytes where Screen Sharing.app puts
     * its keyboard's type and the key's code stay zero. Everything before them is the same.
     */
    @Test fun aKeyBlockMatchesScreenSharingsUpToTheKeyCode() {
        val block = EncryptedInputEvent.keyBlock(keysym = 0x63u, isDown = true, elapsedMicroseconds = 1_595_257u)
        assertEquals(EncryptedInputEvent.BLOCK_LENGTH, block.size)
        assertContentEquals(recordedKey.copyOf(10), block.copyOf(10))
        assertContentEquals(ByteArray(6), block.copyOfRange(10, 16))
        assertEquals(EncryptedInputEvent.Event.Key(0x63u, true), EncryptedInputEvent.parse(recordedKey))
        assertEquals(EncryptedInputEvent.Event.Key(0x63u, true), EncryptedInputEvent.parse(block))
    }

    @Test fun blocksReadBackAsWhatWasPutIn() {
        data class P(val mask: UByte, val x: UShort, val y: UShort, val elapsed: UInt)
        val pointers = listOf(
            P(0u, 0u, 0u, 0u), P(1u, 10u, 20u, 1u), P(5u, UShort.MAX_VALUE, UShort.MAX_VALUE, UInt.MAX_VALUE),
            P(2u, 0x1234u, 0xabcdu, 16_667u),
        )
        for ((mask, x, y, elapsed) in pointers) {
            val block = EncryptedInputEvent.pointerBlock(mask, x, y, elapsed)
            assertEquals(EncryptedInputEvent.BLOCK_LENGTH, block.size)
            assertEquals(EncryptedInputEvent.Event.Pointer(mask, x, y), EncryptedInputEvent.parse(block))
            assertContentEquals(ByteArray(6), block.copyOf(6))
            assertEquals(elapsed, elapsed(block))
        }
        // A keysym from every range the keyboard sends: Latin-1, a function key, a modifier, and
        // a Unicode keysym; a pointer's marker byte in the time must not make a key a pointer event.
        val keys = listOf(
            Triple(0x61u, true, 0u), Triple(0xffbeu, false, 250_000u), Triple(0xffebu, true, UInt.MAX_VALUE),
            Triple(0x0100_20acu, false, 0xff00_00ffu),
        )
        for ((keysym, isDown, elapsed) in keys) {
            val block = EncryptedInputEvent.keyBlock(keysym, isDown, elapsed)
            assertEquals(EncryptedInputEvent.BLOCK_LENGTH, block.size)
            assertEquals(EncryptedInputEvent.Event.Key(keysym, isDown), EncryptedInputEvent.parse(block))
            assertEquals(elapsed, elapsed(block))
        }
    }

    /**
     * No flag is set on anything this client sends. On a pointer event bit 0 would say that the
     * viewer supplies the click count (in bits 1–3), and on a key event bit 1 that the Mac should
     * go by the key code in the block; with neither, the Mac counts clicks from the elapsed times
     * and maps the keysym itself.
     */
    @Test fun noFlagIsSetOnWhatThisClientSends() {
        assertEquals(0x00u.toUByte(), EncryptedInputEvent.plainFlags)
    }

    @Test fun theMessageIsTheTypeTheFlagsAndTheSealedBlock() {
        val sealed = ByteArray(16) { (it * 17).toByte() }
        val message = EncryptedInputEvent.message(0x03u, sealed)
        assertContentEquals(bytes(0x10, 0x03) + sealed, message)
    }

    /** What is in a block is whatever the peer's key made of sixteen bytes: anything at all. */
    @Test fun blocksThatAreNotEventsAreRefusedAndNoneTraps() {
        assertNull(EncryptedInputEvent.parse(ByteArray(0)))
        assertNull(EncryptedInputEvent.parse(recordedPointer.copyOf(15)))
        assertNull(EncryptedInputEvent.parse(recordedKey + bytes(0)))
        assertNull(EncryptedInputEvent.parse(ByteArray(16)))
        // Neither marker where one belongs.
        assertNull(EncryptedInputEvent.parse(hex("01 01 00 00 00 63 00 00 00 00 fe 01 00 0a 00 14")))

        val random = Random(16)
        repeat(20_000) {
            val length = random.nextInt(0, 41)
            val bytes = random.nextBytes(length)
            // Most random blocks carry no marker; put one where it counts in half of them.
            if (length == 16 && random.nextBoolean()) bytes[if (random.nextBoolean()) 0 else 10] = 0xff.toByte()
            val event = EncryptedInputEvent.parse(bytes)
            if (length != 16) assertNull(event)
        }
    }
}
