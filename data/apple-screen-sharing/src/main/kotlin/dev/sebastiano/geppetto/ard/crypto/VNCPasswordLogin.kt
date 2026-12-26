// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDCrypto/VNCPasswordLogin.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; DES through javax.crypto instead of CommonCrypto.
package dev.sebastiano.geppetto.ard.crypto

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Security type 2, RFB's classic VNC password: the server's 16-byte challenge encrypted with DES,
 * keyed by the first eight bytes of the password with each byte's bits reversed (RFC 6143 §7.2.2
 * and the reference implementations).
 *
 * A last resort only: it proves nothing about the server, a captured exchange can be attacked
 * offline, and it agrees no key, so a session after it is not encrypted.
 */
object VNCPasswordLogin {
    const val CHALLENGE_LENGTH = 16

    private const val DES_KEY_LENGTH = 8

    fun response(challenge: ByteArray, password: String): ByteArray {
        if (challenge.size != CHALLENGE_LENGTH) throw CryptoException.Failure("a VNC challenge of ${challenge.size} bytes")
        val key = ByteArray(DES_KEY_LENGTH)
        val utf8 = password.toByteArray(Charsets.UTF_8)
        for (index in 0 until minOf(DES_KEY_LENGTH, utf8.size)) {
            val byte = utf8[index].toInt() and 0xFF
            var reversed = 0
            for (bit in 0 until 8) if (byte and (1 shl bit) != 0) reversed = reversed or (0x80 ushr bit)
            key[index] = reversed.toByte()
        }
        return try {
            val cipher = Cipher.getInstance("DES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            cipher.doFinal(challenge)
        } catch (error: GeneralSecurityException) {
            throw CryptoException.Failure("DES failed: ${error.message}")
        }
    }
}
