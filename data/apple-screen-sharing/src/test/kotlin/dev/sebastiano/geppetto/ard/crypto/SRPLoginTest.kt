// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDCryptoTests/SRPLoginTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. ModularPower is not ported (BigInteger.modPow replaces it),
// so ModularPowerTests' comparisons of Montgomery against general arithmetic and its edge cases are
// left out; the Fermat check on the SRP groups is kept, against modPow. The hostile-input tests use
// kotlin.random.Random with the same seeds instead of upstream's SplitMix64 SeededGenerator, so the
// damage differs from upstream's but is the same on every run.
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.math.BigInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Hands out one fixed value, whatever is asked for: the viewer's SRP private key in the transcript. */
private class FixedRandom(private val value: ByteArray) : RandomSource {
    override fun bytes(count: Int): ByteArray = value.copyOf(count)
}

/**
 * An SRP transcript computed by an independent implementation (Python, whose login a Mac accepted)
 * with chosen private keys, so the Kotlin one can be compared byte for byte.
 */
private object Transcript {
    /** The viewer's private key, `a`. */
    val privateA = hex("030a11181f262d343b424950575e656c737a81888f969da4abb2b9c0c7ced5dce3eaf1f8ff060d141b222930373e454c535a61686f767d848b9299a0a7aeb5bc")
    val salt = hex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
    const val ITERATIONS: ULong = 1000u
    val B = hex(
        "768da1fa71f01f8c1f533495f959d1856a728d17b733e442806413cf35aed4900517c78b2b2928b803744d3fdf8797dc" +
            "fca3041a2e85ef7fc3f295358183c7e577e264c9415e72561da18ea8160e6bd0c7c88678b78e1d9961e2c5845ff4baf3" +
            "0b2825d0a53ece12a29980a2ccfae8b63da4a0e0c05eda334d0e87ad9f4657c50bda399e0785aeb1999bcc2db3a9de6d" +
            "d55aca2bde3d7dff58f04576608b68b716a048ace74c0f0c76da3d1708aff6c7b481efb30c926ebcc0327403e2cce09c" +
            "6d323d5a37454fdef9f0c66e9e7e800a22cc179092b8c9255fe3a638f8bfa331fad5e7e58d4801e3971eaaee048d8a90" +
            "40e54da8f7cf54a833f5a8174df668a3e3815c51f48831c8e34711c544d2ff7bdfd6d1a70dfa94c4d396d9eb1c72384e" +
            "aaeada8baa8a6600e108d329d84ba681db68b4e311d5de26d4d958cd29e8ff420da822b9e542b30d89bedf3364a763d9" +
            "2a217f5de9fa61ffb8d2baf2ba0d7d2c8ebbc50046a169ec95c1bbeaa7bfc987f9eb4e4b31fb9b4314d81e65bc95ba22" +
            "bc8b875405e250065f3e9dc13dea1544c754b91e81a898e39f63b434b3e7ffb5bd5d7ae6911ed0e0a24bdc71af63f22f" +
            "0c7d5a355feddf3f06fd8a51915d8b2eaf8cacf50930a3d3c2c1a4545a91f04c1705dc540e198fdae683ef6f9fcfea3a" +
            "bcf57ba1b67281fcbf7f831c115f534d37ce72f3207c60cd822adafe1d9118ba",
    )
    val A = hex(
        "12c9695688297e723a06fa102a1bf81fe1012660e6922f0fb01f35dec08cd0a4ab8765baf6056fe9112b928e0d9d2675" +
            "e211341c118d1cd12430fd50688669796f7cce33f097ab6892e9b87acd603cb782d0d8d0ffac15beb5c37fc7dcc5cc2e" +
            "1d49fb4401ac5ee7fff10da4c5107e84005e24879fc9c74a51d8cc129947f702f2f6fbcff7033977f32e61627d10ab39" +
            "c304ef52819766edd03a5b9572be4e40b11b839cf46cdd10c525adb60ece9896d6a931bf3b09d673e5a6c9c0c479920c" +
            "d65480da28031bab6e0c348763ae1d1e14f94d7e63a9027f8d1eb8b1a0cdfc51e81522b62fda0a7bbecc6cc6bafe02cb" +
            "c05af1382a96fbdfb806acc57841b7da69cff94db65be91dc92c434ae80d395539a91b96ea93d0a7226b54d65dc59a25" +
            "b03fadb21b578de73cfac0b0e61dd6a3f847ccc8bd37b7267438f94eda4f1d8e3b12dbe2e521ca76e377ae5016d05096" +
            "d65d4f8fcc8ca3ce6a11e09a88ced3fb402dca66c09815559d1807a5bc9beed488b51b3397773bcd47ad51373cdf1e37" +
            "5882b98004c79d1b7af77961f86c8a2a3258796d23f0ef6e1d95269f94b63d59f4a65a16157a2e0fe2968a2e7ba9e051" +
            "6c59054d8618fd2ed021170c466f9750909ea60fb095c76f17c1d7f2b4813879f41679c9531bf5d64405dd44229e8882" +
            "7ae0c5ca7ab21408ca0a5486b52a67abcd6217336ad0e8b3d42486e08420d09d",
    )
    val M1 = hex("902cd640d87fd5ea58d9c740f9ceb098a9e89bafd262b764acae711f09da1776f1f937d3a60fb5477375dcd5ba6054f8f7fb35effc2c33611cc059a08d2a01aa")
    val M2 = hex("08453b2f3a8e39828cac0a1c863acdf2341c625dae5a72e0bf33343e44297c523f0111eb3d768da8272abf9ddededd8566b21e305cb88fae7229e5835677540e")
    val wrapKey = hex("1a355091882c0b273358c8902e24e11b")
}

/**
 * The same exchange over RFC 5054's 2048-bit group, as wayshare (Linux) serves it: computed by an
 * independent implementation (Python, following wayshare's server code) with the account's salt and
 * 20,000 iterations, a fixed server key and `Transcript.privateA`.
 */
private object Wayshare {
    val salt = hex("f949d2020a8c85e1e4bbdbce4dbc9be5")
    const val ITERATIONS: ULong = 20_000u
    val B = hex(
        "aa3f03b414dabd4f7efd001c46d62367609bb3a08248d37706e5ae937158650711fde362456972ca8df216843699f28a" +
            "3479edf2f30a006b1e620fea006a4c0df23c40bd153e20b9de2051bb1a9dfe463b537b8b63155100e8e522b4d388dd2e" +
            "6b465c8a0b275e7551c503b421dd9539162ebcf13969db3c2af01ac5285a373c1e4974d7ea7401f391839beb5bb9c0f3" +
            "d9b13a4452bed90fb08638fd7aa4f64fbd16786c989f209d07d93ea714986a5ee77cfff4a8d8a22996b893924c4a9a42" +
            "9787372d38202bc04a48197a29f64dc023af5e5b362f7e26be105b934e3a488337d642471bfce4fed3107a9604c71c0b" +
            "02b30bb855f0a9596913799c39a97bf0",
    )
    val A = hex(
        "11077707c98453512a53d8dfb8e9cb3946559b4ef13578a63637bc4eab1d4628f04ef8d26e3c9bb2443be98c6eba39d6" +
            "5c3aee34aa180f107421e4815284e35fa2f18e8d3247c24fe570555bec8a5d3d68f76df49d9b2553fdb546ddb461bd03" +
            "76cd70324cfbc40208c462a0877b96cf952349eaca0b767d46ab72343597e9629e87fb2ca10ee0982724101a299463b5" +
            "2ce203ba51d0037a52ca757e9558f619e60cdf44dc19706dca22b272935ca736cffbd6b165f6f494088ac1db1f0ff103" +
            "60014d054b7629c77e275c0dcaba1f7ccd51b3a2b5abd15199e4854960e49719fefc9280b104773a29646641d9ce2f94" +
            "b516d246b78c698371af5e02167cd5ba",
    )
    val M1 = hex("8f157544ad6c8bfabe6471a158f880a32eac771181dffed737fcc3c26cdbe8f2070c0cfcf8b1d960e8c07512c268f5fc44abf9f75764ab10b8999733976ca61f")
    val M2 = hex("ab3e2ddeb18ebaff23b90efed3f61b3405983b1fbd8d071247b84b36ffa8fb69adaae8c75c0c2f35dd756d005cc3dc18437ce64e7d72cbe6ef999c91f7f1ee2a")
    val wrapKey = hex("d7508a2c36058801097268198a829f65")

    /** wayshare's options: a Mac's, and a buffer size. */
    const val OPTIONS = "mda=SHA-512,replay_detection,conf+int=ChaCha20-Poly1305,kdf=SALTED-SHA512-PBKDF2,maxbuffersize=65536"
}

/**
 * A Mac's stored SRP record for an account whose password is "password": what
 * `dscl . -read /Users/<name> ShadowHashData` holds under SRP-RFC5054-4096-SHA512-PBKDF2.
 */
private object MacRecord {
    val salt = hex("aa1126e638792cd3c1355147b5ce0949105acd5aecb6267556b3329e49dec004")
    const val ITERATIONS: ULong = 156250u
    val verifier = hex(
        "a003cfea261abf926924d7f341a833ea9bd3e34fad62a522f80740094c26df08d9d8d1f8de974d2a03de631a1e79a222" +
            "1387787cf8195b6093e026e1884e6506997f0050514238b229c8d28406901003ff684368ab02cd5dc865a4c48020db61" +
            "8816fe32ebea6814e05dcc60981f3da13c74ec72487b690475de491b7c05ce2e326b662adcc99c0ebb4357e8ba72c012" +
            "4d0c0d27b602f0bcfb3dcea611b13bdaddf2f8c27da2df25048b7bb214f6ec4623f5dfa0494f8a8d53eb5bcde26987cc" +
            "44e954c7793379870b42863231cbefd52d97cd1f1d8cea657b7765e1f2c55385dbe3dd5677d603136409c25b095243b4" +
            "4946855991992cd789eb455f22d35d1c07739aeaaaed2e18444f14aea399a50f39444f57ce3d4bf522ae1ac0cebc3242" +
            "2182ffa4335fc6185d18c12da575869d07725fda8e6941273e8f9889aa377d099e9a53e25b43954c08677be498be835c" +
            "43dcaf20457a752dce7b081e48610c2cb0c20d0a2f49abb747910488a25ddad50fbdb9e437ef5f27dcdc3b7c5769f375" +
            "f6fe80e6f13e6ed4eb53ad3bb7e530dc6863a0a23148828eb15db9b150d03e9884c1720cd3495ed9adbb68d990edcf20" +
            "9d4c9e29bb71c842ddd7a669f4d7e91b74acba8e58192af878a39fbc2558903930f4d572b8ceeb0d29608a8ab0bddc0d" +
            "696637a6796a2eca2135382d1bd10fd1db23831487b6c9919478df6303cac1fa",
    )
}

private fun challenge(
    B: ByteArray = Transcript.B,
    salt: ByteArray = Transcript.salt,
    iterations: ULong = Transcript.ITERATIONS,
    options: String = "mda=SHA-512,replay_detection,conf+int=ChaCha20-Poly1305,kdf=SALTED-SHA512-PBKDF2",
    modulus: ByteArray? = null,
    generator: ByteArray = byteArrayOf(5),
): SRPLogin.Challenge = SRPLogin.Challenge(
    modulus = modulus ?: SRPLogin.pad(SRPLogin.modulus),
    generator = generator,
    salt = salt,
    serverPublicKey = B,
    iterations = iterations,
    options = options,
)

class SRPLoginTest {
    @Test fun matchesAnIndependentTranscriptByteForByte() {
        val response = SRPLogin.respond(challenge(), "password", FixedRandom(Transcript.privateA))
        assertContentEquals(Transcript.M2, response.expectedServerProof)
        assertContentEquals(Transcript.wrapKey, response.wrapKey)
        // Message 3: lengths, A, M1, the options, an empty IV.
        val reader = WireReader(response.message)
        val outer = reader.u32()
        val inner = reader.u32()
        assertEquals(response.message.size - 4, outer.toInt())
        assertEquals(response.message.size - 8, inner.toInt())
        assertEquals(512u, reader.u16().toUInt())
        assertContentEquals(Transcript.A, reader.take(512))
        assertEquals(64u, reader.u8().toUInt())
        assertContentEquals(Transcript.M1, reader.take(64))
        assertEquals("mda=SHA-512,replay_detection,kdf=SALTED-SHA512-PBKDF2", String(reader.take(reader.u16().toInt()), Charsets.UTF_8))
        assertEquals(0u, reader.u8().toUInt())
        assertTrue(reader.isAtEnd)
    }

    /** The 2048-bit group, as wayshare offers it: every number padded to 256 bytes, not 512. */
    @Test fun matchesAWayshareTranscriptOverThe2048BitGroup() {
        val group = SRPLogin.rfc5054Group2048
        val offer = SRPLogin.Challenge(
            modulus = group.pad(group.modulus), generator = byteArrayOf(2), salt = Wayshare.salt,
            serverPublicKey = Wayshare.B, iterations = Wayshare.ITERATIONS, options = Wayshare.OPTIONS,
        )
        val response = SRPLogin.respond(offer, "password", FixedRandom(Transcript.privateA))
        assertContentEquals(Wayshare.M2, response.expectedServerProof)
        assertContentEquals(Wayshare.wrapKey, response.wrapKey)
        val reader = WireReader(response.message)
        reader.u32()
        reader.u32()
        assertEquals(256u, reader.u16().toUInt())
        assertContentEquals(Wayshare.A, reader.take(256))
        assertEquals(64u, reader.u8().toUInt())
        assertContentEquals(Wayshare.M1, reader.take(64))
    }

    /** Runs PBKDF2 for 156,250 rounds twice, so it takes a moment. */
    @Test fun thePasswordKeyReproducesAMacsStoredVerifier() {
        val x = SRPLogin.passwordKey("password".toByteArray(), MacRecord.salt, MacRecord.ITERATIONS)
        val verifier = SRPLogin.generator.modPow(x, SRPLogin.modulus)
        assertContentEquals(MacRecord.verifier, SRPLogin.pad(verifier))
        val wrong = SRPLogin.passwordKey("Password".toByteArray(), MacRecord.salt, MacRecord.ITERATIONS)
        assertFalse(SRPLogin.pad(SRPLogin.generator.modPow(wrong, SRPLogin.modulus)).contentEquals(MacRecord.verifier))
    }

    @Test fun theFirstMessageNamesTheAccountTwice() {
        val message = SRPLogin.firstMessage("dev")
        val expected = byteArrayOf(36, 0, 0, 0, 0x11, 0, 0, 0, 0x0d, 0, 3) + "dev".toByteArray() +
            byteArrayOf(0, 3) + "dev".toByteArray() + byteArrayOf(0, 0, 0)
        assertContentEquals(expected, message)
        assertFailsWith<SRPLogin.LoginException.CredentialTooLong> { SRPLogin.firstMessage("x".repeat(256)) }
        // wayshare, like Screen Sharing.app logging in to it, has the type byte only as the choice.
        assertContentEquals(expected.copyOfRange(1, expected.size), SRPLogin.firstMessage("dev", repeatsType = false))
    }

    @Test fun parsesTheChallengeAsAMacSendsIt() {
        val fields = WireWriter()
        fields.u8(0)
        val n = SRPLogin.pad(SRPLogin.modulus)
        fields.u16(n.size); fields.bytes(n)
        fields.u16(1); fields.u8(5)
        fields.u8(Transcript.salt.size); fields.bytes(Transcript.salt)
        fields.u16(Transcript.B.size); fields.bytes(Transcript.B)
        fields.u64(156_250L)
        val options = "mda=SHA-512,replay_detection,conf+int=ChaCha20-Poly1305,kdf=SALTED-SHA512-PBKDF2".toByteArray()
        fields.u16(options.size); fields.bytes(options)
        val reader = WireReader(SRPLogin.framed(fields.data))
        val parsed = SRPLogin.Challenge.parse(reader)
        assertTrue(reader.isAtEnd)
        assertEquals(challenge(iterations = 156_250u, modulus = n), parsed)
    }

    @Test fun readsTheMacsProofOrItsRefusal() {
        val accepted = WireWriter()
        accepted.u8(64); accepted.bytes(Transcript.M2)
        accepted.u8(16); accepted.bytes(ByteArray(16) { 9 })
        accepted.u16(0); accepted.u32(0)
        val reader = WireReader(SRPLogin.framed(accepted.data) + byteArrayOf(0, 0, 0, 0))
        assertEquals(SRPLogin.Verdict.Accepted(Transcript.M2), SRPLogin.parseVerdict(reader))
        assertEquals(0u, reader.u32())
        val refusal = WireReader(byteArrayOf(0, 0, 0, 1))
        assertEquals(SRPLogin.Verdict.Refused, SRPLogin.parseVerdict(refusal))
        assertTrue(refusal.isAtEnd)
    }

    @Test fun aWrongProofFromTheMacIsCaught() {
        SRPLogin.verify(Transcript.M2, Transcript.M2)
        val forged = Transcript.M2.copyOf()
        forged[40] = (forged[40].toInt() xor 1).toByte()
        assertFailsWith<SRPLogin.LoginException.ServerNotAuthenticated> { SRPLogin.verify(forged, Transcript.M2) }
        assertFailsWith<SRPLogin.LoginException.ServerNotAuthenticated> {
            SRPLogin.verify(Transcript.M2.copyOf(32), Transcript.M2)
        }
    }

    @Test fun weakOrForeignParametersAreRefused() {
        val random = FixedRandom(Transcript.privateA)
        fun refused(challenge: SRPLogin.Challenge): Boolean =
            try {
                SRPLogin.respond(challenge, "password", random)
                false
            } catch (error: SRPLogin.LoginException) {
                error is SRPLogin.LoginException.InvalidParameters
            }
        // Another group: RFC 3526's 1536-bit prime would do for the arithmetic, but is not accepted.
        assertTrue(refused(challenge(modulus = ByteArray(192) { 0xff.toByte() })))
        assertTrue(refused(challenge(generator = byteArrayOf(2))))
        // RFC 5054's 2048-bit prime only with its own generator, and with the same checks on B.
        val group2048 = SRPLogin.rfc5054Group2048
        assertTrue(refused(challenge(B = Wayshare.B, modulus = group2048.pad(group2048.modulus), generator = byteArrayOf(5))))
        assertTrue(refused(challenge(B = ByteArray(256), modulus = group2048.pad(group2048.modulus), generator = byteArrayOf(2))))
        assertTrue(refused(challenge(options = "mda=SHA-1,replay_detection")))
        assertTrue(refused(challenge(options = "mda=SHA-512,replay_detection")))
        assertTrue(refused(challenge(iterations = 10u)))
        assertTrue(refused(challenge(iterations = 1uL shl 40)))
        assertTrue(refused(challenge(salt = ByteArray(0))))
        // B ≡ 0 would make the shared secret known to anyone.
        assertTrue(refused(challenge(B = ByteArray(512))))
        assertTrue(refused(challenge(B = SRPLogin.pad(SRPLogin.modulus))))
    }

    @Test fun differentPrivateKeysGiveDifferentProofs() {
        val one = SRPLogin.respond(challenge(), "password", FixedRandom(Transcript.privateA))
        val other = SRPLogin.respond(challenge(), "password", FixedRandom(ByteArray(64) { 7 }))
        assertFalse(one.message.contentEquals(other.message))
        assertFalse(one.wrapKey.contentEquals(other.wrapKey))
    }
}

class SRPGroupTest {
    /**
     * One exponentiation of the size SRP does, against each group's known structure: g^(N-1) = 1,
     * and N = 2q + 1 with g^q = N - 1 (g generates the whole group of a safe prime, as RFC 5054's do).
     */
    @Test fun fermatHoldsInTheSRPGroups() {
        for (group in SRPLogin.groups) {
            val n = group.modulus
            assertEquals(group.length * 8, n.bitLength())
            assertEquals(BigInteger.ONE, group.generator.modPow(n - BigInteger.ONE, n))
            assertEquals(n - BigInteger.ONE, group.generator.modPow((n - BigInteger.ONE).shiftRight(1), n))
        }
    }
}

/** Damages a copy of [data] at a few random places: replaced, cut, inserted or saturated bytes. */
private fun damaged(data: ByteArray, random: Random): ByteArray {
    val bytes = data.toMutableList()
    repeat(random.nextInt(1, 6)) {
        if (bytes.isEmpty()) return@repeat
        val index = random.nextInt(0, bytes.size)
        when (random.nextInt(0, 4)) {
            0 -> bytes[index] = random.nextInt(0, 256).toByte()
            1 -> while (bytes.size > index) bytes.removeAt(bytes.size - 1)
            2 -> bytes.add(index, random.nextInt(0, 256).toByte())
            else -> for (offset in index until minOf(bytes.size, index + 4)) bytes[offset] = 0xff.toByte()
        }
    }
    return bytes.toByteArray()
}

/**
 * What a peer sends before and around the login is read before anything is authenticated; damaged
 * copies must be refused, never crash with anything but the documented exceptions.
 */
class LoginHostileInputTest {
    @Test fun loginChallengesSurviveDamage() {
        val random = Random(36)
        val fields = WireWriter()
        fields.u8(0)
        val n = SRPLogin.pad(SRPLogin.modulus)
        fields.u16(n.size); fields.bytes(n)
        fields.u16(1); fields.u8(5)
        fields.u8(32); fields.bytes(ByteArray(32) { 3 })
        fields.u16(512); fields.bytes(ByteArray(512) { 9 })
        fields.u64(156_250L)
        val options = "mda=SHA-512,replay_detection,kdf=SALTED-SHA512-PBKDF2".toByteArray()
        fields.u16(options.size); fields.bytes(options)
        val challenge = SRPLogin.framed(fields.data)
        val dh = WireWriter()
        dh.u16(5); dh.u16(64); dh.bytes(ByteArray(128) { 0xab.toByte() })
        repeat(1500) {
            try { SRPLogin.Challenge.parse(WireReader(damaged(challenge, random))) } catch (_: WireException) {}
            try { SRPLogin.parseVerdict(WireReader(damaged(challenge, random))) } catch (_: WireException) {}
            try { DiffieHellmanLogin.Challenge.parse(WireReader(damaged(dh.data, random))) } catch (_: WireException) {}
        }
    }

    @Test fun theRecordLayerRefusesDamageWithoutTrapping() {
        val random = Random(30)
        val keys = RecordKeys(ByteArray(16) { 1 }, ByteArray(16) { 2 })
        val sealed = RecordSealer(keys).seal(ByteArray(3000) { it.toByte() })
        repeat(1500) {
            val opener = RecordOpener(keys)
            val ciphertext = InboundBuffer()
            ciphertext.append(damaged(sealed, random))
            val plaintext = InboundBuffer()
            try { opener.open(ciphertext, plaintext) } catch (_: RecordException) {}
        }
    }
}
