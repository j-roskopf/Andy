// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/MediaStreamReceiverTests.swift
// and TestSupport.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The fake transport opens channels without suspending,
// a fake channel copies each datagram as a socket would, and `until` fails the test at once when
// it times out (upstream records an issue and carries on). Waiting is done with Thread.sleep.
// Added: one test that drives the receiver from a TestTimeSource.
//
// All tests of MediaStreamReceiverTests.swift are ported. None needed code outside this module.
package dev.sebastiano.geppetto.session.media

import dev.sebastiano.geppetto.ard.media.AccessUnit
import dev.sebastiano.geppetto.ard.media.MediaKey
import dev.sebastiano.geppetto.ard.media.MediaLegKeys
import dev.sebastiano.geppetto.ard.media.MediaOffer
import dev.sebastiano.geppetto.ard.media.MediaVideoCodec
import dev.sebastiano.geppetto.ard.srtp.SRTPSession
import dev.sebastiano.geppetto.session.transport.Datagram
import dev.sebastiano.geppetto.session.transport.DatagramChannel
import dev.sebastiano.geppetto.session.transport.DatagramOptions
import dev.sebastiano.geppetto.session.transport.TransportException
import dev.sebastiano.geppetto.session.transport.TransportProvider
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/** Polls [condition] every 10 ms; fails the test if it is still false after [timeout]. */
fun until(what: String, timeout: Duration = 5.seconds, condition: () -> Boolean) {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    while (!condition()) {
        if (deadline.hasPassedNow()) fail("timed out waiting for $what")
        Thread.sleep(10)
    }
}

/** A datagram flow the test stands at the far end of. */
class FakeChannel(port: UShort, private val clock: TimeSource.WithComparableMarks) : DatagramChannel {
    override val localPort: UShort = port
    private val lock = Any()
    private var onReceive: ((Datagram) -> Unit)? = null
    private val sentPackets = ArrayList<Pair<ByteArray, ComparableTimeMark>>()

    override fun start(onReceive: (Datagram) -> Unit, onClose: (TransportException?) -> Unit) {
        synchronized(lock) { this.onReceive = onReceive }
    }

    override fun send(payload: ByteArray) {
        val at = clock.markNow()
        synchronized(lock) { sentPackets.add(payload.copyOf() to at) }
    }

    override fun close() {}

    val sent: List<ByteArray> get() = synchronized(lock) { sentPackets.map { it.first } }
    val sentWithTimes: List<Pair<ByteArray, ComparableTimeMark>> get() = synchronized(lock) { sentPackets.toList() }

    /** Delivers a copy, as a socket would: the receiver decrypts what it is given where it lies. */
    fun arrive(payload: ByteArray) {
        val handler = synchronized(lock) { onReceive }
        handler?.invoke(Datagram(payload.copyOf(), clock.markNow()))
    }
}

class FakeTransport(private val clock: TimeSource.WithComparableMarks) : TransportProvider {
    override val isTunnelled = false
    override val supportsDatagrams = true
    val channels = HashMap<Int, FakeChannel>()

    override fun openDatagramChannel(options: DatagramOptions): DatagramChannel {
        val channel = FakeChannel(options.localPort ?: 0u, clock)
        synchronized(channels) { channels[options.remotePort.toInt()] = channel }
        return channel
    }

    fun channel(port: Int): FakeChannel = synchronized(channels) { channels.getValue(port) }
}

fun key(seed: Int): MediaKey = MediaKey(ByteArray(46) { (seed + it).toByte() })

/** A two-byte HEVC NAL header of the given type, then [size] bytes of body. */
private fun nal(type: Int, size: Int = 6): ByteArray =
    byteArrayOf((type shl 1).toByte(), 0x01) + ByteArray(size) { type.toByte() }

private fun ByteArrayOutputStream.u32(value: UInt) {
    write((value shr 24).toInt())
    write((value shr 16).toInt() and 0xff)
    write((value shr 8).toInt() and 0xff)
    write(value.toInt() and 0xff)
}

private fun ByteArrayOutputStream.bytes(vararg values: Int) {
    for (value in values) write(value)
}

private fun ByteArray.u32(offset: Int): UInt =
    ((this[offset].toInt() and 0xff) shl 24 or ((this[offset + 1].toInt() and 0xff) shl 16) or
        ((this[offset + 2].toInt() and 0xff) shl 8) or (this[offset + 3].toInt() and 0xff)).toUInt()

private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** What the receiver reported, in order. */
class EventLog {
    val entries = ArrayList<String>()
    val units = ArrayList<AccessUnit>()
    val audio = ArrayList<UInt>()

    /** The receiver, for the handler to acknowledge pictures as a decoder would. */
    val receiver = AtomicReference<MediaStreamReceiver?>(null)

    /** Holds the handler on its first picture, as a slow decoder would. */
    val stall = AtomicReference<Duration?>(null)
}

/** The Mac's end of one picture leg: it sends protected pictures and reads the viewer's requests. */
class FakeMac(
    timing: MediaStreamReceiver.Timing = quick,
    decodes: Boolean = true,
    acknowledgesOnAssembly: Boolean = false,
    clock: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    companion object {
        const val VIEWER_SSRC: UInt = 0x3333_4444u
        const val MEDIA_SSRC: UInt = 0x0BAD_CAFEu
        val offer = MediaOffer(
            sessionID = UUID.fromString("00112233-4455-6677-8899-AABBCCDDEEFF"),
            flags = MediaOffer.Flags.OMIT_CURSOR,
            audioSSRC = 0x1111_2222u,
            audioKeys = MediaLegKeys(viewerToServer = key(1), serverToViewer = key(60)),
            videos = listOf(
                MediaOffer.Video(
                    ssrc = VIEWER_SSRC, keys = MediaLegKeys(viewerToServer = key(120), serverToViewer = key(180)),
                    width = 1280u, height = 800u, codec = MediaVideoCodec.HEVC, tilesPerFrame = 1,
                ),
            ),
        )

        /** Restart requests are timed against the Mac's one-second rule; tests shorten it to stay quick. */
        val quick = MediaStreamReceiver.Timing(serverGap = 150.milliseconds, repeatInterval = 100.milliseconds)

        private fun describe(protected: ByteArray, inbound: SRTPSession): String? {
            val clear = runCatching { inbound.unprotectRTCP(protected) }.getOrNull()
            if (clear == null || clear.size < 8) return "unreadable"
            val format = clear[0].toInt() and 0x1f
            val type = clear[1].toInt() and 0xff
            return when {
                type == 201 -> null // receiver report
                clear.size < 12 -> "short rtcp"
                type == 204 -> {
                    if (clear.copyOfRange(8, 12).contentEquals("RCTL".toByteArray())) return null
                    "ack ${clear.u32(clear.size - 4)}"
                }
                type == 206 && format == 1 -> "keyframe request"
                type == 206 && format == 2 -> {
                    val width = ((clear[clear.size - 4].toInt() and 0xff) shl 8) or (clear[clear.size - 3].toInt() and 0xff)
                    val height = ((clear[clear.size - 2].toInt() and 0xff) shl 8) or (clear[clear.size - 1].toInt() and 0xff)
                    "refresh request ${width}x$height"
                }
                else -> "rtcp $type/$format"
            }
        }
    }

    val transport = FakeTransport(clock)
    val log = EventLog()
    val receiver: MediaStreamReceiver
    val units: List<AccessUnit> get() = synchronized(log) { log.units.toList() }
    val events: List<String> get() = synchronized(log) { log.entries.toList() }
    private var outbound = SRTPSession(SRTPSession.Direction.OUTBOUND, key(180).bytes)
    private var inbound = SRTPSession(SRTPSession.Direction.INBOUND, key(120).bytes)

    /**
     * Separate sessions for what only some tests look at, so reading reports here does not
     * disturb the replay window `requests()` reads through.
     */
    private var reportsOutbound = outbound
    private var reportsInbound = SRTPSession(SRTPSession.Direction.INBOUND, key(120).bytes)
    private val audioOutbound = SRTPSession(SRTPSession.Direction.OUTBOUND, key(60).bytes)
    private val audioInbound = SRTPSession(SRTPSession.Direction.INBOUND, key(1).bytes)

    /** The SSRC the Mac sends pictures under: a new one for every offer. */
    var mediaSSRC = MEDIA_SSRC
    var sequence: UShort = 100u
    private var timestamp: UInt = 9000u
    private var audioSequence: UShort = 7000u
    private var read = 0

    init {
        receiver = MediaStreamReceiver(
            transport, MediaStreamReceiver.Ports(audio = 5900u, video = listOf(5901u)), offer, timing = timing,
            acknowledgesOnAssembly = acknowledgesOnAssembly, timeSource = clock,
        ) { event ->
            when (event) {
                is MediaStreamEvent.Picture -> {
                    log.stall.getAndSet(null)?.let { Thread.sleep(it.inWholeMilliseconds) }
                    val unit = event.unit
                    val name = if (unit.isKeyframe) "keyframe" else if (unit.isRefresh) "refresh" else "picture"
                    synchronized(log) {
                        log.units.add(unit)
                        log.entries.add("$name ${unit.timestamp}")
                    }
                    if (decodes) log.receiver.get()?.acknowledge(event.leg, unit.ssrc, unit.timestamp)
                }
                is MediaStreamEvent.PictureLoss -> synchronized(log) { log.entries.add("loss") }
                is MediaStreamEvent.Failed -> synchronized(log) { log.entries.add("failed") }
                is MediaStreamEvent.Audio -> synchronized(log) { log.audio.add(event.timestamp) }
            }
        }
        log.receiver.set(receiver)
        receiver.start()
    }

    val channel: FakeChannel get() = transport.channel(5901)
    val audioChannel: FakeChannel get() = transport.channel(5900)

    /** The Mac's side of a new offer with new keys for the picture leg: it sends under a new SSRC. */
    fun takeUp(offer: MediaOffer, newSSRC: UInt) {
        outbound = SRTPSession(SRTPSession.Direction.OUTBOUND, offer.videos[0].keys.serverToViewer.bytes)
        inbound = SRTPSession(SRTPSession.Direction.INBOUND, offer.videos[0].keys.viewerToServer.bytes)
        reportsOutbound = outbound
        reportsInbound = SRTPSession(SRTPSession.Direction.INBOUND, offer.videos[0].keys.viewerToServer.bytes)
        mediaSSRC = newSSRC
        read = channel.sent.size
    }

    /**
     * Numbers [count] packets that never reach the viewer, as a Mac does while the viewer's
     * sockets are suspended. (The Mac's own SRTP follows its numbering in steps it can track.)
     */
    fun skipAhead(count: Int) {
        var left = count
        while (left > 0) {
            val step = minOf(left, 16_000)
            sequence = (sequence + step.toUInt()).toUShort()
            left -= step
            val packet = ByteArrayOutputStream()
            packet.bytes(0x80, 100, sequence.toInt() shr 8, sequence.toInt() and 0xff, 0, 0, 0, 0)
            packet.u32(mediaSSRC)
            packet.write(ByteArray(8))
            outbound.protect(packet.toByteArray())
        }
        sequence++
    }

    /** Lets the receiver's threads and holds catch up with what was sent. */
    fun settle() {
        Thread.sleep(40)
        receiver.waitUntilIdle()
    }

    /** One frame of sound, protected, of the given payload type. */
    fun audioPacket(payloadType: Int = 101, sequence: UShort? = null): ByteArray {
        val number = sequence ?: audioSequence
        if (sequence == null) audioSequence++
        val packet = ByteArrayOutputStream()
        packet.bytes(0x80, payloadType, number.toInt() shr 8, number.toInt() and 0xff)
        packet.u32(number.toUInt() * 480u)
        packet.u32(0x5150_5150u)
        packet.bytes(0x01, 0x40, 0x20, 0x00)
        return audioOutbound.protect(packet.toByteArray())
    }

    fun audioReports(): List<ByteArray> = audioChannel.sent.mapNotNull { runCatching { audioInbound.unprotectRTCP(it) }.getOrNull() }

    /**
     * The packets of one picture, numbered on from the last. `refresh` and the acknowledgement
     * mark ride in the header extension, as a Mac sends them.
     */
    fun picture(keyframe: Boolean = false, refresh: Boolean = false, fragments: Int = 6): MutableList<ByteArray> {
        timestamp += 400u
        val payloads = ArrayList<ByteArray>()
        if (keyframe) {
            val parameters = ByteArrayOutputStream()
            parameters.bytes(48 shl 1, 0x01)
            for (unit in listOf(nal(32), nal(33), nal(34))) {
                parameters.bytes(0, unit.size)
                parameters.write(unit)
            }
            payloads.add(parameters.toByteArray())
        }
        val type = if (keyframe) 19 else 1
        for (index in 0 until fragments) {
            var header = type
            if (index == 0) header = header or 0x80
            if (index == fragments - 1) header = header or 0x40
            payloads.add(bytes(49 shl 1, 0x01, header) + ByteArray(900) { index.toByte() })
        }
        return payloads.mapIndexed { index, payload ->
            val packet = ByteArrayOutputStream()
            packet.bytes(0x90, (if (index == payloads.size - 1) 0x80 else 0) or 100)
            packet.bytes(sequence.toInt() shr 8, sequence.toInt() and 0xff)
            packet.u32(timestamp)
            packet.u32(mediaSSRC)
            // The Mac's fields: the acknowledgement and refresh marks, and the picture's packet count.
            val profile = 0x9301 or 0x0010 or (if (refresh) 0x0020 else 0)
            packet.bytes(profile shr 8, profile and 0xff, 0, 1, 0, payloads.size, 0, 1)
            packet.write(payload)
            sequence++
            outbound.protect(packet.toByteArray())
        }.toMutableList()
    }

    val currentTimestamp: UInt get() = timestamp

    fun send(packets: List<ByteArray>) {
        for (packet in packets) channel.arrive(packet)
    }

    /** What the viewer has sent since the last call, decrypted and named. */
    fun requests(): List<String> = timedRequests().map { it.first }

    fun timedRequests(): List<Pair<String, ComparableTimeMark>> {
        val all = channel.sentWithTimes
        val fresh = all.subList(read, all.size)
        read = all.size
        return fresh.mapNotNull { (payload, at) -> describe(payload, inbound)?.let { it to at } }
    }

    /** Waits for the viewer's next requests that are not acknowledgements. */
    fun nextRequests(what: String, timeout: Duration = 2.seconds): List<String> {
        val found = ArrayList<String>()
        until(what, timeout) {
            found += requests().filter { !it.startsWith("ack") }
            found.isNotEmpty()
        }
        return found
    }

    /** Sends the viewer a sender report, as the Mac does once a second. */
    fun sendSenderReport(ntpSeconds: UInt, ntpFraction: UInt) {
        val packet = ByteArrayOutputStream()
        packet.bytes(0x80, 200, 0, 6)
        for (value in listOf(mediaSSRC, ntpSeconds, ntpFraction, timestamp, 10u, 10_000u)) packet.u32(value)
        channel.arrive(reportsOutbound.protectRTCP(packet.toByteArray()))
    }

    /** The report blocks of the receiver reports the viewer has sent, as 32-bit words after the block's SSRC. */
    fun receptionReports(): List<List<UInt>> = channel.sent.mapNotNull { protected ->
        val clear = runCatching { reportsInbound.unprotectRTCP(protected) }.getOrNull()
        if (clear == null || clear.size != 32 || (clear[1].toInt() and 0xff) != 201) return@mapNotNull null
        (8 until 32 step 4).map { clear.u32(it) }
    }

    val lastSequence: UShort get() = (sequence - 1u).toUShort()
}

class MediaStreamReceiverTest {
    private inline fun withMac(mac: FakeMac, body: (FakeMac) -> Unit) {
        try {
            body(mac)
        } finally {
            mac.receiver.stop()
        }
    }

    @Test fun picturesAreDeliveredInOrderAndEachIsAcknowledgedOnceDecoded() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        val first = mac.currentTimestamp
        mac.send(mac.picture())
        mac.send(mac.picture())
        mac.settle()
        assertEquals(listOf("keyframe $first", "picture ${first + 400u}", "picture ${first + 800u}"), mac.events)
        assertEquals(listOf("ack $first", "ack ${first + 400u}", "ack ${first + 800u}"), mac.requests())
        val statistics = mac.receiver.videoStatistics(0)
        assertEquals(19L, statistics.packets)
        assertEquals(19L, statistics.expectedPackets)
        assertEquals(3, statistics.pictures)
        assertEquals(1, statistics.keyframes)
        assertEquals(0, statistics.losses)
    }

    /**
     * A Mac predicts a refresh picture from an acknowledged one, so only pictures the decoder
     * really holds may be acknowledged: none just for arriving whole.
     */
    @Test fun aPictureThatIsNotDecodedIsNotAcknowledged() = withMac(FakeMac(decodes = false)) { mac ->
        mac.send(mac.picture(keyframe = true))
        mac.send(mac.picture())
        mac.settle()
        assertEquals(2, mac.events.size)
        assertTrue(mac.requests().isEmpty())
        // With nothing acknowledged, a loss can only be mended by a keyframe.
        val broken = mac.picture(fragments = 8)
        broken.removeAt(1)
        mac.send(broken)
        assertTrue(mac.nextRequests("the request").all { it == "keyframe request" })
    }

    @Test fun aToolThatDoesNotDecodeMayHavePicturesAcknowledgedWhole() =
        withMac(FakeMac(decodes = false, acknowledgesOnAssembly = true)) { mac ->
            mac.send(mac.picture(keyframe = true))
            mac.settle()
            assertEquals(listOf("ack ${mac.currentTimestamp}"), mac.requests())
        }

    @Test fun picturesBeforeTheFirstKeyframeAreNotDelivered() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture())
        mac.send(mac.picture())
        mac.settle()
        assertTrue(mac.events.isEmpty())
        // With nothing to start from, the timer asks for a keyframe; no picture is acknowledged.
        val requests = ArrayList<String>()
        until("a keyframe request", 1.seconds) {
            requests += mac.requests()
            requests.isNotEmpty()
        }
        // One, or on a busy machine the repeats that went out before this looked.
        assertTrue(requests.all { it == "keyframe request" }, "$requests")
    }

    @Test fun packetsThatOvertookEachOtherStillMakeTheirPicture() = withMac(FakeMac()) { mac ->
        val keyframe = mac.picture(keyframe = true)
        val first = mac.currentTimestamp
        // The stream's very first packet overtaken, and others well out of place.
        keyframe.swap(0, 1)
        keyframe.swap(2, 5)
        keyframe.swap(5, 6)
        mac.send(keyframe)
        val next = mac.picture()
        next.swap(0, 4)
        mac.send(next)
        mac.settle()
        assertEquals(listOf("keyframe $first", "picture ${first + 400u}"), mac.events)
        assertEquals(listOf("ack $first", "ack ${first + 400u}"), mac.requests())
        assertEquals(0, mac.receiver.videoStatistics(0).losses)
    }

    @Test fun aBrokenFirstKeyframeIsAskedForAgainAsAKeyframe() = withMac(FakeMac()) { mac ->
        val keyframe = mac.picture(keyframe = true)
        keyframe.removeAt(3)
        mac.send(keyframe)
        // Nothing has been acknowledged, so only a keyframe can start the stream. A stream that has
        // not started has lost nothing worth an event; the timer asks for the keyframe.
        mac.send(mac.picture())
        mac.settle()
        assertTrue(mac.events.isEmpty())
        val requests = ArrayList<String>()
        until("a keyframe request", 1.seconds) {
            requests += mac.requests()
            requests.isNotEmpty()
        }
        // One, or on a busy machine the repeats that went out before this looked.
        assertTrue(requests.all { it == "keyframe request" }, "$requests")

        mac.send(mac.picture(keyframe = true))
        val restart = mac.currentTimestamp
        mac.send(mac.picture())
        mac.settle()
        assertEquals(listOf("keyframe $restart", "picture ${restart + 400u}"), mac.events)
        assertEquals(listOf("ack $restart", "ack ${restart + 400u}"), mac.requests().filter { it.startsWith("ack") })
    }

    @Test fun aLossAfterAnAcknowledgedPictureIsMendedByARefresh() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        val first = mac.currentTimestamp
        mac.settle()
        val broken = mac.picture(fragments = 8)
        broken.removeAt(1)
        mac.send(broken)
        mac.settle()
        assertEquals(listOf("keyframe $first", "loss"), mac.events)
        assertEquals(listOf("ack $first"), mac.requests().filter { it.startsWith("ack") })
        // The request waits until the Mac will read it, then goes out.
        assertTrue(mac.nextRequests("the refresh request").all { it == "refresh request 1280x800" })

        // Pictures predicted from the broken one are of no use; they are not delivered or acknowledged.
        mac.send(mac.picture())
        mac.send(mac.picture())
        mac.settle()
        assertEquals(2, mac.events.size)
        assertTrue(mac.requests().all { it == "refresh request 1280x800" })

        mac.send(mac.picture(refresh = true))
        val refresh = mac.currentTimestamp
        mac.send(mac.picture())
        mac.settle()
        assertEquals(listOf("refresh $refresh", "picture ${refresh + 400u}"), mac.events.takeLast(2))
        assertEquals(listOf("ack $refresh", "ack ${refresh + 400u}"), mac.requests().filter { it.startsWith("ack") })
        val statistics = mac.receiver.videoStatistics(0)
        assertEquals(1, statistics.losses)
        assertEquals(statistics.packets + 1, statistics.expectedPackets)
    }

    /** A decoder that dropped one picture still holds the ones before it, so a refresh mends it. */
    @Test fun aSkippedPictureIsMendedByARefresh() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        mac.send(mac.picture())
        mac.settle()
        mac.requests()
        mac.receiver.requestRefresh(0)
        assertTrue(mac.nextRequests("the refresh request").all { it == "refresh request 1280x800" })
        mac.send(mac.picture())
        mac.settle()
        assertEquals(2, mac.events.size)
        mac.send(mac.picture(refresh = true))
        mac.settle()
        assertEquals("refresh ${mac.currentTimestamp}", mac.events.last())
    }

    /**
     * The case a reorder buffer could hide: the loss is near the end of a picture and the screen
     * then stays still, so no later packet arrives to show the gap.
     */
    @Test fun aLossJustBeforeAStillScreenIsNoticedWithoutMorePackets() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        val last = mac.picture(fragments = 6)
        last.removeAt(4)
        mac.send(last)
        // Only the picture's final packet is behind the gap, and nothing follows it.
        until("the loss to be noticed", 1.seconds) { mac.events.lastOrNull() == "loss" }
        assertTrue("refresh request 1280x800" in mac.nextRequests("the refresh request"))
    }

    @Test fun aRequestIsRepeatedUntilThePictureComes() = withMac(FakeMac()) { mac ->
        val keyframe = mac.picture(keyframe = true)
        keyframe.removeAt(2)
        val streamBegan = TimeSource.Monotonic.markNow()
        mac.send(keyframe)
        mac.send(mac.picture())
        // One request may be lost on the way, so it is repeated: here first 150 ms into the stream
        // and then every 100 ms.
        val requests = ArrayList<Pair<String, ComparableTimeMark>>()
        until("four requests", 5.seconds) {
            requests += mac.timedRequests()
            requests.size >= 4
        }
        assertTrue(requests.all { it.first == "keyframe request" }, "${requests.map { it.first }}")
        // Never sooner than that. A request is timed as it is sent, after the receiver decided on
        // it, and a busy machine can hold one send back until the next is nearly due; but a late
        // send only comes later, so each request is held against the start of the stream.
        for ((index, request) in requests.withIndex()) {
            val earliest = (150 + 100 * index).milliseconds
            val after = request.second - streamBegan
            assertTrue(after >= earliest, "request ${index + 1} after $after")
        }

        mac.send(mac.picture(keyframe = true))
        mac.settle()
        mac.requests()
        Thread.sleep(400)
        assertTrue(mac.requests().all { it.startsWith("ack") })
    }

    /**
     * A decoder that fails cannot use a refresh picture, which builds on pictures it no longer
     * has; once pictures have been acknowledged only a full keyframe will do.
     */
    @Test fun aDecoderThatMustStartOverGetsAFullKeyframeAndNothingBeforeIt() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        mac.send(mac.picture())
        mac.settle()
        mac.requests()
        val before = mac.events.size

        mac.receiver.requestKeyframe(0)
        assertTrue(mac.nextRequests("the keyframe request").all { it == "keyframe request" })
        mac.send(mac.picture())
        mac.send(mac.picture(refresh = true))
        mac.settle()
        assertEquals(before, mac.events.size)
        assertTrue(mac.requests().all { it == "keyframe request" })
        Thread.sleep(350)
        val repeats = mac.requests()
        assertTrue(repeats.isNotEmpty() && repeats.all { it == "keyframe request" }, "$repeats")

        mac.send(mac.picture(keyframe = true))
        val restart = mac.currentTimestamp
        mac.settle()
        assertEquals("keyframe $restart", mac.events.last())
        assertEquals(listOf("ack $restart"), mac.requests().filter { it.startsWith("ack") })
        // From here a loss is again mended the cheap way.
        val broken = mac.picture(fragments = 8)
        broken.removeAt(1)
        mac.send(broken)
        assertTrue(mac.nextRequests("the refresh request").all { it == "refresh request 1280x800" })
    }

    /**
     * An acknowledgement can come late, from a decoder thread, for a picture decoded before the
     * decoder failed. It must not let a refresh picture through while a keyframe is required: the
     * refresh builds on pictures the failed decoder no longer holds.
     */
    @Test fun aLateAcknowledgementDoesNotLetARefreshThroughWhileAKeyframeIsRequired() = withMac(FakeMac(decodes = false)) { mac ->
        mac.send(mac.picture(keyframe = true))
        val first = mac.currentTimestamp
        mac.settle()
        mac.receiver.acknowledge(0, FakeMac.MEDIA_SSRC, first)
        mac.requests()
        val before = mac.events.size

        mac.receiver.requestKeyframe(0)
        assertTrue(mac.nextRequests("the keyframe request").all { it == "keyframe request" })
        // The decoder thread acknowledges the keyframe only now.
        mac.receiver.acknowledge(0, FakeMac.MEDIA_SSRC, first)
        mac.send(mac.picture(refresh = true))
        mac.settle()
        assertEquals(before, mac.events.size, "a refresh picture was delivered to a decoder that needs a keyframe")
        Thread.sleep(350)
        assertTrue(mac.requests().filterNot { it.startsWith("ack") }.all { it == "keyframe request" })

        mac.send(mac.picture(keyframe = true))
        mac.settle()
        assertEquals("keyframe ${mac.currentTimestamp}", mac.events.last())
    }

    /**
     * A Mac discards a request made within a second of its last keyframe or refresh picture and
     * never makes up for it, so with the real timing a request is held until that second is over.
     */
    @Test fun requestsWaitOutTheMacsSecond() = withMac(FakeMac(timing = MediaStreamReceiver.Timing())) { mac ->
        val began = TimeSource.Monotonic.markNow()
        mac.send(mac.picture(keyframe = true))
        mac.settle()
        val broken = mac.picture(fragments = 8)
        broken.removeAt(1)
        mac.send(broken)
        mac.settle()
        assertEquals("loss", mac.events.last())
        val wait = 800.milliseconds - began.elapsedNow()
        if (wait.isPositive()) Thread.sleep(wait.inWholeMilliseconds)
        val early = mac.requests()
        // Only meaningful if this really looked before the second was up; a busy machine may not have.
        if (began.elapsedNow() < 1000.milliseconds) {
            assertTrue(early.all { it.startsWith("ack") }, "asked while the Mac would not listen")
        }
        val earlyRequests = early.filter { !it.startsWith("ack") }
        val requests = earlyRequests.ifEmpty { mac.nextRequests("the refresh request", 2.seconds) }
        assertTrue(requests.isNotEmpty() && requests.all { it == "refresh request 1280x800" }, "$requests")
    }

    /**
     * A Mac reads a report block out of every receiver report, whether one is there or not, so
     * once pictures flow the report says what arrived and echoes the Mac's own report.
     */
    @Test fun receiverReportsSayWhatArrivedAndEchoTheSendersReport() = withMac(FakeMac()) { mac ->
        val keyframe = mac.picture(keyframe = true)
        keyframe.removeAt(5)
        keyframe.removeAt(2)
        mac.send(keyframe)
        mac.sendSenderReport(ntpSeconds = 0xAAAA_1234u, ntpFraction = 0x5678_BBBBu)
        var blocks: List<List<UInt>> = emptyList()
        until("a receiver report with a block", 2500.milliseconds) {
            blocks = mac.receptionReports()
            blocks.any { it[4] != 0u }
        }
        val block = assertNotNull(blocks.lastOrNull { it[4] != 0u })
        assertEquals(FakeMac.MEDIA_SSRC, block[0])
        // Two of seven were lost: the running total, and the fraction since the report before.
        assertEquals(2u, block[1] and 0x00ff_ffffu)
        assertEquals(mac.lastSequence.toUInt(), block[2] and 0xffffu)
        // The middle of the sender's clock, and how long it has been held: under three seconds, not zero.
        assertEquals(0x1234_5678u, block[4])
        assertTrue(block[5] > 0u && block[5] < 3u * 65536u, "${block[5]}")
    }

    @Test fun packetsUnderAnotherKeyAreCountedAndIgnored() = withMac(FakeMac()) { mac ->
        val stranger = SRTPSession(SRTPSession.Direction.OUTBOUND, key(7).bytes)
        val packet = bytes(0x80, 100, 0, 1, 0, 0, 0, 1, 0, 0, 0, 9) + ByteArray(40) { 1 }
        mac.channel.arrive(stranger.protect(packet))
        mac.channel.arrive(bytes(1, 2, 3))
        // A replay of a real packet is refused as well.
        val keyframe = mac.picture(keyframe = true)
        mac.send(keyframe)
        mac.channel.arrive(keyframe[0])
        mac.settle()
        assertEquals(1, mac.events.size)
        assertEquals(3, mac.receiver.videoStatistics(0).rejected)
    }

    /**
     * A Mac sends each offer's stream under new SSRCs. A straggler of the old stream must not be
     * taken for yet another new one, which would throw away the stream that just started.
     */
    @Test fun aStragglerOfAReplacedStreamIsTurnedAwayUnread() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        mac.settle()
        val straggler = mac.picture()
        mac.mediaSSRC = 0x0D15_EA5Eu
        mac.sequence = 30_000u
        mac.send(mac.picture(keyframe = true))
        val fresh = mac.currentTimestamp
        mac.settle()
        mac.send(straggler)
        mac.send(mac.picture())
        mac.settle()
        assertEquals(listOf("keyframe $fresh", "picture ${fresh + 400u}"), mac.events.takeLast(2))
        val statistics = mac.receiver.videoStatistics(0)
        assertEquals(straggler.size, statistics.stalePackets)
        assertEquals(0, statistics.rejected)
        assertEquals(0, statistics.losses)
    }

    /** For a new offer with new keys: what is under way is dropped, and the new keys are taken up. */
    @Test fun aNewOfferStartsEveryLegAfresh() = withMac(FakeMac()) { mac ->
        mac.send(mac.picture(keyframe = true))
        mac.settle()
        val offer = FakeMac.offer.copy(
            videos = listOf(
                FakeMac.offer.videos[0].copy(
                    keys = MediaLegKeys(viewerToServer = key(90), serverToViewer = key(150)),
                    ssrc = 0x7777_8888u, width = 2880u, height = 1800u,
                ),
            ),
        )
        val late = mac.picture()
        mac.receiver.beginStream(offer)
        mac.takeUp(offer, newSSRC = 0x0D15_EA5Eu)
        // A late packet of the old stream is turned away unread.
        mac.send(late)
        mac.send(mac.picture())
        mac.send(mac.picture(keyframe = true))
        val fresh = mac.currentTimestamp
        mac.settle()
        assertEquals("keyframe $fresh", mac.events.last())
        assertEquals(2, mac.events.size)
        assertEquals(late.size, mac.receiver.videoStatistics(0).stalePackets)
        // Replies go out under the new keys and the new SSRC, with the new size.
        mac.send(mac.picture(fragments = 8).drop(2))
        mac.settle()
        assertTrue(mac.nextRequests("the refresh request").all { it == "refresh request 2880x1800" })
    }

    /**
     * After a spell in the background a Mac's numbering is further on than SRTP's rollover guess
     * can follow, and reads as old. The stream carries on all the same.
     */
    @Test fun aJumpAheadOfMoreThanHalfTheNumberSpaceIsFollowed() = withMac(FakeMac()) { mac ->
        mac.sequence = 60_000u
        mac.send(mac.picture(keyframe = true))
        mac.send(mac.picture())
        mac.settle()
        // 40 000 packets later, past a wrap of the numbering.
        mac.skipAhead(40_000)
        Thread.sleep(600)
        mac.send(mac.picture())
        mac.send(mac.picture(keyframe = true))
        val resumed = mac.currentTimestamp
        mac.send(mac.picture())
        mac.settle()
        assertEquals(listOf("loss", "keyframe $resumed", "picture ${resumed + 400u}"), mac.events.takeLast(3))
    }

    /** Decoding happens on the leg's own thread, so a slow decoder does not stop the socket being read. */
    @Test fun aSlowHandlerDoesNotHoldUpTheSocket() = withMac(FakeMac()) { mac ->
        mac.log.stall.set(300.milliseconds)
        mac.send(mac.picture(keyframe = true))
        val began = TimeSource.Monotonic.markNow()
        repeat(5) { mac.send(mac.picture()) }
        assertTrue(began.elapsedNow() < 150.milliseconds)
        until("every picture", 2.seconds) { mac.events.size == 6 }
    }

    @Test fun soundIsPutInOrderAndOtherPayloadsAreRefused() = withMac(FakeMac()) { mac ->
        val packets = (0 until 6).map { mac.audioPacket() }
        for (index in listOf(0, 2, 1, 3, 5, 4)) mac.audioChannel.arrive(packets[index])
        mac.audioChannel.arrive(mac.audioPacket(payloadType = 100))
        mac.settle()
        val timestamps = synchronized(mac.log) { mac.log.audio.toList() }
        assertEquals((7000 until 7006).map { it.toUInt() * 480u }, timestamps)
        assertEquals(1, mac.receiver.audioStatistics.rejected)
    }

    /**
     * Apple's viewer sends the sound leg a receiver report with a block, then a source
     * description with an empty name: 58 bytes protected. Without the block the Mac reads garbage.
     */
    @Test fun theSoundLegReportsLikeApplesViewer() = withMac(FakeMac()) { mac ->
        repeat(4) { mac.audioChannel.arrive(mac.audioPacket()) }
        mac.audioPacket() // lost
        mac.audioChannel.arrive(mac.audioPacket())
        until("a sound report with a block", 2500.milliseconds) {
            mac.audioChannel.sent.any { it.size == 58 }
        }
        val report = assertNotNull(mac.audioReports().lastOrNull { it.size == 44 })
        assertContentEquals(bytes(0x81, 201, 0, 7), report.copyOfRange(0, 4))
        assertContentEquals(bytes(0x51, 0x50, 0x51, 0x50), report.copyOfRange(8, 12))
        assertContentEquals(bytes(0, 0, 1), report.copyOfRange(13, 16)) // one lost
        assertContentEquals(bytes(0x81, 202, 0, 2, 0x11, 0x11, 0x22, 0x22, 1, 0, 0, 0), report.copyOfRange(32, report.size))
    }

    @Test fun nothingIsDeliveredAfterStop() {
        val mac = FakeMac()
        mac.send(mac.picture(keyframe = true))
        mac.settle()
        mac.receiver.stop()
        mac.send(mac.picture())
        mac.settle()
        assertEquals(1, mac.events.size)
    }

    /** Not upstream: the receiver keeps time by the clock it is given, so a test can move it. */
    @Test fun theReceiverKeepsTimeByTheClockItIsGiven() {
        val clock = TestTimeSource()
        withMac(FakeMac(clock = clock)) { mac ->
            mac.send(mac.picture(keyframe = true))
            // The first packets wait for stragglers until the test's clock passes the start-up hold.
            mac.settle()
            assertTrue(mac.events.isEmpty())
            clock += 20.milliseconds
            until("the keyframe", 1.seconds) { mac.events.size == 1 }
            mac.sendSenderReport(ntpSeconds = 0u, ntpFraction = 0x1111_0000u)
            mac.settle()
            clock += 1500.milliseconds
            mac.receiver.sendPeriodicReports(20)
            val block = assertNotNull(mac.receptionReports().lastOrNull { it[4] != 0u })
            // Exactly 1.5 s held, in units of 1/65536 s.
            assertEquals(98_304u, block[5])
        }
    }
}

/** The watchdog's verdict on a picture leg, from its counters alone. */
class MediaHealthTest {
    private val start = TestTimeSource().markNow()

    private fun health(heard: Duration?, waiting: Duration? = null, now: Duration, epoch: Duration = Duration.ZERO): MediaLegStatistics.Health {
        val statistics = MediaLegStatistics()
        statistics.lastAuthenticPacket = heard?.let { start + it }
        statistics.waitingForRestartSince = waiting?.let { start + it }
        return statistics.health(start + now, start + epoch, silenceLimit = 8.seconds, repairLimit = 15.seconds)
    }

    @Test fun aLegThatKeepsReportingIsHealthyHoweverStillTheScreen() {
        assertEquals(MediaLegStatistics.Health.HEALTHY, health(heard = 99.seconds, now = 100.seconds))
        assertEquals(MediaLegStatistics.Health.HEALTHY, health(heard = 93.seconds, now = 100.seconds))
    }

    @Test fun silenceIsCountedFromTheLastAuthenticPacket() {
        assertEquals(MediaLegStatistics.Health.SILENT, health(heard = 92.seconds, now = 100.seconds))
        assertEquals(MediaLegStatistics.Health.SILENT, health(heard = 10.seconds, now = 100.seconds))
    }

    @Test fun aLegThatNeverSpokeIsGivenItsTimeFromTheEpoch() {
        assertEquals(MediaLegStatistics.Health.HEALTHY, health(heard = null, now = 7.seconds))
        assertEquals(MediaLegStatistics.Health.SILENT, health(heard = null, now = 8.seconds))
    }

    /** Sockets do not run in the background, so what was heard before the app came back says nothing. */
    @Test fun timeInTheBackgroundDoesNotCount() {
        assertEquals(MediaLegStatistics.Health.HEALTHY, health(heard = 10.seconds, now = 105.seconds, epoch = 100.seconds))
        assertEquals(MediaLegStatistics.Health.SILENT, health(heard = 10.seconds, now = 108.seconds, epoch = 100.seconds))
        assertEquals(
            MediaLegStatistics.Health.HEALTHY,
            health(heard = 104.seconds, waiting = 20.seconds, now = 105.seconds, epoch = 100.seconds),
        )
    }

    @Test fun picturesBrokenForTooLongAreUnrepaired() {
        assertEquals(MediaLegStatistics.Health.HEALTHY, health(heard = 99.seconds, waiting = 90.seconds, now = 100.seconds))
        assertEquals(MediaLegStatistics.Health.UNREPAIRED, health(heard = 99.seconds, waiting = 85.seconds, now = 100.seconds))
        // Silence is the plainer finding when both hold.
        assertEquals(MediaLegStatistics.Health.SILENT, health(heard = 80.seconds, waiting = 70.seconds, now = 100.seconds))
    }

    @Test fun lossIsTheShareOfNumberedPacketsThatNeverCame() {
        val statistics = MediaLegStatistics(packets = 3296, expectedPackets = 4618)
        assertEquals(0.286, statistics.lostShareSince(), 0.001)
    }

    @Test fun tooFewPacketsSayNothingAboutLoss() {
        assertEquals(0.0, MediaLegStatistics(packets = 100, expectedPackets = 199).lostShareSince())
    }

    /** After a long clean stretch, only what came since the restart tells whether the path got worse. */
    @Test fun lossCanBeMeasuredFromALaterPoint() {
        val statistics = MediaLegStatistics(packets = 100_000 + 700, expectedPackets = 100_000 + 1_000)
        assertTrue(statistics.lostShareSince() < MediaLegStatistics.HEAVY_LOSS)
        assertEquals(0.3, statistics.lostShareSince(packetsBefore = 100_000, expectedBefore = 100_000), 0.001)
    }

    @Test fun moreArrivingThanNumberedIsNoLoss() {
        // Duplicates can make the count run ahead of the numbering.
        assertEquals(0.0, MediaLegStatistics(packets = 520, expectedPackets = 500).lostShareSince())
    }
}

private fun <T> MutableList<T>.swap(a: Int, b: Int) {
    val value = this[a]
    this[a] = this[b]
    this[b] = value
}
