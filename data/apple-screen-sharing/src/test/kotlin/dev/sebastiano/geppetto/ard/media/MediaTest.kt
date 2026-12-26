// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/MediaTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The offers are opened with a small binary property-list
// reader written for this test instead of Foundation's PropertyListSerialization, and inflated with
// java.util.zip.Inflater. Random tests use kotlin.random.Random with the same seeds as upstream's
// SeededGenerator, so they draw different numbers. Times come from a TestTimeSource.
package dev.sebastiano.geppetto.ard.media

import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.testing.toHex
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.util.UUID
import java.util.zip.Inflater
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private class ProtobufField(val field: ULong, val value: ULong?, val bytes: ByteArray?)

/** Reads the varint and length-delimited fields of a protobuf message, for checking what we build. */
private fun protobufFields(data: ByteArray): List<ProtobufField> {
    val fields = mutableListOf<ProtobufField>()
    var index = 0
    fun varint(): ULong {
        var value = 0uL
        var shift = 0
        while (index < data.size) {
            val byte = data[index].toInt() and 0xFF
            index += 1
            value = value or ((byte and 0x7f).toULong() shl shift)
            if (byte and 0x80 == 0) break
            shift += 7
        }
        return value
    }
    while (index < data.size) {
        val key = varint()
        if (key and 7uL == 0uL) {
            fields += ProtobufField(key shr 3, varint(), null)
        } else {
            val length = varint().toInt()
            fields += ProtobufField(key shr 3, null, data.copyOfRange(index, index + length))
            index += length
        }
    }
    return fields
}

/**
 * Reads a binary property list whose root is a dictionary of strings to data, integers and
 * strings. It stands in for Foundation's reader, so it follows the format's description rather
 * than our writer: sizes from the trailer, extended counts, and offsets of any width.
 */
private fun readPropertyList(data: ByteArray): Map<String, Any> {
    assertEquals("bplist00", String(data, 0, 8, Charsets.US_ASCII))
    val trailer = data.size - 32
    val offsetSize = data[trailer + 6].toInt()
    val referenceSize = data[trailer + 7].toInt()
    val reader = WireReader(data, from = trailer + 8)
    val objectCount = reader.u64().toInt()
    val root = reader.u64().toInt()
    val table = reader.u64().toInt()
    fun sized(at: Int, size: Int): Int {
        var value = 0
        for (index in 0 until size) value = (value shl 8) or (data[at + index].toInt() and 0xFF)
        return value
    }
    fun offset(reference: Int): Int {
        assertTrue(reference < objectCount)
        return sized(table + reference * offsetSize, offsetSize)
    }
    /** The count in a marker's low nibble, or the integer after it; and where the content starts. */
    fun countAndStart(at: Int): Pair<Int, Int> {
        val low = data[at].toInt() and 0x0f
        if (low < 15) return low to at + 1
        val marker = data[at + 1].toInt() and 0xFF
        assertEquals(0x10, marker and 0xf0)
        val size = 1 shl (marker and 0x0f)
        return sized(at + 2, size) to at + 2 + size
    }
    fun objectAt(reference: Int): Any {
        val at = offset(reference)
        val marker = data[at].toInt() and 0xFF
        return when (marker and 0xf0) {
            0x10 -> sized(at + 1, 1 shl (marker and 0x0f))
            0x40 -> countAndStart(at).let { (count, start) -> data.copyOfRange(start, start + count) }
            0x50 -> countAndStart(at).let { (count, start) -> String(data, start, count, Charsets.US_ASCII) }
            0xd0 -> {
                val (count, start) = countAndStart(at)
                (0 until count).associate { index ->
                    val key = objectAt(sized(start + index * referenceSize, referenceSize)) as String
                    key to objectAt(sized(start + (count + index) * referenceSize, referenceSize))
                }
            }
            else -> error("unexpected marker ${"%02x".format(marker)}")
        }
    }
    @Suppress("UNCHECKED_CAST")
    return objectAt(root) as Map<String, Any>
}

private fun inflate(data: ByteArray, limit: Int): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(data)
        val output = ByteArray(limit)
        val count = inflater.inflate(output)
        assertTrue(inflater.finished(), "the blob is one complete zlib stream")
        return output.copyOf(count)
    } finally {
        inflater.end()
    }
}

private fun key(seed: Int): MediaKey = MediaKey(ByteArray(46) { (seed + it).toByte() })

private val sampleOffer = MediaOffer(
    sessionID = UUID.fromString("00112233-4455-6677-8899-AABBCCDDEEFF"),
    flags = MediaOffer.Flags.SIXTY_FRAMES_PER_SECOND + MediaOffer.Flags.OMIT_CURSOR,
    audioSSRC = 0x1111_2222u,
    audioKeys = MediaLegKeys(viewerToServer = key(1), serverToViewer = key(60)),
    videos = listOf(
        MediaOffer.Video(
            ssrc = 0x3333_4444u, keys = MediaLegKeys(viewerToServer = key(120), serverToViewer = key(180)),
            width = 2880u, height = 1800u, codec = MediaVideoCodec.HEVC, tilesPerFrame = 1,
        ),
    ),
)

class MediaOfferTest {
    private class VideoPart(val keys: Pair<ByteArray, ByteArray>, val offer: ByteArray)

    private class Parts(
        val flags: UInt,
        val session: ByteArray,
        val audioKeys: Pair<ByteArray, ByteArray>,
        val audioOffer: ByteArray,
        val videos: List<VideoPart>,
    )

    /** Splits a `0x1c` message into its header fields and offers. */
    private fun dissect(message: ByteArray): Parts {
        val reader = WireReader(message)
        assertEquals(0x1cu, reader.u8())
        assertEquals(0u, reader.u8())
        assertEquals(message.size - 4, reader.u16().toInt())
        assertEquals(3u, reader.u16())
        val flags = reader.u32()
        val audioLength = reader.u16().toInt()
        val videoLengths = listOf(reader.u16().toInt(), reader.u16().toInt())
        assertEquals(0u, reader.u32())
        val session = reader.take(16)
        val audioKeys = reader.take(46) to reader.take(46)
        assertEquals(0x80, reader.offset)
        val audioOffer = reader.take(audioLength)
        val videos = mutableListOf<VideoPart>()
        for (length in videoLengths) {
            if (length == 0) continue
            videos += VideoPart(reader.take(46) to reader.take(46), reader.take(length))
        }
        assertTrue(reader.isAtEnd)
        return Parts(flags, session, audioKeys, audioOffer, videos)
    }

    private class Opened(val mode: Int, val callID: String, val endpoint: ByteArray, val blob: ByteArray)

    /** Opens an offer with a property-list reader that follows the format, not our writer. */
    private fun open(offer: ByteArray): Opened {
        val dictionary = readPropertyList(offer)
        assertEquals(
            setOf(
                "avcMediaStreamOptionRemoteEndpointInfo", "avcMediaStreamNegotiatorMode",
                "avcMediaStreamNegotiatorMediaBlob", "avcMediaStreamOptionCallID",
            ),
            dictionary.keys,
        )
        val compressed = dictionary["avcMediaStreamNegotiatorMediaBlob"] as ByteArray
        return Opened(
            dictionary["avcMediaStreamNegotiatorMode"] as Int,
            dictionary["avcMediaStreamOptionCallID"] as String,
            dictionary["avcMediaStreamOptionRemoteEndpointInfo"] as ByteArray,
            inflate(compressed, limit = 1 shl 16),
        )
    }

    private fun ByteArray.utf8Hex(): String = toHex()

    @Test fun messageHeaderAndKeysAreWhereTheMacReadsThem() {
        val parts = dissect(sampleOffer.message())
        assertEquals(0x5u, parts.flags)
        assertContentEquals(hex("00112233445566778899aabbccddeeff"), parts.session)
        assertContentEquals(key(1).bytes, parts.audioKeys.first)
        assertContentEquals(key(60).bytes, parts.audioKeys.second)
        assertEquals(1, parts.videos.size)
        assertContentEquals(key(120).bytes, parts.videos[0].keys.first)
        assertContentEquals(key(180).bytes, parts.videos[0].keys.second)
    }

    @Test fun offersAreValidPropertyListsWithTheSessionCallID() {
        val parts = dissect(sampleOffer.message())
        val audio = open(parts.audioOffer)
        val video = open(parts.videos[0].offer)
        assertEquals(8, audio.mode)
        assertEquals(7, video.mode)
        assertEquals("00112233-4455-6677-8899-AABBCCDDEEFF", audio.callID)
        assertEquals(audio.callID, video.callID)
        assertEquals(
            "080010011a0d" + "VirtualMac2,1".toByteArray().utf8Hex() + "2208" + "2215.5.1".toByteArray().utf8Hex() +
                "2a05" + "25G83".toByteArray().utf8Hex(),
            audio.endpoint.toHex(),
        )
    }

    @Test fun audioBlobNamesTheViewerSSRCAndAcceptedPayloads() {
        val blob = open(dissect(sampleOffer.message()).audioOffer).blob
        val fields = protobufFields(blob)
        assertEquals(listOf<ULong?>(1uL, 1uL), fields.take(2).map { it.value })
        val stream = protobufFields(assertNotNull(fields.first { it.field == 3uL }.bytes))
        assertEquals(listOf(1uL, 2uL, 3uL, 4uL, 5uL, 6uL), stream.map { it.field })
        assertEquals(0x1111_2222uL, stream[0].value)
        assertEquals(0x5E7FuL, stream[3].value)
        assertContentEquals("Viceroy 1.7.0".toByteArray(), fields.first { it.field == 6uL }.bytes)
        assertEquals(10, fields.count { it.field == 9uL })
        assertEquals(17_169_649_764_059_066_368uL, fields.first { it.field == 13uL }.value)
        assertEquals(listOf(14uL, 16uL), fields.takeLast(2).map { it.field })
    }

    @Test fun videoBlobCarriesSizeTilesAndBothCodecs() {
        val blob = open(dissect(sampleOffer.message()).videos[0].offer).blob
        val fields = protobufFields(blob)
        val stream = protobufFields(assertNotNull(fields.first { it.field == 5uL }.bytes))
        assertEquals(0x3333_4444uL, stream.first { it.field == 1uL }.value)
        assertEquals(2880uL, stream.first { it.field == 4uL }.value)
        assertEquals(1800uL, stream.first { it.field == 5uL }.value)
        assertEquals(1uL, stream.first { it.field == 6uL }.value)
        val codecs = stream.filter { it.field == 3uL }.mapNotNull { it.bytes }.map(::protobufFields)
        assertEquals(listOf<ULong?>(123uL, 100uL), codecs.map { it.firstOrNull()?.value })
        assertTrue(String(assertNotNull(codecs[1].first { it.field == 3uL }.bytes)).startsWith("FLS;LF:-1;POS:5;"))
        // The 60 Mbit/s entry is the stream's ceiling; without it the Mac's encoder gets a rate of zero.
        val entries = fields.filter { it.field == 9uL }.mapNotNull { it.bytes }.map(::protobufFields)
        assertEquals(10, entries.size)
        assertEquals(listOf<ULong?>(0uL, 40_000_000uL, 12_288uL), entries[0].map { it.value })
        assertTrue(entries.any { entry -> entry.map { it.value } == listOf<ULong?>(0uL, 60_000_000uL, 262_144uL) })
        assertEquals(17_169_649_764_516_085_760uL, fields.first { it.field == 13uL }.value)
    }

    @Test fun videoBlobOffersHDRModesOnlyWhenAsked() {
        fun hdrModes(offer: MediaOffer, leg: Int = 0): ULong? {
            val blob = open(dissect(offer.message()).videos[leg].offer).blob
            val stream = protobufFields(assertNotNull(protobufFields(blob).first { it.field == 5uL }.bytes))
            return stream.firstOrNull { it.field == 9uL }?.value
        }
        assertEquals(1uL, hdrModes(sampleOffer))
        val offer = sampleOffer.copy(videos = listOf(sampleOffer.videos[0].copy(offersHDR = true)))
        assertEquals(9uL, hdrModes(offer))
    }

    /** Not upstream: the pixel-format bitmap is field 8 of the video settings, 63 unless set. */
    @Test fun videoBlobCarriesThePixelFormats() {
        fun pixelFormats(offer: MediaOffer): ULong? {
            val blob = open(dissect(offer.message()).videos[0].offer).blob
            val stream = protobufFields(assertNotNull(protobufFields(blob).first { it.field == 5uL }.bytes))
            return stream.firstOrNull { it.field == 8uL }?.value
        }
        assertEquals(63uL, pixelFormats(sampleOffer))
        val only420f = sampleOffer.copy(videos = listOf(sampleOffer.videos[0].copy(pixelFormats = 0x1uL)))
        assertEquals(0x1uL, pixelFormats(only420f))
    }

    @Test fun h264AloneAndTwoDisplays() {
        val offer = sampleOffer.copy(
            videos = listOf(
                sampleOffer.videos[0].copy(codec = MediaVideoCodec.H264),
                MediaOffer.Video(
                    ssrc = 9u, keys = MediaLegKeys(viewerToServer = key(7), serverToViewer = key(8)),
                    width = 1920u, height = 1080u, codec = MediaVideoCodec.H264, tilesPerFrame = 4,
                ),
            ),
            flags = sampleOffer.flags + MediaOffer.Flags.SIXTY_FRAMES_PER_SECOND_SECOND_STREAM,
        )
        val parts = dissect(offer.message())
        assertEquals(0x7u, parts.flags)
        assertEquals(2, parts.videos.size)
        assertContentEquals(key(7).bytes, parts.videos[1].keys.first)
        for ((index, video) in parts.videos.withIndex()) {
            val stream = protobufFields(assertNotNull(protobufFields(open(video.offer).blob).first { it.field == 5uL }.bytes))
            assertEquals(1, stream.count { it.field == 3uL }, "only H.264 is offered")
            assertEquals(if (index == 0) 1uL else 4uL, stream.first { it.field == 6uL }.value)
        }
    }

    @Test fun isDeterministic() {
        assertContentEquals(sampleOffer.message(), sampleOffer.message())
    }
}

class MediaReplyTest {
    @Test fun portsMessage() {
        // Type 1, version, flags; audio 5900 on; video 5901 on; second video off; ten reserved bytes.
        val body = hex("0001 0001 00000000  170c 00000001  170d 00000001  170e 00000000  00000000000000000000")
        assertEquals(36, body.size)
        assertEquals(MediaReply.Ports(audio = 5900u, video = 5901u, secondVideo = null, hdr = listOf(false)), MediaReply.parse(body))
        val two = hex("0001 0001 00000000  170c 00000001  170d 00000001  170e 00000001  00000000000000000000")
        assertEquals(MediaReply.Ports(audio = 5900u, video = 5901u, secondVideo = 5902u, hdr = listOf(false, false)), MediaReply.parse(two))
        val disabled = hex("0001 0001 00000000  170c 00000001  170d 00000000  170e 00000000  00000000000000000000")
        // A port without its in-use bit is still named; whether it can be used is the session's call.
        assertEquals(MediaReply.Ports(audio = 5900u, video = 5901u, secondVideo = null, hdr = listOf(false)), MediaReply.parse(disabled))
    }

    @Test fun portsMessageMarksHDRDisplays() {
        val first = hex("0001 0001 00000000  170c 00000001  170d 00000003  170e 00000001  00000000000000000000")
        assertEquals(MediaReply.Ports(audio = 5900u, video = 5901u, secondVideo = 5902u, hdr = listOf(true, false)), MediaReply.parse(first))
        val second = hex("0001 0001 00000000  170c 00000001  170d 00000001  170e 00000003  00000000000000000000")
        assertEquals(MediaReply.Ports(audio = 5900u, video = 5901u, secondVideo = 5902u, hdr = listOf(false, true)), MediaReply.parse(second))
        // The audio port's bit 1 says nothing about pictures.
        val audio = hex("0001 0001 00000000  170c 00000003  170d 00000001  170e 00000000  00000000000000000000")
        assertEquals(MediaReply.Ports(audio = 5900u, video = 5901u, secondVideo = null, hdr = listOf(false)), MediaReply.parse(audio))
    }

    @Test fun answerLengthsMustDescribeTheBody() {
        val one = hex("0002 0001 00000000  0003 0002 0000 00000000") + ByteArray(5)
        assertEquals(MediaReply.Answer(videoLegs = 1), MediaReply.parse(one))
        val two = hex("0002 0001 00000000  0001 0001 0001 00000000") + ByteArray(3)
        assertEquals(MediaReply.Answer(videoLegs = 2), MediaReply.parse(two))
        // Bytes beyond the parts may be a field a later macOS adds.
        assertEquals(MediaReply.Answer(videoLegs = 1), MediaReply.parse(one + byteArrayOf(0)))
        assertFailsWith<WireException> { MediaReply.parse(one.copyOf(one.size - 1)) }
    }

    @Test fun failures() {
        assertEquals(MediaReply.Failure(MediaFailure.HeldByAnotherViewer), MediaReply.parse(hex("0003 0001 00000000 00000001 00000001")))
        assertEquals(MediaReply.Failure(MediaFailure.NoConfiguration), MediaReply.parse(hex("0003 0001 00000000 00000002 00000000")))
        assertEquals(MediaReply.Failure(MediaFailure.Other(kind = 9u, subCode = 4u)), MediaReply.parse(hex("0003 0001 00000000 00000009 00000004")))
        assertEquals(MediaReply.Unknown(type = 99u), MediaReply.parse(hex("0063 0001 00000000")))
        assertFailsWith<WireException> { MediaReply.parse(hex("0001 00")) }
    }
}

private fun rtp(
    sequence: Int,
    timestamp: UInt,
    marker: Boolean = false,
    ssrc: UInt = 77u,
    extensionProfile: Int? = null,
    framePackets: Int = 3,
    payload: ByteArray,
): RTPPacket {
    val writer = WireWriter()
    writer.u8(if (extensionProfile == null) 0x80 else 0x90)
    writer.u8((if (marker) 0x80 else 0) or 100)
    writer.u16(sequence and 0xFFFF)
    writer.u32(timestamp)
    writer.u32(ssrc)
    if (extensionProfile != null) {
        writer.u16(extensionProfile)
        writer.u16(1)
        writer.u16(framePackets)
        writer.u16(1)
    }
    writer.bytes(payload)
    return RTPPacket.parse(writer.data)
}

private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** A two-byte HEVC NAL header of the given type, then `size` bytes of body. */
private fun nal(type: Int, size: Int = 6, fill: Int = 0xAA): ByteArray =
    bytesOf(type shl 1, 0x01) + ByteArray(size) { fill.toByte() }

private fun aggregation(units: List<ByteArray>): ByteArray {
    var payload = bytesOf(48 shl 1, 0x01)
    for (unit in units) {
        payload += bytesOf(unit.size shr 8, unit.size and 0xff)
        payload += unit
    }
    return payload
}

/** Splits a NAL unit into fragmentation units of `size` body bytes. */
private fun fragments(unit: ByteArray, size: Int): List<ByteArray> {
    val type = (unit[0].toInt() shr 1) and 0x3f
    val body = unit.copyOfRange(2, unit.size)
    val result = mutableListOf<ByteArray>()
    var offset = 0
    while (offset < body.size) {
        val end = minOf(body.size, offset + size)
        var header = type
        if (offset == 0) header = header or 0x80
        if (end == body.size) header = header or 0x40
        result += bytesOf((unit[0].toInt() and 0x81) or (49 shl 1), unit[1].toInt(), header) + body.copyOfRange(offset, end)
        offset = end
    }
    return result
}

class RTPTest {
    @Test fun parsesHeaderExtensionAndFlags() {
        val plain = rtp(sequence = 9, timestamp = 1234u, marker = true, payload = bytesOf(1, 2, 3))
        assertEquals(100u, plain.payloadType)
        assertTrue(plain.marker)
        assertEquals(9u, plain.sequence)
        assertEquals(1234u, plain.timestamp)
        assertEquals(77u, plain.ssrc)
        assertContentEquals(bytesOf(1, 2, 3), plain.payload)
        assertFalse(plain.isRefresh)
        assertFalse(plain.wantsAcknowledgement)

        val familiar = rtp(sequence = 1, timestamp = 1u, extensionProfile = 0x9301, framePackets = 250, payload = bytesOf(9))
        assertContentEquals(bytesOf(9), familiar.payload)
        assertEquals(MediaControlInfo(profile = 0x9301u, framePacketCount = 250u, frameSequence = 1u), familiar.mediaControl)
        assertEquals(2u, familiar.mediaControl?.version)
        assertEquals(0x13u, familiar.mediaControl?.cameraStatus)
        assertEquals(true, familiar.mediaControl?.isFamiliar)
        assertTrue(rtp(sequence = 1, timestamp = 1u, extensionProfile = 0x9311, payload = bytesOf(9)).wantsAcknowledgement)
        assertTrue(rtp(sequence = 1, timestamp = 1u, extensionProfile = 0x9331, payload = bytesOf(9)).isRefresh)
        // The other long-term-reference bits, or another camera status, do not hide the flags.
        assertTrue(rtp(sequence = 1, timestamp = 1u, extensionProfile = 0x9351, payload = bytesOf(9)).wantsAcknowledgement)
        val otherCamera = rtp(sequence = 1, timestamp = 1u, extensionProfile = 0x9721, payload = bytesOf(9))
        assertTrue(otherCamera.isRefresh)
        assertEquals(false, otherCamera.mediaControl?.isFamiliar)
        // Some other extension profile is skipped without being read as the Mac's.
        val other = rtp(sequence = 1, timestamp = 1u, extensionProfile = 0xBEDE, payload = bytesOf(9))
        assertFalse(other.isRefresh)
        assertNull(other.mediaControl)
    }

    @Test fun readsTheLongTermReferenceTimestampBeforeTheFrameWord() {
        // Flags 0x03: a little-endian timestamp word, then the packet count and picture number.
        val packet = RTPPacket.parse(hex("9064 0001 00000001 00000002 9313 0002 78563412 00fa 0007 aa"))
        assertEquals(
            MediaControlInfo(profile = 0x9313u, longTermReferenceTimestamp = 0x1234_5678u, framePacketCount = 250u, frameSequence = 7u),
            packet.mediaControl,
        )
        assertTrue(packet.wantsAcknowledgement)
        assertContentEquals(bytesOf(0xaa), packet.payload)
        // Flags that promise words the extension does not hold are not trusted.
        assertNull(RTPPacket.parse(hex("9064 0001 00000001 00000002 9303 0001 78563412 aa")).mediaControl)
    }

    @Test fun rejectsMalformedPackets() {
        assertFailsWith<WireException> { RTPPacket.parse(ByteArray(5)) }
        val notVersion2 = assertFailsWith<WireException.Malformed> { RTPPacket.parse(bytesOf(0x40) + ByteArray(15)) }
        assertEquals("not RTP version 2", notVersion2.reason)
        // Extension claims more words than the packet holds.
        assertFailsWith<WireException> { RTPPacket.parse(hex("9064 0001 00000001 00000002 9301 00ff 00")) }
        // Padding longer than the payload.
        assertFailsWith<WireException> { RTPPacket.parse(hex("a064 0001 00000001 00000002 0109")) }
    }

    @Test fun stripsPadding() {
        val packet = RTPPacket.parse(hex("a064 0001 00000001 00000002 aabb 000003"))
        assertContentEquals(bytesOf(0xaa, 0xbb), packet.payload)
    }

    @Test fun classifiesDatagrams() {
        assertEquals(MediaPacketKind.RTCP, MediaPacketKind.classify(hex("80c9 0001 00000001")))
        assertEquals(MediaPacketKind.RTCP, MediaPacketKind.classify(hex("80c8 0006 00000001")))
        assertEquals(MediaPacketKind.RTP, MediaPacketKind.classify(hex("8064 0001 00000001")))
        assertEquals(MediaPacketKind.RTP, MediaPacketKind.classify(hex("80e4 0001 00000001")))
        assertEquals(MediaPacketKind.RTCP, MediaPacketKind.classify(hex("80c0 0001 00000001")))
        assertEquals(MediaPacketKind.RTCP, MediaPacketKind.classify(hex("80df 0001 00000001")))
        assertEquals(MediaPacketKind.RTP, MediaPacketKind.classify(hex("80e0 0001 00000001")))
        assertEquals(MediaPacketKind.NEITHER, MediaPacketKind.classify(hex("0064 0001 00000001")))
        assertEquals(MediaPacketKind.NEITHER, MediaPacketKind.classify(bytesOf(0x80)))
    }

    @Test fun readsTheClaimedSSRCWithoutDecrypting() {
        assertEquals(0x0A0B_0C0Du, MediaPacketKind.claimedSSRC(hex("8064 0001 00000001 0a0b0c0d ffff")))
        assertEquals(0x0A0B_0C0Du, MediaPacketKind.claimedSSRC(hex("80c8 0006 0a0b0c0d 00000000")))
        assertNull(MediaPacketKind.claimedSSRC(hex("8064 0001 00000001")))
    }

    @Test fun rtcpMessagesMatchTheLayoutsAMacAccepts() {
        assertEquals("80c9000101020304", RTCPMessage.receiverReport(ssrc = 0x0102_0304u).toHex())
        assertEquals("81ca0002" + "01020304" + "01000000", RTCPMessage.sourceDescription(ssrc = 0x0102_0304u).toHex())
        assertEquals(
            "80cc0003" + "01020304" + "00000005" + "aabbccdd",
            RTCPMessage.acknowledgement(ssrc = 0x0102_0304u, picture = 0xAABB_CCDDu).toHex(),
        )
        assertEquals("81ce0002" + "00000001" + "00000002", RTCPMessage.pictureLoss(ssrc = 1u, mediaSSRC = 2u).toHex())
        assertEquals(
            "82ce0003" + "00000001" + "00000002" + "0b400708",
            RTCPMessage.refreshRequest(ssrc = 1u, mediaSSRC = 2u, width = 2880u, height = 1800u).toHex(),
        )
        assertEquals(0xCAFEu, RTCPMessage.leading(RTCPMessage.pictureLoss(ssrc = 0xCAFEu, mediaSSRC = 2u))?.ssrc)
        assertEquals(200u.toUByte(), RTCPMessage.leading(hex("80c8 0006 0a0b0c0d"))?.type)
        assertNull(RTCPMessage.leading(bytesOf(1, 2, 3)))
    }
}

private fun ByteArray.slice(from: Int, to: Int): ByteArray = copyOfRange(from, to)

class RateFeedbackTest {
    private val epoch: ComparableTimeMark = TestTimeSource().markNow()

    @Test fun noReportBeforeAPicturePacket() {
        val feedback = RateFeedback(epoch)
        assertNull(feedback.report(ssrc = 1u, now = epoch))
    }

    @Test fun reportLayout() {
        val feedback = RateFeedback(epoch)
        feedback.received(ssrc = 500u, timestamp = 0x0012_3456u, at = epoch + 2000.milliseconds)
        feedback.received(ssrc = 500u, timestamp = 0x0012_3456u, at = epoch + 2001.milliseconds)
        val report = assertNotNull(feedback.report(ssrc = 0xAABB_CCDDu, now = epoch + 2031.milliseconds))
        assertEquals(32, report.size)
        val reader = WireReader(report)
        assertEquals(0x80CC_0007u, reader.u32())
        assertEquals(0xAABB_CCDDu, reader.u32())
        assertContentEquals("RCTL".toByteArray(), reader.take(4))
        assertEquals(0x85u, reader.u8())
        assertEquals(0u, reader.u8())
        assertEquals(4u, reader.u16())
        assertEquals(0x1234u, reader.u16()) // timestamp >> 8
        assertEquals(0u, reader.u32())
        assertEquals(31u, reader.u16()) // milliseconds since the picture's first packet
        assertEquals((2031 * 1024 / 1000).toUShort(), reader.u16()) // viewer clock in 1/1024 s
        assertEquals(0u, reader.u16()) // no delay yet
        assertEquals(1u, reader.u16()) // running count of packets at the picture's first packet
        assertEquals(60_000u, reader.u16())
    }

    @Test fun theEchoIsTheNewestPictureLatchedAtItsFirstPacket() {
        val feedback = RateFeedback(epoch)
        feedback.received(ssrc = 1u, timestamp = 0x0000_1000u, at = epoch + 10.milliseconds)
        feedback.received(ssrc = 1u, timestamp = 0x0000_2000u, at = epoch + 20.milliseconds)
        // A straggler from the older picture, and more of the newer one, move nothing.
        feedback.received(ssrc = 1u, timestamp = 0x0000_1000u, at = epoch + 25.milliseconds)
        feedback.received(ssrc = 1u, timestamp = 0x0000_2000u, at = epoch + 28.milliseconds)
        val report = assertNotNull(feedback.report(ssrc = 9u, now = epoch + 30.milliseconds))
        assertContentEquals(bytesOf(0x00, 0x20), report.slice(16, 18)) // echo of 0x2000
        assertContentEquals(bytesOf(0x00, 10), report.slice(22, 24)) // held since 20 ms
        assertContentEquals(bytesOf(0x00, 2), report.slice(28, 30)) // count when the picture began
        // A timestamp further ahead than 0x7fffffff counts as older.
        feedback.received(ssrc = 1u, timestamp = 0x8000_2000u, at = epoch + 40.milliseconds)
        val later = assertNotNull(feedback.report(ssrc = 9u, now = epoch + 40.milliseconds))
        assertContentEquals(bytesOf(0x00, 0x20), later.slice(16, 18))
    }

    @Test fun aBurstOfLossIsReportedOnceAndCapped() {
        val feedback = RateFeedback(epoch)
        feedback.received(ssrc = 1u, timestamp = 100u, at = epoch)
        feedback.lost(run = 2)
        feedback.lost(run = 5)
        feedback.lost(run = 1)
        val first = assertNotNull(feedback.report(ssrc = 9u, now = epoch))
        assertEquals(5, (first[28].toInt() and 0xFF) shr 4)
        val second = assertNotNull(feedback.report(ssrc = 9u, now = epoch))
        assertEquals(0, (second[28].toInt() and 0xFF) shr 4)
        feedback.lost(run = 400)
        val third = assertNotNull(feedback.report(ssrc = 9u, now = epoch))
        assertEquals(15, (third[28].toInt() and 0xFF) shr 4)
        assertEquals(1, third[29].toInt())
    }

    @Test fun delayGrowsWhenPicturesArriveLaterThanTheirTimestampsAndRecovers() {
        val feedback = RateFeedback(epoch)
        // 30 pictures a second on a 24 kHz clock is 800 ticks a picture.
        var arrival = epoch
        var timestamp = 1000u
        repeat(60) {
            feedback.received(ssrc = 1u, timestamp = timestamp, at = arrival)
            timestamp += 800u
            arrival += 33_333.microseconds
        }
        assertTrue(feedback.delay < 0.001)
        // A queue builds: each picture now arrives 10 ms later than the last one did.
        repeat(30) {
            feedback.received(ssrc = 1u, timestamp = timestamp, at = arrival)
            timestamp += 800u
            arrival += 43_333.microseconds
        }
        assertTrue(feedback.delay > 0.1)
        val congested = feedback.delay
        // The queue drains: pictures arrive on time again, 300 ms behind where they started.
        repeat(60) {
            feedback.received(ssrc = 1u, timestamp = timestamp, at = arrival)
            timestamp += 800u
            arrival += 33_333.microseconds
        }
        assertTrue(feedback.delay <= congested * 1.5)
    }

    @Test fun newStreamStartsTheEstimateAndCountAgain() {
        val feedback = RateFeedback(epoch)
        for (index in 0 until 10) {
            feedback.received(ssrc = 1u, timestamp = index.toUInt() * 800u, at = epoch + (index * 100).milliseconds)
        }
        assertTrue(feedback.delay > 0)
        feedback.received(ssrc = 2u, timestamp = 5u, at = epoch + 2.seconds)
        assertEquals(0.0, feedback.delay)
        val report = assertNotNull(feedback.report(ssrc = 9u, now = epoch + 2.seconds))
        assertContentEquals(bytesOf(0, 1), report.slice(28, 30))
    }

    @Test fun timestampWrapIsNotAJump() {
        val feedback = RateFeedback(epoch)
        var timestamp = UInt.MAX_VALUE - 2000u
        var arrival = epoch
        repeat(20) {
            feedback.received(ssrc = 1u, timestamp = timestamp, at = arrival)
            timestamp += 800u
            arrival += 33_333.microseconds
        }
        assertTrue(feedback.delay < 0.001)
    }
}

/** A summary of depacketizer output that is easy to compare. */
private fun VideoDepacketizer.Output.isPicture(): Boolean = this is VideoDepacketizer.Output.Picture

class HEVCDepacketizerTest {
    private val parameterSets = listOf(nal(32), nal(33), nal(34))

    private fun pictures(packets: List<RTPPacket>, acceptsRefresh: Boolean = false): List<VideoDepacketizer.Output> {
        val depacketizer = HEVCDepacketizer()
        depacketizer.acceptsRefresh = acceptsRefresh
        return packets.map { depacketizer.push(it) }.filter { it != VideoDepacketizer.Output.None }
    }

    /** A keyframe as a Mac sends one: parameter sets aggregated, then the intra slice in fragments. */
    private fun keyframe(startingAt: Int, timestamp: UInt): List<RTPPacket> {
        val slice = nal(19, size = 3000, fill = 0x19)
        val pieces = fragments(slice, size = 1000)
        val packets = mutableListOf(rtp(sequence = startingAt, timestamp = timestamp, payload = aggregation(parameterSets)))
        for ((index, piece) in pieces.withIndex()) {
            packets += rtp(sequence = startingAt + index + 1, timestamp = timestamp, marker = index == pieces.size - 1, payload = piece)
        }
        return packets
    }

    private fun summary(output: List<VideoDepacketizer.Output>, keyframes: Boolean = true): List<String> = output.map { item ->
        when (item) {
            is VideoDepacketizer.Output.Picture -> "${item.unit.timestamp}${if (keyframes && item.unit.isKeyframe) "K" else ""}"
            VideoDepacketizer.Output.Loss -> "loss"
            VideoDepacketizer.Output.None -> "-"
        }
    }

    @Test fun reassemblesAggregatedAndFragmentedKeyframe() {
        val output = pictures(keyframe(startingAt = 100, timestamp = 5000u))
        assertEquals(1, output.size, "expected one picture, got $output")
        val unit = assertIs<VideoDepacketizer.Output.Picture>(output.first()).unit
        assertTrue(unit.isKeyframe)
        assertEquals(5000u, unit.timestamp)
        assertEquals(4, unit.nalUnits.size)
        for (index in 0 until 3) assertContentEquals(parameterSets[index], unit.nalUnits[index])
        assertContentEquals(nal(19, size = 3000, fill = 0x19), unit.nalUnits[3])
        assertContentEquals(bytesOf(0, 0, 0, 1, 32 shl 1, 1), unit.annexB.copyOf(6))
        assertEquals(unit.nalUnits.sumOf { it.size + 4 }, unit.annexB.size)
    }

    @Test fun picturesBeforeAKeyframeAreWithheld() {
        val packets = mutableListOf(rtp(sequence = 1, timestamp = 100u, marker = true, payload = nal(1)))
        packets += keyframe(startingAt = 2, timestamp = 200u)
        packets += rtp(sequence = 6, timestamp = 300u, marker = true, payload = nal(1))
        val output = pictures(packets)
        assertEquals(2, output.size)
        val first = assertIs<VideoDepacketizer.Output.Picture>(output[0]).unit
        val second = assertIs<VideoDepacketizer.Output.Picture>(output[1]).unit
        assertTrue(first.isKeyframe)
        assertFalse(second.isKeyframe)
        assertEquals(300u, second.timestamp)
    }

    @Test fun lossIsReportedOnceAndRecoversAtKeyframe() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 4, timestamp = 200u, marker = true, payload = nal(1))
        // Sequence 5 is lost.
        packets += rtp(sequence = 6, timestamp = 400u, marker = true, payload = nal(1))
        packets += rtp(sequence = 7, timestamp = 500u, marker = true, payload = nal(1))
        packets += keyframe(startingAt = 8, timestamp = 600u)
        packets += rtp(sequence = 12, timestamp = 700u, marker = true, payload = nal(1))
        assertEquals(listOf("100K", "200", "loss", "600K", "700"), summary(pictures(packets)))
    }

    @Test fun refreshPictureRestartsOnlyWhenAccepted() {
        fun stream(): List<RTPPacket> {
            val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
            packets += rtp(sequence = 5, timestamp = 300u, marker = true, payload = nal(1)) // 4 lost
            packets += rtp(sequence = 6, timestamp = 400u, marker = true, extensionProfile = 0x9331, payload = nal(1))
            packets += rtp(sequence = 7, timestamp = 500u, marker = true, payload = nal(1))
            return packets
        }
        fun timestamps(output: List<VideoDepacketizer.Output>): List<UInt> =
            output.filterIsInstance<VideoDepacketizer.Output.Picture>().map { it.unit.timestamp }
        assertEquals(listOf(100u, 400u, 500u), timestamps(pictures(stream(), acceptsRefresh = true)))
        assertEquals(listOf(100u), timestamps(pictures(stream(), acceptsRefresh = false)))
    }

    @Test fun keyframeWithALostFragmentIsNotAccepted() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        packets.removeAt(2) // a middle fragment of the intra slice
        packets += rtp(sequence = 4, timestamp = 200u, marker = true, payload = nal(1))
        assertTrue(pictures(packets).isEmpty())
    }

    @Test fun keyframeWhoseFirstPacketWasLostIsNotAccepted() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 4, timestamp = 200u, marker = true, payload = nal(1))
        // The next keyframe's parameter-set packet (sequence 5) is lost.
        packets += keyframe(startingAt = 5, timestamp = 300u).drop(1)
        val output = pictures(packets)
        assertEquals(3, output.size)
        assertEquals(VideoDepacketizer.Output.Loss, output.last())
    }

    @Test fun lostMarkerDoesNotMergeTwoPictures() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 4, timestamp = 200u, payload = nal(1, fill = 1))
        // Sequence 5, the marked end of picture 200, is lost.
        packets += rtp(sequence = 6, timestamp = 300u, marker = true, payload = nal(1, fill = 2))
        packets += keyframe(startingAt = 7, timestamp = 400u)
        val output = pictures(packets)
        val last = assertIs<VideoDepacketizer.Output.Picture>(output.last(), "expected a picture last").unit
        assertEquals(400u, last.timestamp)
        assertEquals(4, last.nalUnits.size)
        assertEquals(1, output.count { it == VideoDepacketizer.Output.Loss })
    }

    @Test fun newSSRCStartsOver() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 900, timestamp = 50u, marker = true, ssrc = 78u, payload = nal(1))
        val fresh = keyframe(startingAt = 901, timestamp = 60u).map {
            rtp(sequence = it.sequence.toInt(), timestamp = it.timestamp, marker = it.marker, ssrc = 78u, payload = it.payload)
        }
        val output = pictures(packets + fresh)
        // No loss is reported for the jump in sequence numbers: it is a different stream.
        assertEquals(2, output.size)
        assertFalse(VideoDepacketizer.Output.Loss in output)
    }

    @Test fun aJumpAheadByMoreThanHalfTheNumberSpaceIsALossNotAStraggler() {
        val packets = keyframe(startingAt = 100, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 104, timestamp = 200u, marker = true, payload = nal(1))
        // 40 000 packets later, as after a spell in the background: a loss, then a fresh keyframe.
        packets += rtp(sequence = 40_104, timestamp = 900u, marker = true, payload = nal(1))
        packets += keyframe(startingAt = 40_105, timestamp = 1000u)
        assertEquals(listOf("100", "200", "loss", "1000"), summary(pictures(packets), keyframes = false))
    }

    @Test fun aPictureWhosePacketCountIsWholeSurvivesTheGapBeforeIt() {
        // Picture 200 loses its last packet; the refresh picture right after it arrived whole,
        // which only its packet count can tell.
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 4, timestamp = 200u, extensionProfile = 0x9301, framePackets = 2, payload = nal(1))
        // Sequence 5, the marked end of picture 200, is lost.
        packets += rtp(sequence = 6, timestamp = 300u, extensionProfile = 0x9321, framePackets = 2, payload = nal(1, fill = 1))
        packets += rtp(sequence = 7, timestamp = 300u, marker = true, extensionProfile = 0x9321, framePackets = 2, payload = nal(1, fill = 2))
        val output = pictures(packets, acceptsRefresh = true)
        assertEquals(3, output.size)
        assertEquals(VideoDepacketizer.Output.Loss, output[1])
        val refresh = assertIs<VideoDepacketizer.Output.Picture>(output[2], "expected the refresh picture, got $output").unit
        assertEquals(300u, refresh.timestamp)
        assertTrue(refresh.isRefresh)
        // Had the gap taken the picture's own first packet, its count would fall short.
        val short = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        short += rtp(sequence = 5, timestamp = 300u, marker = true, extensionProfile = 0x9321, framePackets = 2, payload = nal(1))
        assertEquals(VideoDepacketizer.Output.Loss, pictures(short, acceptsRefresh = true).last())
    }

    @Test fun packetsThatAreNoNALUnitSpoilThePicture() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        // PACI (type 50) and the unspecified types after it.
        packets += rtp(sequence = 4, timestamp = 200u, marker = true, payload = nal(50))
        packets += rtp(sequence = 5, timestamp = 300u, marker = true, payload = nal(1))
        packets += rtp(sequence = 6, timestamp = 400u, marker = true, payload = nal(63))
        val output = pictures(packets)
        assertEquals(2, output.size)
        assertEquals(VideoDepacketizer.Output.Loss, output.last())
    }

    @Test fun aPictureOfCountlessTinyUnitsIsRefused() {
        // Aggregation packets of two-byte units: a few hundred to a packet.
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        val tiny = aggregation(List(300) { bytesOf(1 shl 1, 1) })
        for (index in 0 until 5) {
            packets += rtp(sequence = 4 + index, timestamp = 200u, marker = index == 4, payload = tiny)
        }
        assertEquals(VideoDepacketizer.Output.Loss, pictures(packets).last())
    }

    @Test fun sequenceNumberWrapIsNotALoss() {
        val packets = keyframe(startingAt = 65_533, timestamp = 100u).toMutableList()
        packets += rtp(sequence = 1, timestamp = 200u, marker = true, payload = nal(1))
        assertEquals(2, pictures(packets).size)
    }

    @Test fun malformedPayloadsSpoilOnlyTheirPicture() {
        val packets = keyframe(startingAt = 0, timestamp = 100u).toMutableList()
        // An aggregation whose length runs past the packet.
        packets += rtp(sequence = 4, timestamp = 200u, marker = true, payload = bytesOf(48 shl 1, 1, 0xFF, 0xFF, 1, 2))
        // A fragment end with no start.
        packets += rtp(sequence = 5, timestamp = 300u, marker = true, payload = bytesOf(49 shl 1, 1, 0x41, 9))
        packets += rtp(sequence = 6, timestamp = 400u, marker = true, payload = bytesOf(1))
        packets += keyframe(startingAt = 7, timestamp = 500u)
        val output = pictures(packets)
        assertTrue(output.first().isPicture())
        assertEquals(1, output.count { it == VideoDepacketizer.Output.Loss })
        assertEquals(3, output.size)
    }

    @Test fun survivesRandomPacketsWithoutCrashing() {
        val generator = Random(99)
        val depacketizer = HEVCDepacketizer()
        repeat(20_000) {
            val length = generator.nextInt(0, 41)
            val payload = generator.nextBytes(length)
            depacketizer.push(
                rtp(
                    sequence = generator.nextInt(0, 51),
                    timestamp = generator.nextInt(0, 6).toUInt(),
                    marker = generator.nextBoolean(),
                    ssrc = generator.nextInt(0, 2).toUInt(),
                    payload = payload,
                ),
            )
        }
    }
}

class SequenceTrackerTest {
    @Test fun countsWhatTheSenderSent() {
        val tracker = SequenceTracker()
        assertEquals(0L, tracker.expected)
        for (sequence in listOf(10, 11, 12, 15, 16)) tracker.note(sequence.toUShort())
        // 10 through 16 is seven packets, of which five arrived.
        assertEquals(7L, tracker.expected)
    }

    @Test fun stragglersAndRepeatsDoNotMoveTheCount() {
        val tracker = SequenceTracker()
        for (sequence in listOf(100, 102, 101, 102, 99)) tracker.note(sequence.toUShort())
        assertEquals(3L, tracker.expected)
    }

    @Test fun survivesTheNumberingWrappingAround() {
        val tracker = SequenceTracker()
        for (sequence in listOf(65534, 65535, 0, 1, 3)) tracker.note(sequence.toUShort())
        assertEquals(6L, tracker.expected)
        // Twice round the number space and a bit.
        val long = SequenceTracker()
        var sequence: UShort = 60000u
        repeat(150_000) {
            long.note(sequence)
            sequence = (sequence + 1u).toUShort()
        }
        assertEquals(150_000L, long.expected)
    }

    @Test fun aJumpOfMoreThanHalfTheNumberSpaceCountsOnFromThere() {
        val tracker = SequenceTracker()
        for (sequence in listOf(100, 101, 102)) tracker.note(sequence.toUShort())
        // After a while in the background the Mac is 40 000 packets further on.
        for (sequence in listOf(40_102, 40_103, 40_105)) tracker.note(sequence.toUShort())
        assertEquals(3L + 4L, tracker.expected)
        assertEquals(40_105u, tracker.extendedHighest)
        tracker.note(40_104u)
        assertEquals(7L, tracker.expected)
        // And a jump that wraps the numbering carries the wrap.
        val wrapping = SequenceTracker()
        for (sequence in listOf(60_000, 60_001)) wrapping.note(sequence.toUShort())
        wrapping.note(30_000u)
        assertEquals(3L, wrapping.expected)
        assertEquals(0x1_0000u + 30_000u, wrapping.extendedHighest)
    }
}

class RTPReorderBufferTest {
    private val epoch: ComparableTimeMark = TestTimeSource().markNow()

    private fun packet(sequence: Int, ssrc: UInt = 7u): RTPPacket = RTPPacket(
        payloadType = 100u, marker = false, sequence = sequence.toUShort(), timestamp = 0u, ssrc = ssrc,
        payload = bytesOf(sequence and 0xFF),
    )

    private fun List<RTPPacket>.sequences(): List<Int> = map { it.sequence.toInt() }

    /**
     * Pushes sequence numbers 1 ms apart in the given arrival order, then lets time pass; returns
     * the order they came out in.
     */
    private fun run(arrivals: List<Int>, hold: Duration = 15.milliseconds, startupHold: Duration = Duration.ZERO): List<Int> {
        val buffer = RTPReorderBuffer(hold = hold, startupHold = startupHold)
        val out = mutableListOf<Int>()
        for ((index, sequence) in arrivals.withIndex()) {
            out += buffer.push(packet(sequence), at = epoch + index.milliseconds).sequences()
        }
        return out + buffer.release(at = epoch + 1.seconds).sequences()
    }

    @Test fun packetsInOrderPassStraightThrough() {
        val buffer = RTPReorderBuffer(startupHold = Duration.ZERO)
        for (sequence in 10..13) {
            assertEquals(listOf(sequence), buffer.push(packet(sequence), at = epoch).sequences())
        }
        assertNull(buffer.deadline)
    }

    @Test fun aStragglerIsPutBackInItsPlace() {
        assertEquals(listOf(10, 11, 12, 13), run(listOf(10, 12, 11, 13)))
        // Many places late, as in a keyframe's burst over Wi-Fi.
        assertEquals((10..18).toList(), run(listOf(10, 12, 13, 14, 15, 16, 17, 11, 18)))
        assertEquals(listOf(10, 11, 12, 13, 14), run(listOf(10, 13, 12, 11, 14)))
    }

    @Test fun aLossIsGivenUpOnOnceThePacketsBehindItHaveWaitedTheirTime() {
        val buffer = RTPReorderBuffer(hold = 15.milliseconds, startupHold = Duration.ZERO)
        assertEquals(listOf(10), buffer.push(packet(10), at = epoch).sequences())
        assertTrue(buffer.push(packet(12), at = epoch + 1.milliseconds).isEmpty())
        assertTrue(buffer.push(packet(13), at = epoch + 5.milliseconds).isEmpty())
        assertEquals(epoch + 16.milliseconds, buffer.deadline)
        assertTrue(buffer.release(at = epoch + 15.milliseconds).isEmpty())
        assertEquals(listOf(12, 13), buffer.release(at = epoch + 16.milliseconds).sequences())
        assertNull(buffer.deadline)
        // A packet after the deadline sees the gap settled first.
        assertTrue(buffer.push(packet(15), at = epoch + 20.milliseconds).isEmpty())
        assertEquals(listOf(15, 16), buffer.push(packet(16), at = epoch + 40.milliseconds).sequences())
    }

    @Test fun tooMuchWaitingGivesTheGapUpAtOnce() {
        val buffer = RTPReorderBuffer(hold = 10.seconds, startupHold = Duration.ZERO, capacity = 3)
        buffer.push(packet(10), at = epoch)
        val out = mutableListOf<Int>()
        for (sequence in listOf(12, 13, 14, 15)) out += buffer.push(packet(sequence), at = epoch).sequences()
        assertEquals(listOf(12, 13, 14, 15), out)
    }

    @Test fun aPacketGivenUpOnIsDroppedIfItComesAfterAll() {
        val buffer = RTPReorderBuffer(startupHold = Duration.ZERO)
        buffer.push(packet(10), at = epoch)
        buffer.push(packet(12), at = epoch)
        assertEquals(listOf(12), buffer.release(at = epoch + 20.milliseconds).sequences())
        assertTrue(buffer.push(packet(11), at = epoch + 21.milliseconds).isEmpty())
        assertEquals(listOf(13), buffer.push(packet(13), at = epoch + 22.milliseconds).sequences())
    }

    @Test fun repeatsAreDropped() {
        assertEquals(listOf(10, 11, 12, 13), run(listOf(10, 10, 12, 12, 11, 11, 13)))
    }

    @Test fun twoGapsAreSettledOneAtATime() {
        // 11 and 14 are missing. 15 and 16 arrive later than 12 and 13, so they wait longer.
        val buffer = RTPReorderBuffer(hold = 15.milliseconds, startupHold = Duration.ZERO)
        buffer.push(packet(10), at = epoch)
        buffer.push(packet(12), at = epoch + 1.milliseconds)
        buffer.push(packet(13), at = epoch + 2.milliseconds)
        buffer.push(packet(15), at = epoch + 10.milliseconds)
        buffer.push(packet(16), at = epoch + 11.milliseconds)
        assertEquals(listOf(12, 13), buffer.release(at = epoch + 16.milliseconds).sequences())
        assertTrue(buffer.isHolding)
        assertEquals(epoch + 25.milliseconds, buffer.deadline)
        assertEquals(listOf(14, 15, 16), buffer.push(packet(14), at = epoch + 20.milliseconds).sequences())
        assertFalse(buffer.isHolding)
    }

    @Test fun aStreamStartsAtItsLowestNumberNotItsFirstArrival() {
        val buffer = RTPReorderBuffer(hold = 15.milliseconds, startupHold = 8.milliseconds)
        assertTrue(buffer.push(packet(102), at = epoch).isEmpty())
        assertTrue(buffer.push(packet(100), at = epoch + 1.milliseconds).isEmpty())
        assertTrue(buffer.push(packet(101), at = epoch + 2.milliseconds).isEmpty())
        assertTrue(buffer.push(packet(104), at = epoch + 3.milliseconds).isEmpty())
        assertEquals(epoch + 8.milliseconds, buffer.deadline)
        assertEquals(listOf(100, 101, 102), buffer.release(at = epoch + 8.milliseconds).sequences())
        // 103 is still awaited, from when 104 arrived.
        assertEquals(epoch + 18.milliseconds, buffer.deadline)
        assertEquals(listOf(103, 104), buffer.push(packet(103), at = epoch + 9.milliseconds).sequences())
    }

    @Test fun numberingMayWrapAround() {
        assertEquals(listOf(65534, 65535, 0, 1), run(listOf(65534, 0, 65535, 1)))
        assertEquals(listOf(65535, 0, 1), run(listOf(0, 65535, 1), startupHold = 8.milliseconds))
    }

    @Test fun aJumpOfMoreThanHalfTheNumberSpaceIsFollowed() {
        val buffer = RTPReorderBuffer(startupHold = Duration.ZERO)
        buffer.push(packet(100), at = epoch)
        buffer.push(packet(101), at = epoch)
        // The Mac went on sending while this side was in the background: 40 000 further on reads
        // as 25 536 behind. It comes out, and so does what follows it.
        assertEquals(listOf(40_101), buffer.push(packet(40_101), at = epoch + 1.milliseconds).sequences())
        assertEquals(listOf(40_102), buffer.push(packet(40_102), at = epoch + 2.milliseconds).sequences())
        // A small step back after a long silence is the stream going on, not a straggler.
        val quiet = RTPReorderBuffer(startupHold = Duration.ZERO)
        quiet.push(packet(100), at = epoch)
        assertEquals(listOf(90), quiet.push(packet(90), at = epoch + 2.seconds).sequences())
        assertEquals(listOf(91), quiet.push(packet(91), at = epoch + 2.seconds).sequences())
        // Without the silence it is.
        assertTrue(quiet.push(packet(85), at = epoch + 2.seconds).isEmpty())
    }

    @Test fun aNewStreamStartsAfreshAndLetsGoOfTheOld() {
        val buffer = RTPReorderBuffer(startupHold = Duration.ZERO)
        buffer.push(packet(10), at = epoch)
        assertTrue(buffer.push(packet(12), at = epoch).isEmpty())
        val out = buffer.push(packet(500, ssrc = 8u), at = epoch)
        assertEquals(listOf(12, 500), out.sequences())
        assertEquals(listOf(501), buffer.push(packet(501, ssrc = 8u), at = epoch).sequences())
        buffer.reset()
        assertEquals(listOf(9), buffer.push(packet(9, ssrc = 8u), at = epoch).sequences())
    }

    @Test fun randomShufflesWithinTheHoldAlwaysComeOutInOrder() {
        val generator = Random(1)
        repeat(200) {
            // Each packet is late by up to 10 places, at 1 ms a packet: well within 15 ms.
            val keyed = (0 until 200).map { index -> index to index.toDouble() + generator.nextDouble(0.0, 10.0) }
            val arrivals = keyed.sortedBy { it.second }.map { 1000 + it.first }
            assertEquals((1000 until 1200).toList(), run(arrivals, startupHold = 12.milliseconds))
        }
    }
}

class H264DepacketizerTest {
    private val sps = bytesOf(0x67, 0x64, 0x00, 0x28, 0xac, 0xd9, 0x40, 0x78)
    private val pps = bytesOf(0x68, 0xeb, 0xe3, 0xcb, 0x22, 0xc0)

    private fun idr(size: Int = 3000): ByteArray = bytesOf(0x65) + ByteArray(size) { (it * 7).toByte() }

    private fun slice(size: Int = 300, fill: Int = 0x41): ByteArray = bytesOf(0x41) + ByteArray(size) { fill.toByte() }

    /** Four bytes, then an `avc1` sample description whose `avcC` box holds the parameter sets. */
    private fun sampleDescriptionPacket(sps: ByteArray = this.sps, pps: ByteArray = this.pps): ByteArray {
        var config = bytesOf(1, sps[1].toInt(), sps[2].toInt(), sps[3].toInt(), 0xff, 0xe1)
        config += bytesOf(sps.size shr 8, sps.size and 0xff)
        config += sps
        config += bytesOf(1)
        config += bytesOf(pps.size shr 8, pps.size and 0xff)
        config += pps
        fun box(type: String, body: ByteArray): ByteArray {
            val size = 8 + body.size
            return bytesOf(size ushr 24, (size shr 16) and 0xff, (size shr 8) and 0xff, size and 0xff) + type.toByteArray() + body
        }
        val entry = box("avc1", ByteArray(78) + box("avcC", config))
        return bytesOf(0x92, 0, 0, 0, 0) + entry
    }

    /** RFC 6184 FU-A fragments of one NAL unit, `size` payload bytes each. */
    private fun fragments(unit: ByteArray, size: Int = 1000): List<ByteArray> {
        val indicator = (unit[0].toInt() and 0xe0) or 28
        val type = unit[0].toInt() and 0x1f
        val body = unit.copyOfRange(1, unit.size)
        val result = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < body.size) {
            val end = minOf(body.size, offset + size)
            var header = type
            if (offset == 0) header = header or 0x80
            if (end == body.size) header = header or 0x40
            result += bytesOf(indicator, header) + body.copyOfRange(offset, end)
            offset = end
        }
        return result
    }

    private fun packets(payloads: List<ByteArray>, from: Int, timestamp: UInt): List<RTPPacket> =
        payloads.mapIndexed { index, payload ->
            rtp(sequence = from + index, timestamp = timestamp, marker = index == payloads.size - 1, payload = payload)
        }

    private fun run(packets: List<RTPPacket>): List<VideoDepacketizer.Output> {
        val depacketizer = VideoDepacketizer(codec = MediaVideoCodec.H264)
        return packets.map { depacketizer.push(it) }.filter { it != VideoDepacketizer.Output.None }
    }

    private fun assertUnits(expected: List<ByteArray>, actual: List<ByteArray>) {
        assertEquals(expected.size, actual.size)
        for (index in expected.indices) assertContentEquals(expected[index], actual[index])
    }

    @Test fun aKeyframeComesWithTheParameterSetsFromItsSampleDescription() {
        val unit = idr()
        val output = run(packets(listOf(sampleDescriptionPacket()) + fragments(unit), from = 10, timestamp = 900u))
        val picture = assertIs<VideoDepacketizer.Output.Picture>(output.firstOrNull(), "no picture: $output").unit
        assertEquals(1, output.size)
        assertEquals(MediaVideoCodec.H264, picture.codec)
        assertTrue(picture.isKeyframe)
        assertUnits(listOf(sps, pps, unit), picture.nalUnits)
        assertEquals(900u, picture.timestamp)
    }

    @Test fun parameterSetsSentAsAPictureOfTheirOwnStillReachTheKeyframe() {
        val depacketizer = VideoDepacketizer(codec = MediaVideoCodec.H264)
        // The sample description alone, marked as the end of its "picture": no picture comes of it.
        assertEquals(
            VideoDepacketizer.Output.None,
            depacketizer.push(rtp(sequence = 1, timestamp = 100u, marker = true, payload = sampleDescriptionPacket())),
        )
        val unit = idr(size = 500)
        var last: VideoDepacketizer.Output = VideoDepacketizer.Output.None
        for (packet in packets(fragments(unit, size = 200), from = 2, timestamp = 200u)) last = depacketizer.push(packet)
        val picture = assertIs<VideoDepacketizer.Output.Picture>(last, "no keyframe: $last").unit
        assertTrue(picture.isKeyframe)
        assertUnits(listOf(sps, pps, unit), picture.nalUnits)
        assertEquals(0, depacketizer.withheld)
    }

    @Test fun picturesBeforeTheFirstKeyframeAreWithheldAndAfterItDelivered() {
        val all = packets(listOf(slice()), from = 1, timestamp = 10u).toMutableList()
        all += packets(listOf(sampleDescriptionPacket()) + fragments(idr()), from = 2, timestamp = 20u)
        val afterKeyframe = 2 + 1 + fragments(idr()).size
        all += packets(listOf(slice(fill = 1)), from = afterKeyframe, timestamp = 30u)
        all += packets(listOf(slice(fill = 2)), from = afterKeyframe + 1, timestamp = 40u)
        val output = run(all)
        assertEquals(3, output.size)
        val first = assertIs<VideoDepacketizer.Output.Picture>(output[0], "unexpected $output").unit
        val second = assertIs<VideoDepacketizer.Output.Picture>(output[1], "unexpected $output").unit
        assertTrue(first.isKeyframe && !second.isKeyframe)
        assertUnits(listOf(slice(fill = 1)), second.nalUnits)
    }

    @Test fun aggregationPacketsAreUnpacked() {
        fun aggregate(units: List<ByteArray>): ByteArray {
            var payload = bytesOf(24)
            for (unit in units) payload += bytesOf(unit.size shr 8, unit.size and 0xff) + unit
            return payload
        }
        val unit = idr(size = 40)
        val output = run(listOf(rtp(sequence = 5, timestamp = 1u, marker = true, payload = aggregate(listOf(sps, pps, unit)))))
        val picture = assertIs<VideoDepacketizer.Output.Picture>(output.firstOrNull(), "no picture").unit
        assertTrue(picture.isKeyframe)
        assertUnits(listOf(sps, pps, unit), picture.nalUnits)
    }

    @Test fun aLossNeedsAKeyframeHoweverTheNextPictureIsMarked() {
        val depacketizer = VideoDepacketizer(codec = MediaVideoCodec.H264)
        // A Mac never marks an H.264 picture as a refresh; even one that claimed to be is not trusted.
        depacketizer.acceptsRefresh = true
        val outputs = mutableListOf<VideoDepacketizer.Output>()
        val keyframe = packets(listOf(sampleDescriptionPacket()) + fragments(idr()), from = 1, timestamp = 10u)
        for (packet in keyframe) outputs += depacketizer.push(packet)
        val next = 1 + keyframe.size
        // Sequence number `next` is lost.
        outputs += depacketizer.push(rtp(sequence = next + 1, timestamp = 30u, marker = true, payload = slice()))
        outputs += depacketizer.push(rtp(sequence = next + 2, timestamp = 40u, marker = true, extensionProfile = 0x9331, payload = slice()))
        val again = packets(listOf(sampleDescriptionPacket()) + fragments(idr()), from = next + 3, timestamp = 50u)
        for (packet in again) outputs += depacketizer.push(packet)
        val reported = outputs.filter { it != VideoDepacketizer.Output.None }
        assertEquals(3, reported.size)
        assertEquals(VideoDepacketizer.Output.Loss, reported[1])
        val restart = assertIs<VideoDepacketizer.Output.Picture>(reported[2], "no restart: $reported").unit
        assertTrue(restart.isKeyframe && restart.timestamp == 50u)
    }

    @Test fun numberedPacketsAndBrokenDescriptionsSpoilTheirPicture() {
        // FU-B (29) carries decoding order numbers, which only strips use.
        val fuB = fragments(idr(size = 100), size = 200)[0]
        fuB[0] = ((fuB[0].toInt() and 0xe0) or 29).toByte()
        assertTrue(run(listOf(rtp(sequence = 1, timestamp = 1u, marker = true, payload = fuB))).isEmpty())
        // A sample description with no avcC in it.
        val empty = bytesOf(0x92, 0, 0, 0, 0) + ByteArray(90) { 0x33 }
        assertTrue(run(packets(listOf(empty) + fragments(idr()), from = 1, timestamp = 1u)).isEmpty())
        // One whose avcC claims more than it holds.
        val full = sampleDescriptionPacket()
        val truncated = full.copyOf(full.size - 3)
        assertTrue(run(packets(listOf(truncated) + fragments(idr()), from = 1, timestamp = 1u)).isEmpty())
    }

    @Test fun sampleDescriptionsOfRandomBytesNeverCrash() {
        val generator = Random(2)
        repeat(2000) {
            val bytes = generator.nextBytes(generator.nextInt(0, 121))
            if (bytes.size > 20 && generator.nextBoolean()) {
                val at = generator.nextInt(4, bytes.size - 4 + 1)
                "avcC".toByteArray().copyInto(bytes, at)
            }
            H264NAL.parameterSets(bytes)
        }
    }
}
