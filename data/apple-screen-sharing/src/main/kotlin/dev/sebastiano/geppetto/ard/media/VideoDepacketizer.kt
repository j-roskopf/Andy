// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/VideoDepacketizer.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. NAL unit types are Int rather than UInt8.
package dev.sebastiano.geppetto.ard.media

import java.io.ByteArrayOutputStream

/** One coded picture: every NAL unit that shares an RTP timestamp, in order, without start codes. */
class AccessUnit(
    val codec: MediaVideoCodec,
    val timestamp: UInt,
    val ssrc: UInt,
    val nalUnits: List<ByteArray>,
    /** Starts a decodable sequence: an intra picture together with its parameter sets. */
    val isKeyframe: Boolean,
    /** The Mac's mark on a picture predicted only from one the viewer acknowledged. */
    val isRefresh: Boolean,
    /** The Mac asked for this picture to be acknowledged. */
    val wantsAcknowledgement: Boolean,
) {
    /** The picture as an Annex B byte stream: each NAL unit behind a four-byte start code. */
    val annexB: ByteArray
        get() {
            val output = ByteArray(nalUnits.sumOf { it.size + 4 })
            var offset = 0
            for (unit in nalUnits) {
                output[offset + 3] = 1
                unit.copyInto(output, offset + 4)
                offset += unit.size + 4
            }
            return output
        }

    override fun equals(other: Any?): Boolean =
        other is AccessUnit && codec == other.codec && timestamp == other.timestamp && ssrc == other.ssrc &&
            isKeyframe == other.isKeyframe && isRefresh == other.isRefresh &&
            wantsAcknowledgement == other.wantsAcknowledgement &&
            nalUnits.size == other.nalUnits.size &&
            nalUnits.indices.all { nalUnits[it].contentEquals(other.nalUnits[it]) }

    override fun hashCode(): Int {
        var result = codec.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + ssrc.hashCode()
        for (unit in nalUnits) result = 31 * result + unit.contentHashCode()
        return result
    }

    override fun toString(): String =
        "AccessUnit(codec=$codec, timestamp=$timestamp, ssrc=$ssrc, nalUnits=${nalUnits.map { it.size }}, " +
            "isKeyframe=$isKeyframe, isRefresh=$isRefresh, wantsAcknowledgement=$wantsAcknowledgement)"
}

/** HEVC NAL unit types this client looks at (ITU-T H.265 table 7-1) and RFC 7798's packet types. */
internal object HEVCNAL {
    const val IDR_WITH_RADL = 19
    const val IDR_NO_LP = 20
    const val CRA = 21
    const val VPS = 32
    const val SPS = 33
    const val PPS = 34
    const val AGGREGATION = 48
    const val FRAGMENTATION = 49

    /**
     * RFC 7798's PACI packet, which a Mac never sends; it and the unspecified types after it are
     * no NAL unit a decoder can take.
     */
    const val PACI = 50

    fun type(firstByte: Byte): Int = (firstByte.toInt() shr 1) and 0x3f
}

/** H.264 NAL unit types this client looks at (ITU-T H.264 table 7-1) and RFC 6184's packet types. */
internal object H264NAL {
    const val IDR = 5
    const val SPS = 7
    const val PPS = 8

    /**
     * Reserved in H.264. A Mac uses it, with the forbidden bit set, for a packet that carries the
     * stream's parameter sets inside an MP4 `avc1` sample description.
     */
    const val APPLE_SAMPLE_DESCRIPTION = 18
    const val AGGREGATION = 24
    const val FRAGMENTATION = 28

    fun type(firstByte: Byte): Int = firstByte.toInt() and 0x1f

    private val AVCC_TAG = "avcC".toByteArray(Charsets.US_ASCII)

    /** The SPS and PPS units of an `avcC` box (ISO/IEC 14496-15, 5.3.3.1) found anywhere in [data]. */
    fun parameterSets(inSampleDescription: ByteArray): List<ByteArray>? {
        val bytes = inSampleDescription
        fun byte(index: Int): Int = bytes[index].toInt() and 0xFF
        if (bytes.size < 8) return null
        val at = (4..(bytes.size - 4)).firstOrNull { start ->
            (0 until 4).all { bytes[start + it] == AVCC_TAG[it] }
        } ?: return null
        val boxSize = (byte(at - 4).toLong() shl 24) or (byte(at - 3).toLong() shl 16) or
            (byte(at - 2).toLong() shl 8) or byte(at - 1).toLong()
        val end = minOf(bytes.size.toLong(), at - 4 + maxOf(boxSize, 0L)).toInt()
        var offset = at + 4
        // configurationVersion, profile, compatibility, level, lengthSizeMinusOne.
        offset += 5
        val units = mutableListOf<ByteArray>()
        fun read(count: Int): Boolean {
            repeat(count) {
                if (offset + 2 > end) return false
                val length = (byte(offset) shl 8) or byte(offset + 1)
                offset += 2
                if (length <= 0 || offset + length > end) return false
                units += bytes.copyOfRange(offset, offset + length)
                offset += length
            }
            return true
        }
        if (offset >= end) return null
        val spsCount = byte(offset) and 0x1f
        offset += 1
        if (!read(spsCount) || offset >= end) return null
        val ppsCount = byte(offset)
        offset += 1
        if (!read(ppsCount)) return null
        val types = units.map { type(it[0]) }
        if (SPS !in types || PPS !in types) return null
        return units
    }
}

/** Alias of [VideoDepacketizer] for callers of its HEVC-only name. */
typealias HEVCDepacketizer = VideoDepacketizer

/**
 * Reassembles the pictures of one RTP video stream as a Mac sends a whole display: HEVC
 * (RFC 7798) or H.264 (RFC 6184, packetization mode 1).
 *
 * Packets must be fed in sending order. A gap in the sequence numbers spoils the picture it falls
 * in and every picture after it until one the stream can restart from; the depacketizer reports
 * the loss once and then stays quiet until that picture arrives. A picture right after a gap is
 * spoiled too, unless the packet count a Mac puts in every packet shows that none of its own
 * packets went missing.
 */
class VideoDepacketizer(val codec: MediaVideoCodec = MediaVideoCodec.HEVC) {
    sealed interface Output {
        /** The packet was taken; nothing is complete yet. */
        data object None : Output

        data class Picture(val unit: AccessUnit) : Output

        /** Packets were lost. Ask the Mac for a picture to restart from. */
        data object Loss : Output
    }

    /** The NAL types and refresh mark of a withheld picture, for diagnostics. */
    data class Withheld(val types: List<Int>, val isRefresh: Boolean)

    private var ssrc: UInt? = null
    private var nextSequence: UShort? = null

    /**
     * H.264's latest parameter sets. A Mac sends them only with a keyframe, inside a sample
     * description, and a keyframe whose parameter sets came separately still needs them.
     */
    private var parameterSets: List<ByteArray> = emptyList()
    private var timestamp: UInt? = null
    private var units = ArrayList<ByteArray>()
    private var fragment: ByteArrayOutputStream? = null

    /** NAL bytes gathered for the picture so far, fragment included. */
    private var gathered = 0
    private var pictureSpoiled = false

    /** The picture's first packet came after a gap, which may have taken its own first packets. */
    private var pictureFollowsGap = false

    /** Packets of the picture taken, and how many the Mac says it sent. */
    private var picturePackets = 0
    private var framePacketCount: UShort? = null
    private var isRefresh = false
    private var wantsAcknowledgement = false

    /** True while pictures cannot be decoded: at the start, and after a loss until a restart point. */
    var isWaitingForRestart = true
        private set

    /**
     * Whether a refresh picture is enough to restart, which is so once a keyframe has been
     * decoded and its pictures acknowledged.
     */
    var acceptsRefresh = false

    /**
     * Pictures that arrived whole but could not be started from, and the NAL types and refresh
     * mark of the latest: for diagnostics.
     */
    var withheld = 0
        private set
    var lastWithheld: Withheld? = null
        private set

    /** Pictures dropped because a packet of theirs was missing or malformed. */
    var spoiled = 0
        private set

    /**
     * Withholds pictures until a keyframe arrives: for a decoder that has lost its footing, which
     * a refresh picture cannot help.
     */
    fun requireKeyframe() {
        isWaitingForRestart = true
        acceptsRefresh = false
    }

    /**
     * Withholds pictures until one the stream can restart from: for a decoder that dropped a
     * picture but kept those before it, which a refresh picture can build on.
     */
    fun requireRestart() {
        isWaitingForRestart = true
    }

    /** Forgets everything, as upstream's `self = VideoDepacketizer(codec:)` does. */
    private fun startOver() {
        ssrc = null
        nextSequence = null
        parameterSets = emptyList()
        beginPicture(null)
        isWaitingForRestart = true
        acceptsRefresh = false
        withheld = 0
        lastWithheld = null
        spoiled = 0
    }

    fun push(packet: RTPPacket): Output {
        var output: Output = Output.None
        var followsGap = false
        val expected = nextSequence
        if (packet.ssrc != ssrc) {
            // A new offer starts a new stream under a new SSRC, with nothing of the old one to go on from.
            if (ssrc != null) startOver()
            ssrc = packet.ssrc
        } else if (expected != null && packet.sequence != expected) {
            // A little older than expected is a straggler or a repeat; anything else is a gap,
            // including a jump ahead by more than half the number space.
            val distance = (packet.sequence.toInt() - expected.toInt()).toShort().toInt()
            if (distance < 0 && distance >= -SequenceTracker.MAXIMUM_LATENESS) return Output.None
            followsGap = true
            if (!isWaitingForRestart) {
                isWaitingForRestart = true
                output = Output.Loss
            }
        }
        nextSequence = (packet.sequence + 1u).toUShort()

        if (packet.timestamp != timestamp) {
            // A picture whose last packet was lost never saw its marker; it is dropped here.
            beginPicture(packet.timestamp)
            // The lost packets may have been this picture's first; its packet count will tell.
            pictureFollowsGap = followsGap
        } else if (followsGap) {
            pictureSpoiled = true
            fragment = null
        }
        isRefresh = isRefresh || packet.isRefresh
        wantsAcknowledgement = wantsAcknowledgement || packet.wantsAcknowledgement
        picturePackets += 1
        packet.mediaControl?.framePacketCount?.let { framePacketCount = it }

        if (!pictureSpoiled && !take(packet.payload)) {
            pictureSpoiled = true
            fragment = null
        }

        if (!packet.marker) return output
        try {
            if (pictureFollowsGap && framePacketCount.let { it == null || it.toInt() != picturePackets }) {
                pictureSpoiled = true
            }
            if (pictureSpoiled || fragment != null || units.isEmpty()) {
                spoiled += 1
                if (!isWaitingForRestart) {
                    isWaitingForRestart = true
                    return Output.Loss
                }
                return output
            }
            val isKeyframe: Boolean
            val types: List<Int>
            when (codec) {
                MediaVideoCodec.HEVC -> {
                    types = units.map { HEVCNAL.type(it[0]) }
                    val hasParameters = HEVCNAL.SPS in types && HEVCNAL.PPS in types
                    val hasIntra = types.any { it == HEVCNAL.IDR_WITH_RADL || it == HEVCNAL.IDR_NO_LP || it == HEVCNAL.CRA }
                    isKeyframe = hasParameters && hasIntra
                }
                MediaVideoCodec.H264 -> {
                    var found = units.map { H264NAL.type(it[0]) }
                    val inBand = units.filter { H264NAL.type(it[0]).let { type -> type == H264NAL.SPS || type == H264NAL.PPS } }
                    if (inBand.isNotEmpty()) parameterSets = inBand
                    // Parameter sets on their own are kept for the keyframe that follows; they are no picture.
                    if (found.none { it != H264NAL.SPS && it != H264NAL.PPS }) return output
                    val hasIntra = H264NAL.IDR in found
                    if (hasIntra && inBand.isEmpty() && parameterSets.isNotEmpty()) {
                        units.addAll(0, parameterSets)
                        found = units.map { H264NAL.type(it[0]) }
                    }
                    types = found
                    isKeyframe = hasIntra && H264NAL.SPS in found && H264NAL.PPS in found
                }
            }
            if (isWaitingForRestart) {
                // Only HEVC has refresh pictures; a Mac's H.264 restarts at keyframes alone.
                if (!(isKeyframe || (codec == MediaVideoCodec.HEVC && isRefresh && acceptsRefresh))) {
                    withheld += 1
                    lastWithheld = Withheld(types, isRefresh)
                    return output
                }
                isWaitingForRestart = false
            }
            return Output.Picture(
                AccessUnit(
                    codec = codec, timestamp = packet.timestamp, ssrc = packet.ssrc, nalUnits = units.toList(),
                    isKeyframe = isKeyframe, isRefresh = isRefresh, wantsAcknowledgement = wantsAcknowledgement,
                ),
            )
        } finally {
            beginPicture(null)
        }
    }

    private fun beginPicture(newTimestamp: UInt?) {
        timestamp = newTimestamp
        units = ArrayList()
        fragment = null
        gathered = 0
        pictureSpoiled = false
        pictureFollowsGap = false
        picturePackets = 0
        framePacketCount = null
        isRefresh = false
        wantsAcknowledgement = false
    }

    /**
     * Adds one packet's payload to the picture. False if the payload is malformed, or the picture
     * would grow past its limits.
     */
    private fun take(payload: ByteArray): Boolean {
        if (gathered + payload.size > MAXIMUM_PICTURE_SIZE) return false
        gathered += payload.size
        val taken = when (codec) {
            MediaVideoCodec.HEVC -> takeHEVC(payload)
            MediaVideoCodec.H264 -> takeH264(payload)
        }
        return taken && units.size <= MAXIMUM_UNITS
    }

    private fun takeH264(payload: ByteArray): Boolean {
        if (payload.isEmpty()) return false
        when (H264NAL.type(payload[0])) {
            H264NAL.APPLE_SAMPLE_DESCRIPTION -> {
                if (fragment != null) return false
                val sets = H264NAL.parameterSets(payload) ?: return false
                units.addAll(sets)
                return true
            }
            H264NAL.AGGREGATION -> {
                if (fragment != null) return false
                var offset = 1
                while (offset < payload.size) {
                    if (offset + 2 > payload.size || units.size >= MAXIMUM_UNITS) return false
                    val size = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
                    offset += 2
                    if (size < 1 || offset + size > payload.size) return false
                    units += payload.copyOfRange(offset, offset + size)
                    offset += size
                }
                return true
            }
            H264NAL.FRAGMENTATION -> {
                if (payload.size < 3) return false
                val header = payload[1].toInt() and 0xFF
                val isStart = header and 0x80 != 0
                val isEnd = header and 0x40 != 0
                if (isStart) {
                    if (fragment != null) return false
                    // The original NAL header: the indicator's forbidden bit and importance, the fragment's type.
                    val unit = ByteArrayOutputStream(payload.size * 4)
                    unit.write((payload[0].toInt() and 0xe0) or (header and 0x1f))
                    fragment = unit
                }
                val unit = fragment ?: return false
                unit.write(payload, 2, payload.size - 2)
                if (isEnd) {
                    units += unit.toByteArray()
                    fragment = null
                }
                return true
            }
            in 1..23 -> {
                if (fragment != null) return false
                units += payload.copyOf()
                return true
            }
            else -> {
                // STAP-B, MTAP and FU-B carry decoding order numbers, which a Mac uses only in strips.
                return false
            }
        }
    }

    private fun takeHEVC(payload: ByteArray): Boolean {
        if (payload.size < 2) return false
        when (HEVCNAL.type(payload[0])) {
            HEVCNAL.AGGREGATION -> {
                if (fragment != null) return false
                var offset = 2
                while (offset < payload.size) {
                    if (offset + 2 > payload.size || units.size >= MAXIMUM_UNITS) return false
                    val size = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
                    offset += 2
                    if (size < 2 || offset + size > payload.size) return false
                    units += payload.copyOfRange(offset, offset + size)
                    offset += size
                }
                return true
            }
            HEVCNAL.FRAGMENTATION -> {
                if (payload.size < 4) return false
                val header = payload[2].toInt() and 0xFF
                val isStart = header and 0x80 != 0
                val isEnd = header and 0x40 != 0
                if (isStart) {
                    if (fragment != null) return false
                    // The original NAL header: this packet's, with the fragment's type put back.
                    val unit = ByteArrayOutputStream(payload.size * 4)
                    unit.write((payload[0].toInt() and 0x81) or ((header and 0x3f) shl 1))
                    unit.write(payload[1].toInt())
                    fragment = unit
                }
                val unit = fragment ?: return false
                unit.write(payload, 3, payload.size - 3)
                if (isEnd) {
                    units += unit.toByteArray()
                    fragment = null
                }
                return true
            }
            in HEVCNAL.PACI..63 -> return false
            else -> {
                if (fragment != null) return false
                units += payload.copyOf()
                return true
            }
        }
    }

    companion object {
        /** Total NAL bytes one picture may hold; a 4K intra picture at 60 Mbit/s is well under it. */
        internal const val MAXIMUM_PICTURE_SIZE = 32 shl 20

        /**
         * NAL units one picture may hold. A Mac's pictures have a handful (parameter sets, one or a
         * few slices); aggregation packets of two-byte units could otherwise make millions.
         */
        internal const val MAXIMUM_UNITS = 1024
    }
}
