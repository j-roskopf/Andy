// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/ScriptedMac.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin with coroutines. The Mac's SRP arithmetic uses
// java.math.BigInteger and its own PBKDF2, because SRPLogin's internals are not visible outside
// :ard. Of the High Performance part only the control channel is ported: layouts and port
// messages for display configurations, answers and refusals for media offers. The datagram half
// (MediaState legs, keyframes, sender reports, viewerSent, ScriptedDatagramChannel,
// ScriptedH264Encoder, the datagram side of ScriptedMacTransport) is left for the session engine
// port, which can add it through `onMediaStreamStarted`. Touch reports are recorded as raw bytes
// (DigitizerReport is not ported).
package dev.sebastiano.geppetto.session.testing

import dev.sebastiano.geppetto.ard.crypto.AES128
import dev.sebastiano.geppetto.ard.crypto.Digest
import dev.sebastiano.geppetto.ard.crypto.RecordKeys
import dev.sebastiano.geppetto.ard.crypto.RecordOpener
import dev.sebastiano.geppetto.ard.crypto.RecordSealer
import dev.sebastiano.geppetto.ard.crypto.VNCPasswordLogin
import dev.sebastiano.geppetto.ard.media.MediaKey
import dev.sebastiano.geppetto.ard.media.MediaLegKeys
import dev.sebastiano.geppetto.ard.protocol.ClientMessageType
import dev.sebastiano.geppetto.ard.protocol.DisplayLayout
import dev.sebastiano.geppetto.ard.protocol.Encoding
import dev.sebastiano.geppetto.ard.protocol.InflateStream
import dev.sebastiano.geppetto.ard.protocol.MessageBitmap
import dev.sebastiano.geppetto.ard.protocol.ServerMessageType
import dev.sebastiano.geppetto.ard.protocol.SessionSelectAnswer
import dev.sebastiano.geppetto.ard.protocol.SessionSelectCommand
import dev.sebastiano.geppetto.ard.protocol.SessionSelectOffer
import dev.sebastiano.geppetto.ard.protocol.SessionSelectResult
import dev.sebastiano.geppetto.ard.protocol.VirtualDisplayMode
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.math.BigInteger
import java.net.URI
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The server's end of Apple's protocol, enough of it to carry a Standard-mode session: the
 * version exchange, the logins (VNC password, Diffie-Hellman, SRP), the extended initialisation,
 * session select, the switch to encrypted records, a display layout, and the picture as zlib or as
 * Adaptive tiles.
 *
 * Written from the protocol notes, not from the client (though it shares the client's crypto
 * primitives). The live suite proves the client against a real Mac; this covers what a real Mac
 * cannot be made to do on demand: refusals, wrong passwords, hang-ups, streams cut at every byte.
 */
class ScriptedMac(private val stream: PipeStream, val options: Options = Options()) {
    sealed class Failure(message: String) : Exception(message) {
        class ViewerHungUp : Failure("the viewer hung up")

        class Unexpected(detail: String) : Failure(detail)
    }

    data class Options(
        val username: String = "tester",
        val password: String = "s3cret",
        val name: String = "Scripted Mac",
        val width: Int = 64,
        val height: Int = 48,
        /** What the Mac says first. A viewer must see `RFB 003.889` to speak Apple's dialect. */
        val version: String = "RFB 003.889\n",
        /**
         * A real Mac also offers 36 (SRP). Left out by default: SRP's 4096-bit arithmetic takes
         * a while, and most tests are about what comes after the login.
         */
        val securityTypes: List<Int> = listOf(30, 33, 35),
        /**
         * SRP only: screensharingd on macOS 15.6, which never recovers from misreading message 1:
         * the login goes no further and the Mac records it ([Record.misreadFirstMessage]).
         */
        val loopsOnAMisreadFirstMessage: Boolean = false,
        /**
         * A Mac whose ServerInit had "set encryption" (0x12) taken out of its message list on the
         * way, by something between it and the viewer.
         */
        val stripsSetEncryption: Boolean = false,
        /** SRP only: answer a correct proof with a wrong one, as something posing as the Mac would. */
        val forgesSRPProof: Boolean = false,
        /** SRP only: the options the Mac insists on, as screensharingd does. */
        val requiredSRPOptions: List<String> = listOf("replay_detection", "kdf=SALTED-SHA512-PBKDF2"),
        /** Set to refuse every viewer before the login, with this reason. */
        val refusal: String? = null,
        /** Answers ClientInit with a plain RFB name instead of Apple's extended initialisation. */
        val answersInPlainForm: Boolean = false,
        /**
         * Serves as wayshare does on Linux: SRP over RFC 5054's 2048-bit group, message 1 without
         * the type byte again, a flags word that is only the display count, and a bitmap with
         * `SetEncryption` only when [wayshareEncrypts]. Offer `[36]` with it.
         */
        val isWayshare: Boolean = false,
        /**
         * wayshare only: offer the record layer, as `--stream-encryption` does. It sends the keys
         * once the viewer asks, and drops a viewer whose switch to records comes before them.
         */
        val wayshareEncrypts: Boolean = true,
        /** Someone else is at the console: a viewer that asks gets a session-select offer. */
        val consoleUser: String? = null,
        /**
         * The console user's answers to successive requests to share; true lets the viewer in.
         * Once they run out, requests go unanswered, as a Mac leaves them.
         */
        val consoleAnswers: List<Boolean> = listOf(true),
        /** What the session-select offer lets the viewer do. */
        val sessionSelectCommands: List<SessionSelectCommand> = listOf(SessionSelectCommand.askConsoleUser, SessionSelectCommand.logInAsSelf),
        /** Send a display layout (`0x451`). Older servers send none, only pixels. */
        val sendsLayout: Boolean = true,
        /**
         * Standard mode's layout flags. With `curtain` (Remote Management on) the Mac acts on
         * curtain requests as a real Mac does: curtained, the session leaves the console
         * (`onVirtualDisplay`, `curtain`); lowered, it returns to a locked console.
         */
        val standardLayoutFlags: DisplayLayout.Flags = DisplayLayout.Flags.onConsole,
        /**
         * How often the Mac sends its heartbeat (status 4); a Mac sends one about every 2.1 s.
         * `null` for one that has gone quiet.
         */
        val heartbeatInterval: Duration? = 2.seconds,
        val highPerformance: HighPerformanceScript = HighPerformanceScript(),
        /**
         * Name `EncryptedInputEvent` (`0x10`) among the messages the Mac takes, as a Mac does. A
         * viewer then seals every key and pointer event under the record layer's key.
         */
        val takesEncryptedInput: Boolean = true,
        /** Refuse control in the initialisation's flags: the viewer may only watch. */
        val isObserveOnly: Boolean = false,
        /**
         * Name `hidReport` among the messages the Mac takes, as macOS 27.3 does: a viewer may then
         * send touches.
         */
        val takesTouches: Boolean = false,
        /**
         * The folder under a viewer's drag when it is let go, which the Mac then names. `null` for
         * something that takes no files (an app's window, the Dock): the Mac says nothing at all.
         */
        val dropFolder: String? = "/Users/tester/Desktop",
    )

    /**
     * What a Mac does with virtual displays and media offers, on the control channel. The defaults
     * are what a Mac on macOS 27 does (see the protocol notes): a layout, then its ports, for every
     * display configuration; an answer for every offer.
     */
    data class HighPerformanceScript(
        /**
         * How long the Mac takes to make the displays of a configuration (about two seconds on
         * a real Mac; short here so tests are quick).
         */
        val layoutDelay: Duration = 20.milliseconds,
        val portsBeforeLayout: Boolean = false,
        /** Port messages repeated after the first, as a Mac does while it waits. */
        val repeatedPortMessages: Int = 0,
        val namesOneVideoPort: Boolean = false,
        /**
         * Makes the HDR displays a configuration asks for, and marks their ports HDR, as macOS 15
         * and 27 do. Otherwise every display is SDR, whatever was asked for.
         */
        val makesHDRDisplays: Boolean = true,
        /** The ports named: sound, then the two picture legs. */
        val ports: List<Int> = listOf(5900, 5901, 5902),
        /** Display configurations, counted from 0, that the Mac never answers. */
        val unansweredConfigurations: Set<Int> = emptySet(),
        /** Offers, counted from 0, that the Mac refuses with a failure of this kind and sub-code. */
        val refusedOffers: Map<Int, Pair<UInt, UInt>> = emptyMap(),
        /** The layout's flags. Without `onVirtualDisplay` the displays are not the session's. */
        val layoutFlags: DisplayLayout.Flags = DisplayLayout.Flags.onVirtualDisplay + DisplayLayout.Flags.onConsole,
        /**
         * Configurations from this one on (counted from 0) are laid out without
         * `onVirtualDisplay`, as at the Login Window after a logout.
         */
        val physicalFromConfiguration: Int = Int.MAX_VALUE,
        /** Extra bytes appended to every answer, as a later macOS might add a field. */
        val answerTrailer: ByteArray = ByteArray(0),
    )

    sealed interface Received {
        data object SetPixelFormat : Received

        data class Encodings(val list: List<Int>) : Received

        data class UpdateRequest(val incremental: Boolean, val x: Int, val y: Int, val width: Int, val height: Int) : Received

        data class Key(val keysym: UInt, val isDown: Boolean) : Received

        data class Pointer(val mask: Int, val x: Int, val y: Int) : Received

        data class Mode(val mode: Int) : Received

        data class AutoUpdate(val interval: UInt, val width: Int, val height: Int) : Received

        data object AutoPasteboard : Received

        data class SetDisplay(val id: UInt?) : Received

        data class Encryption(val command: Int) : Received

        data class Framed(val type: Int, val length: Int) : Received

        data class PasteboardFetch(val token: UInt) : Received

        /** An event message (scroll, gesture): its kind and the whole message as sent. */
        class Event(val kind: Int, val message: ByteArray) : Received {
            override fun equals(other: Any?): Boolean = other is Event && kind == other.kind && message.contentEquals(other.message)

            override fun hashCode(): Int = kind * 31 + message.contentHashCode()

            override fun toString(): String = "Event(kind=$kind, ${message.size} bytes)"
        }

        /** The requested mode of each virtual display, and whether they may be resized live. */
        data class DisplayConfiguration(val modes: List<VirtualDisplayMode>, val dynamic: Boolean) : Received

        data class MediaOffer(val videoKeys: List<MediaLegKeys>) : Received

        data class Curtain(val curtained: Boolean, val note: String) : Received

        /** A drag entering the picture, by the names of the files it carries. No names: the drag is over. */
        data class Drag(val token: UInt, val names: List<String>) : Received

        /** A request for what the drag held on the Mac carries (`0x0e`). */
        data class DragRequest(val token: UInt) : Received

        /** A touch screen report for the display with the Mac's id [display], as sent. */
        class Touch(val display: UInt, val report: ByteArray) : Received {
            override fun equals(other: Any?): Boolean = other is Touch && display == other.display && report.contentEquals(other.report)

            override fun hashCode(): Int = display.hashCode() * 31 + report.contentHashCode()
        }
    }

    /**
     * A key or pointer event that came as an `EncryptedInputEvent`, with what the plain form
     * does not carry.
     */
    class SealedInput(val event: Received, val flags: Int, /** The block as decrypted with the record layer's key. */ val block: ByteArray) {
        /** The microseconds since the viewer's event before this one (bytes 6–9 of either block). */
        val elapsedMicroseconds: UInt
            get() = (6 until 10).fold(0u) { value, index -> (value shl 8) or (block[index].toUInt() and 0xFFu) }
    }

    /** What the Mac saw. Read it through [record]. */
    class Record {
        val logins = mutableListOf<Pair<String, String>>()
        val srpLogins = mutableListOf<Pair<String, Boolean>>()

        /**
         * SRP's first message was misread: it came with the login type yet began with the type
         * again ([Options.loopsOnAMisreadFirstMessage]).
         */
        var misreadFirstMessage = false

        /** The session-select answers, with the name and password of a request to log in. */
        val sessionSelectAnswers = mutableListOf<SessionSelectAnswer>()
        val sessionLogins = mutableListOf<Pair<String, String>>()

        /** VNC-password logins, and whether the response was right. */
        val vncPasswordLogins = mutableListOf<Boolean>()
        val prelude = mutableListOf<Received>()

        /**
         * Everything the viewer sent in the session. A key or pointer event is listed the same
         * whether it came plain or sealed; the sealed ones are in [sealedInput] as well.
         */
        val messages = mutableListOf<Received>()
        val sealedInput = mutableListOf<SealedInput>()

        /** The tokens of the viewer's drags whose drop the Mac named a folder for. */
        val namedDrops = mutableListOf<UInt>()
        var isEncrypted = false

        /** The viewer closed the connection after the session began. */
        var viewerClosed = false
    }

    /** The Mac's view of its High Performance negotiation. */
    class MediaState {
        var configurations = 0
        var offers = 0

        /** The displays the latest configuration made. */
        var screens: List<VirtualDisplayMode> = emptyList()
        var nextScreenID: UInt = 0x4000u
    }

    private val recordLock = Any()
    private val recorded = Record()

    /** Reads (or changes) what the Mac recorded, under its lock. */
    fun <T> record(block: (Record) -> T): T = synchronized(recordLock) { block(recorded) }

    private val mediaLock = Any()
    private val mediaState = MediaState()

    fun <T> media(block: (MediaState) -> T): T = synchronized(mediaLock) { block(mediaState) }

    /**
     * Called once the Mac has answered a media offer, with its keys: where a datagram fake can
     * start sending pictures.
     */
    @Volatile
    var onMediaStreamStarted: ((List<MediaLegKeys>) -> Unit)? = null

    private val outbox = Channel<ByteArray>(Channel.UNLIMITED)

    /** The Mac's High Performance work, done one step at a time in order. */
    private val jobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val pixelLock = Any()
    private val pixels: ByteArray = ByteArray(options.width * options.height * 4).also { picture ->
        for (y in 0 until options.height) {
            for (x in 0 until options.width) pixel(x, y, 0).copyInto(picture, (y * options.width + x) * 4)
        }
    }

    /**
     * The Mac's side of a drag out: whether the viewer's latest pointer event marks it as the
     * owner of a drag that starts now, and whether a drag it was told of is still under way.
     */
    private var viewerHoldsLeftButton = false
    private var ownDragIsUnderWay = false
    private val dragLock = Any()

    /**
     * The viewer has closed the connection. Set as it closes, where [Record.viewerClosed] waits
     * until the Mac has read up to the close.
     */
    val isConnectionClosed: Boolean get() = stream.isIncomingClosed

    companion object {
        /** The pixel the Mac shows at a position: blue, green, red and an unused byte. */
        fun pixel(x: Int, y: Int, generation: Int): ByteArray =
            byteArrayOf((x * 3 + generation * 40).toByte(), (y * 5 + 1).toByte(), (x xor y).toByte(), 0xff.toByte())

        /**
         * The modulus of the exchange: 512 bits, the least a viewer accepts, to keep the many logins
         * of a test run quick. (The viewer checks its range, not its primality, and the arithmetic
         * agrees on both sides either way; a real Mac sends a 4096-bit prime.)
         */
        val prime: BigInteger = BigInteger.ONE.shiftLeft(512) - BigInteger.valueOf(569)

        const val OWN_DRAG_TOKEN: UInt = 1u

        private val random = SecureRandom()

        private fun randomBytes(count: Int, nonZero: Boolean = false): ByteArray =
            ByteArray(count).also { bytes ->
                random.nextBytes(bytes)
                if (nonZero) for (index in bytes.indices) if (bytes[index] == 0.toByte()) bytes[index] = 1
            }

        internal fun update(rectangles: List<RectangleSpec>): ByteArray {
            val writer = WireWriter()
            writer.u8(0)
            writer.u8(0)
            writer.u16(rectangles.size)
            for (rectangle in rectangles) {
                writer.u16(rectangle.x)
                writer.u16(rectangle.y)
                writer.u16(rectangle.width)
                writer.u16(rectangle.height)
                writer.i32(rectangle.encoding)
                writer.bytes(rectangle.body)
            }
            return writer.data
        }

        /**
         * A stand-in the writer replaces with the rectangle's pixels, deflated on the session's one
         * stream at the moment it is sent, so chunks leave in the order they were compressed.
         */
        private fun zlibMarker(x: Int, y: Int, width: Int, height: Int): ByteArray {
            val writer = WireWriter()
            writer.bytes("ZLIB".toByteArray())
            for (value in listOf(x, y, width, height)) writer.u16(value)
            return writer.data
        }

        private fun mediaReply(body: ByteArray): ByteArray {
            val rectangle = WireWriter()
            rectangle.u16(body.size)
            rectangle.bytes(body)
            return update(listOf(RectangleSpec(0, 0, 0, 0, Encoding.appleMediaStream.rawValue, rectangle.data)))
        }

        private fun clamp16(value: Long): Int = value.coerceIn(0, 0xFFFF).toInt()

        private fun layout(modes: List<VirtualDisplayMode>, flags: DisplayLayout.Flags, firstID: UInt): ByteArray {
            val payload = WireWriter()
            payload.u16(1)
            payload.u16(clamp16(modes.sumOf { it.pointWidth.toLong() }))
            payload.u16(clamp16(modes.maxOfOrNull { it.pointHeight.toLong() } ?: 0))
            payload.u16(clamp16(modes.sumOf { it.pixelWidth.toLong() }))
            payload.u16(clamp16(modes.maxOfOrNull { it.pixelHeight.toLong() } ?: 0))
            payload.u32(UInt.MAX_VALUE)
            payload.u32(flags.rawValue)
            payload.u16(modes.size)
            var pointLeft = 0
            var pixelLeft = 0
            for ((index, mode) in modes.withIndex()) {
                payload.f64(mode.pixelWidth.toDouble() / mode.pointWidth.toDouble())
                payload.f64(1.0)
                payload.u32(firstID + index.toUInt())
                for (edge in listOf(0, pointLeft, mode.pointHeight.toInt(), pointLeft + mode.pointWidth.toInt())) payload.i16(edge.coerceIn(-32768, 32767).toShort())
                for (edge in listOf(0, pixelLeft, mode.pixelHeight.toInt(), pixelLeft + mode.pixelWidth.toInt())) payload.i16(edge.coerceIn(-32768, 32767).toShort())
                val screenFlags = (if (index == 0) DisplayLayout.Screen.Flags.main.rawValue else 0u) or DisplayLayout.Screen.Flags.dynamicVirtual.rawValue
                payload.u32(screenFlags)
                payload.zeros(16)
                pointLeft += mode.pointWidth.toInt()
                pixelLeft += mode.pixelWidth.toInt()
            }
            val body = WireWriter()
            body.u16(payload.count)
            body.bytes(payload.data)
            return update(listOf(RectangleSpec(0, 0, 0, 0, Encoding.appleDisplayLayout.rawValue, body.data)))
        }

        private fun parseClientMessage(reader: WireReader): Received = parseClientMessage(reader.u8(), reader)

        /** A viewer message whose type byte has been read. */
        private fun parseClientMessage(type: UByte, reader: WireReader): Received {
            when (type) {
                ClientMessageType.setPixelFormat -> {
                    reader.skip(19)
                    return Received.SetPixelFormat
                }
                ClientMessageType.setEncodings -> {
                    reader.skip(1)
                    val count = reader.u16().toInt()
                    return Received.Encodings(List(count) { reader.i32() })
                }
                ClientMessageType.framebufferUpdateRequest -> {
                    val incremental = reader.u8().toInt() != 0
                    return Received.UpdateRequest(incremental, reader.u16().toInt(), reader.u16().toInt(), reader.u16().toInt(), reader.u16().toInt())
                }
                ClientMessageType.keyEvent -> {
                    val isDown = reader.u8().toInt() != 0
                    reader.skip(2)
                    return Received.Key(reader.u32(), isDown)
                }
                ClientMessageType.pointerEvent -> {
                    val mask = reader.u8().toInt()
                    return Received.Pointer(mask, reader.u16().toInt(), reader.u16().toInt())
                }
                ClientMessageType.setServerScaling -> {
                    reader.skip(9)
                    return Received.Framed(type.toInt(), 8)
                }
                ClientMessageType.autoFramebufferUpdate -> {
                    reader.skip(3)
                    val interval = reader.u32()
                    reader.skip(4)
                    return Received.AutoUpdate(interval, reader.u16().toInt(), reader.u16().toInt())
                }
                ClientMessageType.setDisplayConfiguration -> {
                    reader.skip(1)
                    val body = reader.sub(reader.u16().toInt())
                    body.skip(2) // version
                    val count = body.u16().toInt()
                    body.skip(4)
                    val modes = mutableListOf<VirtualDisplayMode>()
                    var dynamic = false
                    repeat(count) {
                        val descriptor = body.sub(body.u16().toInt() - 2)
                        descriptor.skip(0x78) // the name
                        dynamic = descriptor.u32() and 1u != 0u
                        descriptor.skip(4 + 8 + 8 + 4 + 4 + 2)
                        // The requested mode is the first; the presets follow.
                        val pixelWidth = descriptor.u32()
                        val pixelHeight = descriptor.u32()
                        val pointWidth = descriptor.u32()
                        val pointHeight = descriptor.u32()
                        modes += VirtualDisplayMode(pixelWidth, pixelHeight, pointWidth, pointHeight, descriptor.f64(), descriptor.u32() != 0u)
                    }
                    return Received.DisplayConfiguration(modes, dynamic)
                }
                ClientMessageType.mediaOffer -> {
                    reader.skip(1)
                    val body = reader.sub(reader.u16().toInt())
                    body.skip(6)
                    val audioLength = body.u16().toInt()
                    val videoLengths = listOf(body.u16().toInt(), body.u16().toInt()).filter { it > 0 }
                    body.skip(4 + 16 + 2 * MediaKey.LENGTH + audioLength)
                    val keys = videoLengths.map { length ->
                        val viewerToServer = MediaKey(body.take(MediaKey.LENGTH))
                        val serverToViewer = MediaKey(body.take(MediaKey.LENGTH))
                        body.skip(length)
                        MediaLegKeys(viewerToServer, serverToViewer)
                    }
                    return Received.MediaOffer(keys)
                }
                ClientMessageType.setMode -> {
                    reader.skip(1)
                    return Received.Mode(reader.u16().toInt())
                }
                ClientMessageType.pasteboardFetch -> {
                    reader.skip(3)
                    return Received.PasteboardFetch(reader.u32())
                }
                ClientMessageType.setDisplay -> {
                    val all = reader.u8().toInt() != 0
                    reader.skip(2)
                    val id = reader.u32()
                    return Received.SetDisplay(if (all) null else id)
                }
                ClientMessageType.setEncryption -> {
                    reader.skip(1)
                    val command = reader.u16().toInt()
                    reader.skip(if (command == 1) 8 else 4)
                    return Received.Encryption(command)
                }
                ClientMessageType.autoPasteboard -> {
                    reader.skip(7)
                    return Received.AutoPasteboard
                }
                ClientMessageType.event2 -> {
                    reader.skip(1)
                    val length = reader.u16()
                    val body = reader.take(length.toInt())
                    val header = WireWriter()
                    header.u8(type)
                    header.u8(0)
                    header.u16(length)
                    val kind = if (body.size >= 4) ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF) else 0
                    return Received.Event(kind, header.data + body)
                }
                ClientMessageType.viewerInfo -> {
                    reader.skip(1)
                    val length = reader.u16().toInt()
                    reader.skip(length)
                    return Received.Framed(type.toInt(), length)
                }
                ClientMessageType.setSessionVisibility -> {
                    reader.skip(1)
                    val visible = reader.u16().toInt()
                    val note = reader.sub(reader.u16().toInt())
                    return Received.Curtain(visible == 0, String(note.rest(), Charsets.UTF_8))
                }
                ClientMessageType.dragPasteboard -> {
                    reader.skip(3)
                    val token = reader.u32()
                    val inflatedLength = reader.u32().toInt()
                    val sent = reader.take(reader.u32().toInt())
                    if (inflatedLength <= 0) return Received.Drag(token, emptyList())
                    val archive = runCatching { InflateStream.inflateWhole(sent, inflatedLength) }.getOrNull()
                    if (archive == null || archive.size != inflatedLength) {
                        throw WireException.Malformed("a drag archive that does not inflate to its $inflatedLength bytes")
                    }
                    return Received.Drag(token, draggedNames(archive))
                }
                ClientMessageType.dragRequest -> {
                    reader.skip(3)
                    return Received.DragRequest(reader.u32())
                }
                ClientMessageType.hidReport -> {
                    // Little-endian, unlike everything else.
                    reader.skip(1)
                    val header = reader.take(18)
                    fun littleEndian(offset: Int, count: Int): Long =
                        (0 until count).fold(0L) { value, index -> value or ((header[offset + index].toLong() and 0xFF) shl (8 * index)) }
                    val length = littleEndian(0, 2).toInt()
                    val reportLength = littleEndian(16, 2).toInt()
                    if (littleEndian(2, 2) != 1L || length != 16 + reportLength) {
                        throw WireException.Malformed("HID report message of length $length, version ${littleEndian(2, 2)}, report $reportLength")
                    }
                    return Received.Touch(littleEndian(12, 4).toUInt(), reader.take(reportLength))
                }
                else -> throw WireException.Malformed("viewer message type $type")
            }
        }

        /** The files a drag's archive lists, by name: the last component of each `public.file-url`. */
        private fun draggedNames(archive: ByteArray): List<String> {
            val reader = WireReader(archive).sub(archive.size)
            val names = mutableListOf<String>()
            while (!reader.isAtEnd) {
                repeat(reader.u32().toInt()) {
                    val flavor = String(reader.take(reader.u32().toInt()), Charsets.UTF_8)
                    reader.skip(4)
                    repeat(reader.u32().toInt()) {
                        reader.skip(reader.u32().toInt())
                        reader.skip(reader.u32().toInt())
                    }
                    val data = reader.take(reader.u32().toInt())
                    if (flavor == "public.file-url") {
                        runCatching { URI(String(data, Charsets.UTF_8)).path }.getOrNull()?.let { names += it.trimEnd('/').substringAfterLast('/') }
                    }
                }
            }
            return names
        }

        /**
         * One message of the session. With the record layer's key, an `EncryptedInputEvent` is opened
         * and comes out as the key or pointer event inside it, with its sealed form beside it:
         *
         *     10 | flags | AES-128-ECB(block)
         *     key:     ff | down | u32 keysym | u32 microseconds | six bytes for the key's code
         *     pointer: six zero bytes | u32 microseconds | ff | mask | u16 x | u16 y
         */
        private fun parseSessionMessage(reader: WireReader, inputKey: ByteArray?): Pair<Received, SealedInput?> {
            val type = reader.u8()
            if (inputKey == null || type != ClientMessageType.encryptedInputEvent) {
                return parseClientMessage(type, reader) to null
            }
            val flags = reader.u8().toInt()
            val block = try {
                AES128.decryptECB(reader.take(16), inputKey)
            } catch (error: WireException) {
                throw error
            } catch (error: Exception) {
                throw WireException.Malformed("an input block that does not decrypt")
            }
            val bytes = IntArray(16) { block[it].toInt() and 0xFF }
            val event = if (bytes[0] == 0xff) {
                Received.Key((2..5).fold(0u) { value, index -> (value shl 8) or bytes[index].toUInt() }, bytes[1] != 0)
            } else if (bytes[10] == 0xff && (0 until 6).all { bytes[it] == 0 }) {
                Received.Pointer(bytes[11], (bytes[12] shl 8) or bytes[13], (bytes[14] shl 8) or bytes[15])
            } else {
                throw WireException.Malformed("an input block that is neither a key nor a pointer event: ${bytes.toList()}")
            }
            return event to SealedInput(event, flags, block)
        }
    }

    /** One rectangle of an update, as the Mac writes it. */
    data class RectangleSpec(val x: Int, val y: Int, val width: Int, val height: Int, val encoding: Int, val body: ByteArray)

    // Things the test makes the Mac do

    /** Queues a server message for the encrypted stream. */
    fun send(message: ByteArray) {
        outbox.trySend(message)
    }

    fun sendBell() {
        send(byteArrayOf(0x02))
    }

    /** Repaints a rectangle with a new generation of the pattern and sends it as zlib. */
    fun repaint(x: Int, y: Int, width: Int, height: Int, generation: Int) {
        synchronized(pixelLock) {
            for (row in y until y + height) {
                for (column in x until x + width) pixel(column, row, generation).copyInto(pixels, (row * options.width + column) * 4)
            }
        }
        outbox.trySend(zlibMarker(x, y, width, height))
    }

    /** Says where the Mac's pointer is now (encoding `0x44c`), in framebuffer pixels. */
    fun sendCursorPosition(x: Int, y: Int) {
        send(update(listOf(RectangleSpec(x, y, 0, 0, Encoding.appleCursorPosition.rawValue, ByteArray(0)))))
    }

    /** Sends a status notification (`MiscStatus`). */
    fun sendStatus(status: Int) {
        val writer = WireWriter()
        writer.u8(ServerMessageType.status)
        writer.u8(0)
        writer.u16(4)
        writer.u16(1)
        writer.u16(status)
        send(writer.data)
    }

    /**
     * A drag of files begins on the Mac under the pointer. A Mac announces it, unasked, to the
     * viewer it has marked as the drag's owner: the one whose pointer event had exactly the left
     * button down, and came sealed (a plain pointer event never sets the mark). Anyone else is
     * told nothing; returns whether this viewer was told.
     *
     * The announcement is one item per file, the first with the picture under the pointer beside
     * its URL. (The capture this follows carried one file.)
     */
    fun beginDrag(paths: List<String>, picturePNG: ByteArray): Boolean {
        val isOwner = synchronized(dragLock) {
            if (viewerHoldsLeftButton) ownDragIsUnderWay = true
            viewerHoldsLeftButton
        }
        if (!isOwner) return false
        val archive = WireWriter()
        fun counted(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            archive.u32(bytes.size)
            archive.bytes(bytes)
        }
        for ((index, path) in paths.withIndex()) {
            archive.u32(if (index == 0) 2 else 1) // flavors
            counted("public.file-url")
            archive.u32(0)
            archive.u32(1) // tags
            counted("com.apple.ostype")
            counted("furl")
            counted(java.io.File(path).toURI().toString())
            if (index != 0) continue
            counted("com.apple.remotedesktop.dragimage-png")
            archive.u32(0)
            archive.u32(0)
            archive.u32(picturePNG.size)
            archive.bytes(picturePNG)
        }
        val compressed = DeflateStream(level = 9).chunk(archive.data)
        val message = WireWriter()
        message.u8(ServerMessageType.dragPasteboard)
        message.zeros(3)
        message.u32(OWN_DRAG_TOKEN)
        message.u32(archive.count)
        message.u32(compressed.size)
        message.bytes(compressed)
        send(message.data)
        return true
    }

    /**
     * Says the Mac's drag is over, as a Mac does once the button has come up: the token and two
     * zero lengths.
     */
    private fun endDrag() {
        val message = WireWriter()
        message.u8(ServerMessageType.dragPasteboard)
        message.zeros(3)
        message.u32(OWN_DRAG_TOKEN)
        message.zeros(8)
        send(message.data)
    }

    /** Stops taking what the viewer sends, or starts again, as a stalled TCP path would. */
    fun stallViewer(stalled: Boolean) {
        stream.stallIncoming(stalled)
    }

    suspend fun hangUp() {
        outbox.close()
        stream.close()
    }

    // Wire helpers

    private fun layoutUpdate(flags: DisplayLayout.Flags): ByteArray {
        val payload = WireWriter()
        payload.u16(1) // version
        payload.u16(options.width / 2)
        payload.u16(options.height / 2)
        payload.u16(options.width)
        payload.u16(options.height)
        payload.u32(UInt.MAX_VALUE) // every screen
        payload.u32(flags.rawValue)
        payload.u16(1)
        payload.f64(2.0) // density
        payload.f64(1.0) // server scale
        payload.u32(77) // the screen's id
        for (edge in listOf(0, 0, options.height / 2, options.width / 2)) payload.i16(edge.toShort())
        for (edge in listOf(0, 0, options.height, options.width)) payload.i16(edge.toShort())
        payload.u32(DisplayLayout.Screen.Flags.main.rawValue)
        payload.zeros(16)
        val body = WireWriter()
        body.u16(payload.count)
        body.bytes(payload.data)
        return update(listOf(RectangleSpec(0, 0, 0, 0, Encoding.appleDisplayLayout.rawValue, body.data)))
    }

    /**
     * The quantization tables and one full update that paints every tile white: the least an
     * Adaptive picture can be.
     */
    private fun adaptiveWhiteScreen(): List<ByteArray> {
        val tables = byteArrayOf(2) + ByteArray(128) { 16 }
        val tablesBody = WireWriter()
        tablesBody.u32(tables.size)
        tablesBody.bytes(tables)

        val tiles = ((options.width + 7) / 8) * ((options.height + 7) / 8)
        // One skipped bit, command 0 (white), then a repeat: `1`, `1111` and the count less 17 in
        // seven-bit groups, low group first; then the mark.
        val bits = mutableListOf(false, false, false, false, true, true, true, true, true)
        var remaining = tiles - 17
        val groups = mutableListOf<Int>()
        do {
            groups += remaining and 0x7f
            remaining = remaining ushr 7
        } while (remaining > 0)
        for ((index, group) in groups.withIndex()) {
            val byte = group or (if (index < groups.size - 1) 0x80 else 0)
            for (bit in 7 downTo 0) bits += (byte shr bit) and 1 == 1
        }
        for (bit in 7 downTo 0) bits += (0x6d shr bit) and 1 == 1
        val commands = ByteArray((bits.size + 7) / 8)
        for ((index, bit) in bits.withIndex()) if (bit) commands[index / 8] = (commands[index / 8].toInt() or (0x80 ushr (index % 8))).toByte()
        val offset = 6 + commands.size
        val full = byteArrayOf(0, 3, 5, (offset shr 16).toByte(), (offset shr 8 and 0xff).toByte(), (offset and 0xff).toByte()) + commands + byteArrayOf(0x6d)
        val fullBody = WireWriter()
        fullBody.u32(full.size)
        fullBody.bytes(full)
        return listOf(
            update(listOf(RectangleSpec(0, 0, 0, 0, Encoding.appleAdaptive.rawValue, tablesBody.data))),
            update(listOf(RectangleSpec(0, 0, options.width, options.height, Encoding.appleAdaptive.rawValue, fullBody.data))),
        )
    }

    // Serving one viewer

    suspend fun run() {
        try {
            serve()
        } finally {
            outbox.close()
        }
    }

    private suspend fun serve() {
        stream.write(options.version.toByteArray(Charsets.US_ASCII))
        val version = stream.readExactly(12)
        if (!version.contentEquals("RFB 003.889\n".toByteArray())) throw Failure.Unexpected("viewer version ${String(version)}")

        options.refusal?.let { refusal ->
            val writer = WireWriter()
            writer.u8(0)
            val reason = refusal.toByteArray(Charsets.UTF_8)
            writer.u32(reason.size)
            writer.bytes(reason)
            stream.write(writer.data)
            stream.close()
            return
        }
        stream.write(byteArrayOf(options.securityTypes.size.toByte()) + ByteArray(options.securityTypes.size) { options.securityTypes[it].toByte() })
        val chosen = stream.readExactly(1)[0].toInt() and 0xFF
        // Like screensharingd, a message read with the type byte is taken to start with its length;
        // one read later starts with the type again. What arrives within 50 ms counts as read with
        // it, as for a daemon slow to read.
        if (chosen == 36) delay(50.milliseconds)
        val readWithType = stream.availableCount() > 0
        val wrapKey: ByteArray? = when (chosen) {
            2 -> {
                if (!serveVNCPassword()) return
                null
            }
            36 -> serveSRP(readWithType) ?: return
            30 -> serveDiffieHellman() ?: return
            else -> throw Failure.Unexpected("the viewer picked login type $chosen")
        }
        serveSession(wrapKey)
    }

    /** Type 2: a challenge, and the result word. No key comes of it, so the session stays in clear. */
    private suspend fun serveVNCPassword(): Boolean {
        val challenge = randomBytes(16)
        stream.write(challenge)
        val response = stream.readExactly(16)
        val accepted = response.contentEquals(VNCPasswordLogin.response(challenge, options.password))
        record { it.vncPasswordLogins += accepted }
        stream.write(byteArrayOf(0, 0, 0, if (accepted) 0 else 1))
        if (!accepted) stream.close()
        return accepted
    }

    /** Type 36 as screensharingd serves it. Returns the rekey's wrapping key, or null after a refusal. */
    private suspend fun serveSRP(readWithType: Boolean): ByteArray? {
        suspend fun readMessage(lead: Boolean): WireReader {
            if (lead && !options.isWayshare) {
                if (!stream.readExactly(1).contentEquals(byteArrayOf(36))) throw Failure.Unexpected("SRP message without its type")
            }
            val outer = stream.readExactly(4).fold(0) { value, byte -> (value shl 8) or (byte.toInt() and 0xFF) }
            val reader = WireReader(stream.readExactly(outer))
            val inner = reader.u32().toInt()
            if (inner != reader.remaining) throw Failure.Unexpected("SRP buffer of $inner in ${reader.remaining}")
            return reader
        }
        fun utf8(reader: WireReader): String = String(reader.take(reader.u16().toInt()), Charsets.UTF_8)
        fun frame(fields: ByteArray): ByteArray {
            val writer = WireWriter()
            writer.u32(fields.size + 4)
            writer.u32(fields.size)
            writer.bytes(fields)
            return writer.data
        }
        val group = if (options.isWayshare) SRPServerMath.group2048 else SRPServerMath.group4096
        val n = group.modulus
        val g = group.generator
        val pad = group::pad

        if (readWithType && !options.isWayshare && options.loopsOnAMisreadFirstMessage && stream.peekFirstByte() == 36.toByte()) {
            record { it.misreadFirstMessage = true }
            stream.close()
            return null
        }
        val first = readMessage(lead = !readWithType)
        val authenticationID = utf8(first)
        utf8(first)
        val salt = randomBytes(16)
        val iterations = 1000L
        val x = SRPServerMath.passwordKey(options.password.toByteArray(Charsets.UTF_8), salt, iterations)
        val v = g.modPow(x, n)
        val k = BigInteger(1, Digest.sha512(pad(n) + pad(g)))
        val b = BigInteger(1, randomBytes(32, nonZero = true))
        val bigB = (k * v + g.modPow(b, n)).mod(n)
        val challenge = WireWriter()
        challenge.u8(0)
        challenge.u16(group.length)
        challenge.bytes(pad(n))
        challenge.u16(1)
        challenge.u8(g.toInt())
        challenge.u8(salt.size)
        challenge.bytes(salt)
        challenge.u16(group.length)
        challenge.bytes(pad(bigB))
        challenge.u64(iterations)
        val offered = "mda=SHA-512,replay_detection,conf+int=ChaCha20-Poly1305,kdf=SALTED-SHA512-PBKDF2".toByteArray()
        challenge.u16(offered.size)
        challenge.bytes(offered)
        stream.write(frame(challenge.data))

        val answer = readMessage(lead = false)
        val bigA = BigInteger(1, answer.take(answer.u16().toInt()))
        val m1 = answer.take(answer.u8().toInt())
        val chosen = utf8(answer).split(",").toSet()
        val u = BigInteger(1, Digest.sha512(pad(bigA) + pad(bigB)))
        val s = (bigA * v.modPow(u, n)).mod(n).modPow(b, n)
        val bigK = Digest.sha512(pad(s))
        val hashN = Digest.sha512(pad(n))
        val hashG = Digest.sha512(pad(g))
        val mixed = ByteArray(hashN.size) { (hashN[it].toInt() xor hashG[it].toInt()).toByte() }
        val expected = Digest.sha512(mixed + Digest.sha512(ByteArray(0)) + salt + pad(bigA) + pad(bigB) + bigK)
        val accepted = authenticationID == options.username && m1.contentEquals(expected) &&
            options.requiredSRPOptions.all { it in chosen }
        record { it.srpLogins += authenticationID to accepted }
        if (!accepted) {
            stream.write(byteArrayOf(0, 0, 0, 1))
            stream.close()
            return null
        }
        val proof = Digest.sha512(pad(bigA) + m1 + bigK)
        if (options.forgesSRPProof) proof[0] = (proof[0].toInt() xor 0xff).toByte()
        val reply = WireWriter()
        reply.u8(64)
        reply.bytes(proof)
        reply.u8(16)
        reply.bytes(ByteArray(16) { 7 })
        reply.u16(0)
        reply.u32(0)
        stream.write(frame(reply.data) + byteArrayOf(0, 0, 0, 0))
        return Digest.sha256(bigK).copyOf(16)
    }

    /** Type 30. Returns the rekey's wrapping key, or null after a refusal. */
    private suspend fun serveDiffieHellman(): ByteArray? {
        val length = 64
        val privateKey = BigInteger(1, randomBytes(16, nonZero = true))
        val publicKey = BigInteger.TWO.modPow(privateKey, prime)
        fun padded(number: BigInteger): ByteArray {
            val bytes = number.toByteArray().let { if (it.size > length) it.copyOfRange(it.size - length, it.size) else it }
            return ByteArray(length - bytes.size) + bytes
        }
        val challenge = WireWriter()
        challenge.u16(2)
        challenge.u16(length)
        challenge.bytes(padded(prime))
        challenge.bytes(padded(publicKey))
        stream.write(challenge.data)

        val response = stream.readExactly(128 + length)
        val shared = BigInteger(1, response.copyOfRange(128, 128 + length)).modPow(privateKey, prime)
        val wrapKey = Digest.md5(padded(shared))
        val credentials = AES128.decryptECB(response.copyOf(128), wrapKey)
        val (username, password) = credentialFields(credentials)
        record { it.logins += username to password }
        if (username != options.username || password != options.password) {
            stream.write(byteArrayOf(0, 0, 0, 1))
            stream.close()
            return null
        }
        stream.write(byteArrayOf(0, 0, 0, 0))
        return wrapKey
    }

    private fun credentialFields(credentials: ByteArray): Pair<String, String> {
        fun field(from: Int, to: Int): String {
            val range = credentials.copyOfRange(from, to)
            val end = range.indexOf(0).let { if (it < 0) range.size else it }
            return String(range, 0, end, Charsets.UTF_8)
        }
        return field(0, 64) to field(64, 128)
    }

    /**
     * Session select as a Mac with [consoleUser] at its display serves it: an offer, then a verdict
     * on each answer, until one is accepted.
     */
    private suspend fun serveSessionSelect(consoleUser: String, wrapKey: ByteArray?) {
        val offer = SessionSelectOffer(
            commands = options.sessionSelectCommands.map { SessionSelectOffer.Commands(it) }.fold(SessionSelectOffer.Commands.none) { a, b -> a + b },
            consoleUser = consoleUser,
        )
        stream.write(offer.encoded)
        val answers = options.consoleAnswers.toMutableList()
        while (true) {
            val lengthBytes = stream.readExactly(2)
            val body = stream.readExactly(((lengthBytes[0].toInt() and 0xFF) shl 8) or (lengthBytes[1].toInt() and 0xFF))
            val answer = SessionSelectAnswer.parse(WireReader(lengthBytes + body))
            record { it.sessionSelectAnswers += answer }
            when (answer.command) {
                SessionSelectCommand.logInAsSelf -> {
                    val key = wrapKey ?: throw Failure.Unexpected("credentials without a login key")
                    val credentials = AES128.decryptECB(answer.sealedCredentials, key)
                    val login = credentialFields(credentials)
                    record { it.sessionLogins += login }
                    stream.write(SessionSelectResult.Accepted.encoded)
                    return
                }
                SessionSelectCommand.connectToConsole -> {
                    stream.write(SessionSelectResult.Accepted.encoded)
                    return
                }
                SessionSelectCommand.askConsoleUser -> {
                    if (answers.isEmpty()) {
                        // Nobody answers: the Mac says nothing until the viewer gives up.
                        stream.read(1)
                        throw Failure.ViewerHungUp()
                    }
                    if (answers.removeAt(0)) {
                        stream.write(SessionSelectResult.Accepted.encoded)
                        return
                    }
                    stream.write(SessionSelectResult.Declined(offer).encoded)
                }
            }
        }
    }

    /** Everything after the login: initialisation, the prelude, the switch to records, the session. */
    private suspend fun serveSession(wrapKey: ByteArray?) {
        val clientInit = stream.readExactly(1)[0].toInt() and 0xFF
        val offersSessionSelect = options.consoleUser != null && clientInit and 0x40 != 0
        val initialisation = WireWriter()
        initialisation.u16(options.width)
        initialisation.u16(options.height)
        initialisation.bytes(byteArrayOf(32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0, 0, 0, 0))
        val nameField = WireWriter()
        if (options.isWayshare) {
            // One display, and wayshare's messages.
            nameField.u16(0)
            nameField.u32(1 shl 5)
            val types = listOf(0, 2, 3, 4, 5, 6, 9, 33) + (if (options.wayshareEncrypts) listOf(18) else emptyList())
            nameField.bytes(MessageBitmap(types.map { it.toUByte() }, byteCount = 16).bytes)
        } else if (!options.answersInPlainForm) {
            nameField.u16(0)
            // May control (or only watch), extended, two virtual displays; and session select
            // follows, if it does.
            nameField.u32((if (options.isObserveOnly) 0x01 else 0x02) or 0x10 or (2 shl 5) or (if (offersSessionSelect) 0x04 else 0))
            // Message 0x10 is the first bit of the third byte.
            // Message 0x12, SetEncryption, is the third bit of the third byte.
            val third = (if (options.takesEncryptedInput) 0xe7 else 0x67) and (if (options.stripsSetEncryption) 0x20.inv() else 0xff)
            // Message 0x26, HIDReport, is the seventh bit of the fifth byte.
            val fifth = 0xec or (if (options.takesTouches) 0x02 else 0)
            nameField.bytes(byteArrayOf(0xbf.toByte(), 0xf6.toByte(), third.toByte(), 0x2f, fifth.toByte()) + ByteArray(11))
        }
        nameField.bytes(options.name.toByteArray(Charsets.UTF_8))
        initialisation.u32(nameField.count)
        initialisation.bytes(nameField.data)
        stream.write(initialisation.data)
        if (offersSessionSelect) serveSessionSelect(options.consoleUser, wrapKey)

        // New keys, wrapped under the login's key, in a rectangle of their own; then records.
        // Without a login key (a VNC password) everything stays in clear.
        var keys: RecordKeys? = null
        fun rekey(): ByteArray {
            val key = wrapKey ?: return ByteArray(0)
            val fresh = RecordKeys(randomBytes(16), randomBytes(16))
            val rekey = WireWriter()
            rekey.u32(1)
            rekey.bytes(AES128.encryptECB(fresh.key, key))
            rekey.bytes(AES128.encryptECB(fresh.iv, key))
            record { it.isEncrypted = true }
            keys = fresh
            return update(listOf(RectangleSpec(0, 0, 0, 0, Encoding.appleRekey.rawValue, rekey.data)))
        }

        // The prelude, in clear, up to the viewer's request for the record layer. A Mac sends its
        // keys once both switches are in; wayshare as soon as the first is.
        val clear = InboundBuffer()
        var requestedRecords = wrapKey == null || (options.isWayshare && !options.wayshareEncrypts)
        while (!requestedRecords) {
            val chunk = stream.read(4096) ?: throw Failure.ViewerHungUp()
            clear.append(chunk)
            while (true) {
                val message = clear.parse { parseClientMessage(it) } ?: break
                record { it.prelude += message }
                if (options.isWayshare && message == Received.Encryption(1)) {
                    // wayshare's reader runs ahead of the task that makes the keys: a switch that
                    // arrives in the meantime finds none, and the connection ends.
                    delay(100.milliseconds)
                    clear.append(stream.readAvailable())
                    if (clear.parse { parseClientMessage(it) } == Received.Encryption(2)) {
                        throw Failure.Unexpected("the viewer switched to records before wayshare sent its keys")
                    }
                    stream.write(rekey())
                }
                if (message == Received.Encryption(2)) {
                    requestedRecords = true
                    break
                }
            }
        }
        // wayshare sent its keys before the switch, so the viewer may seal its next messages at
        // once, and they can arrive in the same read as the switch: those bytes are records. A Mac
        // sends its keys only now, so anything after the switch would be in clear.
        val early = if (options.isWayshare) clear.drain() else ByteArray(0)
        if (!clear.isEmpty) throw Failure.Unexpected("the viewer went on in clear after asking for records")
        if (!options.isWayshare && wrapKey != null) stream.write(rekey())

        val sessionKeys = keys
        coroutineScope {
            val writer = launch {
                val sealer = sessionKeys?.let { RecordSealer(it) }
                val deflater = DeflateStream()
                for (message in outbox) {
                    var plain = message
                    if (message.size == 12 && message.copyOf(4).contentEquals("ZLIB".toByteArray())) {
                        val values = (4 until 12 step 2).map { ((message[it].toInt() and 0xFF) shl 8) or (message[it + 1].toInt() and 0xFF) }
                        val (x, y, width, height) = values
                        val raw = java.io.ByteArrayOutputStream(width * height * 4)
                        synchronized(pixelLock) {
                            for (row in y until y + height) raw.write(pixels, (row * options.width + x) * 4, width * 4)
                        }
                        val chunk = deflater.chunk(raw.toByteArray())
                        val body = WireWriter()
                        body.u32(chunk.size)
                        body.bytes(chunk)
                        plain = update(listOf(RectangleSpec(x, y, width, height, Encoding.zlib.rawValue, body.data)))
                    }
                    stream.write(sealer?.seal(plain) ?: plain)
                }
            }
            val worker = launch {
                for (job in jobs) job()
            }
            val heartbeat = launch {
                val interval = options.heartbeatInterval ?: return@launch
                while (true) {
                    delay(interval)
                    sendStatus(4)
                }
            }
            try {
                readSession(sessionKeys, early)
            } finally {
                jobs.close()
                writer.cancel()
                worker.cancel()
                heartbeat.cancel()
            }
        }
    }

    private suspend fun readSession(keys: RecordKeys?, early: ByteArray = ByteArray(0)) {
        val opener = keys?.let { RecordOpener(it) }
        val ciphertext = InboundBuffer()
        val plaintext = InboundBuffer()
        var codec: Int? = null
        // Sealed input is taken only by a Mac that said so, under the record layer's key.
        val inputKey = if (options.takesEncryptedInput && !options.isWayshare) keys?.key else null
        // The viewer's drag over the picture: its token, and whether its button has gone down.
        var viewerDrag: Pair<UInt, Boolean>? = null
        // Bytes that came with the switch to records go first, before waiting for more.
        var pending: ByteArray? = early.takeIf { it.isNotEmpty() }
        while (true) {
            val chunk = pending?.also { pending = null } ?: stream.read(65536) ?: break
            if (opener != null) {
                ciphertext.append(chunk)
                opener.open(ciphertext, plaintext)
            } else {
                plaintext.append(chunk)
            }
            while (true) {
                val (message, sealed) = plaintext.parse { parseSessionMessage(it, inputKey) } ?: break
                record {
                    it.messages += message
                    if (sealed != null) it.sealedInput += sealed
                }
                when (message) {
                    // An empty one calls the drag off: the release that follows drops nothing.
                    is Received.Drag -> viewerDrag = if (message.names.isEmpty()) null else message.token to false
                    is Received.Pointer -> {
                        val mask = message.mask
                        val ownDragEnded = synchronized(dragLock) {
                            viewerHoldsLeftButton = sealed != null && mask == 1
                            val ended = mask == 0 && ownDragIsUnderWay
                            if (mask == 0) ownDragIsUnderWay = false
                            ended
                        }
                        // Whether the files were dropped on the Mac or the viewer took the drag over,
                        // the Mac says it is over when the button comes up.
                        if (ownDragEnded) endDrag()
                        val drag = viewerDrag ?: continue
                        if (mask != 0) {
                            viewerDrag = drag.first to true
                        } else if (drag.second) {
                            viewerDrag = null
                            // A Mac goes along with a drag only for a viewer whose pointer events are
                            // sealed, and names a folder only when one is under the drop.
                            val folder = options.dropFolder
                            if (sealed == null || folder == null) continue
                            val destination = WireWriter()
                            destination.u8(ServerMessageType.dropDestination)
                            destination.zeros(3)
                            destination.u32(drag.first)
                            val folderBytes = folder.toByteArray(Charsets.UTF_8)
                            destination.u32(folderBytes.size)
                            destination.bytes(folderBytes)
                            send(destination.data)
                            record { it.namedDrops += drag.first }
                        }
                    }
                    is Received.Encodings -> {
                        // A Mac codes the picture with the first picture codec the list names.
                        val first = message.list.firstOrNull { it == Encoding.zlib.rawValue || it == Encoding.appleAdaptive.rawValue }
                        // In High Performance the layout is of the displays the viewer configures.
                        if (codec == null && options.sendsLayout && Encoding.appleMediaStream.rawValue !in message.list) {
                            send(layoutUpdate(options.standardLayoutFlags))
                        }
                        codec = first
                    }
                    is Received.Curtain -> if (DisplayLayout.Flags.curtain in options.standardLayoutFlags) {
                        send(
                            layoutUpdate(
                                if (message.curtained) {
                                    DisplayLayout.Flags.onVirtualDisplay + DisplayLayout.Flags.curtain
                                } else {
                                    DisplayLayout.Flags.onConsole + DisplayLayout.Flags.lockScreen
                                },
                            ),
                        )
                    }
                    is Received.DisplayConfiguration -> configured(message.modes)
                    is Received.MediaOffer -> offered(message.videoKeys)
                    is Received.UpdateRequest -> if (!message.incremental) {
                        if (codec == Encoding.appleAdaptive.rawValue) {
                            for (update in adaptiveWhiteScreen()) send(update)
                        } else {
                            outbox.trySend(zlibMarker(0, 0, options.width, options.height))
                        }
                    }
                    else -> {}
                }
            }
        }
        record { it.viewerClosed = true }
    }

    // High Performance, control channel only

    val videoPorts: List<Int> get() = options.highPerformance.ports.drop(1)

    val configurations: List<List<VirtualDisplayMode>>
        get() = record { r -> r.messages.filterIsInstance<Received.DisplayConfiguration>().map { it.modes } }

    val offerCount: Int get() = record { r -> r.messages.count { it is Received.MediaOffer } }

    /** Sends a layout of the displays now made, with these flags. */
    fun sendLayout(flags: DisplayLayout.Flags) {
        val (screens, firstID) = media { it.screens to it.nextScreenID }
        send(layout(screens, flags, firstID))
    }

    /** Names the media ports, as the Mac does once a configuration has taken effect. */
    fun sendPorts() {
        val script = options.highPerformance
        val screens = media { it.screens }
        val legs = maxOf(1, screens.size)
        // Bit 1 marks a picture port's display HDR.
        fun hdrBit(leg: Int): Int = if (script.makesHDRDisplays && leg < screens.size && screens[leg].isHDR) 2 else 0
        val body = WireWriter()
        body.u16(1)
        body.zeros(6)
        body.u16(script.ports[0])
        body.u32(1)
        body.u16(videoPorts[0])
        body.u32(1 or hdrBit(0))
        body.u16(videoPorts[1])
        body.u32(if (legs > 1 && !script.namesOneVideoPort) 1 or hdrBit(1) else 0)
        body.zeros(10)
        send(mediaReply(body.data))
    }

    private fun enqueue(job: suspend () -> Unit) {
        jobs.trySend(job)
    }

    /** A display configuration: after a while, the displays' layout and the media ports. */
    private fun configured(modes: List<VirtualDisplayMode>) {
        val script = options.highPerformance
        val index = media { state -> state.configurations.also { state.configurations += 1 } }
        if (index in script.unansweredConfigurations) return
        enqueue {
            delay(script.layoutDelay)
            // Making new displays stops the stream; new ones get new ids.
            media { state ->
                state.screens = modes
                state.nextScreenID += modes.size.toUInt()
            }
            if (script.portsBeforeLayout) sendPorts()
            val flags = if (index >= script.physicalFromConfiguration) {
                DisplayLayout.Flags(script.layoutFlags.rawValue and DisplayLayout.Flags.onVirtualDisplay.rawValue.inv())
            } else {
                script.layoutFlags
            }
            sendLayout(flags)
            if (!script.portsBeforeLayout) sendPorts()
            repeat(script.repeatedPortMessages) { sendPorts() }
        }
    }

    /** A media offer: an answer, or the refusal the script names. */
    private fun offered(keys: List<MediaLegKeys>) {
        val script = options.highPerformance
        val index = media { state -> state.offers.also { state.offers += 1 } }
        enqueue {
            val refusal = script.refusedOffers[index]
            if (refusal != null) {
                val body = WireWriter()
                body.u16(3)
                body.zeros(6)
                body.u32(refusal.first)
                body.u32(refusal.second)
                send(mediaReply(body.data))
                return@enqueue
            }
            val body = WireWriter()
            body.u16(2)
            body.zeros(6)
            body.u16(4)
            body.u16(4)
            body.u16(if (keys.size > 1) 4 else 0)
            body.zeros(4)
            body.zeros(if (keys.size > 1) 12 else 8)
            body.bytes(script.answerTrailer)
            send(mediaReply(body.data))
            onMediaStreamStarted?.invoke(keys)
        }
    }
}

/** A transport whose every connection reaches a new scripted Mac. */
class ScriptedMacTransport(
    val options: ScriptedMac.Options = ScriptedMac.Options(),
    /** Caps what each read on the viewer's side returns. 1 delivers the Mac's bytes one at a time. */
    val chunkLimit: Int = Int.MAX_VALUE,
) {
    private val lock = Any()
    private val opened = mutableListOf<ScriptedMac>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val macs: List<ScriptedMac> get() = synchronized(lock) { opened.toList() }

    val latest: ScriptedMac get() = synchronized(lock) { opened.last() }

    /** A new connection: the viewer's end of it, with the Mac serving the other in the background. */
    fun openStream(): PipeStream {
        val (client, server) = PipeStream.pair(clientChunkLimit = chunkLimit)
        val mac = ScriptedMac(server, options)
        synchronized(lock) { opened += mac }
        scope.launch {
            try {
                mac.run()
            } catch (_: Exception) {
            } finally {
                server.close()
            }
        }
        return client
    }

    fun shutDown() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
}

/** The Mac's side of SRP's arithmetic, written here because SRPLogin keeps its own internal. */
internal object SRPServerMath {
    class Group(hex: String, val generator: BigInteger) {
        val modulus = BigInteger(hex, 16)
        val length = hex.length / 2

        fun pad(value: BigInteger): ByteArray {
            val bytes = value.toByteArray().let { if (it.size > length) it.copyOfRange(it.size - length, it.size) else it }
            return ByteArray(length - bytes.size) + bytes
        }
    }

    /** RFC 5054 appendix A, the 4096-bit group, generator 5. */
    val group4096 = Group(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
            "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
            "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
            "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
            "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
            "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33" +
            "A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
            "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864" +
            "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E2" +
            "08E24FA074E5AB3143DB5BFCE0FD108E4B82D120A92108011A723C12A787E6D7" +
            "88719A10BDBA5B2699C327186AF4E23C1A946834B6150BDA2583E9CA2AD44CE8" +
            "DBBBC2DB04DE8EF92E8EFC141FBECAA6287C59474E6BC05D99B2964FA090C3A2" +
            "233BA186515BE7ED1F612970CEE2D7AFB81BDD762170481CD0069127D5B05AA9" +
            "93B4EA988D8FDDC186FFB7DC90A6C08F4DF435C934063199FFFFFFFFFFFFFFFF",
        BigInteger.valueOf(5),
    )

    /** RFC 5054 appendix A, the 2048-bit group, generator 2: what wayshare offers. */
    val group2048 = Group(
        "AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050" +
            "A37329CBB4A099ED8193E0757767A13DD52312AB4B03310DCD7F48A9DA04FD50" +
            "E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B8" +
            "55F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773B" +
            "CA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748" +
            "544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6" +
            "AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB6" +
            "94B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73",
        BigInteger.valueOf(2),
    )

    /** x = SHA-512(salt ‖ SHA-512(":" ‖ PBKDF2-HMAC-SHA512(password, salt, iterations, 128))). */
    fun passwordKey(password: ByteArray, salt: ByteArray, iterations: Long): BigInteger {
        val stretched = pbkdf2(password, salt, iterations, 128)
        val inner = Digest.sha512(":".toByteArray() + stretched)
        return BigInteger(1, Digest.sha512(salt + inner))
    }

    private fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Long, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA512"))
        val output = ByteArray(length)
        var block = 1
        var written = 0
        while (written < length) {
            mac.update(salt)
            var u = mac.doFinal(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            val t = u.copyOf()
            for (round in 1 until iterations) {
                u = mac.doFinal(u)
                for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
            }
            val count = minOf(t.size, length - written)
            t.copyInto(output, written, 0, count)
            written += count
            block += 1
        }
        return output
    }
}
