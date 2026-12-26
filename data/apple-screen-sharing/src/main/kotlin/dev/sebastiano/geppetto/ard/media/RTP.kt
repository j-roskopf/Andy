// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/RTP.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Times are kotlin.time marks and durations instead of
// ContinuousClock, and an RTP packet's payload is a copy rather than a slice of the datagram.
//
// The Mac-specific packet layouts follow the description and MIT-licensed implementation in
// andrewtheguy/remotex (docs/apple-vnc-889.md, src/vnc_apple_media.rs), © 2026 Andrew Chen.
package dev.sebastiano.geppetto.ard.media

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.DurationUnit

private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF

private fun ByteArray.u32(index: Int): UInt =
    ((u8(index) shl 24) or (u8(index + 1) shl 16) or (u8(index + 2) shl 8) or u8(index + 3)).toUInt()

/** What a datagram on a media port is. */
enum class MediaPacketKind {
    RTP,
    RTCP,
    NEITHER,
    ;

    companion object {
        /**
         * RTCP packet types 192–223 (RFC 5761, 4) occupy the whole second byte, where RTP would read
         * payload types 64–95, which are never used for media.
         */
        fun classify(datagram: ByteArray): MediaPacketKind {
            if (datagram.size < 8 || datagram.u8(0) shr 6 != 2) return NEITHER
            return if (datagram.u8(1) in 192..223) RTCP else RTP
        }

        /**
         * The SSRC an RTP or RTCP datagram claims, read before it is authenticated: the field is sent
         * in the clear, so a receiver can turn away streams it does not want without paying for the
         * authentication.
         */
        fun claimedSSRC(datagram: ByteArray): UInt? {
            if (datagram.size < 12) return null
            val base = if (classify(datagram) == RTCP) 4 else 8
            return datagram.u32(base)
        }
    }
}

/**
 * What a Mac's video packets say about their picture, in the slot of the RTP header extension.
 *
 * It is not an RFC 8285 extension: the first two bytes, where a profile would be, are themselves
 * fields (they read `93 01` on macOS 27, with the long-term-reference bits added). Byte 0 is a
 * version in its top two bits and a camera status; byte 1 holds the long-term-reference bits in
 * its high nibble and says which optional words follow in its low one. The layout follows
 * rootshell-vnc's `AppleMediaRTPMediaControlInfo` (MIT, © 2026 Rootshell LLC, Kit Knox).
 */
data class MediaControlInfo(
    /** The two bytes as sent. */
    val profile: UShort,
    /** Present when byte 1 has `0x02`. Little-endian on the wire, unlike everything around it. */
    val longTermReferenceTimestamp: UInt? = null,
    /**
     * Present when byte 1 has `0x01`, which a Mac's screen stream always sets: how many packets
     * the picture is sent in, and the picture's own running number.
     */
    val framePacketCount: UShort? = null,
    val frameSequence: UShort? = null,
) {
    val version: UByte get() = (profile.toInt() shr 14).toUByte()
    val cameraStatus: UByte get() = ((profile.toInt() shr 8) and 0x3f).toUByte()

    /**
     * Bit 0: the Mac keeps this picture for the viewer to acknowledge. Bit 1: the picture is
     * predicted only from one the viewer acknowledged.
     */
    val longTermReference: UByte get() = ((profile.toInt() shr 4) and 0x0f).toUByte()

    /** What every Mac seen so far sends; anything else is worth a note in the log. */
    val isFamiliar: Boolean get() = profile.toInt() shr 8 == 0x93

    companion object {
        /**
         * Reads the fields from an extension's profile and words, or `null` for an extension that is
         * not this one (an RFC 8285 extension, or an unknown version).
         */
        internal fun parse(profile: UShort, words: ByteArray): MediaControlInfo? {
            val bits = profile.toInt()
            if (bits shr 14 !in 1..3 || bits == 0xBEDE) return null
            var info = MediaControlInfo(profile)
            val reader = WireReader(words)
            if (bits and 0x02 != 0) {
                if (reader.remaining < 4) return null
                info = info.copy(longTermReferenceTimestamp = Integer.reverseBytes(reader.u32().toInt()).toUInt())
            }
            if (bits and 0x01 != 0 && bits shr 14 == 2) {
                if (reader.remaining < 4) return null
                val count = reader.u16()
                val sequence = reader.u16()
                info = info.copy(framePacketCount = count, frameSequence = sequence)
            }
            return info
        }
    }
}

/** The header of a decrypted RTP packet and its payload. */
data class RTPPacket(
    val payloadType: UByte,
    /** Set on the last packet of a picture. */
    val marker: Boolean,
    val sequence: UShort,
    val timestamp: UInt,
    val ssrc: UInt,
    /** The Mac's mark on a picture it keeps so that the viewer can acknowledge it. */
    val wantsAcknowledgement: Boolean = false,
    /** The Mac's mark on a picture predicted only from one the viewer acknowledged. */
    val isRefresh: Boolean = false,
    /** The Mac's picture fields, when the packet carries them. */
    val mediaControl: MediaControlInfo? = null,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is RTPPacket && payloadType == other.payloadType && marker == other.marker &&
            sequence == other.sequence && timestamp == other.timestamp && ssrc == other.ssrc &&
            wantsAcknowledgement == other.wantsAcknowledgement && isRefresh == other.isRefresh &&
            mediaControl == other.mediaControl && payload.contentEquals(other.payload)

    override fun hashCode(): Int {
        var result = sequence.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + ssrc.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        /** Parses a packet. The payload is copied out of [packet]. */
        fun parse(packet: ByteArray): RTPPacket {
            val reader = WireReader(packet)
            val first = reader.u8().toInt()
            if (first shr 6 != 2) throw WireException.Malformed("not RTP version 2")
            val second = reader.u8().toInt()
            val sequence = reader.u16()
            val timestamp = reader.u32()
            val ssrc = reader.u32()
            reader.skip(4 * (first and 0x0f)) // contributing sources
            var mediaControl: MediaControlInfo? = null
            if (first and 0x10 != 0) {
                val profile = reader.u16()
                val words = reader.take(4 * reader.u16().toInt())
                mediaControl = MediaControlInfo.parse(profile, words)
            }
            var end = packet.size
            if (first and 0x20 != 0) {
                val count = if (packet.isEmpty()) 0 else packet.u8(packet.size - 1)
                if (count <= 0 || count > reader.remaining) {
                    throw WireException.Malformed("RTP padding exceeds the packet")
                }
                end -= count
            }
            val reference = mediaControl?.longTermReference?.toInt() ?: 0
            return RTPPacket(
                payloadType = (second and 0x7f).toUByte(), marker = second and 0x80 != 0,
                sequence = sequence, timestamp = timestamp, ssrc = ssrc,
                wantsAcknowledgement = reference and 0x1 != 0, isRefresh = reference and 0x2 != 0,
                mediaControl = mediaControl,
                payload = packet.copyOfRange(reader.offset, end),
            )
        }
    }
}

/**
 * The RTCP packets a viewer sends a Mac. Each is complete and unprotected; all go out as SRTCP.
 *
 * A Mac reads a datagram only if its first packet names the SSRC the viewer put in its offer.
 */
object RTCPMessage {
    const val SENDER_REPORT_TYPE: UByte = 200u
    const val RECEIVER_REPORT_TYPE: UByte = 201u

    private fun header(first: Int, type: Int, words: Int, ssrc: UInt): WireWriter {
        val writer = WireWriter(capacity = 32)
        writer.u8(first)
        writer.u8(type)
        writer.u16(words)
        writer.u32(ssrc)
        return writer
    }

    /** A receiver report with no report blocks. A Mac stops a stream that hears none for a while. */
    fun receiverReport(ssrc: UInt): ByteArray =
        header(0x80, type = RECEIVER_REPORT_TYPE.toInt(), words = 1, ssrc = ssrc).data

    /** What a receiver report says about the stream it reports on (RFC 3550, 6.4.1). */
    data class ReceptionReport(
        val mediaSSRC: UInt,
        /** Share of packets lost since the last report, as a fraction of 256. */
        val fractionLost: UByte,
        /** Packets lost since the stream began; 24 bits on the wire. */
        val cumulativeLost: UInt,
        val extendedHighestSequence: UInt,
        val jitter: UInt,
        /** The middle 32 bits of the NTP time in the sender's latest report, or 0 before one came. */
        val lastSenderReport: UInt,
        /** How long ago that report arrived, in units of 1/65536 s. */
        val delaySinceLastSenderReport: UInt,
    )

    /** A receiver report with one report block, from which the Mac can work out the round trip. */
    fun receiverReport(ssrc: UInt, report: ReceptionReport): ByteArray {
        val writer = header(0x81, type = RECEIVER_REPORT_TYPE.toInt(), words = 7, ssrc = ssrc)
        writer.u32(report.mediaSSRC)
        writer.u32((report.fractionLost.toUInt() shl 24) or (report.cumulativeLost and 0x00ff_ffffu))
        writer.u32(report.extendedHighestSequence)
        writer.u32(report.jitter)
        writer.u32(report.lastSenderReport)
        writer.u32(report.delaySinceLastSenderReport)
        return writer.data
    }

    /**
     * A source description with one chunk holding an empty CNAME, which Apple's viewer puts after
     * the receiver report on its sound leg (with the SRTCP trailer the datagram is 58 bytes).
     */
    fun sourceDescription(ssrc: UInt): ByteArray {
        val writer = header(0x81, type = 202, words = 2, ssrc = ssrc)
        writer.u32(0x0100_0000) // CNAME, length 0; then the end of the list, padded to a word
        return writer.data
    }

    /** The middle 32 bits of the NTP timestamp of a sender report, which a receiver report echoes. */
    fun senderReportTime(packet: ByteArray): UInt? {
        if (packet.size < 16 || packet.u8(1) != SENDER_REPORT_TYPE.toInt()) return null
        val base = 8
        val seconds = (packet.u8(base + 2) shl 8) or packet.u8(base + 3)
        val fraction = (packet.u8(base + 4) shl 8) or packet.u8(base + 5)
        return ((seconds shl 16) or fraction).toUInt()
    }

    /**
     * Acknowledges a picture the viewer has whole. [picture] is what the Mac filed it under: its
     * RTP timestamp in a stream of one picture per frame, its decoding order number in strips.
     * Must be alone in its datagram.
     */
    fun acknowledgement(ssrc: UInt, picture: UInt): ByteArray {
        val writer = header(0x80, type = 204, words = 3, ssrc = ssrc)
        writer.u32(5) // the APP packet's "name"
        writer.u32(picture)
        return writer.data
    }

    /** Picture Loss Indication: the Mac answers with a keyframe. */
    fun pictureLoss(ssrc: UInt, mediaSSRC: UInt): ByteArray {
        val writer = header(0x81, type = 206, words = 2, ssrc = ssrc)
        writer.u32(mediaSSRC)
        return writer.data
    }

    /**
     * Asks for a picture to go on from after a loss: one predicted from the last acknowledged
     * picture where there is one, otherwise a keyframe smaller than a PLI brings.
     */
    fun refreshRequest(ssrc: UInt, mediaSSRC: UInt, width: UShort, height: UShort): ByteArray {
        val writer = header(0x82, type = 206, words = 3, ssrc = ssrc)
        writer.u32(mediaSSRC)
        writer.u16(width)
        writer.u16(height)
        return writer.data
    }

    /** The packet type and sender SSRC of the first packet in an RTCP datagram. */
    data class Leading(val type: UByte, val ssrc: UInt)

    /** The sender SSRC and packet type of the first packet in an RTCP datagram. */
    fun leading(datagram: ByteArray): Leading? {
        if (datagram.size < 8) return null
        return Leading(type = datagram.u8(1).toUByte(), ssrc = datagram.u32(4))
    }
}

/**
 * Builds the rate report a Mac's encoder is steered by.
 *
 * The Mac's rate controller acts only on these reports: without them its target stands still. What
 * moves it is the one-way delay — how much later pictures arrive than their timestamps say they
 * were sent, relative to the best case seen — which is the signature of a queue building on the
 * path — and bursts of loss.
 */
class RateFeedback(private val epoch: ComparableTimeMark) {
    private var mediaSSRC: UInt? = null

    /**
     * The newest picture seen, latched at its first packet: its timestamp, when that packet
     * arrived, and the running count of packets then. Apple's viewer
     * (`-[VCVideoStreamRateAdaptationFeedbackOnly updateRTPReceiveWithTimestamp:…]`) records the
     * three only for the first packet of a newer timestamp, so a straggler from an older picture
     * or the rest of the same picture leaves them alone.
     */
    private class Newest(val timestamp: UInt, val arrival: ComparableTimeMark, val count: UInt)

    private var newest: Newest? = null
    private var received: UInt = 0u

    /** The longest run of packets lost together since the last report. */
    private var burst = 0
    private var bandwidth = ReceiveBandwidthEstimator()

    private var first: ComparableTimeMark? = null
    private var previousTimestamp: UInt = 0u
    private var ticks: ULong = 0uL
    private var shortAverage = 0.0
    private var longAverage = 0.0

    /** The one-way relative delay the next report carries, in seconds. */
    var delay = 0.0
        private set

    /** What the path is estimated to carry, in kbit/s, or 0 before the first measurement. */
    val bandwidthEstimate: UShort get() = bandwidth.rctlKbps

    /** Forgets everything but the epoch, as upstream's `self = RateFeedback(epoch:)` does. */
    private fun startOver() {
        mediaSSRC = null
        newest = null
        received = 0u
        burst = 0
        bandwidth = ReceiveBandwidthEstimator()
        first = null
        previousTimestamp = 0u
        ticks = 0uL
        shortAverage = 0.0
        longAverage = 0.0
        delay = 0.0
    }

    /**
     * Records an authentic picture packet. Each new stream (new SSRC) starts the estimate again.
     *
     * @param size The packet's size, for the bandwidth estimate.
     * @param marker Whether it ends its picture.
     * @param startsProbe Whether its payload may start a measured train: see
     *   [ReceiveBandwidthEstimator.startsProbe].
     */
    fun received(
        ssrc: UInt,
        timestamp: UInt,
        at: ComparableTimeMark,
        size: Int = 0,
        marker: Boolean = false,
        startsProbe: Boolean = false,
    ) {
        val arrival = at
        if (ssrc != mediaSSRC) {
            startOver()
            mediaSSRC = ssrc
        }
        received += 1u
        if (size > 0) {
            bandwidth.notePacket(
                arrivalSeconds = seconds(arrival - epoch), rtpTimestamp = timestamp, sizeBytes = size,
                marker = marker, startsProbe = startsProbe,
            )
        }
        newest?.let { newest ->
            // Newer means ahead by less than 0x7fffffff, as Apple's viewer reckons it.
            val ahead = timestamp - newest.timestamp
            if (ahead == 0u || ahead >= 0x7fff_ffffu) return
        }
        newest = Newest(timestamp, arrival, received)

        // Only the first packet of a newer picture is a sample.
        val first = first
        if (first == null) {
            restart(timestamp, arrival)
            return
        }
        val step = timestamp - previousTimestamp
        previousTimestamp = timestamp
        ticks += step.toULong()
        val lag = seconds(arrival - first) - ticks.toDouble() / VIDEO_CLOCK
        if (lag - shortAverage > SPURIOUS_LAG || longAverage - lag > SPURIOUS_LAG) {
            restart(timestamp, arrival)
            return
        }
        longAverage = 0.9999 * longAverage + 0.0001 * lag
        shortAverage = 0.9 * shortAverage + 0.1 * lag
        delay = shortAverage - longAverage
        if (delay < 0) {
            longAverage = shortAverage
            delay = 0.0
        }
    }

    /**
     * Records packets found missing together: a gap of [run] in the sequence numbers.
     *
     * The report's burst nibble is what Apple calls the "max frame burst loss", the longest run of
     * packets lost within a picture; a Mac that hears 5 or more ramps its rate down to its floor.
     */
    fun lost(run: Int) {
        burst = maxOf(burst, minOf(run, MAXIMUM_BURST))
    }

    private fun restart(timestamp: UInt, arrival: ComparableTimeMark) {
        first = arrival
        previousTimestamp = timestamp
        ticks = 0uL
        shortAverage = 0.0
        longAverage = 0.0
        delay = 0.0
    }

    /**
     * The report to send now, once there is a picture packet to echo. Must be alone in its datagram.
     * A burst of loss is reported once.
     */
    fun report(ssrc: UInt, now: ComparableTimeMark): ByteArray? {
        val newest = newest ?: return null
        val writer = WireWriter(capacity = 32)
        writer.u8(0x80)
        writer.u8(204)
        writer.u16(7)
        writer.u32(ssrc)
        writer.bytes("RCTL".toByteArray(Charsets.US_ASCII))
        writer.u8(0x85)
        writer.u8(0) // a delay the Mac ignores
        writer.u16(4) // payload words after this field
        writer.u16((newest.timestamp shr 8).toInt() and 0xFFFF) // echo
        writer.u32(0)
        writer.u16(clampToU16((seconds(now - newest.arrival) * 1000).toLong())) // held for, ms
        writer.u16((seconds(now - epoch) * 1024).toLong().toInt() and 0xFFFF) // viewer clock
        writer.u16(clampToU16((delay * 8192).toLong()))
        writer.u16((burst shl 12) or (newest.count and 0xfffu).toInt()) // bursty loss; running count
        val estimate = bandwidth.rctlKbps
        writer.u16(if (estimate.toInt() == 0) REPORTED_BANDWIDTH else estimate)
        burst = 0
        return writer.data
    }

    companion object {
        /** The picture leg's RTP clock, in ticks a second. */
        internal const val VIDEO_CLOCK = 24_000.0

        /**
         * The bandwidth reported, in kbit/s, until the estimate has a figure: the Mac's own ceiling
         * for this kind of stream. The field caps the Mac's rate controller (see
         * [ReceiveBandwidthEstimator]), so anything less would hold the stream back for nothing.
         */
        internal const val REPORTED_BANDWIDTH: UShort = 60_000u

        /** A lag this far from either average is a jumped clock, not a queue. */
        internal const val SPURIOUS_LAG = 30.0

        /** The burst field is a nibble. */
        internal const val MAXIMUM_BURST = 15

        private fun clampToU16(value: Long): Int = value.coerceIn(0L, 0xFFFFL).toInt()

        private fun seconds(duration: Duration): Double = maxOf(0.0, duration.toDouble(DurationUnit.SECONDS))
    }
}

/**
 * Counts how many packets a sender has sent on one stream, from the sequence numbers that arrive,
 * so that the share that went missing can be worked out (RFC 3550, appendix A.3).
 */
class SequenceTracker {
    private var first: UInt? = null

    /** The highest sequence number seen, extended past 16 bits by the number of wraps. */
    private var highest: UInt = 0u

    /** Packets expected before the numbering last jumped. */
    private var expectedBeforeJump = 0L

    fun note(sequence: UShort) {
        val first = first
        if (first == null) {
            this.first = sequence.toUInt()
            highest = sequence.toUInt()
            return
        }
        // Ahead by less than half the number space is newer; a little behind is a straggler.
        val ahead = (sequence.toInt() - highest.toInt()).toShort().toInt()
        if (ahead > 0) {
            highest += ahead.toUInt()
        } else if (ahead < -MAXIMUM_LATENESS) {
            // The numbering jumped: count on from here, without the jump as loss.
            expectedBeforeJump += (highest - first).toLong() + 1
            val jumped = (highest and 0xffff_0000u) or sequence.toUInt()
            highest = if (jumped > highest) jumped else jumped + 0x1_0000u
            this.first = highest
        }
    }

    /** The newest sequence number seen, extended past 16 bits. */
    val extendedHighest: UInt get() = highest

    /** Packets the sender must have sent between the first and the newest one seen. */
    val expected: Long
        get() = first?.let { expectedBeforeJump + (highest - it).toLong() + 1 } ?: 0L

    override fun equals(other: Any?): Boolean =
        other is SequenceTracker && first == other.first && highest == other.highest &&
            expectedBeforeJump == other.expectedBeforeJump

    override fun hashCode(): Int = (first?.hashCode() ?: 0) * 31 + highest.hashCode()

    companion object {
        /**
         * How far behind the newest a packet may be and still be a straggler. Further back than the
         * SRTP replay window is a sender that jumped ahead by more than half the number space (a Mac
         * does after the viewer spent a while in the background), not a late packet.
         */
        const val MAXIMUM_LATENESS = 2048
    }
}
