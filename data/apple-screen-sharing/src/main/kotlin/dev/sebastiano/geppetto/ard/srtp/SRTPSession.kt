// SPDX-License-Identifier: Apache-2.0
// Implements SRTP and SRTCP (RFC 3711) with the AES_CM_256_HMAC_SHA1_80 profile (RFC 6188).
// New code: upstream Marionette's SwiftSRTP wraps libsrtp; this keeps its API and behaviour.
package dev.sebastiano.geppetto.ard.srtp

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Why a packet could not be protected or unprotected. */
sealed class SRTPException(message: String) : Exception(message) {
    /** The master key is not 46 bytes (a 32-byte AES-256 key and a 14-byte salt). */
    class InvalidKeyLength(val length: Int) : SRTPException("an SRTP master key is 46 bytes, not $length")

    /** The packet's authentication tag does not match: corrupted, forged, or wrong key. */
    class AuthenticationFailed : SRTPException("authentication failed")

    /** The packet was already received, or is older than the replay window. */
    class Replayed : SRTPException("replayed or too old")

    /** The packet is too short or malformed to process. */
    class InvalidPacket(reason: String) : SRTPException(reason)

    /**
     * The packet index would pass its limit (2^48 for SRTP, 2^31 for SRTCP), after which this
     * master key must not be used. Upstream reports this as a libsrtp status code.
     */
    class IndexExhausted : SRTPException("packet index exhausted; new keys are needed")
}

/**
 * One direction of SRTP and SRTCP under one master key, for any number of SSRCs.
 *
 * Uses `AES_CM_256_HMAC_SHA1_80` (RFC 6188) for both RTP and RTCP, with a key derivation rate of
 * zero. Each SSRC seen gets its own replay window and rollover counter. Safe to share between
 * threads; calls are serialised.
 *
 * @param masterKey 32 bytes of key followed by 14 bytes of salt.
 * @param replayWindow How many packets back a late packet is still accepted (inbound only).
 *   High-bitrate video sends thousands of packets a second, so the default is generous. It is
 *   clamped to 64...32767, as libsrtp does.
 */
class SRTPSession(
    val direction: Direction,
    masterKey: ByteArray,
    replayWindow: Int = 2048,
) {
    enum class Direction {
        /** Verifies and decrypts packets from the peer. */
        INBOUND,

        /** Encrypts and signs packets for the peer. */
        OUTBOUND,
    }

    companion object {
        const val MASTER_KEY_LENGTH = 46

        /** Bytes added to an RTP packet by protection. */
        const val RTP_OVERHEAD = 10

        /** Bytes added to an RTCP packet by protection: the index word and the tag. */
        const val RTCP_OVERHEAD = 14

        private const val KEY_LENGTH = 32
        private const val TAG_LENGTH = 10
        private const val AUTH_KEY_LENGTH = 20
        private const val RTP_HEADER = 12
        private const val RTCP_HEADER = 8
        private const val MAX_PACKET = 65_535

        /** Half the sequence number space, the reach of the rollover counter guess. */
        private const val SEQUENCE_MEDIAN = 0x8000L

        /** Largest SRTP packet index: 48 bits. */
        private const val MAX_RTP_INDEX = (1L shl 48) - 1

        /** Largest SRTCP index: 31 bits. */
        private const val MAX_RTCP_INDEX = 0x7FFF_FFFFL

        /** SRTCP's replay window. libsrtp fixes it at 128 packets. */
        private const val RTCP_REPLAY_WINDOW = 128
    }

    private val rtpWindow = replayWindow.coerceIn(64, 0x7FFF)
    private val lock = Any()
    private val rtp: Context
    private val rtcp: Context

    /** Per-SSRC state for SRTP. Only packets that authenticated (or were sent) create one. */
    private val rtpStreams = HashMap<Int, ReplayWindow>()

    /** Per-SSRC state for SRTCP. */
    private val rtcpStreams = HashMap<Int, RtcpStream>()

    private class RtcpStream {
        /** The last SRTCP index sent; the first packet uses 1, as libsrtp does. */
        var sent: Long = 0
        val received = ReplayWindow(RTCP_REPLAY_WINDOW)
    }

    init {
        if (masterKey.size != MASTER_KEY_LENGTH) throw SRTPException.InvalidKeyLength(masterKey.size)
        val key = masterKey.copyOfRange(0, KEY_LENGTH)
        val salt = masterKey.copyOfRange(KEY_LENGTH, MASTER_KEY_LENGTH)
        rtp = Context(key, salt, Label.RTP_ENCRYPTION, Label.RTP_AUTHENTICATION, Label.RTP_SALT)
        rtcp = Context(key, salt, Label.RTCP_ENCRYPTION, Label.RTCP_AUTHENTICATION, Label.RTCP_SALT)
        // The derived keys are all that is kept; do not leave a copy of the master key here.
        key.fill(0)
        salt.fill(0)
    }

    // ---- SRTP ----

    /** Verifies and decrypts one SRTP packet, returning the RTP packet. */
    fun unprotect(packet: ByteArray): ByteArray {
        val copy = packet.copyOf()
        return copy.copyOf(unprotect(copy, 0, copy.size))
    }

    /**
     * Verifies and decrypts one SRTP packet where it lies, leaving the RTP packet in its place.
     * Returns the RTP packet's length, which starts at [offset]. If it throws, the bytes are
     * unchanged.
     */
    fun unprotect(packet: ByteArray, offset: Int, length: Int): Int {
        checkRange(packet, offset, length)
        if (length < RTP_HEADER + RTP_OVERHEAD || length > MAX_PACKET) {
            throw SRTPException.InvalidPacket("an SRTP packet of $length bytes")
        }
        val body = length - TAG_LENGTH
        val header = rtpHeaderLength(packet, offset, body)
        val sequence = u16(packet, offset + 2)
        val ssrc = u32(packet, offset + 8)
        synchronized(lock) {
            val stream = rtpStreams[ssrc]
            val index = if (stream == null) sequence else estimateIndex(stream.highest, sequence)
            if (index > MAX_RTP_INDEX) throw SRTPException.IndexExhausted()
            if (stream != null && !stream.isFresh(index)) throw SRTPException.Replayed()
            if (!rtpTagMatches(packet, offset, body, index)) throw SRTPException.AuthenticationFailed()
            accept(packet, offset, header, body, ssrc, index, stream)
        }
        return body
    }

    /** Encrypts and signs one RTP packet, returning the SRTP packet. */
    fun protect(packet: ByteArray): ByteArray {
        val length = packet.size
        if (length < RTP_HEADER || length > MAX_PACKET) throw SRTPException.InvalidPacket("an RTP packet of $length bytes")
        val header = rtpHeaderLength(packet, 0, length)
        val sequence = u16(packet, 2)
        val ssrc = u32(packet, 8)
        val output = packet.copyOf(length + RTP_OVERHEAD)
        synchronized(lock) {
            val stream = rtpStreams[ssrc]
            val index = if (stream == null) sequence else estimateIndex(stream.highest, sequence)
            if (index > MAX_RTP_INDEX) throw SRTPException.IndexExhausted()
            // libsrtp, with repeated transmission not allowed, refuses to send an index twice.
            if (stream != null && !stream.isFresh(index)) throw SRTPException.Replayed()
            rtp.crypt(output, header, length, ssrc, index)
            rtp.tag(output, 0, length, rolloverCounter(index)).copyInto(output, length)
            (stream ?: ReplayWindow(rtpWindow).also { rtpStreams[ssrc] = it }).accept(index)
        }
        return output
    }

    /**
     * Verifies and decrypts an SRTP packet from a sender that may have jumped ahead by more than
     * half the sequence number space since its last packet here. Returns a new array.
     */
    fun unprotectAfterJump(packet: ByteArray, maximumRollovers: Int = 16): ByteArray {
        val copy = packet.copyOf()
        return copy.copyOf(unprotectAfterJump(copy, 0, copy.size, maximumRollovers))
    }

    /**
     * Verifies and decrypts, in place, an SRTP packet from a sender that may have jumped ahead by
     * more than half the sequence number space since its last packet here.
     *
     * The rollover counter is never sent; a receiver infers it from how far the sequence number
     * moved (RFC 3711, 3.3.1), which cannot follow a jump of more than 2^15. The usual guess then
     * rejects that packet and every later one as a replay or a forgery. A Mac jumps that far while
     * a viewer's sockets are suspended in the background. When the usual guess fails, each counter
     * from the stream's current one to [maximumRollovers] past it is tried; the 80-bit tag, which
     * covers the counter, tells which is right. Each try costs one HMAC, so call this only after
     * a silence. A sender further ahead, or a new SSRC, needs new keys (a new offer).
     *
     * Returns the RTP packet's length, which starts at [offset]. If it throws, the bytes and the
     * stream's state are unchanged.
     */
    fun unprotectAfterJump(packet: ByteArray, offset: Int, length: Int, maximumRollovers: Int = 16): Int {
        val firstError = try {
            return unprotect(packet, offset, length)
        } catch (error: SRTPException.Replayed) {
            error
        } catch (error: SRTPException.AuthenticationFailed) {
            error
        }
        val body = length - TAG_LENGTH
        val header = rtpHeaderLength(packet, offset, body)
        val sequence = u16(packet, offset + 2)
        val ssrc = u32(packet, offset + 8)
        synchronized(lock) {
            val stream = rtpStreams[ssrc] ?: throw firstError
            val current = stream.highest ushr 16
            for (step in 0..maxOf(0, maximumRollovers)) {
                val candidate = current + step
                if (candidate > 0xFFFF_FFFFL) break
                val index = (candidate shl 16) or sequence
                if (!stream.isFresh(index)) continue
                if (!rtpTagMatches(packet, offset, body, index)) continue
                accept(packet, offset, header, body, ssrc, index, stream)
                return body
            }
        }
        throw firstError
    }

    /**
     * Forgets everything kept for one SSRC: its replay windows, rollover counter and SRTCP index.
     * A stream that is over should be removed, since each SSRC that ever authenticated is
     * otherwise kept for the life of the session.
     */
    fun removeStream(ssrc: UInt) {
        synchronized(lock) {
            rtpStreams.remove(ssrc.toInt())
            rtcpStreams.remove(ssrc.toInt())
        }
    }

    // ---- SRTCP ----

    /** Verifies and decrypts one SRTCP packet (possibly compound), returning the RTCP packet. */
    fun unprotectRTCP(packet: ByteArray): ByteArray {
        val copy = packet.copyOf()
        return copy.copyOf(unprotectRTCP(copy, 0, copy.size))
    }

    /**
     * Verifies and decrypts one SRTCP packet where it lies. Returns the RTCP packet's length,
     * which starts at [offset]. If it throws, the bytes are unchanged.
     */
    fun unprotectRTCP(packet: ByteArray, offset: Int, length: Int): Int {
        checkRange(packet, offset, length)
        if (length < RTCP_HEADER + RTCP_OVERHEAD || length > MAX_PACKET) {
            throw SRTPException.InvalidPacket("an SRTCP packet of $length bytes")
        }
        val authenticated = length - TAG_LENGTH
        val body = authenticated - 4
        val word = u32(packet, offset + body).toLong() and 0xFFFF_FFFFL
        val encrypted = (word and 0x8000_0000L) != 0L
        val index = word and MAX_RTCP_INDEX
        val ssrc = u32(packet, offset + 4)
        synchronized(lock) {
            val stream = rtcpStreams[ssrc]
            if (stream != null && !stream.received.isFresh(index)) throw SRTPException.Replayed()
            val expected = rtcp.tag(packet, offset, offset + authenticated, rolloverCounter = null)
            if (!MessageDigest.isEqual(expected, packet.copyOfRange(offset + authenticated, offset + length))) {
                throw SRTPException.AuthenticationFailed()
            }
            if (encrypted) rtcp.crypt(packet, offset + RTCP_HEADER, offset + body, ssrc, index)
            (stream ?: RtcpStream().also { rtcpStreams[ssrc] = it }).received.accept(index)
        }
        return body
    }

    /** Encrypts and signs one RTCP packet (possibly compound), returning the SRTCP packet. */
    fun protectRTCP(packet: ByteArray): ByteArray {
        val length = packet.size
        if (length < RTCP_HEADER || length > MAX_PACKET) throw SRTPException.InvalidPacket("an RTCP packet of $length bytes")
        val ssrc = u32(packet, 4)
        val output = packet.copyOf(length + RTCP_OVERHEAD)
        synchronized(lock) {
            val stream = rtcpStreams.getOrPut(ssrc) { RtcpStream() }
            val index = stream.sent + 1
            if (index > MAX_RTCP_INDEX) throw SRTPException.IndexExhausted()
            stream.sent = index
            rtcp.crypt(output, RTCP_HEADER, length, ssrc, index)
            // The E flag says the body is encrypted; the low 31 bits are the SRTCP index.
            val word = (index or 0x8000_0000L).toInt()
            output[length] = (word ushr 24).toByte()
            output[length + 1] = (word ushr 16).toByte()
            output[length + 2] = (word ushr 8).toByte()
            output[length + 3] = word.toByte()
            rtcp.tag(output, 0, length + 4, rolloverCounter = null).copyInto(output, length + 4)
        }
        return output
    }

    // ---- Internals ----

    /** Decrypts an authenticated packet and records its index. Call with [lock] held. */
    private fun accept(
        packet: ByteArray,
        offset: Int,
        header: Int,
        body: Int,
        ssrc: Int,
        index: Long,
        stream: ReplayWindow?,
    ) {
        rtp.crypt(packet, offset + header, offset + body, ssrc, index)
        (stream ?: ReplayWindow(rtpWindow).also { rtpStreams[ssrc] = it }).accept(index)
    }

    private fun rtpTagMatches(packet: ByteArray, offset: Int, body: Int, index: Long): Boolean {
        val expected = rtp.tag(packet, offset, offset + body, rolloverCounter(index))
        return MessageDigest.isEqual(expected, packet.copyOfRange(offset + body, offset + body + TAG_LENGTH))
    }

    private fun rolloverCounter(index: Long): Int = (index ushr 16).toInt()

    /**
     * The packet index for [sequence], given the highest index received so far (RFC 3711, 3.3.1).
     *
     * The rollover counter never goes below zero: while it is zero, a sequence number more than
     * 2^15 ahead of the last one is taken as ahead, not as late from before the stream began.
     * libsrtp does the same, and the upstream tests rely on it.
     */
    private fun estimateIndex(highest: Long, sequence: Long): Long {
        val rollover = highest ushr 16
        val last = highest and 0xFFFF
        val guess = if (last < SEQUENCE_MEDIAN) {
            if (sequence - last > SEQUENCE_MEDIAN) rollover - 1 else rollover
        } else {
            if (last - SEQUENCE_MEDIAN > sequence) rollover + 1 else rollover
        }
        return maxOf(0L, guess) * 0x1_0000L + sequence
    }

    /**
     * The length of the RTP header, with its CSRC list and header extension, which stay in the
     * clear. [available] is how many bytes from [offset] the header may use.
     */
    private fun rtpHeaderLength(packet: ByteArray, offset: Int, available: Int): Int {
        val first = packet[offset].toInt() and 0xFF
        var length = RTP_HEADER + 4 * (first and 0x0F)
        if ((first and 0x10) != 0) {
            if (length + 4 > available) throw SRTPException.InvalidPacket("the header extension runs past the packet")
            length += 4 + 4 * u16(packet, offset + length + 2).toInt()
        }
        if (length > available) throw SRTPException.InvalidPacket("the RTP header runs past the packet")
        return length
    }

    private fun checkRange(packet: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset + length <= packet.size) { "range outside the array" }
    }

    private fun u16(bytes: ByteArray, at: Int): Long =
        ((bytes[at].toInt() and 0xFF) shl 8 or (bytes[at + 1].toInt() and 0xFF)).toLong()

    private fun u32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF shl 24) or (bytes[at + 1].toInt() and 0xFF shl 16) or
            (bytes[at + 2].toInt() and 0xFF shl 8) or (bytes[at + 3].toInt() and 0xFF)

    /** The session keys for SRTP or for SRTCP, with a cipher and a MAC to reuse under [lock]. */
    private class Context(masterKey: ByteArray, masterSalt: ByteArray, encryption: Int, authentication: Int, salt: Int) {
        private val encryptionKey = SecretKeySpec(AesCm.derive(masterKey, masterSalt, encryption, KEY_LENGTH), "AES")
        private val sessionSalt = AesCm.derive(masterKey, masterSalt, salt, AesCm.SALT_LENGTH)
        private val cipher: Cipher = Cipher.getInstance("AES/CTR/NoPadding")
        private val mac: Mac = Mac.getInstance("HmacSHA1").apply {
            val key = AesCm.derive(masterKey, masterSalt, authentication, AUTH_KEY_LENGTH)
            init(SecretKeySpec(key, "HmacSHA1"))
            key.fill(0)
        }
        private val rollover = ByteArray(4)

        /**
         * XORs the keystream for one packet over `packet[from until to]`. The counter starts at
         * `IV = (k_s * 2^16) XOR (SSRC * 2^64) XOR (index * 2^16)` (RFC 3711, 4.1.1).
         */
        fun crypt(packet: ByteArray, from: Int, to: Int, ssrc: Int, index: Long) {
            if (to <= from) return
            val iv = sessionSalt.copyOf(AesCm.BLOCK_SIZE)
            for (i in 0 until 4) iv[4 + i] = (iv[4 + i].toInt() xor (ssrc ushr (24 - 8 * i))).toByte()
            for (i in 0 until 6) iv[8 + i] = (iv[8 + i].toInt() xor (index ushr (40 - 8 * i)).toInt()).toByte()
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, IvParameterSpec(iv))
            cipher.doFinal(packet, from, to - from, packet, from)
        }

        /**
         * HMAC-SHA1 over `packet[from until to]`, then the rollover counter for SRTP, truncated to
         * 80 bits (RFC 3711, 4.2).
         */
        fun tag(packet: ByteArray, from: Int, to: Int, rolloverCounter: Int?): ByteArray {
            mac.update(packet, from, to - from)
            if (rolloverCounter != null) {
                rollover[0] = (rolloverCounter ushr 24).toByte()
                rollover[1] = (rolloverCounter ushr 16).toByte()
                rollover[2] = (rolloverCounter ushr 8).toByte()
                rollover[3] = rolloverCounter.toByte()
                mac.update(rollover)
            }
            return mac.doFinal().copyOf(TAG_LENGTH)
        }
    }
}
