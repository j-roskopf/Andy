// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/SessionSelectTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Nothing is left out.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.testing.bytes
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Session select, byte for byte as captured between Screen Sharing.app and macOS 27.0.1 (the viewer's
 * computer name replaced by "Viewer").
 */
class SessionSelectTest {
    @Test fun theMacsOfferNamesTheConsoleUserAndWhatItTakes() {
        val reader = WireReader(offer)
        val parsed = SessionSelectOffer.parse(reader)
        assertTrue(reader.isAtEnd)
        assertEquals("Alex", parsed.consoleUser)
        assertTrue(SessionSelectCommand.askConsoleUser in parsed.commands && SessionSelectCommand.logInAsSelf in parsed.commands)
        assertEquals(5u, parsed.commands.rawValue)
        assertContentEquals(offer, parsed.encoded)
    }

    @Test fun askingTheConsoleUserIsSeventyFourBytes() {
        assertContentEquals(askAnswer, SessionSelectAnswer(SessionSelectCommand.askConsoleUser, "Viewer").encoded)
    }

    @Test fun connectingToTheConsoleIsShapedLikeAsking() {
        // Unverified: built as rootshell sends it, since no Mac has offered command 1 to us.
        val encoded = SessionSelectAnswer(SessionSelectCommand.connectToConsole, "Viewer").encoded
        assertContentEquals(bytes(0x00, 0x48, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00) + name("Viewer"), encoded)
        assertEquals(SessionSelectCommand.connectToConsole, SessionSelectAnswer.parse(WireReader(encoded)).command)
        assertTrue(SessionSelectCommand.connectToConsole in SessionSelectOffer.Commands(2u))
    }

    @Test fun loggingInCarriesTheSealedCredentials() {
        val sealed = ByteArray(128) { it.toByte() }
        val encoded = SessionSelectAnswer(SessionSelectCommand.logInAsSelf, "Viewer", sealed).encoded
        assertContentEquals(bytes(0x00, 0xc8, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00), encoded.copyOf(10))
        assertEquals(202, encoded.size)
        assertContentEquals(name("Viewer"), encoded.copyOfRange(10, 74))
        assertContentEquals(sealed, encoded.copyOfRange(encoded.size - 128, encoded.size))
        val parsed = SessionSelectAnswer.parse(WireReader(encoded))
        assertEquals(SessionSelectAnswer(SessionSelectCommand.logInAsSelf, "Viewer", sealed), parsed)
    }

    @Test fun verdicts() {
        var reader = WireReader(accepted)
        assertEquals(SessionSelectResult.Accepted, SessionSelectResult.parse(reader))
        assertTrue(reader.isAtEnd)
        assertContentEquals(accepted, SessionSelectResult.Accepted.encoded)

        reader = WireReader(declined)
        val result = SessionSelectResult.parse(reader)
        assertTrue(reader.isAtEnd)
        val refusal = assertIs<SessionSelectResult.Declined>(result)
        assertEquals("Alex", refusal.offer.consoleUser)
        assertContentEquals(declined, SessionSelectResult.Declined(refusal.offer).encoded)
    }

    @Test fun namesAreCutAtACharacterAndAlwaysEndInANul() {
        val long = "é".repeat(40) // 80 bytes of UTF-8
        val field = encodeName(long)
        assertEquals(64, field.size)
        assertEquals(0, field.last().toInt())
        assertEquals("é".repeat(31), decodeName(field))
        assertEquals("Mac’s iPhone", decodeName(encodeName("Mac’s iPhone")))
    }

    @Test fun hostileLengthsAreRefusedOrWaitedFor() {
        assertFailsWith<WireException> { SessionSelectOffer.parse(WireReader(bytes(0xff, 0xff) + ByteArray(10))) }
        val truncated = assertFailsWith<WireException.Truncated> { SessionSelectOffer.parse(WireReader(bytes(0x00, 0x4a, 0x00, 0x01))) }
        assertEquals(76, truncated.needed)
        assertFailsWith<WireException> { SessionSelectAnswer.parse(WireReader(bytes(0x00, 0x48, 0x00, 0x01, 0, 0, 0, 0, 9, 0) + name("x"))) }
        assertEquals(
            SessionSelectResult.Declined(SessionSelectOffer(commands = SessionSelectOffer.Commands.none, consoleUser = "")),
            SessionSelectResult.parse(WireReader(bytes(0x00, 0x04, 0x00, 0x01, 0x01, 0x00))),
        )
    }

    companion object {
        fun name(text: String): ByteArray = text.encodeToByteArray().copyOf(64)

        /** The Mac's offer: console user "Alex", commands 0 and 2. */
        val offer: ByteArray = bytes(0x00, 0x4a, 0x00, 0x01, 0x00, 0x00, 0x00, 0x05, 0x00, 0x00, 0x00, 0x00) + name("Alex")
        val askAnswer: ByteArray = bytes(0x00, 0x48, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00) + name("Viewer")
        val accepted: ByteArray = bytes(0x00, 0x50, 0x00, 0x01, 0x00, 0x00) + ByteArray(76)
        val declined: ByteArray = bytes(0x00, 0x50, 0x00, 0x01, 0x01, 0x00) + offer
    }
}
