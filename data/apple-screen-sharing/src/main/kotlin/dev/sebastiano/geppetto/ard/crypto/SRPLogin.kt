// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDCrypto/SRPLogin.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. CommonCrypto's PBKDF2 is replaced by PBKDF2 written over
// javax.crypto.Mac, so the password's bytes are exactly its UTF-8. ModularPower is not ported:
// exponentiation uses java.math.BigInteger.modPow, which is NOT constant-time (a known limitation, see
// docs/PLAN.md). Every number is written at a fixed width, never with BigInteger's sign byte.
//
// Security type 36 as a Mac's screensharingd serves it. The message framing and options were found by
// our own probes of a Mac and its log; the arithmetic is SRP-6a as corecrypto's `ccsrp` computes it
// by default, and the exchange is the SASL SRP mechanism of Cyrus SASL (Carnegie Mellon University's
// libsasl, as Apple ships it in passwordserver_sasl). Those sources were read as documentation;
// no code is taken from them. See Docs/protocol/apple-screen-sharing.md.
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.math.BigInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Security type 36: SRP-6a over RFC 5054's 4096-bit group (2048-bit for wayshare) with SHA-512, the
 * password first stretched with PBKDF2.
 *
 * Unlike type 30 it proves both ends: the Mac learns that the viewer knows the password without
 * seeing it, and the viewer checks that the Mac holds the account's verifier, so a machine in the
 * middle can neither read the password nor pass as the Mac.
 *
 * The exchange, after the viewer picks type 36:
 * 1. viewer: `36`, a `u32` length, and a SASL SRP buffer `{ utf8(U) utf8(I) utf8(sid) os(cn) }` with
 *    the account name as both U and I (servers that are not Macs, such as wayshare, want no `36`);
 * 2. Mac: a `u32` length and a buffer `{ 0 mpi(N) mpi(g) os(salt) mpi(B) u64(iterations) utf8(L) }`;
 *    an account that does not exist gets made-up values, and the proof simply fails later;
 * 3. viewer: a `u32` length and `{ mpi(A) os(M1) utf8(o) os(cIV) }`;
 * 4. Mac: a `u32` length and `{ os(M2) os(sIV) utf8(sid) u32(ttl) }`, then the result word; or, for
 *    a wrong proof, the result word alone.
 *
 * A SASL buffer is itself a `u32` length and its fields: `mpi` a `u16` length and big-endian bytes,
 * `os` a `u8` length, `utf8` a `u16` length, `u64` eight bytes.
 */
object SRPLogin {
    /** An SRP group: a safe prime and its generator. */
    internal class Group(hex: String, val generator: BigInteger) {
        val modulus: BigInteger = BigInteger(hex, 16)

        /** N's length in bytes, to which every padded number is widened. */
        val length: Int = hex.length / 2

        fun pad(value: BigInteger): ByteArray = fixedWidth(value, length)
    }

    /** RFC 5054 appendix A, the 4096-bit group, whose generator is 5: what a Mac offers. */
    internal val modulusHex = listOf(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74",
        "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437",
        "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED",
        "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05",
        "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB",
        "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B",
        "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718",
        "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33",
        "A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7",
        "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864",
        "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E2",
        "08E24FA074E5AB3143DB5BFCE0FD108E4B82D120A92108011A723C12A787E6D7",
        "88719A10BDBA5B2699C327186AF4E23C1A946834B6150BDA2583E9CA2AD44CE8",
        "DBBBC2DB04DE8EF92E8EFC141FBECAA6287C59474E6BC05D99B2964FA090C3A2",
        "233BA186515BE7ED1F612970CEE2D7AFB81BDD762170481CD0069127D5B05AA9",
        "93B4EA988D8FDDC186FFB7DC90A6C08F4DF435C934063199FFFFFFFFFFFFFFFF",
    ).joinToString("")
    internal val rfc5054Group4096 = Group(modulusHex, BigInteger.valueOf(5))
    internal val modulus: BigInteger = rfc5054Group4096.modulus
    internal val generator: BigInteger = rfc5054Group4096.generator
    internal val length: Int = rfc5054Group4096.length

    /** RFC 5054 appendix A, the 2048-bit group, whose generator is 2: what wayshare offers. */
    internal val rfc5054Group2048 = Group(
        listOf(
            "AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050",
            "A37329CBB4A099ED8193E0757767A13DD52312AB4B03310DCD7F48A9DA04FD50",
            "E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B8",
            "55F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773B",
            "CA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748",
            "544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6",
            "AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB6",
            "94B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73",
        ).joinToString(""),
        BigInteger.valueOf(2),
    )

    /**
     * The only groups this client accepts, each exactly as RFC 5054 gives it: a machine in the
     * middle must not be able to offer a weak or doctored one. The smaller group makes a captured
     * proof somewhat cheaper to guess against than the Mac's, but the PBKDF2 floor dominates that
     * cost. RFC 5054's 3072-bit group is left out: no known server uses it.
     */
    internal val groups = listOf(rfc5054Group4096, rfc5054Group2048)

    /**
     * What this viewer asks for. A Mac refuses a login that does not ask for replay detection
     * ("abort: SRP not using replay detection") or does not name the key derivation ("Error
     * initializing security layer"). Neither layer is applied afterwards: the session's records
     * are the AES ones that follow the rekey.
     */
    const val OPTIONS = "mda=SHA-512,replay_detection,kdf=SALTED-SHA512-PBKDF2"

    /**
     * Bounds on the stretching a Mac may ask for. Below the floor a machine in the middle could make
     * guessing the password from a captured proof cheap; above the ceiling the login would hang.
     */
    internal val iterationRange: ULongRange = 1_000uL..20_000_000uL

    /** The security type byte of this login. */
    private const val SECURITY_TYPE: Int = 36 // SecurityType.SRP

    sealed class LoginException(message: String, cause: Throwable? = null) : Exception(message, cause) {
        class CredentialTooLong : LoginException("credential too long")

        /**
         * The Mac offered parameters this client refuses: another group, a degenerate key, an
         * unsupported digest or an implausible iteration count.
         */
        class InvalidParameters(val reason: String) : LoginException(reason)

        /**
         * The Mac's proof does not match. It does not hold this account's verifier: whatever
         * answered is not the Mac, or the account changed underneath the login.
         */
        class ServerNotAuthenticated : LoginException("the server's SRP proof does not match")

        class Crypto(val error: CryptoException) : LoginException(error.message ?: "crypto failure", error)
    }

    // Messages

    /**
     * Message 1, after the login type. With [repeatsType], the type byte (36) is in front of it: sent
     * in one write, the two are the choice of type followed by message 1, which every server reads.
     *
     * The caller must send the whole result in ONE write to the socket. Split into two writes (the
     * type byte, then message 1), macOS 15.6 screensharingd loops until it is restarted.
     */
    fun firstMessage(username: String, repeatsType: Boolean = true): ByteArray {
        if (username.toByteArray(Charsets.UTF_8).size > 255) throw LoginException.CredentialTooLong()
        val fields = WireWriter()
        utf8(username, fields)
        utf8(username, fields)
        utf8("", fields)
        fields.u8(0)
        val message = WireWriter()
        if (repeatsType) message.u8(SECURITY_TYPE)
        message.bytes(framed(fields.data))
        return message.data
    }

    class Challenge(
        val modulus: ByteArray,
        val generator: ByteArray,
        val salt: ByteArray,
        val serverPublicKey: ByteArray,
        val iterations: ULong,
        val options: String,
    ) {
        override fun equals(other: Any?): Boolean =
            other is Challenge && modulus.contentEquals(other.modulus) && generator.contentEquals(other.generator) &&
                salt.contentEquals(other.salt) && serverPublicKey.contentEquals(other.serverPublicKey) &&
                iterations == other.iterations && options == other.options

        override fun hashCode(): Int =
            listOf(
                modulus.contentHashCode(), generator.contentHashCode(), salt.contentHashCode(),
                serverPublicKey.contentHashCode(), iterations.hashCode(), options.hashCode(),
            ).hashCode()

        companion object {
            /** Message 2. Reads the outer length and the buffer inside it. */
            fun parse(reader: WireReader): Challenge {
                val buffer = unframe(reader)
                if (buffer.u8().toInt() != 0) throw WireException.Malformed("SRP challenge offers to reuse a session")
                val modulus = mpi(buffer)
                val generator = mpi(buffer)
                val salt = buffer.take(buffer.u8().toInt())
                val serverPublicKey = mpi(buffer)
                val iterations = buffer.u64()
                val options = String(buffer.take(buffer.u16().toInt()), Charsets.UTF_8)
                return Challenge(modulus, generator, salt, serverPublicKey, iterations, options)
            }
        }
    }

    class Response(
        /** Message 3. */
        val message: ByteArray,
        /** The proof the Mac must answer with. */
        val expectedServerProof: ByteArray,
        /** The key the session's rekey is wrapped under: the first 16 bytes of SHA-256 of K. */
        val wrapKey: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is Response && message.contentEquals(other.message) &&
                expectedServerProof.contentEquals(other.expectedServerProof) && wrapKey.contentEquals(other.wrapKey)

        override fun hashCode(): Int =
            (message.contentHashCode() * 31 + expectedServerProof.contentHashCode()) * 31 + wrapKey.contentHashCode()
    }

    /** The Mac's answer to message 3. */
    sealed interface Verdict {
        /** The Mac accepted the proof and sent its own. The result word follows. */
        class Accepted(val serverProof: ByteArray) : Verdict {
            override fun equals(other: Any?): Boolean = other is Accepted && serverProof.contentEquals(other.serverProof)

            override fun hashCode(): Int = serverProof.contentHashCode()

            override fun toString(): String = "Accepted(${serverProof.size} bytes)"
        }

        /** The Mac refused the proof: a wrong password. This was the result word itself. */
        data object Refused : Verdict
    }

    /** Message 4, or the bare result word a Mac sends instead when it refuses the proof. */
    fun parseVerdict(reader: WireReader): Verdict {
        val length = reader.u32()
        // A real answer is at least 76 bytes; a result word is a small number with nothing after it.
        if (length < 8u) return Verdict.Refused
        // Upstream's Int is 64 bits; a length past Int.MAX_VALUE cannot be in memory here either.
        if (length > Int.MAX_VALUE.toUInt()) throw WireException.Malformed("SRP answer of $length bytes")
        val outer = reader.sub(length.toInt())
        val buffer = unframeInner(outer)
        val proof = buffer.take(buffer.u8().toInt())
        return Verdict.Accepted(proof)
    }

    // The arithmetic

    fun respond(challenge: Challenge, password: String, random: RandomSource): Response {
        val offeredModulus = unsignedInteger(challenge.modulus)
        val offeredGenerator = unsignedInteger(challenge.generator)
        val group = groups.firstOrNull { it.modulus == offeredModulus && it.generator == offeredGenerator }
            ?: throw LoginException.InvalidParameters(
                "the server offered an SRP group other than RFC 5054's 2048- or 4096-bit one",
            )
        val n = group.modulus
        val generator = group.generator
        val pad = group::pad
        val offered = challenge.options.split(",").map { it.lowercase() }.toSet()
        if ("mda=sha-512" !in offered || "kdf=salted-sha512-pbkdf2" !in offered) {
            throw LoginException.InvalidParameters("the server offered SRP options ${challenge.options}")
        }
        if (challenge.iterations !in iterationRange) {
            throw LoginException.InvalidParameters("the server asked for ${challenge.iterations} rounds of PBKDF2")
        }
        if (challenge.salt.isEmpty()) throw LoginException.InvalidParameters("empty salt")
        val b = unsignedInteger(challenge.serverPublicKey)
        if (b.mod(n).signum() == 0 || b >= n) throw LoginException.InvalidParameters("degenerate server key")
        val passwordBytes = password.toByteArray(Charsets.UTF_8)
        if (passwordBytes.size > 1024) throw LoginException.CredentialTooLong()

        val x = passwordKey(passwordBytes, challenge.salt, challenge.iterations)
        val k = unsignedInteger(Digest.sha512(pad(n) + pad(generator)))

        var a = unsignedInteger(random.bytes(64))
        if (a.signum() == 0) a = BigInteger.ONE
        // BigInteger.modPow is not constant-time; upstream's ModularPower is.
        val bigA = generator.modPow(a, n)
        val paddedA = pad(bigA)
        val paddedB = pad(b)
        val u = unsignedInteger(Digest.sha512(paddedA + paddedB))
        if (u.signum() == 0) throw LoginException.InvalidParameters("degenerate scrambling parameter")

        // S = (B - k·g^x)^(a + u·x) mod N
        val kgx = (k * generator.modPow(x, n)).mod(n)
        val base = (b + n - kgx).mod(n)
        val s = base.modPow(a + u * x, n)
        val bigK = Digest.sha512(pad(s))

        // corecrypto's M with an empty user name, as screensharingd computes it.
        val hashN = Digest.sha512(pad(n))
        val hashG = Digest.sha512(pad(generator))
        val mixed = ByteArray(hashN.size) { (hashN[it].toInt() xor hashG[it].toInt()).toByte() }
        val m1 = Digest.sha512(mixed + Digest.sha512(ByteArray(0)) + challenge.salt + paddedA + paddedB + bigK)
        val m2 = Digest.sha512(paddedA + m1 + bigK)

        val fields = WireWriter()
        fields.u16(paddedA.size)
        fields.bytes(paddedA)
        fields.u8(m1.size)
        fields.bytes(m1)
        utf8(OPTIONS, fields)
        fields.u8(0)
        return Response(framed(fields.data), m2, Digest.sha256(bigK).copyOf(16))
    }

    /** Checks the Mac's proof in constant time. */
    fun verify(serverProof: ByteArray, expected: ByteArray) {
        if (serverProof.size != expected.size) throw LoginException.ServerNotAuthenticated()
        var difference = 0
        for (index in serverProof.indices) difference = difference or (serverProof[index].toInt() xor expected[index].toInt())
        if (difference and 0xFF != 0) throw LoginException.ServerNotAuthenticated()
    }

    /**
     * x = SHA-512(salt ‖ SHA-512(":" ‖ PBKDF2-HMAC-SHA512(password, salt, iterations, 128))). The
     * user name is left out, as in the verifiers macOS stores (checked against one).
     */
    internal fun passwordKey(password: ByteArray, salt: ByteArray, iterations: ULong): BigInteger {
        val stretched = try {
            pbkdf2HmacSha512(password, salt, iterations, 128)
        } catch (error: java.security.GeneralSecurityException) {
            throw LoginException.Crypto(CryptoException.Failure("PBKDF2 failed: ${error.message}"))
        }
        val inner = Digest.sha512(":".toByteArray(Charsets.UTF_8) + stretched)
        return unsignedInteger(Digest.sha512(salt + inner))
    }

    /**
     * PBKDF2 (RFC 8018 section 5.2) with HMAC-SHA-512, over the password's raw bytes. Written out
     * rather than taken from `SecretKeyFactory`, whose `PBEKeySpec` takes characters and leaves
     * their encoding to the provider.
     */
    private fun pbkdf2HmacSha512(password: ByteArray, salt: ByteArray, iterations: ULong, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        // HMAC pads its key with zeros to the block size, so an empty key and a single zero byte are
        // the same key. SecretKeySpec refuses an empty array; give it the equivalent one.
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA512"))
        val hashLength = mac.macLength
        val output = ByteArray(length)
        var blockIndex = 1
        var written = 0
        while (written < length) {
            mac.update(salt)
            mac.update(byteArrayOf((blockIndex ushr 24).toByte(), (blockIndex ushr 16).toByte(), (blockIndex ushr 8).toByte(), blockIndex.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            var round = 1uL
            while (round < iterations) {
                u = mac.doFinal(u)
                for (index in t.indices) t[index] = (t[index].toInt() xor u[index].toInt()).toByte()
                round++
            }
            val take = minOf(hashLength, length - written)
            t.copyInto(output, written, 0, take)
            written += take
            blockIndex++
        }
        return output
    }

    // Wire helpers

    internal fun pad(value: BigInteger): ByteArray = fixedWidth(value, length)

    internal fun utf8(text: String, writer: WireWriter) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        writer.u16(bytes.size)
        writer.bytes(bytes)
    }

    internal fun mpi(reader: WireReader): ByteArray {
        val count = reader.u16().toInt()
        if (count > length) throw WireException.Malformed("SRP number of $count bytes")
        return reader.take(count)
    }

    /** A SASL buffer inside the outer length a Mac puts around every SRP message. */
    internal fun framed(fields: ByteArray): ByteArray {
        val writer = WireWriter(fields.size + 8)
        writer.u32(fields.size + 4)
        writer.u32(fields.size)
        writer.bytes(fields)
        return writer.data
    }

    internal fun unframe(reader: WireReader): WireReader {
        val length = reader.u32()
        if (length > (1u shl 16)) throw WireException.Malformed("SRP message of $length bytes")
        val outer = reader.sub(length.toInt())
        return unframeInner(outer)
    }

    internal fun unframeInner(outer: WireReader): WireReader {
        val inner = outer.u32()
        if (inner.toLong() != outer.remaining.toLong()) {
            throw WireException.Malformed("SRP buffer of $inner bytes in ${outer.remaining}")
        }
        return outer.sub(inner.toInt())
    }
}
