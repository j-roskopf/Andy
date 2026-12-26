// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/MediaNegotiation.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. MediaOffer.Video takes the pixel-format bitmap (protobuf
// field 8 of the video settings) as a constructor parameter, still 63 by default. The offer blob is
// compressed with java.util.zip.Deflater, and the 0x1c message type is a local constant.
//
// The layout of the offers follows the description and MIT-licensed implementation in
// andrewtheguy/remotex (docs/apple-vnc-889.md, src/vnc_apple_media.rs), © 2026 Andrew Chen.
package dev.sebastiano.geppetto.ard.media

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.Deflater

/**
 * A minimal protocol-buffers writer: varint and length-delimited fields, which is all the media
 * offers use.
 */
internal class ProtobufWriter {
    private val output = ByteArrayOutputStream()

    val data: ByteArray get() = output.toByteArray()

    private fun varint(value: ULong) {
        var rest = value
        while (rest >= 0x80uL) {
            output.write((rest.toInt() and 0x7f) or 0x80)
            rest = rest shr 7
        }
        output.write(rest.toInt())
    }

    fun uint(field: Int, value: ULong) {
        varint(field.toULong() shl 3)
        varint(value)
    }

    fun bytes(field: Int, value: ByteArray) {
        varint((field.toULong() shl 3) or 2uL)
        varint(value.size.toULong())
        output.write(value)
    }

    fun string(field: Int, value: String) {
        bytes(field, value.toByteArray(Charsets.UTF_8))
    }

    fun message(field: Int, build: (ProtobufWriter) -> Unit) {
        val inner = ProtobufWriter()
        build(inner)
        bytes(field, inner.data)
    }
}

/**
 * Writes the one shape of binary property list the offers need: a flat dictionary of strings to
 * data, small integers and strings, in a given order.
 */
internal object BinaryPropertyList {
    sealed interface Value {
        class DataValue(val bytes: ByteArray) : Value

        class IntegerValue(val value: UByte) : Value

        class StringValue(val text: String) : Value
    }

    fun dictionary(entries: List<Pair<String, Value>>): ByteArray {
        check(entries.size < 15) { "the offer dictionary is small" }
        fun marker(output: ByteArrayOutputStream, kind: Int, count: Int) {
            if (count < 15) {
                output.write(kind or count)
            } else if (count < 256) {
                output.write(byteArrayOf((kind or 0x0f).toByte(), 0x10, count.toByte()))
            } else {
                output.write(byteArrayOf((kind or 0x0f).toByte(), 0x11, (count shr 8).toByte(), (count and 0xff).toByte()))
            }
        }

        val output = ByteArrayOutputStream()
        output.write("bplist00".toByteArray(Charsets.US_ASCII))
        val offsets = mutableListOf<Int>()
        val count = entries.size
        // Object 0 is the dictionary: key references 1...n, then value references n+1...2n.
        offsets += output.size()
        marker(output, kind = 0xd0, count = count)
        for (index in 0 until count) output.write(1 + index)
        for (index in 0 until count) output.write(1 + count + index)
        for ((key, _) in entries) {
            offsets += output.size()
            val utf8 = key.toByteArray(Charsets.UTF_8)
            marker(output, kind = 0x50, count = utf8.size)
            output.write(utf8)
        }
        for ((_, value) in entries) {
            offsets += output.size()
            when (value) {
                is Value.DataValue -> {
                    marker(output, kind = 0x40, count = value.bytes.size)
                    output.write(value.bytes)
                }
                is Value.IntegerValue -> output.write(byteArrayOf(0x10, value.value.toByte()))
                is Value.StringValue -> {
                    val utf8 = value.text.toByteArray(Charsets.UTF_8)
                    marker(output, kind = 0x50, count = utf8.size)
                    output.write(utf8)
                }
            }
        }
        val table = output.size()
        check(table <= 0xFFFF) { "offer exceeds two-byte offsets" }
        for (offset in offsets) {
            output.write(offset shr 8)
            output.write(offset and 0xff)
        }
        // Trailer: unused bytes, offset size 2, reference size 1, object count, root, table offset.
        output.write(byteArrayOf(0, 0, 0, 0, 0, 0, 2, 1))
        val writer = WireWriter(capacity = 24)
        writer.u64(offsets.size.toLong())
        writer.u64(0L)
        writer.u64(table.toLong())
        output.write(writer.data)
        return output.toByteArray()
    }
}

/** Compresses [data] as one complete zlib stream, as upstream's `Deflate.compress` does. */
private fun zlibCompress(data: ByteArray, level: Int): ByteArray {
    val deflater = Deflater(level)
    try {
        deflater.setInput(data)
        deflater.finish()
        val output = ByteArrayOutputStream(data.size / 2 + 64)
        val buffer = ByteArray(4096)
        while (!deflater.finished()) {
            val produced = deflater.deflate(buffer)
            output.write(buffer, 0, produced)
        }
        return output.toByteArray()
    } finally {
        deflater.end()
    }
}

/** The video codec a Mac is asked to send. */
enum class MediaVideoCodec(
    /** RTP payload type the Mac uses for it. */
    val payloadType: UByte,
) {
    /** HEVC Range Extensions, 8-bit 4:4:4. Offered alongside H.264; the Mac picks HEVC. */
    HEVC(100u),

    /** H.264 High, 8-bit 4:2:0. Offered alone, which is the only way to be sent it. */
    H264(123u),
    ;

    companion object {
        /** The codec an RTP payload type names, if it is one of these. */
        fun fromPayloadType(payloadType: UByte): MediaVideoCodec? = when (payloadType.toInt()) {
            100 -> HEVC
            123 -> H264
            else -> null
        }
    }
}

/** An SRTP master key as the offer carries it: 32 bytes of AES-256 key, then 14 bytes of salt. */
class MediaKey(bytes: ByteArray) {
    val bytes: ByteArray = bytes.copyOf()

    init {
        require(bytes.size == LENGTH) { "an SRTP master key is 46 bytes" }
    }

    override fun equals(other: Any?): Boolean = other is MediaKey && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "MediaKey(${bytes.size} bytes)"

    companion object {
        const val LENGTH = 46
    }
}

/** Keys for one leg of the media stream, one per direction. */
data class MediaLegKeys(
    /** Protects what the viewer sends: its RTCP reports. */
    val viewerToServer: MediaKey,
    /** Protects what the Mac sends: media and its own reports. */
    val serverToViewer: MediaKey,
)

/** The viewer's side of a media-stream negotiation: what it offers the Mac in message `0x1c`. */
data class MediaOffer(
    /** Identifies the session in every offer of it. */
    val sessionID: UUID,
    val flags: Flags,
    val audioSSRC: UInt,
    val audioKeys: MediaLegKeys,
    /** One per virtual display, in the Mac's order. */
    val videos: List<Video>,
    val bandwidthProfile: BandwidthProfile = BandwidthProfile.FULL,
) {
    init {
        require(videos.size in 1..2) { "one or two video legs" }
    }

    data class Video(
        /** The viewer's SSRC on this leg. The Mac only reads reports that lead with it. */
        val ssrc: UInt,
        val keys: MediaLegKeys,
        /** The display's size in backing pixels. */
        val width: UShort,
        val height: UShort,
        val codec: MediaVideoCodec,
        /** Pictures per frame: 1 for the whole display in one picture, 4 for Apple's four strips. */
        val tilesPerFrame: Int,
        /**
         * Offer HDR pictures as well as SDR ones. Apple's viewer does so for a leg whose port the
         * Mac marked HDR ([MediaReply.Ports.hdr]).
         */
        val offersHDR: Boolean = false,
        /**
         * Pixel formats the viewer accepts, as a bitmap. It is written as protobuf field 8 of the
         * video settings. The bits are:
         *
         * - `0x1` `'420f'` (4:2:0, full range)
         * - `0x2` `'420v'` (4:2:0, video range)
         * - `0x4` `'x420'`
         * - `0x8` `'444f'` (4:4:4, full range)
         * - `0x10` `'444v'` (4:4:4, video range)
         * - `0x20` `'xf44'`
         * - `0x40` `'v0a8'`
         * - `0x80` `'s4as'`
         *
         * The default, 63, is what Apple's viewer offers. A viewer whose decoder takes only 4:2:0
         * offers `0x1`; the Mac then encodes HEVC Main, 4:2:0, full range.
         */
        val pixelFormats: ULong = 63uL,
    )

    @JvmInline
    value class Flags(val rawValue: UInt) {
        operator fun plus(other: Flags): Flags = Flags(rawValue or other.rawValue)

        operator fun contains(other: Flags): Boolean = (rawValue and other.rawValue) == other.rawValue

        companion object {
            val NONE = Flags(0u)

            /** Configure the first video stream for 60 frames a second where the Mac's encoder allows. */
            val SIXTY_FRAMES_PER_SECOND = Flags(0x1u)

            /** The same for the second video stream. */
            val SIXTY_FRAMES_PER_SECOND_SECOND_STREAM = Flags(0x2u)

            /** Capture without the pointer, which the viewer then draws itself. */
            val OMIT_CURSOR = Flags(0x4u)
        }
    }

    /**
     * Which of the Mac's media configurations the pictures are negotiated under. AVConference
     * sets each one's bitrate range and rate control from it (`+negotiatorSettingsForMode:`).
     */
    enum class BandwidthProfile(val rawValue: UByte) {
        /** Negotiator mode 7, remote-desktop screen sharing: 20–60 Mbit/s. Apple's viewer's. */
        FULL(7u),

        /**
         * Negotiator mode 5, CoreDevice screen sharing: 0.33–6 Mbit/s, for paths that cannot
         * carry the full rate.
         */
        CONSTRAINED(5u),
    }

    private fun wrapped(mode: UByte, blob: ByteArray): ByteArray = BinaryPropertyList.dictionary(
        listOf(
            "avcMediaStreamOptionRemoteEndpointInfo" to BinaryPropertyList.Value.DataValue(remoteEndpointInfo),
            "avcMediaStreamNegotiatorMode" to BinaryPropertyList.Value.IntegerValue(mode),
            "avcMediaStreamNegotiatorMediaBlob" to BinaryPropertyList.Value.DataValue(zlibCompress(blob, level = -1)),
            "avcMediaStreamOptionCallID" to BinaryPropertyList.Value.StringValue(sessionID.toString().uppercase(Locale.ROOT)),
        ),
    )

    /** The complete `0x1c` message. */
    fun message(): ByteArray {
        val audio = wrapped(AUDIO_MODE, audioBlob(audioSSRC))
        val videoOffers = videos.map { wrapped(bandwidthProfile.rawValue, videoBlob(it)) }

        val writer = WireWriter(capacity = 0x80 + audio.size + videoOffers.sumOf { it.size + 92 })
        writer.u8(MEDIA_OFFER_MESSAGE_TYPE)
        writer.u8(0)
        writer.u16(0) // body length, filled in below
        writer.u16(3) // version
        writer.u32(flags.rawValue)
        writer.u16(audio.size)
        writer.u16(videoOffers[0].size)
        writer.u16(if (videoOffers.size > 1) videoOffers[1].size else 0)
        writer.u32(0)
        writer.u64(sessionID.mostSignificantBits)
        writer.u64(sessionID.leastSignificantBits)
        writer.bytes(audioKeys.viewerToServer.bytes)
        writer.bytes(audioKeys.serverToViewer.bytes)
        check(writer.count == 0x80)
        writer.bytes(audio)
        for ((video, offer) in videos.zip(videoOffers)) {
            writer.bytes(video.keys.viewerToServer.bytes)
            writer.bytes(video.keys.serverToViewer.bytes)
            writer.bytes(offer)
        }
        val message = writer.data
        val bodyLength = message.size - 4
        check(bodyLength <= 0xFFFF) { "media offer exceeds its length field" }
        message[2] = (bodyLength shr 8).toByte()
        message[3] = (bodyLength and 0xff).toByte()
        return message
    }

    companion object {
        /** `ClientMessageType.mediaOffer` upstream. */
        private const val MEDIA_OFFER_MESSAGE_TYPE = 0x1c

        // Constants captured from Apple's viewer

        private val AUDIO_MODE: UByte = 8u
        private const val LIBRARY_NAME = "Viceroy 1.7.0"
        private const val AUDIO_FIELD_13: ULong = 17_169_649_764_059_066_368uL
        private const val VIDEO_FIELD_13: ULong = 17_169_649_764_516_085_760uL

        /** The viewer's model and builds, as Apple's client reports them. */
        private val remoteEndpointInfo: ByteArray = ProtobufWriter().run {
            uint(1, 0uL)
            uint(2, 1uL)
            string(3, "VirtualMac2,1")
            string(4, "2215.5.1")
            string(5, "25G83")
            data
        }

        private data class CodecEntry(val first: ULong, val second: ULong, val third: ULong?)

        /**
         * Audio codecs and, with a first field of zero, bitrate ceilings in bits per second. The third
         * field says which connections an entry applies to; Screen Sharing's is the 60 Mbit/s one.
         */
        private val codecEntries: List<CodecEntry> = listOf(
            CodecEntry(1uL, 299uL, null),
            CodecEntry(4074uL, 0uL, 16_384uL),
            CodecEntry(0uL, 75_000_000uL, 524_288uL),
            CodecEntry(0uL, 20_000_000uL, 98_304uL),
            CodecEntry(0uL, 40_000_000uL, 12_288uL),
            CodecEntry(0uL, 60_000_000uL, 262_144uL),
            CodecEntry(16uL, 4100uL, null),
            CodecEntry(0uL, 100_000_000uL, 1_048_576uL),
            CodecEntry(4uL, 6500uL, null),
            CodecEntry(0uL, 6_000_000uL, 131_072uL),
        )

        private fun tail(blob: ProtobufWriter, entries: List<CodecEntry>, field13: ULong) {
            blob.string(6, LIBRARY_NAME)
            blob.uint(8, 0uL)
            for (entry in entries) {
                blob.message(9) { message ->
                    message.uint(1, entry.first)
                    message.uint(2, entry.second)
                    entry.third?.let { message.uint(3, it) }
                }
            }
            blob.uint(13, field13)
            blob.uint(14, 2uL)
            blob.uint(16, 0uL)
        }

        internal fun audioBlob(ssrc: UInt): ByteArray {
            val blob = ProtobufWriter()
            blob.uint(1, 1uL)
            blob.uint(2, 1uL)
            blob.message(3) { stream ->
                stream.uint(1, ssrc.toULong())
                stream.uint(2, 0uL)
                stream.uint(3, 0uL)
                // The RTP payload types the viewer takes, one bit each; 0x1000 is AAC-ELD's 101.
                stream.uint(4, 0x5E7FuL)
                stream.uint(5, 0uL)
                stream.uint(6, 0uL)
            }
            tail(blob, codecEntries, AUDIO_FIELD_13)
            return blob.data
        }

        internal fun videoBlob(video: Video): ByteArray {
            fun codec(stream: ProtobufWriter, id: ULong, levels: List<ULong>, features: String, field4: ULong) {
                stream.message(3) { codec ->
                    codec.uint(1, id)
                    for (level in levels) {
                        codec.message(2) { entry ->
                            entry.uint(1, 1uL)
                            entry.uint(2, level)
                            entry.uint(3, 50_115uL)
                            entry.uint(4, 0uL)
                        }
                    }
                    codec.string(3, features)
                    codec.uint(4, field4)
                }
            }
            val blob = ProtobufWriter()
            blob.uint(1, 1uL)
            blob.uint(2, 1uL)
            blob.message(5) { stream ->
                stream.uint(1, video.ssrc.toULong())
                stream.uint(2, 0uL)
                codec(
                    stream, id = 123uL, levels = listOf(1uL, 2uL, 1uL, 2uL),
                    features = "FLS;MS:-1;LF:-1;LTR;CABAC;POS:0;EOD:1;HTS:2;RR:3;AR:4/3,5/8;XR:4/3,5/8;", field4 = 1uL,
                )
                if (video.codec == MediaVideoCodec.HEVC) {
                    codec(
                        stream, id = 100uL, levels = listOf(1uL, 2uL),
                        features = "FLS;LF:-1;POS:5;EOD:1;HTS:2;RR:3;POSE:4;AR:4/3,5/8;XR:4/3,5/8;", field4 = 14uL,
                    )
                }
                stream.uint(4, video.width.toULong())
                stream.uint(5, video.height.toULong())
                stream.uint(6, video.tilesPerFrame.toULong())
                stream.uint(7, 1uL)
                stream.uint(8, video.pixelFormats)
                // The HDR modes the viewer takes, a bit for each: mode 0 is SDR; Apple's viewer adds
                // mode 3 for an HDR display.
                stream.uint(9, if (video.offersHDR) 0b1001uL else 0b1uL)
                stream.uint(12, 1uL)
            }
            // The same entries with the 40 Mbit/s one moved to the front, as Apple's viewer orders them.
            val entries = codecEntries.toMutableList()
            entries.add(0, entries.removeAt(4))
            tail(blob, entries, VIDEO_FIELD_13)
            return blob.data
        }
    }
}

/** What a Mac says about the media stream, carried in rectangles of the media-stream encoding. */
sealed interface MediaReply {
    /**
     * The Mac is ready for an offer. Media will come from these ports on the Mac to the same port
     * numbers on the viewer. [hdr] has an entry for each picture port, in order: whether the Mac
     * marked it HDR.
     */
    data class Ports(val audio: UShort, val video: UShort, val secondVideo: UShort?, val hdr: List<Boolean>) : MediaReply

    /** The Mac accepted the offer; the stream starts. */
    data class Answer(val videoLegs: Int) : MediaReply

    /** The Mac could not start the stream. */
    data class Failure(val failure: MediaFailure) : MediaReply

    data class Unknown(val type: UShort) : MediaReply

    companion object {
        fun parse(body: ByteArray): MediaReply {
            val reader = WireReader(body)
            if (reader.remaining < 8) throw WireException.Malformed("media-stream reply of ${reader.remaining} bytes")
            val type = reader.u16()
            reader.skip(6) // version and flags
            when (type.toInt()) {
                1 -> {
                    if (reader.remaining < 28) throw WireException.Malformed("media-stream port message of ${body.size} bytes")
                    // Bit 0 of each port's flags word marks it as in use. Every Mac seen sets it for sound and
                    // the first picture; what clearing it would mean is unknown, so those two ports are taken
                    // as named and the session's own checks decide whether they can be used. Bit 1 of a
                    // picture port's word marks its display HDR: Apple's viewer then offers HDR pictures.
                    val audioPort = reader.u16()
                    reader.skip(4)
                    val videoPort = reader.u16()
                    val videoFlags = reader.u32()
                    val secondPort = reader.u16()
                    val secondFlags = reader.u32()
                    val hasSecond = secondFlags and 1u != 0u
                    val hdr = mutableListOf(videoFlags and 2u != 0u)
                    if (hasSecond) hdr += secondFlags and 2u != 0u
                    return Ports(audioPort, videoPort, if (hasSecond) secondPort else null, hdr)
                }
                2 -> {
                    if (reader.remaining < 10) throw WireException.Malformed("media-stream answer of ${body.size} bytes")
                    val audio = reader.u16().toInt()
                    val video = reader.u16().toInt()
                    val second = reader.u16().toInt()
                    reader.skip(4)
                    // Bytes after the three parts may be a field a later macOS adds; they are not read.
                    if (reader.remaining < audio + video + second) {
                        throw WireException.Malformed("media-stream answer lengths do not describe its ${body.size} bytes")
                    }
                    return Answer(videoLegs = if (second == 0) 1 else 2)
                }
                3 -> {
                    if (reader.remaining < 8) throw WireException.Malformed("media-stream error of ${body.size} bytes")
                    val kind = reader.u32()
                    val subCode = reader.u32()
                    if (kind == 1u && subCode == 1u) return Failure(MediaFailure.HeldByAnotherViewer)
                    if (kind == 2u) return Failure(MediaFailure.NoConfiguration)
                    return Failure(MediaFailure.Other(kind, subCode))
                }
                else -> return Unknown(type)
            }
        }
    }
}

sealed interface MediaFailure {
    /** Another viewer already holds this Mac's media stream. A Mac gives it to one viewer at a time. */
    data object HeldByAnotherViewer : MediaFailure

    /**
     * The Mac could not set up its stream: it could use nothing in the offer, or another program held
     * its sound or picture port. The Mac does not say which.
     */
    data object NoConfiguration : MediaFailure

    data class Other(val kind: UInt, val subCode: UInt) : MediaFailure
}
