package com.joetr.andy.mobile.data.vnc

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Apple Remote Desktop / macOS Screen Sharing security type 30.
 *
 * Protocol: Diffie-Hellman -> MD5(fixed-width shared secret) -> AES-128-ECB of
 * username[64] + password[64] (NUL-terminated, random padding), then send ciphertext +
 * client DH public key.
 *
 * Hardened against weak/degenerate DH parameters and credential truncation, and uses a
 * 512-bit private exponent with [BigInteger.modPow] so 4096-bit macOS primes work reliably
 * on every Android JCA provider.
 */
internal object ArdAuthentication {
    const val SecurityType = 30
    private const val CREDENTIAL_FIELD_LENGTH = 64
    private const val PRIVATE_KEY_LENGTH = 64

    fun authenticate(
        generatorBytes: ByteArray,
        keyLength: Int,
        prime: ByteArray,
        peerPublicKey: ByteArray,
        username: String,
        password: String,
        random: SecureRandom = SecureRandom(),
    ): Pair<ByteArray, ByteArray> {
        require(keyLength in 64..1024) { "Invalid ARD key length: $keyLength" }
        require(prime.size == keyLength && peerPublicKey.size == keyLength) {
            "ARD prime/peer key length mismatch"
        }

        val userBytes = username.toByteArray(Charsets.UTF_8)
        val passBytes = password.toByteArray(Charsets.UTF_8)
        require(userBytes.size < CREDENTIAL_FIELD_LENGTH && passBytes.size < CREDENTIAL_FIELD_LENGTH) {
            "Username and password must each be shorter than 64 UTF-8 bytes"
        }

        val primeInt = BigInteger(1, prime)
        val generatorInt = BigInteger(1, generatorBytes)
        val peerY = BigInteger(1, peerPublicKey)
        val primeMinusOne = primeInt.subtract(BigInteger.ONE)

        require(primeInt > BigInteger.valueOf(3) && primeInt.testBit(0)) {
            "Invalid ARD Diffie-Hellman prime"
        }
        require(generatorInt > BigInteger.ONE && generatorInt < primeMinusOne) {
            "Invalid ARD Diffie-Hellman generator"
        }
        require(peerY > BigInteger.ONE && peerY < primeMinusOne) {
            "Invalid ARD Diffie-Hellman server public key"
        }

        val privateBytes = ByteArray(PRIVATE_KEY_LENGTH).also { random.nextBytes(it) }
        val privateKey = BigInteger(1, privateBytes).setBit(0)
        val clientPublic = generatorInt.modPow(privateKey, primeInt)
        val sharedInt = peerY.modPow(privateKey, primeInt)
        val sharedSecret = bigIntegerToFixedLength(sharedInt, keyLength)

        val aesKey = MessageDigest.getInstance("MD5").digest(sharedSecret)
        val credentials = ByteArray(CREDENTIAL_FIELD_LENGTH * 2).also { random.nextBytes(it) }
        packCredential(credentials, 0, userBytes)
        packCredential(credentials, CREDENTIAL_FIELD_LENGTH, passBytes)

        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
        val ciphertext = cipher.doFinal(credentials)
        credentials.fill(0)
        sharedSecret.fill(0)
        aesKey.fill(0)

        val publicKey = bigIntegerToFixedLength(clientPublic, keyLength)
        return ciphertext to publicKey
    }

    private fun packCredential(dest: ByteArray, offset: Int, bytes: ByteArray) {
        System.arraycopy(bytes, 0, dest, offset, bytes.size)
        dest[offset + bytes.size] = 0
    }

    private fun bigIntegerToFixedLength(value: BigInteger, length: Int): ByteArray {
        val raw = value.toByteArray()
        return when {
            raw.size == length -> raw
            raw.size > length -> raw.copyOfRange(raw.size - length, raw.size)
            else -> ByteArray(length).also { dest ->
                System.arraycopy(raw, 0, dest, length - raw.size, raw.size)
            }
        }
    }
}
