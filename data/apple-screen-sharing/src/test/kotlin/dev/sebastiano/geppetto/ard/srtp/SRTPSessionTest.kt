// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/SwiftSRTP/Tests/SwiftSRTPTests/SRTPSessionTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The reference implementation uses javax.crypto instead
// of CommonCrypto and CryptoKit. The thread test uses plain threads instead of a task group.
package dev.sebastiano.geppetto.ard.srtp

import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * An independent implementation of RFC 3711 / RFC 6188 for one packet, written straight from the
 * RFCs on top of the platform's AES and HMAC, to check the session against.
 */
object ReferenceSRTP {
    fun aesCTR(key: ByteArray, counter: ByteArray, length: Int): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter))
        return cipher.doFinal(ByteArray(length))
    }

    /** RFC 3711 4.3.1 with a key derivation rate of zero. */
    fun derive(masterKey: ByteArray, masterSalt: ByteArray, label: Int, length: Int): ByteArray {
        val x = masterSalt.copyOf() // 14 bytes
        x[7] = (x[7].toInt() xor label).toByte() // key_id = label || 48-bit r(=0), right-aligned in 112 bits
        return aesCTR(masterKey, x + byteArrayOf(0, 0), length)
    }

    fun xor(a: ByteArray, b: ByteArray): ByteArray = ByteArray(minOf(a.size, b.size)) { (a[it].toInt() xor b[it].toInt()).toByte() }

    fun protect(rtp: ByteArray, master: ByteArray, rolloverCounter: Long = 0): ByteArray {
        val masterKey = master.copyOfRange(0, 32)
        val masterSalt = master.copyOfRange(32, 46)
        val encryptionKey = derive(masterKey, masterSalt, 0, 32)
        val authenticationKey = derive(masterKey, masterSalt, 1, 20)
        val salt = derive(masterKey, masterSalt, 2, 14)

        val sequence = (rtp[2].toLong() and 0xFF shl 8) or (rtp[3].toLong() and 0xFF)
        val ssrc = rtp.copyOfRange(8, 12)
        val index = (rolloverCounter shl 16) or sequence
        // IV = (salt * 2^16) XOR (SSRC * 2^64) XOR (index * 2^16)
        val iv = salt + byteArrayOf(0, 0)
        for ((offset, byte) in ssrc.withIndex()) iv[4 + offset] = (iv[4 + offset].toInt() xor byte.toInt()).toByte()
        for (shift in 0 until 6) iv[13 - shift] = (iv[13 - shift].toInt() xor (index ushr (8 * shift)).toInt()).toByte()

        val header = rtp.copyOfRange(0, 12)
        val payload = rtp.copyOfRange(12, rtp.size)
        val encrypted = xor(payload, aesCTR(encryptionKey, iv, payload.size))
        val authenticated = header + encrypted
        val roc = byteArrayOf(
            (rolloverCounter ushr 24).toByte(), (rolloverCounter ushr 16).toByte(),
            (rolloverCounter ushr 8).toByte(), rolloverCounter.toByte(),
        )
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(authenticationKey, "HmacSHA1"))
        val tag = mac.doFinal(authenticated + roc).copyOf(10)
        return authenticated + tag
    }
}

fun rtpPacket(
    sequence: Int,
    timestamp: Long = 1000,
    ssrc: Long = 0xCAFE_BABE,
    payloadType: Int = 100,
    payload: ByteArray = ByteArray(40) { it.toByte() },
): ByteArray {
    val packet = mutableListOf<Byte>(0x80.toByte(), payloadType.toByte(), (sequence shr 8).toByte(), sequence.toByte())
    for (value in listOf(timestamp, ssrc)) {
        packet += listOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())
    }
    return packet.toByteArray() + payload
}

fun receiverReport(ssrc: Long): ByteArray =
    byteArrayOf(0x80.toByte(), 201.toByte(), 0x00, 0x01, (ssrc shr 24).toByte(), (ssrc shr 16).toByte(), (ssrc shr 8).toByte(), ssrc.toByte())

val testKey = ByteArray(46) { (0x11 * (it + 3)).toByte() }

class SRTPSessionTest {
    @Test fun outputMatchesIndependentImplementation() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        for (sequence in listOf(1, 2, 500, 65_535)) {
            val packet = rtpPacket(sequence, payload = ByteArray(173) { (it * 5).toByte() })
            assertContentEquals(ReferenceSRTP.protect(packet, testKey), sender.protect(packet), "sequence $sequence")
        }
    }

    @Test fun acceptsPacketsMadeByTheIndependentImplementation() {
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        val packet = rtpPacket(77)
        assertContentEquals(packet, receiver.unprotect(ReferenceSRTP.protect(packet, testKey)))
    }

    @Test fun roundTripsAcrossSSRCs() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        // Four strips of a display arrive on consecutive SSRCs, each with its own numbering.
        for (ssrc in 1000L until 1004L) {
            for (sequence in 10 until 20) {
                val packet = rtpPacket(sequence, ssrc = ssrc)
                val protected = sender.protect(packet)
                assertEquals(packet.size + SRTPSession.RTP_OVERHEAD, protected.size)
                assertContentEquals(packet, receiver.unprotect(protected))
            }
        }
    }

    @Test fun rejectsReplayTamperingAndWrongKey() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        val protected = sender.protect(rtpPacket(5))
        receiver.unprotect(protected)
        assertFailsWith<SRTPException.Replayed> { receiver.unprotect(protected) }

        val next = sender.protect(rtpPacket(6))
        for (index in listOf(0, 3, 12, next.size - 11, next.size - 1)) {
            val tampered = next.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x40).toByte()
            assertFailsWith<SRTPException>("byte $index") { receiver.unprotect(tampered) }
        }
        // The untampered packet is still accepted afterwards: failures do not advance the window.
        assertContentEquals(rtpPacket(6), receiver.unprotect(next))

        val otherKey = testKey.copyOf()
        otherKey[0] = (otherKey[0].toInt() xor 1).toByte()
        val stranger = SRTPSession(SRTPSession.Direction.INBOUND, otherKey)
        assertFailsWith<SRTPException.AuthenticationFailed> { stranger.unprotect(sender.protect(rtpPacket(7))) }
    }

    @Test fun toleratesReorderingWithinTheWindowOnly() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey, replayWindow = 128)
        val protected = (0 until 400).map { sender.protect(rtpPacket(it)) }
        receiver.unprotect(protected[0])
        receiver.unprotect(protected[399])
        // 100 behind the newest is inside a 128-packet window; 300 behind is not.
        assertContentEquals(rtpPacket(299), receiver.unprotect(protected[299]))
        assertFailsWith<SRTPException.Replayed> { receiver.unprotect(protected[99]) }
    }

    @Test fun survivesSequenceNumberRollover() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        var sequence = 65_000
        // 70,000 packets: the 16-bit sequence wraps and the rollover counter must follow on both sides.
        for (count in 0 until 70_000) {
            val packet = rtpPacket(sequence, timestamp = count.toLong(), payload = byteArrayOf(count.toByte()))
            val protected = sender.protect(packet)
            if (count == 1000) {
                // Past the first wrap the rollover counter is 1, which the reference must reproduce.
                assertEquals(464, sequence)
                assertContentEquals(ReferenceSRTP.protect(packet, testKey, rolloverCounter = 1), protected)
            }
            assertContentEquals(packet, receiver.unprotect(protected))
            sequence = (sequence + 1) and 0xFFFF
        }
    }

    @Test fun rtcpRoundTripAndReplay() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        val report = receiverReport(0x0102_0304)
        val first = sender.protectRTCP(report)
        val second = sender.protectRTCP(report)
        assertEquals(report.size + SRTPSession.RTCP_OVERHEAD, first.size)
        // The header stays readable; the SRTCP index after the body increments.
        assertContentEquals(report.copyOf(8), first.copyOf(8))
        assertFalse(first.contentEquals(second))
        assertContentEquals(report, receiver.unprotectRTCP(first))
        assertContentEquals(report, receiver.unprotectRTCP(second))
        assertFailsWith<SRTPException.Replayed> { receiver.unprotectRTCP(first) }
        val tampered = sender.protectRTCP(report)
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 1).toByte()
        assertFailsWith<SRTPException.AuthenticationFailed> { receiver.unprotectRTCP(tampered) }
    }

    @Test fun rejectsBadKeysAndRunts() {
        assertEquals(30, assertFailsWith<SRTPException.InvalidKeyLength> { SRTPSession(SRTPSession.Direction.INBOUND, ByteArray(30)) }.length)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        assertFailsWith<SRTPException.InvalidPacket> { receiver.unprotect(ByteArray(5)) }
        assertFailsWith<SRTPException.InvalidPacket> { receiver.unprotectRTCP(ByteArray(10)) }
        assertFailsWith<SRTPException> { receiver.unprotect(ByteArray(60)) }
    }

    @Test fun unprotectsInPlaceAndFromSlices() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        val packet = rtpPacket(3)
        // A datagram that sits inside a larger buffer, as a parsed slice does.
        val surrounded = byteArrayOf(0xEE.toByte(), 0xEE.toByte()) + sender.protect(packet) + byteArrayOf(0xEE.toByte())
        val length = receiver.unprotect(surrounded, 2, surrounded.size - 3)
        assertContentEquals(packet, surrounded.copyOfRange(2, 2 + length))
        assertEquals(0xEE.toByte(), surrounded[0])
        assertEquals(0xEE.toByte(), surrounded[surrounded.size - 1])
        val report = sender.protectRTCP(receiverReport(9))
        val reportLength = receiver.unprotectRTCP(report, 0, report.size)
        assertContentEquals(receiverReport(9), report.copyOf(reportLength))
        val forged = sender.protect(rtpPacket(4))
        forged[forged.size - 1] = (forged[forged.size - 1].toInt() xor 1).toByte()
        val before = forged.copyOf()
        assertFailsWith<SRTPException.AuthenticationFailed> { receiver.unprotect(forged, 0, forged.size) }
        assertContentEquals(before, forged)
    }

    @Test fun aRemovedStreamIsForgotten() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        val protected = sender.protect(rtpPacket(5, ssrc = 42))
        receiver.unprotect(protected)
        assertFailsWith<SRTPException.Replayed> { receiver.unprotect(protected) }
        receiver.removeStream(42u)
        // Its replay window went with it; other streams are untouched, and removing twice is harmless.
        assertContentEquals(rtpPacket(5, ssrc = 42), receiver.unprotect(protected))
        receiver.removeStream(7u)
        receiver.removeStream(7u)
    }

    private class Packet(val clear: ByteArray, val protected: ByteArray)

    private fun packet(index: Long): Packet {
        val clear = rtpPacket((index and 0xFFFF).toInt(), timestamp = index and 0xFFFF_FFFF)
        return Packet(clear, ReferenceSRTP.protect(clear, testKey, rolloverCounter = index ushr 16))
    }

    @Test fun aJumpOfMoreThanHalfTheNumberSpaceIsFollowedOnlyByTryingRolloverCounters() {
        for (jump in listOf(40_000L, 50_000L, 200_000L)) {
            val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
            // A stream well into its second time round the numbering, reached in steps it can follow.
            val start = 0x1_9000L
            for (index in 0L until start step 0x4000) receiver.unprotect(packet(index).protected)
            for (index in start until start + 10) receiver.unprotect(packet(index).protected)
            val after = start + 9 + jump
            // RFC 3711's guess reads the packet as an old one, so the ordinary path turns it away.
            assertFailsWith<SRTPException>("jump $jump") { receiver.unprotect(packet(after).protected) }
            val jumped = packet(after).protected
            val length = receiver.unprotectAfterJump(jumped, 0, jumped.size)
            assertContentEquals(packet(after).clear, jumped.copyOf(length))
            // From there the ordinary guess follows the stream again.
            for (index in (after + 1) until (after + 5)) {
                assertContentEquals(packet(index).clear, receiver.unprotect(packet(index).protected))
            }
        }
        // Further ahead than the counters tried is beyond help, and leaves the stream as it was.
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        for (index in 0L..0x1_9000L step 0x4000) receiver.unprotect(packet(index).protected)
        receiver.unprotect(packet(0x1_9000).protected)
        val far = packet(0x1_9000L + 40 * 65_536).protected
        assertFailsWith<SRTPException> { receiver.unprotectAfterJump(far, 0, far.size, maximumRollovers = 16) }
        assertContentEquals(packet(0x1_9001).clear, receiver.unprotect(packet(0x1_9001).protected))
    }

    @Test fun isSafeToUseFromManyThreads() {
        val sender = SRTPSession(SRTPSession.Direction.OUTBOUND, testKey)
        val receiver = SRTPSession(SRTPSession.Direction.INBOUND, testKey)
        val failure = AtomicReference<Throwable?>(null)
        val threads = (1L..8L).map { ssrc ->
            Thread {
                try {
                    for (sequence in 0 until 500) {
                        val packet = rtpPacket(sequence, ssrc = ssrc)
                        val recovered = receiver.unprotect(sender.protect(packet))
                        assertContentEquals(packet, recovered)
                    }
                } catch (error: Throwable) {
                    failure.compareAndSet(null, error)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertNull(failure.get())
    }
}
