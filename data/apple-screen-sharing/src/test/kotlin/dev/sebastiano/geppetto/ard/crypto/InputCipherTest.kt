// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDCryptoTests/InputCipherTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The check that a Data slice with a non-zero start index
// works is dropped: Kotlin byte arrays have no slices. DispatchQueue.concurrentPerform became a
// fixed thread pool.
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.crypto.PrimitiveTest.Companion.fipsCipher
import dev.sebastiano.geppetto.ard.crypto.PrimitiveTest.Companion.fipsKey
import dev.sebastiano.geppetto.ard.crypto.PrimitiveTest.Companion.fipsPlain
import dev.sebastiano.geppetto.ard.protocol.EncryptedInputEvent
import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.testing.hex
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The cipher that seals key and pointer events: one AES-128-ECB block under the record layer's key. */
class InputCipherTest {
    /** FIPS-197 appendix C.1, as an input message. */
    @Test fun sealsOneBlockUnderItsKey() {
        val cipher = InputCipher(fipsKey)
        assertContentEquals(bytes(0x10, 0x00) + fipsCipher, cipher.message(0x00u, fipsPlain))
        assertContentEquals(bytes(0x10, 0x03) + fipsCipher, cipher.message(0x03u, fipsPlain))
    }

    @Test fun agreesWithTheBlockPrimitiveForEventBlocks() {
        val key = hex("3c4fcf098815f7aba6d2ae2816157e2b")
        val cipher = InputCipher(key)
        val blocks = listOf(
            EncryptedInputEvent.pointerBlock(buttonMask = 1u, x = 1914u, y = 140u, elapsedMicroseconds = 159_218u),
            EncryptedInputEvent.pointerBlock(buttonMask = 0u, x = 0u, y = 0u, elapsedMicroseconds = 0u),
            EncryptedInputEvent.keyBlock(keysym = 0x63u, isDown = true, elapsedMicroseconds = 1_595_257u),
            EncryptedInputEvent.keyBlock(keysym = 0xffebu, isDown = false, elapsedMicroseconds = UInt.MAX_VALUE),
        )
        for (block in blocks) {
            val message = cipher.message(EncryptedInputEvent.plainFlags, block)
            assertEquals(2 + EncryptedInputEvent.BLOCK_LENGTH, message.size)
            val sealed = message.copyOfRange(2, message.size)
            assertContentEquals(AES128.encryptECB(block, key), sealed)
            val opened = AES128.decryptECB(sealed, key)
            assertContentEquals(block, opened)
            assertEquals(EncryptedInputEvent.parse(block), EncryptedInputEvent.parse(opened))
        }
    }

    @Test fun everyMessageStandsAlone() {
        val cipher = InputCipher(fipsKey)
        val first = cipher.message(1u, fipsPlain)
        cipher.message(1u, ByteArray(16))
        assertContentEquals(first, cipher.message(1u, fipsPlain))
    }

    @Test fun onlyAnAES128KeyIsTaken() {
        assertEquals(0, assertFailsWith<CryptoException.InvalidKeyLength> { InputCipher(ByteArray(0)) }.length)
        assertEquals(15, assertFailsWith<CryptoException.InvalidKeyLength> { InputCipher(ByteArray(15)) }.length)
        assertEquals(32, assertFailsWith<CryptoException.InvalidKeyLength> { InputCipher(ByteArray(32)) }.length)
    }

    /** Keys come from one thread and the pointer from another; a session has one cipher for both. */
    @Test fun sealsCorrectlyFromManyThreadsAtOnce() {
        val key = fipsKey
        val cipher = InputCipher(key)
        val blocks = (0 until 64).map { index ->
            EncryptedInputEvent.pointerBlock(1u, index.toUShort(), (index * 3).toUShort(), (index * 1000).toUInt())
        }
        val expected = blocks.map { EncryptedInputEvent.message(0x03u, AES128.encryptECB(it, key)) }
        val wrong = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(8)
        repeat(4000) { index ->
            pool.execute {
                if (!cipher.message(0x03u, blocks[index % blocks.size]).contentEquals(expected[index % blocks.size])) {
                    wrong.incrementAndGet()
                }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        assertEquals(0, wrong.get())
    }
}
