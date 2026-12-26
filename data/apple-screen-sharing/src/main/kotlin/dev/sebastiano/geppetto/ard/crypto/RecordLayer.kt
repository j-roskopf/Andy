// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDCrypto/RecordLayer.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. A misframed record is reported straight from the parse
// closure instead of being passed through a WireError's text.
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireWriter

/**
 * The AES-128 key and IV a rekey installs. Both directions start from this pair and diverge as
 * each side's chain advances.
 */
class RecordKeys(val key: ByteArray, val iv: ByteArray) {
    override fun equals(other: Any?): Boolean = other is RecordKeys && key.contentEquals(other.key) && iv.contentEquals(other.iv)

    override fun hashCode(): Int = key.contentHashCode() * 31 + iv.contentHashCode()

    /** What [unwrap] reads from a rekey body. */
    data class Unwrapped(val generation: UInt, val keys: RecordKeys)

    companion object {
        /** Length of a rekey rectangle's body: a generation word, a wrapped key, a wrapped IV. */
        const val REKEY_LENGTH = 36

        /**
         * Recovers the keys from a rekey body. Each half is one AES block decrypted on its own under
         * the key the login produced.
         */
        fun unwrap(body: ByteArray, wrapKey: ByteArray): Unwrapped {
            if (body.size != REKEY_LENGTH) throw CryptoException.Failure("rekey body of ${body.size} bytes")
            var generation = 0u
            for (index in 0 until 4) generation = (generation shl 8) or (body[index].toUInt() and 0xFFu)
            val key = AES128.decryptECB(body.copyOfRange(4, 20), wrapKey)
            val iv = AES128.decryptECB(body.copyOfRange(20, 36), wrapKey)
            return Unwrapped(generation, RecordKeys(key, iv))
        }
    }
}

sealed class RecordException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** A record's length is not a whole number of blocks, or too short to hold a record. */
    class Misframed(val length: Int) : RecordException("misframed record of $length bytes")

    /** The integrity check failed: corruption, tampering, or a lost or repeated record. */
    class IntegrityFailure(val sequence: UInt) : RecordException("record $sequence failed its integrity check")

    class Crypto(val error: CryptoException) : RecordException(error.message ?: "crypto failure", error)
}

/**
 * Record geometry shared by both directions.
 *
 *     u16 ciphertext_len
 *     AES-128-CBC( u16 body_len || body || filler || SHA1(u32 seq || everything before it) )
 */
internal object RecordFormat {
    const val BLOCK = AES128.BLOCK_SIZE
    const val TRAILER = 20
    const val BODY_LENGTH_FIELD = 2

    /** Largest ciphertext the length prefix can describe, in whole blocks. */
    const val MAXIMUM_CIPHERTEXT = 0xFFFF / BLOCK * BLOCK
    const val MAXIMUM_BODY = MAXIMUM_CIPHERTEXT - BODY_LENGTH_FIELD - TRAILER

    fun filler(forBody: Int): Int = (BLOCK - (BODY_LENGTH_FIELD + forBody + TRAILER) % BLOCK) % BLOCK

    val MINIMUM_CIPHERTEXT = BODY_LENGTH_FIELD + filler(0) + TRAILER

    fun trailer(sequence: UInt, covering: ByteArray, length: Int = covering.size): ByteArray {
        val writer = WireWriter(4 + length)
        writer.u32(sequence)
        writer.bytes(covering, 0, length)
        return Digest.sha1(writer.data)
    }
}

/**
 * Wraps outgoing messages in records. Not thread-safe: seal and transmit in one critical section,
 * because a record only decrypts in the order it was sealed.
 */
class RecordSealer(keys: RecordKeys) {
    private val cipher = AES128CBCStream(AES128CBCStream.Direction.ENCRYPT, keys.key, keys.iv)
    private var sequence: UInt = 0u

    /** One complete message as one or more records. */
    fun seal(message: ByteArray): ByteArray {
        val output = WireWriter(message.size + 64)
        var offset = 0
        do {
            val length = minOf(RecordFormat.MAXIMUM_BODY, message.size - offset)
            appendRecord(message, offset, length, output)
            offset += length
        } while (offset < message.size)
        return output.data
    }

    private fun appendRecord(message: ByteArray, from: Int, length: Int, output: WireWriter) {
        val plaintext = WireWriter(RecordFormat.BODY_LENGTH_FIELD + length + RecordFormat.BLOCK + RecordFormat.TRAILER)
        plaintext.u16(length)
        plaintext.bytes(message, from, from + length)
        plaintext.zeros(RecordFormat.filler(length))
        plaintext.bytes(RecordFormat.trailer(sequence, plaintext.data))
        sequence++ // wraps like Swift's &+=
        val ciphertext = cipher.update(plaintext.data)
        output.u16(ciphertext.size)
        output.bytes(ciphertext)
    }
}

/** Unwraps incoming records back into the byte stream they carry. Not thread-safe. */
class RecordOpener(keys: RecordKeys) {
    private val cipher = AES128CBCStream(AES128CBCStream.Direction.DECRYPT, keys.key, keys.iv)
    private var sequence: UInt = 0u

    /**
     * Moves every complete record in [ciphertext] into [plaintext]. A partial record stays where it
     * is until the rest arrives. Messages may span records, so the result is a stream, not messages.
     */
    fun open(ciphertext: InboundBuffer, plaintext: InboundBuffer) {
        while (true) {
            val record = ciphertext.parse { reader ->
                val length = reader.u16().toInt()
                if (length % RecordFormat.BLOCK != 0 || length < RecordFormat.MINIMUM_CIPHERTEXT) {
                    throw RecordException.Misframed(length)
                }
                reader.take(length)
            } ?: return
            plaintext.append(decrypt(record))
        }
    }

    private fun decrypt(record: ByteArray): ByteArray {
        val clear = try {
            // Only reached with a whole record in hand: decrypting advances the chain for good.
            cipher.update(record)
        } catch (error: CryptoException) {
            throw RecordException.Crypto(error)
        }
        val current = sequence
        sequence++
        val covered = clear.size - RecordFormat.TRAILER
        val bodyLength = ((clear[0].toInt() and 0xFF) shl 8) or (clear[1].toInt() and 0xFF)
        if (bodyLength > covered - RecordFormat.BODY_LENGTH_FIELD) throw RecordException.IntegrityFailure(current)
        val expected = RecordFormat.trailer(current, clear, covered)
        // Compared in constant time so a forger learns nothing from how early a mismatch is found.
        var difference = 0
        for (index in 0 until RecordFormat.TRAILER) difference = difference or (expected[index].toInt() xor clear[covered + index].toInt())
        if (difference and 0xFF != 0) throw RecordException.IntegrityFailure(current)
        return clear.copyOfRange(2, 2 + bodyLength)
    }
}
