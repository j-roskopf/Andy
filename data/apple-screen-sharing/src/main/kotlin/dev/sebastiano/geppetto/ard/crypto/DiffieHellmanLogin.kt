// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDCrypto/DiffieHellmanLogin.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. ModularPower is not ported: exponentiation uses
// java.math.BigInteger.modPow, which is NOT constant-time (a known limitation, see docs/PLAN.md).
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.math.BigInteger

/**
 * Security type 30: a Diffie-Hellman exchange whose shared secret encrypts the account's name and
 * password. It hides the password from a passive listener, but nothing in it proves which machine
 * the viewer is talking to.
 */
object DiffieHellmanLogin {
    /** What the Mac sends after the viewer picks type 30. */
    class Challenge(val generator: UShort, val prime: ByteArray, val serverPublicKey: ByteArray) {
        val keyLength: Int get() = prime.size

        override fun equals(other: Any?): Boolean =
            other is Challenge && generator == other.generator && prime.contentEquals(other.prime) &&
                serverPublicKey.contentEquals(other.serverPublicKey)

        override fun hashCode(): Int = (generator.hashCode() * 31 + prime.contentHashCode()) * 31 + serverPublicKey.contentHashCode()

        companion object {
            /** Key lengths Apple's viewer accepts, in bytes. */
            internal val keyLengths = 64..1024

            fun parse(reader: WireReader): Challenge {
                val generator = reader.u16()
                val length = reader.u16().toInt()
                if (length !in keyLengths) throw WireException.Malformed("Diffie-Hellman key of $length bytes")
                return Challenge(generator, reader.take(length), reader.take(length))
            }
        }
    }

    class Response(
        /** The encrypted credential block followed by the viewer's public key. */
        val message: ByteArray,
        /** The key later rekeys are wrapped under. */
        val wrapKey: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is Response && message.contentEquals(other.message) && wrapKey.contentEquals(other.wrapKey)

        override fun hashCode(): Int = message.contentHashCode() * 31 + wrapKey.contentHashCode()
    }

    sealed class LoginException(message: String, cause: Throwable? = null) : Exception(message, cause) {
        /** The name or password does not fit the 63 bytes the exchange allows each. */
        class CredentialTooLong : LoginException("credential too long")

        /** The server's parameters are unusable (even prime, generator or public key out of range). */
        class InvalidParameters : LoginException("invalid Diffie-Hellman parameters")

        class Crypto(val error: CryptoException) : LoginException(error.message ?: "crypto failure", error)
    }

    internal const val CREDENTIAL_FIELD_LENGTH = 64

    /**
     * Bytes of private exponent. Short exponents are sound in a safe-prime group and keep the
     * exchange fast; 512 bits is well over twice the group's strength.
     */
    internal const val PRIVATE_KEY_LENGTH = 64

    fun respond(challenge: Challenge, username: String, password: String, random: RandomSource): Response {
        val name = username.toByteArray(Charsets.UTF_8)
        val secret = password.toByteArray(Charsets.UTF_8)
        if (name.size >= CREDENTIAL_FIELD_LENGTH || secret.size >= CREDENTIAL_FIELD_LENGTH) {
            throw LoginException.CredentialTooLong()
        }

        val prime = unsignedInteger(challenge.prime)
        val generator = BigInteger.valueOf(challenge.generator.toLong())
        val serverPublic = unsignedInteger(challenge.serverPublicKey)
        val primeMinusOne = prime - BigInteger.ONE
        if (prime <= BigInteger.valueOf(3) || !prime.testBit(0) ||
            generator <= BigInteger.ONE || generator >= primeMinusOne ||
            serverPublic <= BigInteger.ONE || serverPublic >= primeMinusOne
        ) {
            throw LoginException.InvalidParameters()
        }

        val privateKey = unsignedInteger(random.bytes(PRIVATE_KEY_LENGTH)).setBit(0)
        // BigInteger.modPow is not constant-time; upstream's ModularPower is.
        val publicKey = generator.modPow(privateKey, prime)
        val shared = serverPublic.modPow(privateKey, prime)
        val wrapKey = Digest.md5(fixedWidth(shared, challenge.keyLength))

        val encrypted = sealCredentials(username, password, wrapKey, random)
        return Response(encrypted + fixedWidth(publicKey, challenge.keyLength), wrapKey)
    }

    /**
     * The 128-byte credential block: name at 0 and password at 64, each NUL-terminated, the rest
     * random so equal credentials do not produce equal blocks; AES-128-ECB under [key]. The type-30
     * login sends it, and so does a session-select request to log in as oneself, under whichever
     * key the login produced.
     */
    fun sealCredentials(username: String, password: String, key: ByteArray, random: RandomSource): ByteArray {
        val name = username.toByteArray(Charsets.UTF_8)
        val secret = password.toByteArray(Charsets.UTF_8)
        if (name.size >= CREDENTIAL_FIELD_LENGTH || secret.size >= CREDENTIAL_FIELD_LENGTH) {
            throw LoginException.CredentialTooLong()
        }
        val block = random.bytes(CREDENTIAL_FIELD_LENGTH * 2).copyOf(CREDENTIAL_FIELD_LENGTH * 2)
        name.copyInto(block, 0)
        block[name.size] = 0
        secret.copyInto(block, CREDENTIAL_FIELD_LENGTH)
        block[CREDENTIAL_FIELD_LENGTH + secret.size] = 0
        return try {
            AES128.encryptECB(block, key)
        } catch (error: CryptoException) {
            throw LoginException.Crypto(error)
        }
    }
}

/** The Mac's side of security type 30, for tools and tests that stand in for a Mac. */
class DiffieHellmanServer(random: RandomSource = SystemRandomSource()) {
    /** The viewer's name and password, and the key the rekey is wrapped under. */
    data class Accepted(val username: String, val password: String, val wrapKey: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is Accepted && username == other.username && password == other.password && wrapKey.contentEquals(other.wrapKey)

        override fun hashCode(): Int = (username.hashCode() * 31 + password.hashCode()) * 31 + wrapKey.contentHashCode()
    }

    private val privateKey: BigInteger = unsignedInteger(random.bytes(64)).setBit(0)

    /** The challenge to send: generator, key length, prime, public key. */
    val challenge: ByteArray

    /** Bytes of the viewer's answer: the encrypted credential block and its public key. */
    val responseLength: Int get() = 128 + LENGTH

    init {
        val publicKey = SRPLogin.generator.modPow(privateKey, SRPLogin.modulus)
        val writer = WireWriter()
        writer.u16(5)
        writer.u16(LENGTH)
        writer.bytes(SRPLogin.pad(SRPLogin.modulus))
        writer.bytes(SRPLogin.pad(publicKey))
        challenge = writer.data
    }

    /** Reads the viewer's answer: its name, password, and the key the rekey is wrapped under. */
    fun accept(response: ByteArray): Accepted {
        if (response.size != responseLength) throw CryptoException.Failure("type 30 answer of ${response.size} bytes")
        val viewerKey = unsignedInteger(response.copyOfRange(response.size - LENGTH, response.size))
        val shared = viewerKey.modPow(privateKey, SRPLogin.modulus)
        val wrapKey = Digest.md5(SRPLogin.pad(shared))
        val block = AES128.decryptECB(response.copyOfRange(0, 128), wrapKey)
        fun field(from: Int, to: Int): String {
            var end = from
            while (end < to && block[end] != 0.toByte()) end++
            return String(block, from, end - from, Charsets.UTF_8)
        }
        return Accepted(field(0, 64), field(64, 128), wrapKey)
    }

    private companion object {
        const val LENGTH = 512
    }
}
