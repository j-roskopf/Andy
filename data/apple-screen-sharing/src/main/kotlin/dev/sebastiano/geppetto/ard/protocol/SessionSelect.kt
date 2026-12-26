// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/SessionSelect.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.core.graphemes
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter

// Session select: what happens when the account that logs in is not the one using the Mac's
// display. Layouts are from captures of Screen Sharing.app on macOS 27.0.1, with the Mac's log
// (`screensharingd`) naming each step; see `Docs/protocol/apple-screen-sharing.md` upstream.
//
// A viewer that sets ClientInit flag 0x40 gets, when someone else is at the console, ServerInit flag
// 0x04 and then an offer. It answers with a command, and the Mac answers with a result. A declined
// request carries a fresh offer, and the viewer may answer again on the same connection. Only then
// does the usual prelude (ViewerInfo, SetMode, …) begin. All of it is in clear, before the record
// layer.

/** Fixed-size, NUL-terminated UTF-8 name fields in session-select messages. */
internal const val sessionSelectNameLength = 64

/**
 * The Mac's offer, sent straight after ServerInit when its flags include
 * [ServerInit.Flags.sessionSelectFollows].
 *
 * `u16 length (74) | u16 version (1) | u32 commands | u32 0 | char[64] console user`
 */
data class SessionSelectOffer(
    val version: UShort = 1u,
    val commands: Commands,
    /** The display name of the account at the console, as the Mac shows it. */
    val consoleUser: String,
) {
    /** One bit per [SessionSelectCommand] the Mac will take. */
    @JvmInline
    value class Commands(val rawValue: UInt) {
        constructor(command: SessionSelectCommand) : this(1u shl command.rawValue.toInt())

        operator fun plus(other: Commands) = Commands(rawValue or other.rawValue)

        operator fun contains(command: SessionSelectCommand): Boolean {
            val bit = Commands(command).rawValue
            return rawValue and bit == bit
        }

        companion object {
            val none = Commands(0u)
        }
    }

    val encoded: ByteArray
        get() {
            val writer = WireWriter()
            writer.u16(bodyLength)
            writer.u16(version)
            writer.u32(commands.rawValue)
            writer.u32(0)
            writer.bytes(encodeName(consoleUser))
            return writer.data
        }

    companion object {
        internal const val bodyLength = 74

        /** Far more than a Mac sends; a longer claim is refused rather than waited for. */
        internal const val maximumLength = 1024

        fun parse(reader: WireReader): SessionSelectOffer {
            val length = reader.u16().toInt()
            if (length < bodyLength - 64 + 1 || length > maximumLength) {
                throw WireException.Malformed("session-select offer of $length bytes")
            }
            val body = reader.sub(length)
            val version = body.u16()
            val commands = Commands(body.u32())
            body.skip(4)
            val name = body.take(minOf(sessionSelectNameLength, body.remaining))
            return SessionSelectOffer(version, commands, decodeName(name))
        }
    }
}

/** What the viewer asks for. */
enum class SessionSelectCommand(val rawValue: UByte) {
    /**
     * Ask the person at the console to share their display. Nothing is sent back until they answer;
     * the Mac sets no time limit.
     */
    askConsoleUser(0u),

    /**
     * Connect to the console's session directly. **Unverified:** macOS 27 offers only 0 and 2.
     * Rootshell (0ccb286) takes it whenever it is offered, after a login with only a VNC password,
     * answering like [askConsoleUser]: 72 bytes, version 1.
     */
    connectToConsole(1u),

    /** Log in to the viewer's own session: a new one, or the one the account already has. */
    logInAsSelf(2u),
    ;

    companion object {
        fun of(rawValue: UByte): SessionSelectCommand? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/**
 * The viewer's answer to an offer.
 *
 * `u16 length | u16 version | u32 0 | u8 command | u8 0 | char[64] viewer name`, and for
 * [SessionSelectCommand.logInAsSelf] (version 2) the 128-byte credential block of a type-30 login,
 * encrypted under the login's key. The viewer name is what the console user is told the request
 * comes from ("A guest user connecting from address …").
 */
class SessionSelectAnswer(
    val command: SessionSelectCommand,
    val viewerName: String,
    /** 128 bytes for [SessionSelectCommand.logInAsSelf], empty otherwise. */
    val sealedCredentials: ByteArray = ByteArray(0),
) {
    val encoded: ByteArray
        get() {
            val body = WireWriter()
            body.u16(if (sealedCredentials.isEmpty()) 1 else 2)
            body.u32(0)
            body.u8(command.rawValue)
            body.u8(0)
            body.bytes(encodeName(viewerName))
            body.bytes(sealedCredentials)
            val writer = WireWriter()
            writer.u16(body.count)
            writer.bytes(body.data)
            return writer.data
        }

    override fun equals(other: Any?): Boolean =
        other is SessionSelectAnswer && other.command == command && other.viewerName == viewerName &&
            other.sealedCredentials.contentEquals(sealedCredentials)

    override fun hashCode(): Int = (command.hashCode() * 31 + viewerName.hashCode()) * 31 + sealedCredentials.contentHashCode()

    override fun toString(): String =
        "SessionSelectAnswer(command=$command, viewerName=$viewerName, sealedCredentials=${sealedCredentials.size} bytes)"

    companion object {
        const val sealedCredentialsLength = 128

        /** The Mac's side, for tools and tests that stand in for a Mac. */
        fun parse(reader: WireReader): SessionSelectAnswer {
            val length = reader.u16().toInt()
            if (length < 8 + sessionSelectNameLength || length > SessionSelectOffer.maximumLength) {
                throw WireException.Malformed("session-select answer of $length bytes")
            }
            val body = reader.sub(length)
            val version = body.u16().toInt()
            body.skip(4)
            val raw = body.u8()
            val command = SessionSelectCommand.of(raw) ?: throw WireException.Malformed("session-select command $raw")
            body.skip(1)
            val name = decodeName(body.take(sessionSelectNameLength))
            val credentials = if (version >= 2) body.take(minOf(sealedCredentialsLength, body.remaining)) else ByteArray(0)
            return SessionSelectAnswer(command, name, credentials)
        }
    }
}

/**
 * The Mac's verdict on an answer.
 *
 * `u16 length (80) | u16 version (1) | u8 status | u8 0 | 76 bytes`, where the 76 bytes are a new
 * offer (length included) after a declined request and zeros otherwise.
 */
sealed interface SessionSelectResult {
    data object Accepted : SessionSelectResult

    /** The console user declined. The offer stands again, and the viewer may answer it. */
    data class Declined(val offer: SessionSelectOffer) : SessionSelectResult

    val encoded: ByteArray
        get() {
            val body = WireWriter()
            body.u16(1)
            when (this) {
                Accepted -> body.u16(0)
                is Declined -> {
                    body.u8(1)
                    body.u8(0)
                    body.bytes(offer.encoded)
                }
            }
            body.padTo(bodyLength)
            val writer = WireWriter()
            writer.u16(bodyLength)
            writer.bytes(body.data)
            return writer.data
        }

    companion object {
        internal const val bodyLength = 80

        fun parse(reader: WireReader): SessionSelectResult {
            val length = reader.u16().toInt()
            if (length < 4 || length > SessionSelectOffer.maximumLength) {
                throw WireException.Malformed("session-select result of $length bytes")
            }
            val body = reader.sub(length)
            body.u16()
            val status = body.u8().toInt()
            body.skip(1)
            if (status == 0) return Accepted
            // A refusal with no usable offer is still a refusal; the console user is unknown.
            val offer = try {
                SessionSelectOffer.parse(body)
            } catch (_: WireException) {
                return Declined(SessionSelectOffer(commands = SessionSelectOffer.Commands.none, consoleUser = ""))
            }
            return Declined(offer)
        }
    }
}

/** A name field: UTF-8 cut at a character boundary to leave room for the NUL, then zero-filled. */
internal fun encodeName(name: String): ByteArray {
    val writer = WireWriter(sessionSelectNameLength)
    for (character in graphemes(name)) {
        val encoded = character.encodeToByteArray()
        if (writer.count + encoded.size >= sessionSelectNameLength) break
        writer.bytes(encoded)
    }
    writer.padTo(sessionSelectNameLength)
    return writer.data
}

internal fun decodeName(field: ByteArray): String {
    val end = field.indexOf(0).let { if (it < 0) field.size else it }
    return field.copyOfRange(0, end).decodeToString()
}
