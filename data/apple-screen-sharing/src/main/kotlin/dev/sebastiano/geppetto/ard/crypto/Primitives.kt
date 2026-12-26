// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDCrypto/Primitives.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; CommonCrypto and CryptoKit replaced by javax.crypto and
// java.security; added the unsigned big-integer helpers that BigInt gave upstream.
package dev.sebastiano.geppetto.ard.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Where secret random bytes come from. Injected so that protocol exchanges can be replayed byte for
 * byte in tests.
 */
fun interface RandomSource {
    fun bytes(count: Int): ByteArray
}

class SystemRandomSource : RandomSource {
    private val random = SecureRandom()

    override fun bytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }
}

sealed class CryptoException(message: String) : Exception(message) {
    class InvalidKeyLength(val length: Int) : CryptoException("invalid key length $length")

    class NotBlockAligned(val length: Int) : CryptoException("$length bytes is not a whole number of blocks")

    class Failure(val reason: String) : CryptoException(reason)
}

object Digest {
    fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

    fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)
}

/** AES-128 on whole blocks. */
object AES128 {
    const val BLOCK_SIZE = 16
    internal const val KEY_SIZE = 16

    fun encryptECB(data: ByteArray, key: ByteArray): ByteArray = crypt(Cipher.ENCRYPT_MODE, data, key)

    fun decryptECB(data: ByteArray, key: ByteArray): ByteArray = crypt(Cipher.DECRYPT_MODE, data, key)

    private fun crypt(mode: Int, data: ByteArray, key: ByteArray): ByteArray {
        if (key.size != KEY_SIZE) throw CryptoException.InvalidKeyLength(key.size)
        if (data.size % BLOCK_SIZE != 0) throw CryptoException.NotBlockAligned(data.size)
        if (data.isEmpty()) return ByteArray(0)
        val output = try {
            Cipher.getInstance("AES/ECB/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"))
                doFinal(data)
            }
        } catch (error: java.security.GeneralSecurityException) {
            throw CryptoException.Failure("AES-ECB: ${error.message}")
        }
        if (output.size != data.size) throw CryptoException.Failure("AES-ECB produced ${output.size} bytes")
        return output
    }
}

/**
 * One direction of an AES-128-CBC stream whose chain carries across calls.
 *
 * Not thread-safe; each direction of a connection owns one.
 */
class AES128CBCStream(direction: Direction, key: ByteArray, iv: ByteArray) {
    enum class Direction { ENCRYPT, DECRYPT }

    private val cipher: Cipher

    init {
        if (key.size != AES128.KEY_SIZE) throw CryptoException.InvalidKeyLength(key.size)
        if (iv.size != AES128.BLOCK_SIZE) throw CryptoException.InvalidKeyLength(iv.size)
        cipher = try {
            Cipher.getInstance("AES/CBC/NoPadding").apply {
                init(
                    if (direction == Direction.ENCRYPT) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
                    SecretKeySpec(key, "AES"),
                    IvParameterSpec(iv),
                )
            }
        } catch (error: java.security.GeneralSecurityException) {
            throw CryptoException.Failure("AES-CBC init: ${error.message}")
        }
    }

    /** Transforms whole blocks, continuing the chain from the previous call. */
    fun update(data: ByteArray): ByteArray {
        if (data.size % AES128.BLOCK_SIZE != 0) throw CryptoException.NotBlockAligned(data.size)
        if (data.isEmpty()) return ByteArray(0)
        // Cipher.update never finalises, so the chain carries into the next call. With no padding
        // and whole blocks, every block comes out at once.
        val output = cipher.update(data) ?: ByteArray(0)
        if (output.size != data.size) throw CryptoException.Failure("AES-CBC produced ${output.size} of ${data.size} bytes")
        return output
    }
}

/** A non-negative number from big-endian bytes, as BigInt's `BigUInt(Data)` reads them. */
internal fun unsignedInteger(bytes: ByteArray): BigInteger = BigInteger(1, bytes)

/**
 * [value] as exactly [length] big-endian bytes: zeros in front when it is shorter, its last [length]
 * bytes when it is longer. `BigInteger.toByteArray` may add a sign byte in front; that byte is zero
 * and the suffix drops it.
 */
internal fun fixedWidth(value: BigInteger, length: Int): ByteArray = leftPadded(value.toByteArray(), length)

/** [data] widened with zeros in front to [length], or its last [length] bytes when it is longer. */
internal fun leftPadded(data: ByteArray, length: Int): ByteArray =
    if (data.size >= length) {
        data.copyOfRange(data.size - length, data.size)
    } else {
        ByteArray(length).also { data.copyInto(it, length - data.size) }
    }
