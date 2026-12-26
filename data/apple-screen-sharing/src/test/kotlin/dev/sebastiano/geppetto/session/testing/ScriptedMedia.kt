// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/ScriptedMac.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin, and only the datagram half: the Mac's picture leg
// sends over real UDP on loopback instead of an in-memory ScriptedDatagramChannel, and its pictures
// are a tiny fake HEVC stream (parameter sets, then one fragmented picture) instead of H.264 from
// the system's encoder. Each picture is protected with the ported SRTP code and laid out as
// MediaStreamReceiverTest's FakeMac lays it out. Sound is not sent. Also holds ScriptedMacServer,
// which serves scripted Macs over TCP on loopback.
package dev.sebastiano.geppetto.session.testing

import dev.sebastiano.geppetto.ard.media.MediaLegKeys
import dev.sebastiano.geppetto.ard.srtp.SRTPSession
import dev.sebastiano.geppetto.session.transport.DatagramChannel
import dev.sebastiano.geppetto.session.transport.DatagramOptions
import dev.sebastiano.geppetto.session.transport.TransportProvider
import dev.sebastiano.geppetto.session.transport.UDPDatagramChannel
import java.io.ByteArrayOutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import java.nio.channels.DatagramChannel as NioDatagramChannel

/**
 * The Mac's end of the media path, over UDP on loopback.
 *
 * A Mac sends from its ports to the same port numbers on the viewer, which on one machine cannot
 * both be bound. So the Mac's sockets here are bound to ports of their own, and [transport], the
 * viewer's provider, sends each leg there instead of to the port the Mac named. The viewer still
 * binds the named ports ([namedPorts]), as it would with a real Mac.
 */
class ScriptedMediaPath(
    /** How often a picture goes out. */
    val pictureInterval: Duration = 40.milliseconds,
    /** Every this many pictures is a keyframe, besides the first and those asked for. */
    val keyframeInterval: Int = 30,
) : AutoCloseable {
    private val loopback = InetAddress.getLoopbackAddress()

    /** The Mac's own sockets, bound first so that none of them can take a port the viewer is to bind. */
    private val macChannels: List<NioDatagramChannel> = List(3) { NioDatagramChannel.open().bind(InetSocketAddress(loopback, 0)) }

    /**
     * Each named port stays bound here until the viewer opens its socket on it, so nothing else
     * (another socket of this test run, or of the system) takes it in between.
     */
    private val reservations = java.util.concurrent.ConcurrentHashMap<Int, DatagramSocket>()

    /** The ports the Mac names: sound, then two picture ports. Free ports, all 1024 or above. */
    val namedPorts: List<Int> = List(3) {
        val socket = reservePort()
        reservations[socket.localPort] = socket
        socket.localPort
    }

    /** The Mac's own socket for each port it names. */
    private val macSockets: Map<Int, NioDatagramChannel> = namedPorts.zip(macChannels).toMap()

    private fun macPort(named: Int): Int = (macSockets.getValue(named).localAddress as InetSocketAddress).port

    /** The viewer's way to the Mac: every leg goes to the Mac's socket for the port it was named. */
    val transport: TransportProvider = object : TransportProvider {
        override val isTunnelled = false
        override val supportsDatagrams = true

        override fun openDatagramChannel(options: DatagramOptions): DatagramChannel {
            val named = options.remotePort.toInt()
            options.localPort?.let { reservations.remove(it.toInt())?.close() }
            val remote = if (named in macSockets) macPort(named) else named
            return UDPDatagramChannel.open(loopback, options.copy(remotePort = remote.toUShort()))
        }
    }

    /** Whether the Mac sends anything at all (a path that blocks datagrams when false). */
    @Volatile
    var sendsMedia = true

    private val lock = Any()
    private var sender: ScheduledExecutorService? = null
    private var readers = ArrayList<Thread>()
    private var outbound: SRTPSession? = null
    private var inbound: SRTPSession? = null
    private var mediaSSRC = 0x0BAD_0000u
    private var sequence: UShort = 100u
    private var timestamp: UInt = 9000u
    private var picturesSent = 0
    private var keyframeWanted = true
    private val sentPictures = ArrayList<Pair<UInt, Boolean>>()
    private val acks = ArrayList<UInt>()
    private var keyframeRequestCount = 0
    private var streams = 0

    /** The timestamps of the pictures sent, and whether each was a keyframe. */
    val sent: List<Pair<UInt, Boolean>> get() = synchronized(lock) { sentPictures.toList() }

    /** The timestamps the viewer acknowledged, in order. */
    val acknowledgements: List<UInt> get() = synchronized(lock) { acks.toList() }

    val keyframeRequests: Int get() = synchronized(lock) { keyframeRequestCount }

    /** How many streams the Mac has started (one per answered offer). */
    val streamCount: Int get() = synchronized(lock) { streams }

    /**
     * Starts the stream an answered offer agreed: the first picture leg, under [keys], to the viewer's
     * picture port. Replaces a stream already running, as a Mac's new offer does.
     */
    fun start(keys: List<MediaLegKeys>) {
        stopMedia()
        val leg = keys.first()
        val socket = macSockets.getValue(namedPorts[1])
        synchronized(lock) {
            if (!socket.isConnected) socket.connect(InetSocketAddress(loopback, namedPorts[1]))
            outbound = SRTPSession(SRTPSession.Direction.OUTBOUND, leg.serverToViewer.bytes)
            inbound = SRTPSession(SRTPSession.Direction.INBOUND, leg.viewerToServer.bytes)
            mediaSSRC += 1u
            keyframeWanted = true
            streams += 1
        }
        if (!sendsMedia) return
        val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "scripted-mac-media").apply { isDaemon = true } }
        synchronized(lock) { sender = executor }
        executor.scheduleAtFixedRate({ runCatching { sendPicture(socket) } }, 0, pictureInterval.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        startReader(socket)
    }

    /** Stops sending, as a Mac whose path went away. */
    fun stopMedia() {
        val executor = synchronized(lock) { sender.also { sender = null } }
        // Not shutdownNow: an interrupt that lands while a picture is being sent closes the channel,
        // and the next stream on this port would find it closed.
        executor?.shutdown()
        executor?.awaitTermination(1, TimeUnit.SECONDS)
    }

    private fun startReader(socket: NioDatagramChannel) {
        synchronized(lock) { if (readers.isNotEmpty()) return }
        val thread = Thread({
            val buffer = ByteBuffer.allocate(65536)
            while (true) {
                buffer.clear()
                try {
                    socket.receive(buffer) ?: break
                } catch (_: Exception) {
                    break
                }
                buffer.flip()
                val datagram = ByteArray(buffer.remaining()).also { buffer.get(it) }
                readViewer(datagram)
            }
        }, "scripted-mac-rtcp").apply { isDaemon = true }
        synchronized(lock) { readers += thread }
        thread.start()
    }

    /** One datagram from the viewer: its reports, acknowledgements and requests. */
    private fun readViewer(datagram: ByteArray) {
        synchronized(lock) {
            val clear = runCatching { inbound?.unprotectRTCP(datagram) }.getOrNull() ?: return
            var offset = 0
            while (offset + 8 <= clear.size) {
                val format = clear[offset].toInt() and 0x1f
                val type = clear[offset + 1].toInt() and 0xff
                val length = ((((clear[offset + 2].toInt() and 0xff) shl 8) or (clear[offset + 3].toInt() and 0xff)) + 1) * 4
                val end = minOf(clear.size, offset + length)
                val packet = clear.copyOfRange(offset, end)
                when {
                    type == 204 && packet.size >= 16 && !packet.copyOfRange(8, 12).contentEquals("RCTL".toByteArray()) ->
                        acks += u32(packet, packet.size - 4)
                    type == 206 && format == 1 -> {
                        keyframeRequestCount += 1
                        keyframeWanted = true
                    }
                    type == 206 && format == 2 -> keyframeWanted = true
                }
                offset += length
            }
        }
    }

    private fun sendPicture(socket: NioDatagramChannel) {
        val packets = synchronized(lock) {
            val keyframe = keyframeWanted || picturesSent % keyframeInterval == 0
            keyframeWanted = false
            picturesSent += 1
            timestamp += 1500u
            sentPictures += timestamp to keyframe
            picture(keyframe)
        }
        for (packet in packets) socket.write(ByteBuffer.wrap(packet))
    }

    /**
     * The packets of one picture: a keyframe's parameter sets in one aggregation packet, then the
     * picture in fragments. The Mac's header extension carries the acknowledgement mark and the
     * picture's packet count.
     */
    private fun picture(keyframe: Boolean, fragments: Int = 3): List<ByteArray> {
        val payloads = ArrayList<ByteArray>()
        if (keyframe) {
            val parameters = ByteArrayOutputStream()
            parameters.write(48 shl 1)
            parameters.write(0x01)
            for (unit in listOf(nal(32), nal(33), nal(34))) {
                parameters.write(0)
                parameters.write(unit.size)
                parameters.write(unit)
            }
            payloads += parameters.toByteArray()
        }
        val type = if (keyframe) 19 else 1
        for (index in 0 until fragments) {
            var header = type
            if (index == 0) header = header or 0x80
            if (index == fragments - 1) header = header or 0x40
            payloads += byteArrayOf((49 shl 1).toByte(), 0x01, header.toByte()) + ByteArray(200) { index.toByte() }
        }
        val session = outbound ?: return emptyList()
        return payloads.mapIndexed { index, payload ->
            val packet = ByteArrayOutputStream()
            packet.write(0x90)
            packet.write((if (index == payloads.size - 1) 0x80 else 0) or 100)
            packet.write(sequence.toInt() shr 8)
            packet.write(sequence.toInt() and 0xff)
            writeU32(packet, timestamp)
            writeU32(packet, mediaSSRC)
            val profile = 0x9301 or 0x0010
            for (byte in intArrayOf(profile shr 8, profile and 0xff, 0, 1, 0, payloads.size, 0, 1)) packet.write(byte)
            packet.write(payload)
            sequence++
            session.protect(packet.toByteArray())
        }
    }

    override fun close() {
        stopMedia()
        for (socket in macSockets.values) runCatching { socket.close() }
        for (socket in reservations.values) runCatching { socket.close() }
        reservations.clear()
        val threads = synchronized(lock) { readers.toList() }
        for (thread in threads) thread.join(1000)
    }

    companion object {
        /** A two-byte HEVC NAL header of the given type, then a few bytes of body. */
        fun nal(type: Int, size: Int = 6): ByteArray =
            byteArrayOf((type shl 1).toByte(), 0x01) + ByteArray(size) { type.toByte() }

        private fun writeU32(output: ByteArrayOutputStream, value: UInt) {
            output.write((value shr 24).toInt() and 0xff)
            output.write((value shr 16).toInt() and 0xff)
            output.write((value shr 8).toInt() and 0xff)
            output.write(value.toInt() and 0xff)
        }

        private fun u32(bytes: ByteArray, offset: Int): UInt =
            ((bytes[offset].toInt() and 0xff) shl 24 or ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)).toUInt()

        /** A UDP port that was free a moment ago, 1024 or above. */
        fun freePort(): Int = reservePort().use { it.localPort }

        /**
         * A socket bound to a free UDP port, on every address as the viewer binds it.
         *
         * The port comes from below every system's ephemeral range (32768 on Linux, 49152 on macOS
         * and Windows). A reservation is closed just before the viewer binds the port, and in that
         * moment any socket bound to port 0, in this process or another (a DNS lookup, a parallel
         * build), could take an ephemeral port. Nothing takes a port outside that range unless it
         * asks for it by number.
         */
        fun reservePort(): DatagramSocket {
            while (true) {
                val socket = DatagramSocket(null)
                try {
                    socket.reuseAddress = false
                    socket.bind(InetSocketAddress(RESERVED_PORTS.random()))
                    return socket
                } catch (_: java.net.SocketException) {
                    socket.close()
                }
            }
        }

        /** Above the well-known ports, below every ephemeral range. */
        private val RESERVED_PORTS = 10_000 until 32_768
    }
}

/**
 * Serves scripted Macs over TCP on loopback: each connection gets a Mac of its own, bridged to the
 * socket through an in-memory pipe.
 */
class ScriptedMacServer(
    options: ScriptedMac.Options,
    /** Called with each new Mac before it reads a byte. */
    private val onNewMac: (ScriptedMac) -> Unit = {},
) : AutoCloseable {
    val transport = ScriptedMacTransport(options)
    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    private val sockets = ArrayList<Socket>()

    init {
        Thread({
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                synchronized(sockets) { sockets += socket }
                val pipe = transport.openStream()
                onNewMac(transport.latest)
                bridge(socket, pipe)
            }
        }, "scripted-mac-accept").apply { isDaemon = true }.start()
    }

    private fun bridge(socket: Socket, pipe: PipeStream) {
        Thread({
            val input = socket.getInputStream()
            val buffer = ByteArray(65536)
            try {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    runBlocking { pipe.write(buffer.copyOf(count)) }
                }
            } catch (_: Exception) {
            } finally {
                runBlocking { pipe.close() }
            }
        }, "scripted-mac-in").apply { isDaemon = true }.start()
        Thread({
            val output = socket.getOutputStream()
            try {
                while (true) {
                    val chunk = runBlocking { pipe.read(65536) } ?: break
                    output.write(chunk)
                    output.flush()
                }
            } catch (_: Exception) {
            } finally {
                runCatching { socket.close() }
            }
        }, "scripted-mac-out").apply { isDaemon = true }.start()
    }

    override fun close() {
        runCatching { server.close() }
        synchronized(sockets) { for (socket in sockets) runCatching { socket.close() } }
        transport.shutDown()
    }
}
