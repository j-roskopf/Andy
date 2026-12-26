// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/ClientMessages.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Every message is ported; the ones whose bodies come from
// files this port leaves out (curtain, encrypted input, drag, file transfer) keep only their type byte here.
// Changed: VirtualDisplayMode.fitting applies its 2x minimum and its pixel maximum to the long and
// short sides, not to width and height, so that a portrait display (a phone) gets the same limits.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.WireWriter
import kotlin.time.Duration

/** Client-to-server message type bytes. */
object ClientMessageType {
    const val setPixelFormat: UByte = 0x00u
    const val setEncodings: UByte = 0x02u
    const val framebufferUpdateRequest: UByte = 0x03u
    const val keyEvent: UByte = 0x04u
    const val pointerEvent: UByte = 0x05u
    const val setServerScaling: UByte = 0x08u
    const val autoFramebufferUpdate: UByte = 0x09u
    const val setMode: UByte = 0x0au
    const val pasteboardFetch: UByte = 0x0bu

    /** Curtain mode on or off (upstream `Curtain`, not ported). */
    const val setSessionVisibility: UByte = 0x0cu
    const val setDisplay: UByte = 0x0du

    /**
     * Asks what the drag now held on the Mac carries: `0e 00 00 00`, a token. The Mac answers with
     * its drag and cancels it there, so it is only for taking a drag over. This client goes by what
     * the Mac announces unasked instead.
     */
    const val dragRequest: UByte = 0x0eu

    /** A key or pointer event in one encrypted block (upstream `EncryptedInputEvent`). */
    const val encryptedInputEvent: UByte = 0x10u
    const val setEncryption: UByte = 0x12u
    const val autoPasteboard: UByte = 0x15u

    /** The second event message; a scroll is one kind of it. */
    const val event2: UByte = 0x17u
    const val mediaOffer: UByte = 0x1cu
    const val setDisplayConfiguration: UByte = 0x1du
    const val pasteboardData: UByte = 0x1fu

    /** A drag entering the Mac's picture, or the end of one. The Mac sends the same type. */
    const val dragPasteboard: UByte = 0x20u
    const val viewerInfo: UByte = 0x21u

    /** Native file transfer; the Mac sends the same type. */
    const val fileTransfer: UByte = 0x22u

    /**
     * A touch screen report for one of the Mac's displays ([ClientMessage.hidReport]). A Mac lists it
     * from macOS 27.3.
     */
    const val hidReport: UByte = 0x26u
}

/** The kinds of [ClientMessageType.event2] (the `u16` after the length and version). */
enum class EventMessageKind(val rawValue: UShort) {
    gestureBegin(1u),
    gestureEnd(2u),
    gestureMagnify(3u),
    gestureSmartMagnify(4u),
    gestureRotate(5u),
    gesturePageSwipe(6u),
    gestureLookUp(7u),
    gestureScroll(8u),
    scrollWheel(11u),
}

/** The scroll-wheel message's flags word; the Mac sets one CGEvent field per bit. */
@JvmInline
value class ScrollFlags(val rawValue: UInt) {
    operator fun plus(other: ScrollFlags) = ScrollFlags(rawValue or other.rawValue)

    operator fun contains(other: ScrollFlags): Boolean = rawValue and other.rawValue == other.rawValue

    companion object {
        val none = ScrollFlags(0u)

        /** Field 14, "instant mouser". */
        val instantMouser = ScrollFlags(1u shl 0)

        /** Field 88: deltas are precise distances (trackpad), not wheel notches. */
        val continuous = ScrollFlags(1u shl 1)

        /** Field 137: the deltas run opposite to the fingers' movement on the device. */
        val directionInvertedFromDevice = ScrollFlags(1u shl 2)
    }
}

/** A scroll's phase, as the Mac's scroll-phase field takes it (CGScrollPhase). */
enum class ScrollPhase(val rawValue: UInt) {
    none(0u),
    began(1u),
    changed(2u),
    ended(4u),
    cancelled(8u),
    mayBegin(128u),
}

/** The inertia after the fingers lift, as the Mac's momentum-phase field takes it (CGMomentumScrollPhase). */
enum class MomentumPhase(val rawValue: UInt) {
    none(0u),
    begin(1u),
    `continue`(2u),
    end(3u),
}

/** A gesture's phase as the Mac's gesture-phase field (132) takes it: IOHID phase bits. */
enum class GesturePhase(val rawValue: ULong) {
    began(1u),
    changed(2u),
    ended(4u),
    cancelled(8u),
    mayBegin(128u),
    ;

    companion object {
        /** What the Mac itself puts in field 133 when a magnify or rotate message has no mask. */
        const val defaultMask: ULong = 4u
    }
}

/** The fields of a fluid page swipe, named as Screen Sharing.app logs them. */
data class PageSwipe(
    val motion: UInt,
    val swipeMask: UInt,
    val progress: Float,
    val positionX: Float = 0f,
    val positionY: Float = 0f,
    val velocityX: Float = 0f,
    val velocityY: Float = 0f,
    val velocityZ: Float = 0f,
    val flags: UInt = 0u,
    val flavor: UInt = 0u,
)

/** Server-to-client message type bytes beyond RFB's own. */
object ServerMessageType {
    const val status: UByte = 0x14u
    const val accessibility: UByte = 0x15u
    const val dropDestination: UByte = 0x1eu
    const val pasteboardData: UByte = 0x1fu
    const val dragPasteboard: UByte = 0x20u
    const val fileTransfer: UByte = 0x22u
    const val userRequest: UByte = 0x23u
    const val systemInfo: UByte = 0x51u
}

/** Framebuffer encodings and pseudo-encodings. */
@JvmInline
value class Encoding(val rawValue: Int) {
    val description: String get() = if (rawValue >= 0) "0x%x".format(rawValue) else "$rawValue"

    override fun toString(): String = description

    companion object {
        val raw = Encoding(0)
        val zlib = Encoding(6)
        val zrle = Encoding(16)
        val desktopSize = Encoding(-223)
        val lastRect = Encoding(-224)

        /** Apple: RGB 5-5-5 through zlib. */
        val appleHalftone555 = Encoding(0x3ea)

        /** Apple: messages about the media stream travel as rectangles of this encoding. */
        val appleMediaStream = Encoding(0x3f2)

        /** Apple: 8×8 transform-coded tiles, the picture of Adaptive quality. */
        val appleAdaptive = Encoding(0x3f3)
        val appleCursorPosition = Encoding(0x44c)
        val appleDisplayInfo = Encoding(0x44d)
        val appleUserInfo = Encoding(0x44e)
        val appleRekey = Encoding(0x44f)
        val appleCursorImage = Encoding(0x450)
        val appleDisplayLayout = Encoding(0x451)
        val appleVendorKeysyms = Encoding(0x453)
        val appleKeyboardSource = Encoding(0x455)
        val appleDeviceInfo = Encoding(0x456)

        /**
         * What every Apple session lists besides its picture codec. Each one is either decoded or
         * stepped over by its own framing; a Mac sends whatever it finds listed.
         */
        internal val appleMetadata: List<Encoding> = listOf(
            raw, appleCursorPosition, appleDisplayInfo, appleRekey, appleCursorImage,
            appleDisplayLayout, appleVendorKeysyms, appleKeyboardSource, desktopSize, lastRect,
        )

        /**
         * The list for Standard mode at Full quality: zlib alone, so the Mac sends lossless zlib and
         * has no codec in reserve that this client cannot decode.
         */
        val standardFull: List<Encoding> = appleMetadata + zlib

        /**
         * The list for Standard mode at Adaptive quality: the Mac's 8×8 tiles first. A Mac codes every
         * rectangle with the first picture codec listed and keeps the last lossless one in reserve, so
         * zlib, which this client decodes, is the only other one named. (This port does not decode
         * the tiles.)
         */
        val standardAdaptive: List<Encoding> = appleMetadata + appleAdaptive + zlib

        /** The list for High Performance: the media stream first, which also stops pixel repaints. */
        val highPerformance: List<Encoding> = listOf(appleMediaStream) + appleMetadata + zrle
    }
}

/** How much authority the viewer asks for. */
enum class ViewerMode(val rawValue: UShort) {
    observe(0u),
    control(1u),

    /** Control with the Mac's own keyboard and mouse inhibited. */
    exclusiveControl(2u),
}

/** The application and system versions a viewer gives in its ViewerInfo. */
data class ViewerVersions(val application: List<UInt>, val system: List<UInt>)

/** Builders for everything the viewer sends. Each returns the complete message. */
object ClientMessage {
    /** An Apple control message: type, a reserved byte, the body's length, the body. */
    internal fun framed(type: UByte, body: ByteArray): ByteArray {
        require(body.size <= 0xFFFF) { "control message body exceeds its length field" }
        val writer = WireWriter(4 + body.size)
        writer.u8(type)
        writer.u8(0)
        writer.u16(body.size)
        writer.bytes(body)
        return writer.data
    }

    fun clientInit(flags: ClientInitFlags): ByteArray = byteArrayOf(flags.rawValue.toByte())

    fun setPixelFormat(format: PixelFormat): ByteArray {
        val writer = WireWriter(20)
        writer.u8(ClientMessageType.setPixelFormat)
        writer.zeros(3)
        format.write(writer)
        return writer.data
    }

    fun setEncodings(encodings: List<Encoding>): ByteArray {
        val writer = WireWriter(4 + encodings.size * 4)
        writer.u8(ClientMessageType.setEncodings)
        writer.u8(0)
        writer.u16(encodings.size)
        for (encoding in encodings) writer.i32(encoding.rawValue)
        return writer.data
    }

    fun framebufferUpdateRequest(incremental: Boolean, x: UShort, y: UShort, width: UShort, height: UShort): ByteArray {
        val writer = WireWriter(10)
        writer.u8(ClientMessageType.framebufferUpdateRequest)
        writer.u8(if (incremental) 1 else 0)
        writer.u16(x)
        writer.u16(y)
        writer.u16(width)
        writer.u16(height)
        return writer.data
    }

    fun keyEvent(keysym: UInt, isDown: Boolean): ByteArray {
        val writer = WireWriter(8)
        writer.u8(ClientMessageType.keyEvent)
        writer.u8(if (isDown) 1 else 0)
        writer.u16(0)
        writer.u32(keysym)
        return writer.data
    }

    /** [buttonMask] is in Apple's numbering on this revision: bit 0 left, bit 1 right, bit 2 centre. */
    fun pointerEvent(buttonMask: UByte, x: UShort, y: UShort): ByteArray {
        val writer = WireWriter(6)
        writer.u8(ClientMessageType.pointerEvent)
        writer.u8(buttonMask)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    /**
     * A scroll by a distance, at the pointer.
     *
     * [deltaX]/[deltaY] are in points with the Mac's sign: positive scrolls up and to the left.
     * [phase] is a [ScrollPhase] raw value, [momentumPhase] a [MomentumPhase] one. The Mac turns the
     * message into a scroll-wheel CGEvent field by field (see the protocol notes).
     */
    fun scroll(
        deltaX: Int,
        deltaY: Int,
        x: UShort,
        y: UShort,
        phase: UInt = 0u,
        momentumPhase: UInt = 0u,
        flags: ScrollFlags = ScrollFlags.continuous,
    ): ByteArray {
        val pointsPerLine = 10
        val axes = intArrayOf(deltaX, deltaY, 0)
        val writer = WireWriter(58)
        writer.u8(ClientMessageType.event2)
        writer.u8(0)
        writer.u16(54)
        writer.u16(1) // version
        writer.u16(EventMessageKind.scrollWheel.rawValue)
        for (points in axes) writer.i16((points / pointsPerLine).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        for (points in axes) {
            writer.i32((points.toLong() * 65536 / pointsPerLine).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
        }
        for (points in axes) writer.i32(points)
        writer.u32(phase)
        writer.u32(momentumPhase)
        writer.u32(0) // scroll count
        writer.u32(flags.rawValue)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    // Trackpad gestures
    //
    // Each is a kind of [ClientMessageType.event2] with Screen Sharing.app's exact layout
    // (`RFBPostGestureEvent*` in ScreenSharing.framework); the Mac posts a gesture CGEvent (type 29)
    // for each. Positions are the pointer's, as in a pointer event.

    /** Opens a gesture series. [seriesType] goes to the Mac's gesture-series field (117). */
    fun gestureBegin(seriesType: UInt, x: UShort, y: UShort): ByteArray =
        gestureBracket(EventMessageKind.gestureBegin, seriesType, x, y)

    /** Closes a gesture series opened with [gestureBegin]. */
    fun gestureEnd(seriesType: UInt, x: UShort, y: UShort): ByteArray =
        gestureBracket(EventMessageKind.gestureEnd, seriesType, x, y)

    private fun gestureBracket(kind: EventMessageKind, seriesType: UInt, x: UShort, y: UShort): ByteArray {
        val writer = eventHeader(kind, bodyLength = 12, version = 1)
        writer.u32(seriesType)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    /**
     * Pinch. [magnification] is the change since the previous event (0.1 = 10 % larger). [phase] is a
     * [GesturePhase] raw value; [mask] goes to the Mac's field 133.
     */
    fun gestureMagnify(magnification: Double, phase: ULong, mask: ULong = GesturePhase.defaultMask, x: UShort, y: UShort): ByteArray =
        twoFingerGesture(EventMessageKind.gestureMagnify, magnification, phase, mask, x, y)

    /** Two-finger rotation by [degrees] since the previous event; positive is counter-clockwise. */
    fun gestureRotate(degrees: Double, phase: ULong, mask: ULong = GesturePhase.defaultMask, x: UShort, y: UShort): ByteArray =
        twoFingerGesture(EventMessageKind.gestureRotate, degrees, phase, mask, x, y)

    private fun twoFingerGesture(kind: EventMessageKind, value: Double, phase: ULong, mask: ULong, x: UShort, y: UShort): ByteArray {
        val writer = eventHeader(kind, bodyLength = 32, version = 2)
        writer.f64(if (value.isFinite()) value else 0.0)
        writer.u16(x)
        writer.u16(y)
        writer.u64(phase)
        writer.u64(mask)
        return writer.data
    }

    /** Two-finger double tap: smart zoom. */
    fun gestureSmartMagnify(x: UShort, y: UShort): ByteArray {
        val writer = eventHeader(EventMessageKind.gestureSmartMagnify, bodyLength = 8, version = 1)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    /** Force click or three-finger tap: look up what is under the pointer. */
    fun gestureLookUp(x: UShort, y: UShort): ByteArray {
        val writer = eventHeader(EventMessageKind.gestureLookUp, bodyLength = 8, version = 1)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    /**
     * A trackpad scroll as a gesture event (HID scroll), which Screen Sharing.app sends beside the
     * scroll-wheel message. [phase] is a [GesturePhase] raw value.
     */
    fun gestureScroll(
        deltaX: Float,
        deltaY: Float,
        deltaZ: Float = 0f,
        naturalScrolling: Boolean,
        phase: UInt,
        mask: UInt,
        x: UShort,
        y: UShort,
    ): ByteArray {
        val writer = eventHeader(EventMessageKind.gestureScroll, bodyLength = 32, version = 1)
        writer.f32(deltaX)
        writer.f32(deltaY)
        writer.f32(deltaZ)
        writer.u32(if (naturalScrolling) 1 else 0)
        writer.u32(phase)
        writer.u32(mask)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    /** A fluid page swipe (HID navigation swipe), field for field as the Mac's agent copies it. */
    fun gesturePageSwipe(swipe: PageSwipe, x: UShort, y: UShort): ByteArray {
        val writer = eventHeader(EventMessageKind.gesturePageSwipe, bodyLength = 48, version = 1)
        writer.u32(swipe.motion)
        writer.u32(swipe.swipeMask)
        for (value in floatArrayOf(swipe.progress, swipe.positionX, swipe.positionY, swipe.velocityX, swipe.velocityY, swipe.velocityZ)) {
            writer.f32(if (value.isFinite()) value else 0f)
        }
        writer.u32(swipe.flags)
        writer.u32(swipe.flavor)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    private fun eventHeader(kind: EventMessageKind, bodyLength: Int, version: Int): WireWriter {
        val writer = WireWriter(4 + bodyLength)
        writer.u8(ClientMessageType.event2)
        writer.u8(0)
        writer.u16(bodyLength)
        writer.u16(version)
        writer.u16(kind.rawValue)
        return writer
    }

    /** The versions this viewer gives: Screen Sharing 6.1.0 on macOS 26.6.2. */
    val viewerVersions = ViewerVersions(application = listOf(6u, 1u, 0u), system = listOf(26u, 6u, 2u))

    /** Identifies the viewer. Required before the Mac will send status notifications. */
    fun viewerInfo(versions: ViewerVersions = viewerVersions): ByteArray {
        val writer = WireWriter(66)
        writer.u8(ClientMessageType.viewerInfo)
        writer.u8(0)
        writer.u16(62)
        writer.u16(1) // application class: generic viewer
        writer.u32(2) // application id: Screen Sharing
        for (part in (versions.application + listOf(0u, 0u, 0u)).take(3)) writer.u32(part)
        for (part in (versions.system + listOf(0u, 0u, 0u)).take(3)) writer.u32(part)
        // The server message types this viewer handles, as Apple's viewer states them. The Mac tests
        // bit 20 before each status message and bit 21 before accessibility messages.
        val bitmap = ByteArray(32)
        bitmap[0] = 0xb0.toByte()
        bitmap[2] = 0x0c
        bitmap[3] = 0x03
        bitmap[4] = 0x90.toByte()
        bitmap[10] = 0x40
        writer.bytes(bitmap)
        return writer.data
    }

    fun setMode(mode: ViewerMode): ByteArray {
        val writer = WireWriter(4)
        writer.u8(ClientMessageType.setMode)
        writer.u8(0)
        writer.u16(mode.rawValue)
        return writer.data
    }

    /** Asks the Mac to draw a fresh key and start the record layer. */
    fun startEncryption(): ByteArray = byteArrayOf(0x12, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01)

    /** Tells the Mac that everything the viewer sends after the rekey is in records. */
    fun enableInboundDecryption(): ByteArray = byteArrayOf(0x12, 0x00, 0x00, 0x02, 0x00, 0x01, 0x00, 0x00)

    fun autoPasteboard(enabled: Boolean): ByteArray =
        byteArrayOf(ClientMessageType.autoPasteboard.toByte(), 0, 0, if (enabled) 1 else 2, 0, 0, 0, 0)

    /** Asks for the Mac's pasteboard. [token] comes back in the reply. */
    fun pasteboardFetch(token: UInt): ByteArray {
        val writer = WireWriter(8)
        writer.u8(ClientMessageType.pasteboardFetch)
        writer.zeros(3)
        writer.u32(token)
        return writer.data
    }

    /**
     * A HID input report for the virtual touch screen the Mac keeps for one of its displays, [display]
     * being the Mac's own id for it (a layout's screen id). Unlike every other message its fields are
     * little-endian, as Screen Sharing.app writes them (`RFBSendHIDReport`): `26 00`, `u16` the length
     * of what follows it (16 plus the report's), `u16` version 1, eight zero bytes, `u32` the display,
     * `u16` the report's length, the report.
     */
    fun hidReport(display: UInt, report: ByteArray): ByteArray {
        require(report.size <= 0xFFFF - 16) { "HID report exceeds its length field" }
        val message = java.nio.ByteBuffer.allocate(2 + 2 + 2 + 8 + 4 + 2 + report.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        message.put(ClientMessageType.hidReport.toByte())
        message.put(0)
        message.putShort((16 + report.size).toShort())
        message.putShort(1)
        message.put(ByteArray(8))
        message.putInt(display.toInt())
        message.putShort(report.size.toShort())
        message.put(report)
        return message.array()
    }

    /**
     * Arms server-driven updates of a rectangle. [interval] paces them; zero means as fast as the Mac
     * captures, and `null` turns them off.
     */
    fun autoFramebufferUpdate(interval: Duration?, width: UShort, height: UShort): ByteArray {
        val writer = WireWriter(16)
        writer.u8(ClientMessageType.autoFramebufferUpdate)
        writer.u8(0)
        writer.u16(1)
        if (interval != null) {
            val microseconds = interval.inWholeMicroseconds
            writer.u32(microseconds.coerceIn(0L, UInt.MAX_VALUE.toLong() - 1).toUInt())
        } else {
            writer.u32(UInt.MAX_VALUE)
        }
        writer.u16(0)
        writer.u16(0)
        writer.u16(width)
        writer.u16(height)
        return writer.data
    }

    /** Shares one physical display, or all of them combined when [id] is null. */
    fun setDisplay(id: UInt?): ByteArray {
        val writer = WireWriter(8)
        writer.u8(ClientMessageType.setDisplay)
        writer.u8(if (id == null) 1 else 0)
        writer.u16(0)
        writer.u32(id ?: 0u)
        return writer.data
    }

    /** Asks the Mac to render at [factor] of native size before encoding. [factor] is in (0, 1]. */
    fun setServerScaling(factor: Double): ByteArray {
        require(factor > 0 && factor <= 1) { "scaling factor must be in (0, 1]" }
        val writer = WireWriter(10)
        writer.u8(ClientMessageType.setServerScaling)
        writer.u8(0)
        writer.f64(factor)
        return writer.data
    }

    /** Creates or resizes the session's virtual displays, one per mode. */
    fun setDisplayConfiguration(displays: List<VirtualDisplayMode>, dynamic: Boolean): ByteArray {
        require(displays.size in 1..2) { "one or two virtual displays" }
        val body = WireWriter(8 + displays.size * 0x130)
        body.u16(1) // version
        body.u16(displays.size)
        body.u32(0) // flags
        displays.forEachIndexed { index, mode ->
            body.bytes(VirtualDisplayMode.descriptor(mode, index, dynamic))
        }
        return framed(ClientMessageType.setDisplayConfiguration, body.data)
    }
}

/** One mode of a virtual display: the pixels the Mac renders and the points they cover. */
data class VirtualDisplayMode(
    val pixelWidth: UInt,
    val pixelHeight: UInt,
    val pointWidth: UInt,
    val pointHeight: UInt,
    val refreshRate: Double = 60.0,
    val isHDR: Boolean = false,
) {
    companion object {
        /** The largest backing size a dynamic virtual display may be given. */
        const val maximumPixelWidth: UInt = 3840u
        const val maximumPixelHeight: UInt = 2160u

        /**
         * The least size of a 2x display, in points. (At 700 × 1000 a Mac still agreed; at 440 × 956
         * and at 800 × 500 it substituted a mode of its own.)
         */
        const val minimumPointWidth: UInt = 800u
        const val minimumPointHeight: UInt = 600u

        /** The least side of a 1x display. A Mac made one of 200 × 200; nothing smaller was tried. */
        const val minimumPointSideAt1x: UInt = 200u

        /** The mode every virtual display is first created with, before the session's own size is applied. */
        val opening = VirtualDisplayMode(pixelWidth = 3840u, pixelHeight = 2160u, pointWidth = 1920u, pointHeight = 1080u)

        /**
         * A mode covering [pointWidth] × [pointHeight] points at 1x or 2x, held within what a Mac
         * accepts (measured on macOS 27):
         * - at 1x anything from 200 × 200 up, portrait included;
         * - at 2x roughly 800 × 600 points or more, and a smaller request is answered with some other
         *   mode, so one is served here at 1x with the same pixels instead;
         * - never more than 3840 × 2160 pixels, because a larger request gets no answer at all;
         * - this port applies both limits to the long and short sides, in either orientation (a Mac
         *   agreed to 700 × 1000 at 2x; a portrait request is otherwise squeezed to 2160 pixels high);
         * - an even number of pixels on each side.
         *
         * The point size is re-derived after clamping so pixels and points keep one ratio.
         */
        fun fitting(pointWidth: Int, pointHeight: Int, scale: Int, refreshRate: Double = 60.0, isHDR: Boolean = false): VirtualDisplayMode {
            var displayScale = if (scale >= 2) 2L else 1L
            var wantedWidth = maxOf(pointWidth, 1).toLong()
            var wantedHeight = maxOf(pointHeight, 1).toLong()
            val portrait = wantedHeight > wantedWidth
            val minimumWidth = if (portrait) minimumPointHeight else minimumPointWidth
            val minimumHeight = if (portrait) minimumPointWidth else minimumPointHeight
            val maximumWidth = if (portrait) maximumPixelHeight else maximumPixelWidth
            val maximumHeight = if (portrait) maximumPixelWidth else maximumPixelHeight
            if (displayScale == 2L && (wantedWidth < minimumWidth.toLong() || wantedHeight < minimumHeight.toLong())) {
                displayScale = 1
                wantedWidth *= 2
                wantedHeight *= 2
            }
            fun axis(points: Long, minimum: UInt, maximum: UInt): Pair<UInt, UInt> {
                val wanted = maxOf(points, minimum.toLong()).coerceAtMost(UInt.MAX_VALUE.toLong())
                // Even, because a Mac sends no H.264 picture of a display with an odd side.
                val pixels = minOf(wanted * displayScale, maximum.toLong()) and 1L.inv()
                return pixels.toUInt() to (pixels / displayScale).toUInt()
            }
            val width = axis(wantedWidth, if (displayScale == 2L) minimumWidth else minimumPointSideAt1x, maximumWidth)
            val height = axis(wantedHeight, if (displayScale == 2L) minimumHeight else minimumPointSideAt1x, maximumHeight)
            return VirtualDisplayMode(
                pixelWidth = width.first, pixelHeight = height.first,
                pointWidth = width.second, pointHeight = height.second,
                refreshRate = refreshRate, isHDR = isHDR,
            )
        }

        /**
         * The four fixed modes Apple's viewer lists after the requested one. It marks every mode of an
         * HDR display as HDR, these included.
         */
        private fun presets(refreshRate: Double, isHDR: Boolean): List<VirtualDisplayMode> = listOf(
            VirtualDisplayMode(2880u, 1800u, 1440u, 900u, refreshRate, isHDR),
            VirtualDisplayMode(3840u, 2160u, 1920u, 1080u, refreshRate, isHDR),
            VirtualDisplayMode(2880u, 1620u, 1440u, 810u, refreshRate, isHDR),
            VirtualDisplayMode(2624u, 1696u, 1312u, 848u, refreshRate, isHDR),
        )

        internal fun name(index: Int): String =
            if (index == 0) "Screen Sharing Virtual Display" else "Screen Sharing Virtual Display #${index + 1}"

        /**
         * One display descriptor: a 0x9c-byte head, then 0x1c bytes per mode. It leads with its own
         * length, which is how the Mac steps from one descriptor to the next.
         */
        internal fun descriptor(mode: VirtualDisplayMode, index: Int, dynamic: Boolean): ByteArray {
            val modes = listOf(mode) + presets(mode.refreshRate, mode.isHDR)
            val headLength = 0x9c
            val modeLength = 0x1c
            val total = headLength + modes.size * modeLength
            // Millimetres per backing pixel at 264 dots per inch, as Apple's viewer fills the size.
            val millimetresPerPixel = 25.4 / 264.0
            val maximumWidth = modes.maxOf { it.pixelWidth }
            val maximumHeight = modes.maxOf { it.pixelHeight }

            val writer = WireWriter(total)
            writer.u16(total)
            val name = name(index).encodeToByteArray()
            writer.bytes(name, 0, minOf(name.size, 119))
            writer.padTo(0x7a) // the name's 120 bytes, zero-filled
            writer.u32(if (dynamic) 1 else 0) // display flags: bit 0 dynamic resolution
            writer.u32(0) // display type
            // A Mac creates no display when the physical or maximum size is zero.
            writer.f32((maximumWidth.toDouble() * millimetresPerPixel).toFloat())
            writer.f32((maximumHeight.toDouble() * millimetresPerPixel).toFloat())
            writer.u32(maximumWidth)
            writer.u32(maximumHeight)
            writer.u16(0) // current mode index
            writer.u16(0) // preferred mode index
            writer.u32(7) // rotations, as Apple's viewer sends
            writer.u16(modes.size)
            check(writer.count == headLength)
            for (entry in modes) {
                writer.u32(entry.pixelWidth)
                writer.u32(entry.pixelHeight)
                writer.u32(entry.pointWidth)
                writer.u32(entry.pointHeight)
                writer.f64(entry.refreshRate)
                writer.u32(if (entry.isHDR) 1 else 0)
            }
            check(writer.count == total)
            return writer.data
        }
    }
}
