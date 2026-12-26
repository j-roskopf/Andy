// SPDX-License-Identifier: Apache-2.0
// Tests for VNCPasswordLogin (RFC 6143 section 7.2.2). Not a port: upstream has no unit test for it.
package dev.sebastiano.geppetto.ard.crypto

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class VNCPasswordLoginTest {
    private val challenge = ByteArray(16) { (it * 17 + 3).toByte() }

    private fun des(key: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("DES/ECB/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            doFinal(data)
        }

    @Test
    fun theKeyIsThePasswordWithEachBytesBitsReversed() {
        // "pass" is 70 61 73 73; reversed bit by bit: 0e 86 ce ce, then zeros.
        val key = byteArrayOf(0x0e, 0x86.toByte(), 0xce.toByte(), 0xce.toByte(), 0, 0, 0, 0)
        assertContentEquals(des(key, challenge), VNCPasswordLogin.response(challenge, "pass"))
    }

    @Test
    fun onlyTheFirstEightBytesCount() {
        assertContentEquals(VNCPasswordLogin.response(challenge, "12345678"), VNCPasswordLogin.response(challenge, "123456789abc"))
    }

    @Test
    fun aChallengeOfTheWrongLengthIsRefused() {
        assertFailsWith<CryptoException.Failure> { VNCPasswordLogin.response(ByteArray(15), "x") }
    }
}
