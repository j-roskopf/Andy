// SPDX-License-Identifier: Apache-2.0
// Tests against the test vectors of RFC 3711 (Appendix B.2, B.3) and RFC 6188 (7.1, 7.2), and
// SRTP behaviour that the upstream tests do not cover. New code.
package dev.sebastiano.geppetto.ard.srtp

import dev.sebastiano.geppetto.ard.testing.hex
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AesCmVectorsTest {
    /** Checks the first three and the last three blocks of the 65,282-block keystream segment. */
    private fun checkKeystream(key: ByteArray, first: List<String>, last: List<String>) {
        val blocks = 65_282
        val stream = AesCm.keystream(key, hex("F0F1F2F3F4F5F6F7F8F9FAFBFCFD0000"), blocks * 16)
        for ((i, block) in first.withIndex()) {
            assertContentEquals(hex(block), stream.copyOfRange(i * 16, i * 16 + 16), "block $i")
        }
        for ((i, block) in last.withIndex()) {
            val at = (blocks - last.size + i) * 16
            assertContentEquals(hex(block), stream.copyOfRange(at, at + 16), "block ${at / 16}")
        }
    }

    @Test fun rfc3711B2AesCmKeystream() {
        checkKeystream(
            hex("2B7E151628AED2A6ABF7158809CF4F3C"),
            listOf("E03EAD0935C95E80E166B16DD92B4EB4", "D23513162B02D0F72A43A2FE4A5F97AB", "41E95B3BB0A2E8DD477901E4FCA894C0"),
            listOf("EC8CDF7398607CB0F2D21675EA9EA1E4", "362B7C3C6773516318A077D7FC5073AE", "6A2CC3787889374FBEB4C81B17BA6C44"),
        )
    }

    @Test fun rfc6188Section71Aes256CmKeystream() {
        checkKeystream(
            hex("57f82fe3613fd170a85ec93c40b1f092 2ec4cb0dc025b58272147cc438944a98"),
            listOf("92bdd28a93c3f52511c677d08b5515a4", "9da71b2378a854f67050756ded165bac", "63c4868b7096d88421b563b8c94c9a31"),
            listOf("cea518c90fd91ced9cbb18c078a54711", "3dbc4814f4da5f00a08772b63c6a046d", "6eb246913062a16891433e97dd01a57f"),
        )
    }

    @Test fun rfc3711B3KeyDerivation() {
        val masterKey = hex("E1F97A0D3E018BE0D64FA32C06DE4139")
        val masterSalt = hex("0EC675AD498AFEEBB6960B3AABE6")
        assertContentEquals(hex("C61E7A93744F39EE10734AFE3FF7A087"), AesCm.derive(masterKey, masterSalt, Label.RTP_ENCRYPTION, 16))
        assertContentEquals(hex("30CBBC08863D8C85D49DB34A9AE1"), AesCm.derive(masterKey, masterSalt, Label.RTP_SALT, 14))
        val authKey = hex(
            """
            CEBE321F6FF7716B6FD4AB49AF256A15 6D38BAA48F0A0ACF3C34E2359E6CDBCE
            E049646C43D9327AD175578EF7227098 6371C10C9A369AC2F94A8C5FBCDDDC25
            6D6E919A48B610EF17C2041E47403576 6B68642C59BBFC2F34DB60DBDFB2
            """,
        )
        assertEquals(94, authKey.size)
        assertContentEquals(authKey, AesCm.derive(masterKey, masterSalt, Label.RTP_AUTHENTICATION, 94))
    }

    @Test fun rfc6188Section72Aes256KeyDerivation() {
        val masterKey = hex("f0f04914b513f2763a1b1fa130f10e29 98f6f6e43e4309d1e622a0e332b9f1b6")
        val masterSalt = hex("3b04803de51ee7c96423ab5b78d2")
        assertContentEquals(
            hex("5ba1064e30ec51613cad926c5a28ef73 1ec7fb397f70a960653caf06554cd8c4"),
            AesCm.derive(masterKey, masterSalt, Label.RTP_ENCRYPTION, 32),
        )
        assertContentEquals(hex("fa31791685ca444a9e07c6c64e93"), AesCm.derive(masterKey, masterSalt, Label.RTP_SALT, 14))
        assertContentEquals(
            hex("fd9c32d39ed5fbb5a9dc96b30818454d1313dc05"),
            AesCm.derive(masterKey, masterSalt, Label.RTP_AUTHENTICATION, 20),
        )
    }
}

/** An independent SRTCP sender (RFC 3711, 3.4), for checking the session's SRTCP. */
private fun referenceSRTCP(rtcp: ByteArray, master: ByteArray, index: Long, encrypt: Boolean = true): ByteArray {
    val masterKey = master.copyOfRange(0, 32)
    val masterSalt = master.copyOfRange(32, 46)
    val encryptionKey = ReferenceSRTP.derive(masterKey, masterSalt, 3, 32)
    val authenticationKey = ReferenceSRTP.derive(masterKey, masterSalt, 4, 20)
    val salt = ReferenceSRTP.derive(masterKey, masterSalt, 5, 14)
    val iv = salt + byteArrayOf(0, 0)
    for (i in 0 until 4) iv[4 + i] = (iv[4 + i].toInt() xor rtcp[4 + i].toInt()).toByte()
    for (shift in 0 until 6) iv[13 - shift] = (iv[13 - shift].toInt() xor (index ushr (8 * shift)).toInt()).toByte()
    val body = rtcp.copyOfRange(8, rtcp.size)
    val sealed = if (encrypt) ReferenceSRTP.xor(body, ReferenceSRTP.aesCTR(encryptionKey, iv, body.size)) else body
    val word = index or (if (encrypt) 0x8000_0000L else 0L)
    val authenticated = rtcp.copyOf(8) + sealed +
        byteArrayOf((word ushr 24).toByte(), (word ushr 16).toByte(), (word ushr 8).toByte(), word.toByte())
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(authenticationKey, "HmacSHA1"))
    return authenticated + mac.doFinal(authenticated).copyOf(10)
}

class SRTPBehaviourTest {
    private fun session(direction: SRTPSession.Direction, window: Int = 2048) = SRTPSession(direction, testKey, window)

    private val senderReport = hex(
        "80c8 0006 01020304 e1b2c3d4 a5b6c7d8 00010203 00000010 00000400",
    )

    @Test fun srtcpMatchesIndependentImplementation() {
        val sender = session(SRTPSession.Direction.OUTBOUND)
        // libsrtp starts the SRTCP index at 1.
        assertContentEquals(referenceSRTCP(senderReport, testKey, 1), sender.protectRTCP(senderReport))
        assertContentEquals(referenceSRTCP(senderReport, testKey, 2), sender.protectRTCP(senderReport))
        val protected = sender.protectRTCP(senderReport)
        assertEquals(0x80.toByte(), protected[senderReport.size]) // E flag set, index 3
        assertEquals(3.toByte(), protected[senderReport.size + 3])
    }

    @Test fun srtcpWithoutTheEncryptionFlagIsAuthenticatedButNotDecrypted() {
        val receiver = session(SRTPSession.Direction.INBOUND)
        val clear = referenceSRTCP(senderReport, testKey, 5, encrypt = false)
        assertContentEquals(senderReport, clear.copyOf(senderReport.size))
        assertContentEquals(senderReport, receiver.unprotectRTCP(clear))
        // The E flag is covered by the tag.
        val flipped = clear.copyOf()
        flipped[senderReport.size] = (flipped[senderReport.size].toInt() xor 0x80).toByte()
        assertFailsWith<SRTPException.AuthenticationFailed> { session(SRTPSession.Direction.INBOUND).unprotectRTCP(flipped) }
    }

    @Test fun srtcpReplayWindowIs128() {
        val receiver = session(SRTPSession.Direction.INBOUND)
        receiver.unprotectRTCP(referenceSRTCP(senderReport, testKey, 300))
        assertContentEquals(senderReport, receiver.unprotectRTCP(referenceSRTCP(senderReport, testKey, 173)))
        assertFailsWith<SRTPException.Replayed> { receiver.unprotectRTCP(referenceSRTCP(senderReport, testKey, 172)) }
        assertFailsWith<SRTPException.Replayed> { receiver.unprotectRTCP(referenceSRTCP(senderReport, testKey, 300)) }
        // RTP and RTCP keep separate state for the same SSRC.
        val sender = session(SRTPSession.Direction.OUTBOUND)
        val rtp = rtpPacket(1, ssrc = 0x0102_0304)
        assertContentEquals(rtp, receiver.unprotect(sender.protect(rtp)))
    }

    @Test fun csrcListAndHeaderExtensionStayInTheClear() {
        // Version 2, X set, two CSRCs; then a 2-word header extension; then the payload.
        val header = hex("92 64 0010 00000064 cafebabe 00000001 00000002 bede 0002 11223344 55667788")
        val payload = ByteArray(33) { (it * 7).toByte() }
        val packet = header + payload
        val sender = session(SRTPSession.Direction.OUTBOUND)
        val receiver = session(SRTPSession.Direction.INBOUND)
        val protected = sender.protect(packet)
        assertContentEquals(header, protected.copyOf(header.size))
        assertFalse(payload.contentEquals(protected.copyOfRange(header.size, packet.size)))
        assertContentEquals(packet, receiver.unprotect(protected))

        // The keystream starts right after the extension: the payload matches a plain packet's.
        val plain = rtpPacket(0x10, timestamp = 100, ssrc = 0xCAFE_BABE, payload = payload)
        val reference = ReferenceSRTP.protect(plain, testKey)
        assertContentEquals(reference.copyOfRange(12, 12 + payload.size), protected.copyOfRange(header.size, packet.size))
    }

    @Test fun headerThatRunsPastThePacketIsInvalid() {
        val sender = session(SRTPSession.Direction.OUTBOUND)
        // Fifteen CSRCs claimed, none present.
        assertFailsWith<SRTPException.InvalidPacket> { sender.protect(hex("8f 64 0001 00000000 00000001 0000")) }
        // An extension that claims more words than the packet holds.
        assertFailsWith<SRTPException.InvalidPacket> { sender.protect(hex("90 64 0001 00000000 00000001 bede 0009 00000000")) }
    }

    @Test fun lateFirstRolloverPacketGetsTheOldCounter() {
        val receiver = session(SRTPSession.Direction.INBOUND)
        fun packet(index: Long) = ReferenceSRTP.protect(rtpPacket((index and 0xFFFF).toInt()), testKey, index ushr 16)
        receiver.unprotect(packet(65_534))
        receiver.unprotect(packet(65_536 + 1)) // sequence 1, rollover counter 1
        // Sequence 65,535 arrives late; the estimate must use rollover counter 0, not 1.
        assertContentEquals(rtpPacket(65_535), receiver.unprotect(packet(65_535)))
        assertContentEquals(rtpPacket(0), receiver.unprotect(packet(65_536)))
        assertContentEquals(rtpPacket(2), receiver.unprotect(packet(65_538)))
        assertFailsWith<SRTPException.Replayed> { receiver.unprotect(packet(65_535)) }
    }

    @Test fun senderRefusesToProtectTheSameIndexTwice() {
        // libsrtp does the same when repeated transmission is not allowed.
        val sender = session(SRTPSession.Direction.OUTBOUND)
        sender.protect(rtpPacket(9))
        assertFailsWith<SRTPException.Replayed> { sender.protect(rtpPacket(9)) }
    }

    @Test fun replayedPacketIsStillRefusedAfterAJump() {
        val sender = session(SRTPSession.Direction.OUTBOUND)
        val receiver = session(SRTPSession.Direction.INBOUND)
        val protected = sender.protect(rtpPacket(100))
        receiver.unprotect(protected)
        assertFailsWith<SRTPException.Replayed> { receiver.unprotectAfterJump(protected) }
        // An unknown SSRC cannot be recovered by trying counters.
        val stranger = ReferenceSRTP.protect(rtpPacket(5, ssrc = 77), testKey, rolloverCounter = 3)
        assertFailsWith<SRTPException.AuthenticationFailed> { receiver.unprotectAfterJump(stranger) }
    }

    @Test fun replayWindowForgetsAfterALongJump() {
        val window = ReplayWindow(100)
        assertTrue(window.isFresh(5))
        window.accept(5)
        assertFalse(window.isFresh(5))
        window.accept(10_000)
        assertFalse(window.isFresh(5))
        assertTrue(window.isFresh(9_901))
        assertFalse(window.isFresh(9_900))
        window.accept(9_950)
        assertFalse(window.isFresh(9_950))
        assertTrue(window.isFresh(9_951))
        window.accept(10_001)
        assertTrue(window.isFresh(9_951))
        assertFalse(window.isFresh(10_000))
    }
}
