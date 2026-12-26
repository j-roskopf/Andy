// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDCrypto/InputCipher.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; a javax.crypto Cipher behind a lock replaces CommonCrypto's
// cryptor behind a Mutex.
package dev.sebastiano.geppetto.ard.crypto

import dev.sebastiano.geppetto.ard.protocol.EncryptedInputEvent
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Seals key and pointer events as `EncryptedInputEvent` messages: one AES-128-ECB block each,
 * under the key of the record layer (the one its rekey installed, not the login's).
 *
 * One key schedule serves the whole session; a pointer can send more than a hundred events a
 * second. Safe to use from any thread.
 */
class InputCipher(key: ByteArray) {
    /** A javax.crypto Cipher is not safe to share without a lock. */
    private val cipher: Cipher

    init {
        if (key.size != AES128.KEY_SIZE) throw CryptoException.InvalidKeyLength(key.size)
        cipher = try {
            Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        } catch (error: java.security.GeneralSecurityException) {
            throw CryptoException.Failure("AES-ECB init: ${error.message}")
        }
    }

    /**
     * The complete message for one event block ([EncryptedInputEvent.pointerBlock] or
     * [EncryptedInputEvent.keyBlock]).
     */
    fun message(flags: UByte, block: ByteArray): ByteArray {
        require(block.size == EncryptedInputEvent.BLOCK_LENGTH) { "an input block is ${EncryptedInputEvent.BLOCK_LENGTH} bytes" }
        val sealed = synchronized(cipher) { cipher.doFinal(block) }
        // A whole block into an unpadded ECB cipher cannot fail.
        check(sealed.size == EncryptedInputEvent.BLOCK_LENGTH)
        return EncryptedInputEvent.message(flags, sealed)
    }
}
