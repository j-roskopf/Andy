// SPDX-License-Identifier: Apache-2.0
// Implements AES in counter mode and the SRTP key derivation of RFC 3711 (4.1.1, 4.3) and RFC 6188.
package dev.sebastiano.geppetto.ard.srtp

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** AES in counter mode (RFC 3711, 4.1.1) and the AES-CM pseudo-random function (RFC 3711, 4.3.3). */
internal object AesCm {
    const val BLOCK_SIZE = 16

    /**
     * The first [length] bytes of AES-CM keystream under [key], starting at the 128-bit [counter].
     *
     * The counter is incremented as one 128-bit big-endian integer, as RFC 3711 requires. The key
     * length chooses AES-128, AES-192 or AES-256.
     */
    fun keystream(key: ByteArray, counter: ByteArray, length: Int): ByteArray {
        require(counter.size == BLOCK_SIZE) { "an AES-CM counter is 16 bytes" }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter))
        return cipher.doFinal(ByteArray(length))
    }

    /**
     * Derives one session key from the master key and salt, with a key derivation rate of zero
     * (RFC 3711, 4.3.1).
     *
     * `key_id = label || r`, where `r = index DIV key_derivation_rate` is 48 zero bits. It is
     * XORed with the 112-bit master salt, so the label lands in byte 7 of the salt. The result,
     * multiplied by 2^16, is the first AES-CM counter block (RFC 3711, 4.3.3).
     */
    fun derive(masterKey: ByteArray, masterSalt: ByteArray, label: Int, length: Int): ByteArray {
        require(masterSalt.size == SALT_LENGTH) { "an SRTP master salt is 14 bytes" }
        val counter = masterSalt.copyOf(BLOCK_SIZE)
        counter[7] = (counter[7].toInt() xor label).toByte()
        return keystream(masterKey, counter, length)
    }

    /** Length of the master salt and of a session salt, in bytes (112 bits). */
    const val SALT_LENGTH = 14
}

/** Key derivation labels (RFC 3711, 4.3.2). */
internal object Label {
    const val RTP_ENCRYPTION = 0x00
    const val RTP_AUTHENTICATION = 0x01
    const val RTP_SALT = 0x02
    const val RTCP_ENCRYPTION = 0x03
    const val RTCP_AUTHENTICATION = 0x04
    const val RTCP_SALT = 0x05
}
