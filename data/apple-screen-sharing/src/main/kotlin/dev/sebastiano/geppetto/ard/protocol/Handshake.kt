// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/Handshake.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter

/** The twelve bytes each side opens with. */
data class ProtocolVersion(val major: Int, val minor: Int) {
    val description: String get() = String.format(java.util.Locale.ROOT, "%03d.%03d", major, minor)

    override fun toString(): String = description

    val encoded: ByteArray get() = "RFB $description\n".encodeToByteArray()

    companion object {
        /** Apple's own revision. A Mac only speaks its extensions to a viewer that answers with it. */
        val apple = ProtocolVersion(3, 889)

        const val encodedLength = 12

        fun parse(reader: WireReader): ProtocolVersion {
            val bytes = reader.take(encodedLength)
            if (bytes.any { it < 0 }) throw WireException.Malformed("not an RFB version line")
            val text = String(bytes, Charsets.US_ASCII)
            if (!text.startsWith("RFB ") || !text.endsWith("\n")) throw WireException.Malformed("not an RFB version line")
            // Swift's split drops empty pieces.
            val parts = text.substring(4, text.length - 1).split('.').filter { it.isNotEmpty() }
            val major = parts.getOrNull(0)?.toIntOrNull()
            val minor = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size != 2 || parts.any { it.length != 3 } || major == null || minor == null) {
                throw WireException.Malformed("unreadable RFB version")
            }
            return ProtocolVersion(major, minor)
        }
    }
}

/** RFB security types a Mac lists. */
@JvmInline
value class SecurityType(val rawValue: UByte) {
    val description: String
        get() = when (this) {
            none -> "none"
            vncPassword -> "VNC password"
            diffieHellman -> "Diffie-Hellman (30)"
            askToObserve -> "ask to observe (31)"
            askToControl -> "ask to control (32)"
            rsa -> "RSA (33)"
            preSharedKey -> "pre-shared key (34)"
            kerberos -> "Kerberos (35)"
            srp -> "SRP (36)"
            else -> "type $rawValue"
        }

    override fun toString(): String = description

    companion object {
        val none = SecurityType(1u)

        /** Classic VNC password (DES challenge). */
        val vncPassword = SecurityType(2u)

        /** Diffie-Hellman with AES-encrypted name and password. */
        val diffieHellman = SecurityType(30u)

        /** Ask the Mac's user for permission to observe. */
        val askToObserve = SecurityType(31u)

        /** Ask the Mac's user for permission to control. */
        val askToControl = SecurityType(32u)

        /** RSA envelope carrying a plain login or SRP. */
        val rsa = SecurityType(33u)
        val preSharedKey = SecurityType(34u)
        val kerberos = SecurityType(35u)

        /** SRP-6a. */
        val srp = SecurityType(36u)
    }
}

/** The server's list of acceptable security types, or its refusal. */
sealed interface SecurityOffer {
    data class Types(val types: List<SecurityType>) : SecurityOffer

    data class Refused(val reason: String) : SecurityOffer

    companion object {
        fun parse(reader: WireReader): SecurityOffer {
            val count = reader.u8().toInt()
            if (count == 0) {
                val length = reader.u32().toLong()
                if (length > 4096) throw WireException.Malformed("refusal reason of $length bytes")
                return Refused(reader.take(length.toInt()).decodeToString())
            }
            return Types(reader.take(count).map { SecurityType(it.toUByte()) })
        }
    }
}

data class PixelFormat(
    val bitsPerPixel: UByte,
    val depth: UByte,
    val isBigEndian: Boolean,
    val isTrueColour: Boolean,
    val redMax: UShort,
    val greenMax: UShort,
    val blueMax: UShort,
    val redShift: UByte,
    val greenShift: UByte,
    val blueShift: UByte,
) {
    val bytesPerPixel: Int get() = bitsPerPixel.toInt() / 8

    fun write(writer: WireWriter) {
        writer.u8(bitsPerPixel)
        writer.u8(depth)
        writer.u8(if (isBigEndian) 1 else 0)
        writer.u8(if (isTrueColour) 1 else 0)
        writer.u16(redMax)
        writer.u16(greenMax)
        writer.u16(blueMax)
        writer.u8(redShift)
        writer.u8(greenShift)
        writer.u8(blueShift)
        writer.zeros(3)
    }

    companion object {
        const val encodedLength = 16

        /**
         * 32 bits per pixel, little-endian, blue in the low byte: bytes arrive as B, G, R, X. This is a
         * Mac's native format and matches `kCVPixelFormatType_32BGRA`, so pixels are copied, not converted.
         */
        val bgrx = PixelFormat(
            bitsPerPixel = 32u, depth = 24u, isBigEndian = false, isTrueColour = true,
            redMax = 255u, greenMax = 255u, blueMax = 255u, redShift = 16u, greenShift = 8u, blueShift = 0u,
        )

        fun parse(reader: WireReader): PixelFormat {
            val format = PixelFormat(
                bitsPerPixel = reader.u8(), depth = reader.u8(),
                isBigEndian = reader.u8().toInt() != 0, isTrueColour = reader.u8().toInt() != 0,
                redMax = reader.u16(), greenMax = reader.u16(), blueMax = reader.u16(),
                redShift = reader.u8(), greenShift = reader.u8(), blueShift = reader.u8(),
            )
            reader.skip(3)
            if (format.bitsPerPixel.toInt() !in setOf(8, 16, 32)) {
                throw WireException.Malformed("${format.bitsPerPixel} bits per pixel")
            }
            return format
        }
    }
}

@JvmInline
value class ClientInitFlags(val rawValue: UByte) {
    operator fun plus(other: ClientInitFlags) = ClientInitFlags(rawValue or other.rawValue)

    operator fun contains(other: ClientInitFlags): Boolean = rawValue and other.rawValue == other.rawValue

    companion object {
        /** Leave other viewers connected. */
        val shared = ClientInitFlags(0x01u)

        /** Ask for the session-select exchange when someone else is at the console. */
        val sessionSelect = ClientInitFlags(0x40u)

        /** Ask for Apple's extended ServerInit. */
        val extended = ClientInitFlags(0x80u)
    }
}

/** What a Mac says about itself and the connection once the login is accepted. */
data class ServerInit(
    val framebufferWidth: UShort,
    val framebufferHeight: UShort,
    val pixelFormat: PixelFormat,
    val name: String,
    /** `null` when the server answered in the plain RFB form. */
    val flags: Flags?,
    /** One bit per client message type the Mac accepts; `null` in the plain form. */
    val acceptedMessages: MessageBitmap?,
) {
    /** The flags word of the extended form. */
    @JvmInline
    value class Flags(val rawValue: UInt) {
        operator fun contains(other: Flags): Boolean = rawValue and other.rawValue == other.rawValue

        /** How many virtual displays the Mac will create for a session. */
        val maximumVirtualDisplays: Int get() = (rawValue shr 5).toInt()

        companion object {
            /** Control is refused; the viewer may only watch. */
            val observeOnly = Flags(0x01u)

            /** The account holds the control privilege. */
            val mayControl = Flags(0x02u)

            /** A session-select block follows ServerInit. */
            val sessionSelectFollows = Flags(0x04u)

            /** The Mac is not permitted to capture its screen. */
            val captureNotPermitted = Flags(0x08u)

            /** Marks the extended form. */
            val extended = Flags(0x10u)
        }
    }

    /**
     * Whether the Mac can hold a High Performance session: it accepts the message that creates
     * virtual displays and the one that offers the media stream, and will create at least one.
     */
    val supportsHighPerformance: Boolean
        get() {
            val accepted = acceptedMessages ?: return false
            val flags = flags ?: return false
            return accepted.contains(ClientMessageType.setDisplayConfiguration) &&
                accepted.contains(ClientMessageType.mediaOffer) &&
                flags.maximumVirtualDisplays >= 1
        }

    companion object {
        /** Upper bound on the name field. A Mac's is under a hundred bytes. */
        internal const val maximumNameLength = 4096
        internal const val extendedHeaderLength = 22

        fun parse(reader: WireReader, extended: Boolean): ServerInit {
            val width = reader.u16()
            val height = reader.u16()
            val format = PixelFormat.parse(reader)
            val length = reader.u32().toLong()
            if (length > maximumNameLength) throw WireException.Malformed("ServerInit name of $length bytes")
            val field = reader.take(length.toInt())

            var flags: Flags? = null
            var bitmap: MessageBitmap? = null
            var nameStart = 0
            // In the extended form the "name" is a zero word, a flags word and a bitmap, then the name.
            // A Mac sets `extended` in the flags; wayshare does not (its word is just the display
            // count), and Screen Sharing.app takes its form as extended all the same.
            if (extended && length >= extendedHeaderLength) {
                val probe = WireReader(field)
                if (probe.u16().toInt() == 0) {
                    flags = Flags(probe.u32())
                    bitmap = MessageBitmap(probe.take(16))
                    nameStart = probe.offset
                }
            }
            val name = field.copyOfRange(nameStart, field.size).decodeToString()
            return ServerInit(width, height, format, name, flags, bitmap)
        }
    }
}

/** A set of message types, one bit each, most significant bit first within each byte. */
class MessageBitmap(bytes: ByteArray) {
    private val storage = bytes.copyOf()

    /** The bitmap's bytes, copied out. */
    val bytes: ByteArray get() = storage.copyOf()

    constructor(types: Iterable<UByte>, byteCount: Int) : this(ByteArray(byteCount)) {
        for (type in types) insert(type)
    }

    fun contains(type: UByte): Boolean {
        val index = type.toInt() / 8
        if (index >= storage.size) return false
        return storage[index].toInt() and (0x80 ushr (type.toInt() % 8)) != 0
    }

    fun insert(type: UByte) {
        val index = type.toInt() / 8
        if (index >= storage.size) return
        storage[index] = (storage[index].toInt() or (0x80 ushr (type.toInt() % 8))).toByte()
    }

    val types: List<UByte>
        get() = (0 until minOf(storage.size * 8, 256)).map { it.toUByte() }.filter(::contains)

    override fun equals(other: Any?): Boolean = other is MessageBitmap && storage.contentEquals(other.storage)

    override fun hashCode(): Int = storage.contentHashCode()

    override fun toString(): String = "MessageBitmap(types=$types)"
}
