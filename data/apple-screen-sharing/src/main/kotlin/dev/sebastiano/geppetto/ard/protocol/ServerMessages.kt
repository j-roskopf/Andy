// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/ServerMessages.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader

/** Status notifications a Mac sends once the viewer has identified itself. */
@JvmInline
value class MiscStatus(val rawValue: UShort) {
    companion object {
        /** The Mac's user ended the session; the connection closes next. */
        val sessionEndedByUser = MiscStatus(1u)
        val pasteboardChanged = MiscStatus(2u)

        /** The Mac needs the data of a flavor the viewer promised. */
        val pasteboardDataNeeded = MiscStatus(3u)

        /** Sent when nothing else has been for two seconds. */
        val heartbeat = MiscStatus(4u)
        val displaysAsleep = MiscStatus(5u)
        val displaysAwake = MiscStatus(6u)
        val controlAllowed = MiscStatus(9u)
        val observeOnly = MiscStatus(10u)
        val pointerHidden = MiscStatus(11u)
        val pointerShown = MiscStatus(12u)

        /** A login or logout happened at the Mac. */
        val userSessionChanged = MiscStatus(17u)
    }
}

/**
 * The position, size and encoding that head every rectangle. Metadata encodings reuse the geometry
 * fields for their own purposes or leave them zero.
 */
data class RectangleHeader(
    val x: UShort,
    val y: UShort,
    val width: UShort,
    val height: UShort,
    val encoding: Encoding,
)

/** Base for the cases that carry bytes, so that they compare by content. */
abstract class BytesCase(val data: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other != null && other.javaClass == javaClass && (other as BytesCase).data.contentEquals(data)

    override fun hashCode(): Int = javaClass.hashCode() * 31 + data.contentHashCode()

    override fun toString(): String = "${javaClass.simpleName}(${data.size} bytes)"
}

sealed interface RectangleBody {
    /** Uncompressed pixels in the session's pixel format. */
    class Raw(data: ByteArray) : BytesCase(data), RectangleBody

    /** The next chunk of the session's shared deflate stream, inflating to raw pixels. */
    class Zlib(data: ByteArray) : BytesCase(data), RectangleBody

    /** The next chunk of the session's ZRLE deflate stream. */
    class Zrle(data: ByteArray) : BytesCase(data), RectangleBody

    /** Apple's 8×8 tiles, undecoded. (This port has no decoder for them.) */
    class Adaptive(data: ByteArray) : BytesCase(data), RectangleBody

    /** A wrapped key and IV for the record layer. */
    class Rekey(data: ByteArray) : BytesCase(data), RectangleBody

    /** Stores a cursor shape (non-empty [deflated]) or selects a stored one (empty). */
    class CursorImage(val cacheID: UInt, val deflated: ByteArray) : RectangleBody {
        override fun equals(other: Any?): Boolean =
            other is CursorImage && other.cacheID == cacheID && other.deflated.contentEquals(deflated)

        override fun hashCode(): Int = cacheID.hashCode() * 31 + deflated.contentHashCode()

        override fun toString(): String = "CursorImage(cacheID=$cacheID, ${deflated.size} bytes)"
    }

    data object CursorPosition : RectangleBody

    data class DisplayLayout(val layout: dev.sebastiano.geppetto.ard.protocol.DisplayLayout) : RectangleBody

    data class KeyboardSource(val source: dev.sebastiano.geppetto.ard.protocol.KeyboardSource) : RectangleBody

    class MediaStream(data: ByteArray) : BytesCase(data), RectangleBody

    data object DesktopSize : RectangleBody

    data object LastRectangle : RectangleBody

    /** Metadata this client lists but has no use for; already stepped over. */
    data object Ignored : RectangleBody

    /**
     * Length-framed metadata whose fields could not be read, stepped over by its length; the reason
     * is for diagnostics. A layout the Mac could not have meant arrives this way too.
     */
    data class Unusable(val reason: String) : RectangleBody
}

data class Rectangle(val header: RectangleHeader, val body: RectangleBody)

/** The Mac's current input source and whether a secure text field has focus. */
data class KeyboardSource(val inputSourceID: String, val isSecureInputActive: Boolean)

/** The header of a pasteboard transfer and its compressed archive. */
class PasteboardData(
    /** True when the archive lists flavors without their data. */
    val isPromisesOnly: Boolean,
    /** The value the viewer put in its fetch. */
    val token: UInt,
    val uncompressedLength: UInt,
    val compressed: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is PasteboardData && other.isPromisesOnly == isPromisesOnly && other.token == token &&
            other.uncompressedLength == uncompressedLength && other.compressed.contentEquals(compressed)

    override fun hashCode(): Int = (token.hashCode() * 31 + uncompressedLength.hashCode()) * 31 + compressed.contentHashCode()

    override fun toString(): String =
        "PasteboardData(isPromisesOnly=$isPromisesOnly, token=$token, uncompressedLength=$uncompressedLength, ${compressed.size} bytes)"
}

/**
 * A server message this client advertises in its ViewerInfo, as Apple's viewer does, but does not act
 * on: each is stepped over by its own length and kept for diagnostics. Framing from the viewer's
 * `_HandleServerMessage` and screensharingd's encoders; none has been seen on the wire.
 */
sealed interface ServerNotice {
    val description: String

    /**
     * `0x15`: `u32 feature`, `u32 message`, `u32 reply-to id`, `u16 length`, then that many bytes. The
     * Mac writes these fields in host order, little-endian, unlike every other message.
     */
    class Accessibility(val feature: UInt, val message: UInt, val replyTo: UInt, val payload: ByteArray) : ServerNotice {
        override val description: String
            get() = "accessibility: feature $feature, message $message, reply to $replyTo, ${payload.size} bytes ${hex(payload)}"

        override fun equals(other: Any?): Boolean =
            other is Accessibility && other.feature == feature && other.message == message && other.replyTo == replyTo &&
                other.payload.contentEquals(payload)

        override fun hashCode(): Int = feature.hashCode() * 31 + payload.contentHashCode()

        override fun toString(): String = description
    }

    /**
     * `0x23`: a request the Mac's user or system makes of the viewer; its meaning is unknown.
     * `u8 pad`, `u16 length`, `u16 version`, `u32 request`, two `u32`s, then `length − 14` more bytes.
     */
    class UserRequest(val version: UShort, val request: UInt, val first: UInt, val second: UInt, val extra: ByteArray) :
        ServerNotice {
        override val description: String
            get() = "user request $request (version $version): $first, $second, ${extra.size} more bytes ${hex(extra)}"

        override fun equals(other: Any?): Boolean =
            other is UserRequest && other.version == version && other.request == request && other.first == first &&
                other.second == second && other.extra.contentEquals(extra)

        override fun hashCode(): Int = request.hashCode() * 31 + extra.contentHashCode()

        override fun toString(): String = description
    }

    /**
     * `0x51`: information about the Mac's system. `u8 pad`, `u32 length`, `u16 version`, `u32 sender
     * token`, `u32 flags` (bit 0: the payload is zlib), `u32 inflated length`, `u32 payload length`,
     * payload.
     */
    class SystemInfo(val version: UShort, val senderToken: UInt, val flags: UInt, val inflatedLength: UInt, val payload: ByteArray) :
        ServerNotice {
        override val description: String
            get() {
                var text = "system info (version $version, token $senderToken, flags 0x${flags.toString(16)}): ${payload.size} bytes"
                val limit = minOf(inflatedLength.toLong(), maximumDescribedPayload.toLong()).toInt()
                val inflated = if (flags and 1u != 0u) {
                    try {
                        InflateStream.inflateWhole(payload, limit)
                    } catch (_: CompressionException) {
                        null
                    }
                } else {
                    null
                }
                text += if (inflated != null) {
                    ", ${inflated.size} inflated: " + inflated.copyOf(minOf(inflated.size, 512)).decodeToString()
                } else {
                    " " + hex(payload)
                }
                return text
            }

        override fun equals(other: Any?): Boolean =
            other is SystemInfo && other.version == version && other.senderToken == senderToken && other.flags == flags &&
                other.inflatedLength == inflatedLength && other.payload.contentEquals(payload)

        override fun hashCode(): Int = senderToken.hashCode() * 31 + payload.contentHashCode()

        override fun toString(): String = description
    }

    /** A length-framed message whose fields could not be read. */
    data class Unusable(val type: UByte, val reason: String) : ServerNotice {
        override val description: String get() = "message 0x%02x stepped over: ".format(type.toInt()) + reason
    }

    companion object {
        /** Largest inflated system-info payload shown in a description. */
        internal const val maximumDescribedPayload = 64 shl 10

        private fun hex(data: ByteArray): String = data.take(32).joinToString("") { "%02x".format(it) }
    }
}

sealed interface ServerEvent {
    data class UpdateBegan(val rectangleCount: Int) : ServerEvent

    data class Rectangle(val rectangle: dev.sebastiano.geppetto.ard.protocol.Rectangle) : ServerEvent

    data object UpdateEnded : ServerEvent

    data object Bell : ServerEvent

    data class CutText(val text: String) : ServerEvent

    data class Status(val status: MiscStatus) : ServerEvent

    data class Pasteboard(val data: PasteboardData) : ServerEvent

    data class Drag(val drag: DragPasteboard) : ServerEvent

    data class DropDestination(val destination: dev.sebastiano.geppetto.ard.protocol.DropDestination) : ServerEvent

    data class FileTransfer(val message: FileTransferMessage) : ServerEvent

    /** Something the Mac said that this client does not act on; for diagnostics. */
    data class Notice(val notice: ServerNotice) : ServerEvent
}

/**
 * Turns the server's byte stream into events, one rectangle or message at a time.
 *
 * Sizes taken from the wire are capped before anything is waited for or allocated, so a hostile
 * length ends the session instead of exhausting memory.
 */
class ServerMessageParser {
    /** The format rectangles arrive in; set to whatever the client last asked for. */
    var pixelFormat: PixelFormat = PixelFormat.bgrx

    private var rectanglesRemaining: Int? = null

    /** True between the header of a framebuffer update and its last rectangle. */
    val isInsideUpdate: Boolean get() = rectanglesRemaining != null

    /** The next event, or `null` when more bytes are needed. */
    fun next(buffer: InboundBuffer): ServerEvent? {
        val remaining = rectanglesRemaining
        if (remaining != null) {
            if (remaining == 0) {
                rectanglesRemaining = null
                return ServerEvent.UpdateEnded
            }
            val format = pixelFormat
            val rectangle = buffer.parse { parseRectangle(it, format) } ?: return null
            rectanglesRemaining = if (rectangle.body == RectangleBody.LastRectangle) 0 else remaining - 1
            return ServerEvent.Rectangle(rectangle)
        }

        val event = buffer.parse(::parseMessage) ?: return null
        if (event is ServerEvent.UpdateBegan) rectanglesRemaining = event.rectangleCount
        return event
    }

    companion object {
        /** Largest pixel payload accepted for one rectangle: an uncompressed 5K frame with headroom. */
        internal const val maximumPixelPayload = 96 shl 20
        internal const val maximumCursorPayload = 1 shl 20
        const val maximumPasteboardPayload = 100 shl 20
        internal const val maximumCutText = 1 shl 20
        internal const val maximumSystemInfo = 16 shl 20



        private fun parseMessage(reader: WireReader): ServerEvent {
            val type = reader.u8()
            when (type) {
                0x00.toUByte() -> {
                    reader.skip(1)
                    return ServerEvent.UpdateBegan(reader.u16().toInt())
                }
                0x02.toUByte() -> return ServerEvent.Bell
                0x03.toUByte() -> {
                    reader.skip(3)
                    val length = reader.u32().toLong()
                    if (length > maximumCutText) throw WireException.Malformed("cut text of $length bytes")
                    return ServerEvent.CutText(reader.take(length.toInt()).decodeToString())
                }
                ServerMessageType.status -> {
                    reader.skip(1)
                    val body = reader.sub(reader.u16().toInt())
                    if (body.remaining < 4) {
                        return ServerEvent.Notice(ServerNotice.Unusable(type, "status of ${body.remaining} bytes"))
                    }
                    body.skip(2) // version
                    return ServerEvent.Status(MiscStatus(body.u16()))
                }
                ServerMessageType.accessibility -> {
                    val feature = Integer.reverseBytes(reader.u32().toInt()).toUInt()
                    val message = Integer.reverseBytes(reader.u32().toInt()).toUInt()
                    val replyTo = Integer.reverseBytes(reader.u32().toInt()).toUInt()
                    val length = java.lang.Short.reverseBytes(reader.u16().toShort()).toInt() and 0xFFFF
                    return ServerEvent.Notice(ServerNotice.Accessibility(feature, message, replyTo, reader.take(length)))
                }
                ServerMessageType.userRequest -> {
                    reader.skip(1)
                    val length = reader.u16().toInt()
                    // The fixed part is read whatever the length says; the length counts what follows it.
                    val body = reader.sub(maxOf(length, 14))
                    return ServerEvent.Notice(
                        ServerNotice.UserRequest(
                            version = body.u16(), request = body.u32(), first = body.u32(), second = body.u32(), extra = body.rest(),
                        ),
                    )
                }
                ServerMessageType.systemInfo -> {
                    reader.skip(1)
                    val length = reader.u32().toLong()
                    if (length > maximumSystemInfo) throw WireException.Malformed("system info of $length bytes")
                    val body = reader.sub(length.toInt())
                    return try {
                        val version = body.u16()
                        val token = body.u32()
                        val flags = body.u32()
                        val inflated = body.u32()
                        val payload = body.take(saturated(body.u32()))
                        ServerEvent.Notice(ServerNotice.SystemInfo(version, token, flags, inflated, payload))
                    } catch (error: WireException) {
                        ServerEvent.Notice(ServerNotice.Unusable(type, error.message ?: "unreadable"))
                    }
                }
                0x1f.toUByte() -> {
                    reader.skip(1)
                    val flags = reader.u8().toInt()
                    reader.skip(1)
                    val token = reader.u32()
                    val uncompressed = reader.u32()
                    val compressed = reader.u32().toLong()
                    if (compressed > maximumPasteboardPayload || uncompressed.toLong() > maximumPasteboardPayload) {
                        throw WireException.Malformed("pasteboard of $compressed bytes, $uncompressed inflated")
                    }
                    return ServerEvent.Pasteboard(
                        PasteboardData(
                            isPromisesOnly = flags and 1 != 0, token = token,
                            uncompressedLength = uncompressed, compressed = reader.take(compressed.toInt()),
                        ),
                    )
                }
                ServerMessageType.dropDestination ->
                    return ServerEvent.DropDestination(DropDestination.parseAfterType(reader))
                ServerMessageType.dragPasteboard -> return ServerEvent.Drag(DragPasteboard.parseAfterType(reader))
                ServerMessageType.fileTransfer -> return ServerEvent.FileTransfer(FileTransferMessage.parseAfterType(reader))
                // The stream has no framing above the record layer, so an unknown type cannot be
                // stepped over: there is no telling where the next message starts.
                else -> throw WireException.Malformed("server message type 0x%02x".format(type.toInt()))
            }
        }

        private fun parseRectangle(reader: WireReader, pixelFormat: PixelFormat): Rectangle {
            val header = RectangleHeader(
                x = reader.u16(), y = reader.u16(),
                width = reader.u16(), height = reader.u16(),
                encoding = Encoding(reader.i32()),
            )
            val body: RectangleBody = when (header.encoding) {
                Encoding.raw -> {
                    val length = header.width.toLong() * header.height.toLong() * pixelFormat.bytesPerPixel
                    if (length > maximumPixelPayload) throw WireException.Malformed("raw rectangle of $length bytes")
                    RectangleBody.Raw(reader.take(length.toInt()))
                }
                Encoding.zlib -> RectangleBody.Zlib(counted32(reader, maximumPixelPayload, "zlib rectangle"))
                Encoding.zrle -> RectangleBody.Zrle(counted32(reader, maximumPixelPayload, "ZRLE rectangle"))
                Encoding.appleAdaptive -> RectangleBody.Adaptive(counted32(reader, maximumPixelPayload, "adaptive rectangle"))
                Encoding.appleRekey -> RectangleBody.Rekey(reader.take(36))
                Encoding.appleCursorImage -> {
                    val cacheID = reader.u32()
                    RectangleBody.CursorImage(cacheID, counted32(reader, maximumCursorPayload, "cursor image"))
                }
                Encoding.appleCursorPosition -> RectangleBody.CursorPosition
                Encoding.appleDisplayLayout -> {
                    val payload = reader.sub(reader.u16().toInt())
                    stepping { RectangleBody.DisplayLayout(DisplayLayout.parse(payload)) }
                }
                Encoding.appleKeyboardSource -> {
                    val payload = reader.sub(reader.u16().toInt())
                    stepping {
                        payload.skip(2) // version
                        val flag = payload.u32()
                        val name = payload.take(payload.u16().toInt())
                        RectangleBody.KeyboardSource(KeyboardSource(name.decodeToString(), flag and 1u != 0u))
                    }
                }
                Encoding.appleVendorKeysyms, Encoding.appleDeviceInfo, Encoding.appleUserInfo -> {
                    reader.skip(reader.u16().toInt())
                    RectangleBody.Ignored
                }
                Encoding.appleDisplayInfo -> {
                    // The older display list: ten bytes of header ending in a count, then 0x1c per screen.
                    reader.skip(8)
                    reader.skip(reader.u16().toInt() * 0x1c)
                    RectangleBody.Ignored
                }
                Encoding.appleMediaStream -> RectangleBody.MediaStream(reader.take(reader.u16().toInt()))
                Encoding.desktopSize -> RectangleBody.DesktopSize
                Encoding.lastRect -> RectangleBody.LastRectangle
                else -> throw WireException.Malformed("rectangle encoding ${header.encoding} was never requested")
            }
            return Rectangle(header, body)
        }

        /**
         * The body [parse] reads from a length-framed field whose frame is already consumed, or
         * [RectangleBody.Unusable]: the stream after it is intact either way.
         */
        private inline fun stepping(parse: () -> RectangleBody): RectangleBody = try {
            parse()
        } catch (error: WireException.Malformed) {
            RectangleBody.Unusable(error.reason)
        } catch (_: WireException.Truncated) {
            RectangleBody.Unusable("cut short")
        }

        private fun counted32(reader: WireReader, limit: Int, what: String): ByteArray {
            val length = reader.u32().toLong()
            if (length > limit) throw WireException.Malformed("$what of $length bytes")
            return reader.take(length.toInt())
        }

        /** A `u32` length as an `Int`, held at `Int.MAX_VALUE`: only for bounded readers, which refuse it. */
        private fun saturated(value: UInt): Int = if (value > Int.MAX_VALUE.toUInt()) Int.MAX_VALUE else value.toInt()
    }
}
