// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDCryptoTests/CryptoTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Parameterised tests became loops. The checks that a
// Data slice with a non-zero start index works are dropped: Kotlin byte arrays have no slices.
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.testing.toHex
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Hands out a fixed byte pattern, so exchanges are reproducible. */
class CountingRandom(private val start: Int = 1) : RandomSource {
    override fun bytes(count: Int): ByteArray = ByteArray(count) { (start + it * 13).toByte() }
}

class PrimitiveTest {
    companion object {
        // FIPS-197 appendix C.1.
        val fipsKey = hex("000102030405060708090a0b0c0d0e0f")
        val fipsPlain = hex("00112233445566778899aabbccddeeff")
        val fipsCipher = hex("69c4e0d86a7b0430d8cdb78070b4c55a")

        // NIST SP 800-38A F.2.1, CBC-AES128.
        val cbcKey = hex("2b7e151628aed2a6abf7158809cf4f3c")
        val cbcIV = hex("000102030405060708090a0b0c0d0e0f")
        val cbcPlain = hex(
            """
            6bc1bee22e409f96e93d7e117393172a ae2d8a571e03ac9c9eb76fac45af8e51
            30c81c46a35ce411e5fbc1191a0a52ef f69f2445df4f9b17ad2b417be66c3710
            """,
        )
        val cbcCipher = hex(
            """
            7649abac8119b246cee98e9b12e9197d 5086cb9b507219ee95db113a917678b2
            73bed6b8e3c1743b7116e69e22229516 3ff1caa1681fac09120eca307586e1a7
            """,
        )
    }

    @Test fun aesECBKnownAnswer() {
        assertContentEquals(fipsCipher, AES128.encryptECB(fipsPlain, fipsKey))
        assertContentEquals(fipsPlain, AES128.decryptECB(fipsCipher, fipsKey))
        // ECB: equal blocks encrypt equally, independent of position.
        assertContentEquals(fipsCipher + fipsCipher, AES128.encryptECB(fipsPlain + fipsPlain, fipsKey))
    }

    @Test fun aesRejectsBadSizes() {
        assertEquals(5, assertFailsWith<CryptoException.InvalidKeyLength> { AES128.encryptECB(fipsPlain, ByteArray(5)) }.length)
        assertEquals(15, assertFailsWith<CryptoException.NotBlockAligned> { AES128.encryptECB(ByteArray(15), fipsKey) }.length)
        assertEquals(
            8,
            assertFailsWith<CryptoException.InvalidKeyLength> {
                AES128CBCStream(AES128CBCStream.Direction.ENCRYPT, fipsKey, ByteArray(8))
            }.length,
        )
    }

    @Test fun cbcKnownAnswerAndChainCarriesAcrossCalls() {
        val whole = AES128CBCStream(AES128CBCStream.Direction.ENCRYPT, cbcKey, cbcIV)
        assertContentEquals(cbcCipher, whole.update(cbcPlain))

        val pieces = AES128CBCStream(AES128CBCStream.Direction.ENCRYPT, cbcKey, cbcIV)
        var joined = ByteArray(0)
        for (offset in 0 until 64 step 16) {
            joined += pieces.update(cbcPlain.copyOfRange(offset, offset + 16))
        }
        assertContentEquals(cbcCipher, joined)

        val decryptor = AES128CBCStream(AES128CBCStream.Direction.DECRYPT, cbcKey, cbcIV)
        assertContentEquals(
            cbcPlain,
            decryptor.update(cbcCipher.copyOfRange(0, 32)) + decryptor.update(cbcCipher.copyOfRange(32, 64)),
        )
    }

    @Test fun digestsKnownAnswers() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Digest.md5("abc".toByteArray()).toHex())
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Digest.sha1("abc".toByteArray()).toHex())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Digest.sha256("abc".toByteArray()).toHex(),
        )
    }
}

class RecordLayerTest {
    private val keys = RecordKeys(hex("00112233445566778899aabbccddeeff"), hex("0f0e0d0c0b0a09080706050403020100"))

    private fun open(ciphertext: ByteArray, chunk: Int, opener: RecordOpener): ByteArray {
        val cipher = InboundBuffer()
        val plain = InboundBuffer()
        var offset = 0
        while (offset < ciphertext.size) {
            val end = minOf(ciphertext.size, offset + chunk)
            cipher.append(ciphertext, offset, end)
            offset = end
            opener.open(cipher, plain)
        }
        assertTrue(cipher.isEmpty)
        return plain.drain()
    }

    private fun recordLength(sealed: ByteArray, at: Int = 0): Int =
        ((sealed[at].toInt() and 0xFF) shl 8) or (sealed[at + 1].toInt() and 0xFF)

    @Test fun rekeyHalvesAreUnwrappedIndependently() {
        val wrapKey = hex("000102030405060708090a0b0c0d0e0f")
        val key = hex("a0a1a2a3a4a5a6a7a8a9aaabacadaeaf")
        val iv = hex("b0b1b2b3b4b5b6b7b8b9babbbcbdbebf")
        val body = hex("00000003") + AES128.encryptECB(key, wrapKey) + AES128.encryptECB(iv, wrapKey)
        val unwrapped = RecordKeys.unwrap(body, wrapKey)
        assertEquals(3u, unwrapped.generation)
        assertEquals(RecordKeys(key, iv), unwrapped.keys)
        assertFailsWith<CryptoException> { RecordKeys.unwrap(body.copyOf(body.size - 1), wrapKey) }
    }

    @Test fun recordHasTheSpecifiedShape() {
        // Body of 4: 2 + 4 + filler + 20 rounds up to 32, so filler is 6.
        val message = bytes(0x0a, 0x00, 0x00, 0x01)
        val sealed = RecordSealer(keys).seal(message)
        assertEquals(2 + 32, sealed.size)
        assertContentEquals(bytes(0x00, 0x20), sealed.copyOfRange(0, 2))

        val clear = AES128CBCStream(AES128CBCStream.Direction.DECRYPT, keys.key, keys.iv).update(sealed.copyOfRange(2, sealed.size))
        assertContentEquals(bytes(0x00, 0x04), clear.copyOfRange(0, 2))
        assertContentEquals(message, clear.copyOfRange(2, 6))
        assertContentEquals(ByteArray(6), clear.copyOfRange(6, 12))
        // The trailer covers the big-endian sequence number, then everything before the trailer.
        assertContentEquals(Digest.sha1(bytes(0, 0, 0, 0) + clear.copyOfRange(0, 12)), clear.copyOfRange(clear.size - 20, clear.size))
    }

    @Test fun roundTripsSingleRecordSizes() {
        for (length in listOf(0, 1, 9, 10, 11, 26, 27, 4096, 65_497, 65_498)) {
            val message = ByteArray(length) { it.toByte() }
            val sealed = RecordSealer(keys).seal(message)
            val recordLength = recordLength(sealed)
            assertEquals(0, recordLength % 16, "length $length")
            assertEquals(sealed.size - 2, recordLength, "length $length")
            assertTrue(recordLength <= 65_520, "length $length")
            assertContentEquals(message, open(sealed, sealed.size, RecordOpener(keys)), "length $length")
        }
    }

    @Test fun largeMessageSpansRecordsAndReassembles() {
        val message = ByteArray(200_000) { (it * 31).toByte() }
        val sealed = RecordSealer(keys).seal(message)
        // 200,000 bytes at 65,498 per record is four records.
        var count = 0
        var offset = 0
        while (offset < sealed.size) {
            offset += 2 + recordLength(sealed, offset)
            count += 1
        }
        assertEquals(4, count)
        assertContentEquals(message, open(sealed, 1, RecordOpener(keys)))
        assertContentEquals(message, open(sealed, 7919, RecordOpener(keys)))
    }

    @Test fun consecutiveMessagesChainAndCount() {
        val sealer = RecordSealer(keys)
        val opener = RecordOpener(keys)
        val first = sealer.seal("one".toByteArray())
        val second = sealer.seal("one".toByteArray())
        // Same plaintext, different ciphertext: the chain and the sequence number both moved.
        assertFalse(first.contentEquals(second))
        assertContentEquals("oneone".toByteArray(), open(first + second, 5, opener))
    }

    @Test fun outOfOrderRecordFailsIntegrity() {
        val sealer = RecordSealer(keys)
        sealer.seal("first".toByteArray())
        val second = sealer.seal("second".toByteArray())
        val cipher = InboundBuffer()
        val plain = InboundBuffer()
        cipher.append(second)
        val error = assertFailsWith<RecordException.IntegrityFailure> { RecordOpener(keys).open(cipher, plain) }
        assertEquals(0u, error.sequence)
        assertTrue(plain.isEmpty)
    }

    @Test fun tamperingAnywhereYieldsNoPlaintext() {
        val sealed = RecordSealer(keys).seal("attack at dawn, bring snacks".toByteArray())
        for (index in 2 until sealed.size) {
            val tampered = sealed.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x01).toByte()
            val cipher = InboundBuffer()
            val plain = InboundBuffer()
            cipher.append(tampered)
            assertFailsWith<RecordException>("byte $index") { RecordOpener(keys).open(cipher, plain) }
            assertTrue(plain.isEmpty)
        }
    }

    @Test fun misframedLengthIsRefusedBeforeDecrypting() {
        for (length in listOf(0, 16, 17, 31, 33)) {
            val cipher = InboundBuffer()
            val plain = InboundBuffer()
            cipher.append(bytes(length shr 8, length and 0xff) + ByteArray(length))
            val error = assertFailsWith<RecordException.Misframed> { RecordOpener(keys).open(cipher, plain) }
            assertEquals(length, error.length)
        }
    }

    @Test fun wrongKeyFailsIntegrity() {
        val sealed = RecordSealer(keys).seal("secret".toByteArray())
        val otherKey = keys.key.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val other = RecordKeys(otherKey, keys.iv)
        val cipher = InboundBuffer()
        val plain = InboundBuffer()
        cipher.append(sealed)
        val error = assertFailsWith<RecordException.IntegrityFailure> { RecordOpener(other).open(cipher, plain) }
        assertEquals(0u, error.sequence)
    }

    @Test fun partialRecordWaitsWithoutAdvancingTheChain() {
        val sealer = RecordSealer(keys)
        val opener = RecordOpener(keys)
        val sealed = sealer.seal("patience".toByteArray())
        val cipher = InboundBuffer()
        val plain = InboundBuffer()
        cipher.append(sealed, 0, sealed.size - 1)
        opener.open(cipher, plain)
        opener.open(cipher, plain)
        assertTrue(plain.isEmpty)
        cipher.append(sealed, sealed.size - 1, sealed.size)
        opener.open(cipher, plain)
        assertContentEquals("patience".toByteArray(), plain.drain())
    }
}

class DiffieHellmanLoginTest {
    companion object {
        // RFC 5054 appendix A, 1024-bit group.
        val prime = hex(
            """
            EEAF0AB9ADB38DD69C33F80AFA8FC5E86072618775FF3C0B9EA2314C9C256576D674DF7496EA81D3383B4813D692C6E0
            E0D5D8E250B98BE48E495C1D6089DAD15DC7D7B46154D6B6CE8EF4AD69B15D4982559B297BCF1885C529F566660E57EC
            68EDBC3C05726CC02FD4CBF4976EAA9AFD5138FE8376435B9FC61D2FC0EB06E3
            """,
        )
    }

    /** Big-endian bytes with no sign byte, as BigInt's `serialize()` gives them. */
    private fun serialize(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    }

    private fun challenge(serverPrivate: BigInteger, generator: Int = 2): DiffieHellmanLogin.Challenge {
        val p = BigInteger(1, prime)
        val serverPublic = serialize(BigInteger.valueOf(generator.toLong()).modPow(serverPrivate, p))
        val writer = WireWriter()
        writer.u16(generator)
        writer.u16(prime.size)
        writer.bytes(prime)
        writer.bytes(ByteArray(prime.size - serverPublic.size) + serverPublic)
        return DiffieHellmanLogin.Challenge.parse(WireReader(writer.data))
    }

    private fun nulTerminated(bytes: ByteArray, from: Int): String {
        var end = from
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes, from, end - from, Charsets.UTF_8)
    }

    @Test fun serverRecoversCredentialsAndBothSidesAgreeOnTheKey() {
        val serverPrivate = BigInteger(1, hex("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
        val challenge = challenge(serverPrivate)
        assertEquals(128, challenge.keyLength)

        val response = DiffieHellmanLogin.respond(challenge, "dev", "pässword", CountingRandom())
        assertEquals(128 + 128, response.message.size)

        // The server's side of the exchange.
        val clientPublic = BigInteger(1, response.message.copyOfRange(128, 256))
        val serialized = serialize(clientPublic.modPow(serverPrivate, BigInteger(1, prime)))
        val key = Digest.md5(ByteArray(128 - serialized.size) + serialized)
        assertContentEquals(response.wrapKey, key)
        val block = AES128.decryptECB(response.message.copyOfRange(0, 128), key)
        assertEquals("dev", nulTerminated(block, 0))
        assertEquals("pässword", nulTerminated(block, 64))
    }

    @Test fun sameInputsGiveSameBytesAndDifferentRandomDiffers() {
        val challenge = challenge(BigInteger.valueOf(12345))
        val first = DiffieHellmanLogin.respond(challenge, "a", "b", CountingRandom(start = 1))
        val again = DiffieHellmanLogin.respond(challenge, "a", "b", CountingRandom(start = 1))
        val other = DiffieHellmanLogin.respond(challenge, "a", "b", CountingRandom(start = 2))
        assertEquals(first, again)
        assertFalse(first.message.contentEquals(other.message))
        assertFalse(first.wrapKey.contentEquals(other.wrapKey))
    }

    @Test fun credentialsMustFitTheirField() {
        val challenge = challenge(BigInteger.valueOf(12345))
        val long = "x".repeat(64)
        val fits = "x".repeat(63)
        assertFailsWith<DiffieHellmanLogin.LoginException.CredentialTooLong> {
            DiffieHellmanLogin.respond(challenge, "u", long, CountingRandom())
        }
        assertFailsWith<DiffieHellmanLogin.LoginException.CredentialTooLong> {
            DiffieHellmanLogin.respond(challenge, long, "p", CountingRandom())
        }
        DiffieHellmanLogin.respond(challenge, fits, fits, CountingRandom())
    }

    @Test fun degenerateServerParametersAreRefused() {
        // A public key of 1 would make the shared secret 1 whatever the viewer picks.
        val writer = WireWriter()
        writer.u16(2)
        writer.u16(128)
        writer.bytes(prime)
        writer.bytes(ByteArray(127) + bytes(1))
        val weak = DiffieHellmanLogin.Challenge.parse(WireReader(writer.data))
        assertFailsWith<DiffieHellmanLogin.LoginException.InvalidParameters> {
            DiffieHellmanLogin.respond(weak, "u", "p", CountingRandom())
        }
        // An even "prime".
        val even = WireWriter()
        even.u16(2)
        even.u16(128)
        even.bytes(prime.copyOf(prime.size - 1) + bytes(0xE2))
        even.bytes(ByteArray(127) + bytes(5))
        val evenChallenge = DiffieHellmanLogin.Challenge.parse(WireReader(even.data))
        assertFailsWith<DiffieHellmanLogin.LoginException.InvalidParameters> {
            DiffieHellmanLogin.respond(evenChallenge, "u", "p", CountingRandom())
        }
    }

    @Test fun keyLengthOutsideAppleRangeIsMalformed() {
        val error = assertFailsWith<WireException.Malformed> {
            DiffieHellmanLogin.Challenge.parse(WireReader(hex("0002 0020") + ByteArray(64)))
        }
        assertEquals("Diffie-Hellman key of 32 bytes", error.reason)
        assertFailsWith<WireException> { DiffieHellmanLogin.Challenge.parse(WireReader(hex("0002 ffff"))) }
        val partial = assertFailsWith<WireException.Truncated> {
            DiffieHellmanLogin.Challenge.parse(WireReader(hex("0005 0200") + ByteArray(100)))
        }
        assertEquals(4 + 512, partial.needed)
    }

    /** Not upstream: the stand-in Mac and the viewer agree end to end. */
    @Test fun theStandInServerReadsTheViewersAnswer() {
        val server = DiffieHellmanServer(CountingRandom(start = 9))
        val challenge = DiffieHellmanLogin.Challenge.parse(WireReader(server.challenge))
        val response = DiffieHellmanLogin.respond(challenge, "dev", "pässword", CountingRandom())
        assertEquals(server.responseLength, response.message.size)
        val accepted = server.accept(response.message)
        assertEquals("dev", accepted.username)
        assertEquals("pässword", accepted.password)
        assertContentEquals(response.wrapKey, accepted.wrapKey)
        assertNotEquals(0, accepted.wrapKey.size)
    }
}
