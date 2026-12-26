// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/ScriptedMacTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Upstream drives these through AppleScreenSharingBackend;
// here they drive ARDConnection directly, so each test checks what the connection itself
// promises (and what the Mac recorded), and a "session" is a few messages the test sends itself.
//
// Ported (adapted to the connection): logsInSetsUpEncryptionAndShowsTheMacsPixelsExactly,
// survivesTheMacsBytesArrivingOneAtATime, survivesAnyReadSize, aWrongPasswordIsAskedForAgainOnANewConnection,
// aPasswordTooLongForTheExchangeIsRefusedWithoutBeingSent, the SRP tests, the VNC password tests, the
// wayshare tests, the "encryption cannot be talked away" tests, aServerThatIsNotAMacIsAnotherProtocol,
// aMacWithNoLoginThisClientKnowsIsUnsupported, aRefusalBeforeTheLoginCarriesTheMacsReason,
// aMacThatAnswersInThePlainFormIsUnsupported, aMacThatHangsUpDuringTheHandshake, aMacThatGoesQuietDuringTheLogin,
// theMacHangingUpEndsTheSessionAndSaysSo, garbageInsideTheEncryptedStreamEndsTheSessionAsAViolation,
// aBellIsPassedOn, aMacThatGoesQuietEndsTheSessionAsLost, and the session-select tests.
//
// Skipped, because their subject is ARDEngine, ARDSessionCore, AppleScreenSharingBackend, file
// transfer, the pasteboard, Adaptive tiles or MediaStream: standardModeConformsToTheSessionContract,
// aRepaintedRectangleChangesOnlyItsPixelsAndSaysWhere, adaptiveQualityIsAskedForAndDecoded,
// threeWrongPasswordsEndAsAnAuthenticationFailure, decliningThePasswordCancels,
// highPerformanceIsNotOfferedThroughATunnel, automaticModeThroughATunnelIsStandardWithoutSound,
// aRectangleClaimingAnEnormousSizeEndsTheSessionCleanly (the decoder's check),
// inputIsHeldUntilTheMacWillTakeItThenArrivesInOrder, gesturesReachTheMacAsScreenSharingSendsThem,
// scrollPhasesAndMomentumReachTheMac, choosingOneDisplayAsksTheMacForIt, showingEveryDisplayIsSaidAtTheStart,
// manySessionsOneAfterAnotherAllWork, aServerWithoutLayoutsIsOneScreenOfItsFramebuffer,
// updatesAreArmedForTheWholeScreenAndOffWhileSuspended, switchingToObserveReleasesHeldKeysFirst,
// theMacSayingItTakesNoInputWithdrawsControl, curtainModeFollowsWhatTheMacReports, curtainModeNeedsRemoteManagement,
// thePointerFollowsMovesMadeAtTheMac, aPasteboardFetchNobodyAnswersEndsOrCanBeCancelled, turningDownTheChoiceCancels,
// all of ScriptedHighPerformanceTests and FramebufferSnapshotTests. Two tests are added for messages the
// session engine will send: a display configuration with a media offer, and sealed input.
package dev.sebastiano.geppetto.session.connection

import dev.sebastiano.geppetto.ard.crypto.InputCipher
import dev.sebastiano.geppetto.ard.crypto.SRPLogin
import dev.sebastiano.geppetto.ard.media.MediaKey
import dev.sebastiano.geppetto.ard.media.MediaLegKeys
import dev.sebastiano.geppetto.ard.media.MediaOffer
import dev.sebastiano.geppetto.ard.media.MediaReply
import dev.sebastiano.geppetto.ard.media.MediaVideoCodec
import dev.sebastiano.geppetto.ard.protocol.ClientMessage
import dev.sebastiano.geppetto.ard.protocol.DisplayLayout
import dev.sebastiano.geppetto.ard.protocol.EncryptedInputEvent
import dev.sebastiano.geppetto.ard.protocol.Encoding
import dev.sebastiano.geppetto.ard.protocol.InflateStream
import dev.sebastiano.geppetto.ard.protocol.MiscStatus
import dev.sebastiano.geppetto.ard.protocol.PixelFormat
import dev.sebastiano.geppetto.ard.protocol.RectangleBody
import dev.sebastiano.geppetto.ard.protocol.SecurityType
import dev.sebastiano.geppetto.ard.protocol.ServerEvent
import dev.sebastiano.geppetto.ard.protocol.SessionSelectAnswer
import dev.sebastiano.geppetto.ard.protocol.SessionSelectCommand
import dev.sebastiano.geppetto.ard.protocol.SessionSelectResult
import dev.sebastiano.geppetto.ard.protocol.VirtualDisplayMode
import dev.sebastiano.geppetto.session.testing.PipeStream
import dev.sebastiano.geppetto.session.testing.ScriptedMac
import dev.sebastiano.geppetto.session.testing.ScriptedMac.Received
import dev.sebastiano.geppetto.session.testing.ScriptedMacTransport
import dev.sebastiano.geppetto.session.transport.ByteStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Runs a test body with real time and a generous limit. */
internal fun scripted(limit: Duration = 60.seconds, body: suspend CoroutineScope.() -> Unit) = runBlocking {
    withTimeout(limit) { body() }
}

/** Waits until [condition] holds, failing after [timeout]. */
internal suspend fun until(what: String, timeout: Duration = 5.seconds, condition: () -> Boolean) {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    while (!condition()) {
        if (deadline.hasPassedNow()) fail("timed out waiting for $what")
        delay(10.milliseconds)
    }
}

/** Blue, green and red of every pixel of the pattern the Mac shows. */
private fun expected(width: Int, height: Int, generation: (Int, Int) -> Int = { _, _ -> 0 }): List<List<Int>> =
    (0 until height).flatMap { y -> (0 until width).map { x -> ScriptedMac.pixel(x, y, generation(x, y)).take(3).map { it.toInt() and 0xFF } } }

class ScriptedMacTest {
    private fun options(configure: ScriptedMac.Options.() -> ScriptedMac.Options = { this }) = ScriptedMac.Options().configure()

    private val offersSRP = options { copy(securityTypes = listOf(30, 33, 36, 35)) }
    private val wayshare = options { copy(securityTypes = listOf(36), isWayshare = true) }

    private suspend fun connect(
        transport: ScriptedMacTransport,
        configuration: ARDConnection.Configuration = ARDConnection.Configuration(),
        password: String = "s3cret",
    ): Pair<ARDConnection, ARDConnection.Established> {
        val connection = ARDConnection(transport.openStream(), configuration)
        return connection to connection.handshake("tester", password)
    }

    /** What a Standard-mode session asks for first: the pixel format, the encodings, the whole screen. */
    private fun startStandard(connection: ARDConnection, width: Int = 64, height: Int = 48) {
        connection.setPixelFormat(PixelFormat.bgrx)
        connection.send(ClientMessage.setEncodings(Encoding.standardFull))
        connection.send(ClientMessage.framebufferUpdateRequest(false, 0u, 0u, width.toUShort(), height.toUShort()))
    }

    /**
     * Reads events up to the next zlib rectangle and paints it into [frame] (blue, green, red per
     * pixel), inflating on the session's one stream. Returns the rectangle's header, or null at the end.
     */
    private suspend fun nextPicture(
        connection: ARDConnection,
        inflater: InflateStream,
        frame: Array<List<Int>>,
        width: Int = 64,
        seen: MutableList<ServerEvent>? = null,
    ): dev.sebastiano.geppetto.ard.protocol.RectangleHeader? {
        while (true) {
            val event = connection.nextEvent() ?: return null
            seen?.add(event)
            if (event !is ServerEvent.Rectangle) continue
            val body = event.rectangle.body as? RectangleBody.Zlib ?: continue
            val header = event.rectangle.header
            val pixels = inflater.inflateExactly(body.data, header.width.toInt() * header.height.toInt() * 4)
            for (row in 0 until header.height.toInt()) {
                for (column in 0 until header.width.toInt()) {
                    val offset = (row * header.width.toInt() + column) * 4
                    frame[(header.y.toInt() + row) * width + header.x.toInt() + column] = (0 until 3).map { pixels[offset + it].toInt() and 0xFF }
                }
            }
            return header
        }
    }

    @Test
    fun logsInSetsUpEncryptionAndShowsTheMacsPixelsExactly() = scripted {
        val transport = ScriptedMacTransport()
        val (connection, established) = connect(transport)
        val mac = transport.latest

        assertEquals("Scripted Mac", established.serverInit.name)
        assertEquals(SecurityType.diffieHellman, established.usedSecurityType)
        assertTrue(established.isEncrypted)
        assertNotNull(established.inputKey)
        mac.record { seen ->
            assertEquals(listOf("tester"), seen.logins.map { it.first })
            assertEquals(listOf("s3cret"), seen.logins.map { it.second })
            assertTrue(seen.isEncrypted)
            // The prelude goes in clear and in this order; a Mac ignores parts of it otherwise.
            assertEquals(
                listOf(Received.Framed(0x21, 62), Received.Mode(1), Received.AutoPasteboard, Received.Encryption(1), Received.Encryption(2)),
                seen.prelude,
            )
        }

        startStandard(connection)
        val events = mutableListOf<ServerEvent>()
        val frame = Array(64 * 48) { emptyList<Int>() }
        val header = assertNotNull(nextPicture(connection, InflateStream(), frame, seen = events))
        assertEquals(64, header.width.toInt())
        assertEquals(expected(64, 48), frame.toList())
        // The layout came before the picture: one screen of the Mac's, with its id and density.
        val layout = events.filterIsInstance<ServerEvent.Rectangle>().map { it.rectangle.body }.filterIsInstance<RectangleBody.DisplayLayout>().single().layout
        assertEquals(77u, layout.screens.single().id)
        mac.record { seen ->
            assertEquals(Received.SetPixelFormat, seen.messages.first())
            assertTrue(Received.UpdateRequest(false, 0, 0, 64, 48) in seen.messages)
        }
        connection.close()
        transport.shutDown()
    }

    private fun survivesChunks(chunk: Int, repaint: Boolean) = scripted {
        val transport = ScriptedMacTransport(chunkLimit = chunk)
        val (connection, _) = connect(transport)
        startStandard(connection)
        val inflater = InflateStream()
        val frame = Array(64 * 48) { emptyList<Int>() }
        nextPicture(connection, inflater, frame)
        assertEquals(expected(64, 48), frame.toList())
        if (repaint) {
            transport.latest.repaint(3, 3, 20, 20, 5)
            nextPicture(connection, inflater, frame)
            assertEquals(expected(64, 48) { x, y -> if (x in 3 until 23 && y in 3 until 23) 5 else 0 }, frame.toList())
        }
        connection.close()
        transport.shutDown()
    }

    @Test
    fun survivesTheMacsBytesArrivingOneAtATime() = survivesChunks(1, repaint = true)

    @Test
    fun survivesAnyReadSize() {
        for (chunk in listOf(2, 3, 7, 61, 4096)) survivesChunks(chunk, repaint = false)
    }

    /** A refused login ends the connection, so a second try is a second one. */
    @Test
    fun aWrongPasswordIsAskedForAgainOnANewConnection() = scripted {
        val transport = ScriptedMacTransport()
        assertFailsWith<ARDException.AuthenticationFailed> { connect(transport, password = "wrong") }
        val (connection, _) = connect(transport)
        assertEquals(2, transport.macs.size)
        assertEquals(listOf("wrong"), transport.macs.first().record { r -> r.logins.map { it.second } })
        connection.close()
        transport.shutDown()
    }

    @Test
    fun aPasswordTooLongForTheExchangeIsRefusedWithoutBeingSent() = scripted {
        val transport = ScriptedMacTransport()
        assertFailsWith<ARDException.CredentialTooLong> { connect(transport, password = "x".repeat(64)) }
        val (connection, _) = connect(transport)
        assertEquals(listOf("s3cret"), transport.macs.flatMap { mac -> mac.record { r -> r.logins.map { it.second } } })
        connection.close()
        transport.shutDown()
    }

    // SRP

    /**
     * Where a Mac offers SRP it is used, and the whole session runs on the key it agrees: the
     * rekey is wrapped under SHA-256 of SRP's session key.
     */
    @Test
    fun srpIsChosenWhereOfferedAndCarriesTheSession() = scripted {
        val transport = ScriptedMacTransport(offersSRP)
        val (connection, established) = connect(transport)
        val mac = transport.latest
        assertEquals(listOf(true), mac.record { r -> r.srpLogins.map { it.second } })
        assertEquals(listOf("tester"), mac.record { r -> r.srpLogins.map { it.first } })
        assertTrue(mac.record { it.logins.isEmpty() }, "the weaker login was used as well")
        assertEquals(SecurityType.srp, established.usedSecurityType)
        assertTrue(established.isEncrypted)
        startStandard(connection)
        val frame = Array(64 * 48) { emptyList<Int>() }
        nextPicture(connection, InflateStream(), frame)
        assertEquals(expected(64, 48), frame.toList())
        connection.close()
        transport.shutDown()
    }

    /**
     * screensharingd reads SRP's first message according to what came with the type byte, and on
     * macOS 15.6 never recovers from misreading it: the viewer sends both in one write.
     */
    @Test
    fun theSRPLoginTypeAndFirstMessageAreReadTogether() = scripted {
        val transport = ScriptedMacTransport(offersSRP.copy(loopsOnAMisreadFirstMessage = true))
        val (connection, _) = connect(transport)
        val mac = transport.latest
        assertFalse(mac.record { it.misreadFirstMessage })
        assertEquals(listOf(true), mac.record { r -> r.srpLogins.map { it.second } })
        connection.close()
        transport.shutDown()
    }

    /**
     * A writer held up for a while, as on a busy device, still sends the type and message 1 so
     * that the Mac reads them right.
     */
    @Test
    fun aHeldUpWriterStillSendsAFirstMessageTheMacReadsRight() = scripted {
        /**
         * Stalls once, at the first write after the version, for longer than a viewer might pause
         * after the login type, then catches up.
         */
        class HeldUp(val base: ByteStream) : ByteStream {
            private val writes = AtomicInteger(0)

            override suspend fun read(maxLength: Int): ByteArray? = base.read(maxLength)

            override suspend fun write(data: ByteArray) {
                if (writes.incrementAndGet() == 2) delay(400.milliseconds)
                base.write(data)
            }

            override suspend fun close() = base.close()
        }
        val transport = ScriptedMacTransport(offersSRP.copy(loopsOnAMisreadFirstMessage = true))
        val connection = ARDConnection(HeldUp(transport.openStream()))
        connection.logIn("tester", "s3cret")
        assertFalse(transport.latest.record { it.misreadFirstMessage })
        assertEquals(listOf(true), transport.latest.record { r -> r.srpLogins.map { it.second } })
        connection.close()
        transport.shutDown()
    }

    /**
     * The Mac modelled above misreads what a Mac misreads, so the test before this one means
     * something: the type byte alone followed by message 1 is read either way they arrive.
     */
    @Test
    fun theTypeAloneThenMessageOneIsMisreadOnlyWhenTheyArriveTogether() {
        for (together in listOf(true, false)) scripted {
            val transport = ScriptedMacTransport(offersSRP.copy(loopsOnAMisreadFirstMessage = true))
            val stream = transport.openStream()
            val version = stream.readExactly(12)
            stream.write(version)
            val count = stream.readExactly(1)[0].toInt()
            stream.readExactly(count)
            val message = SRPLogin.firstMessage("tester")
            if (together) {
                stream.write(byteArrayOf(36) + message)
            } else {
                stream.write(byteArrayOf(36))
                delay(100.milliseconds)
                stream.write(message)
            }
            // The Mac answers message 1 with its challenge, or closes the connection.
            val answer = stream.read(4)
            assertEquals(together, answer == null)
            assertEquals(together, transport.latest.record { it.misreadFirstMessage })
            stream.close()
            transport.shutDown()
        }
    }

    @Test
    fun aWrongPasswordOverSRPIsAskedForAgain() = scripted {
        val transport = ScriptedMacTransport(offersSRP)
        assertFailsWith<ARDException.AuthenticationFailed> { connect(transport, password = "wrong") }
        val (connection, _) = connect(transport)
        assertEquals(listOf(false, true), transport.macs.flatMap { mac -> mac.record { r -> r.srpLogins.map { it.second } } })
        connection.close()
        transport.shutDown()
    }

    /**
     * Something that accepts the proof but cannot prove itself does not hold the account's
     * verifier: the login stops there, and the password is not tried on the weaker login.
     */
    @Test
    fun aMacThatCannotProveItselfIsRefusedWithoutFallingBack() = scripted {
        val transport = ScriptedMacTransport(offersSRP.copy(forgesSRPProof = true))
        val error = assertFailsWith<ARDException.ServerNotAuthenticated> { connect(transport) }
        assertEquals(ARDException.SERVER_NOT_AUTHENTICATED_EXPLANATION, error.message)
        assertEquals(1, transport.macs.size)
        assertTrue(transport.macs.all { mac -> mac.record { it.logins.isEmpty() } })
        transport.shutDown()
    }

    /**
     * A Mac known to offer SRP that offers only type 30 now: something stripped the offer. When
     * asked to, the login stops before the password goes anywhere.
     */
    @Test
    fun aLoginThatCannotProveTheMacIsRefusedWhenProofIsRequired() = scripted {
        val transport = ScriptedMacTransport()
        assertFailsWith<ARDException.Unsupported> { connect(transport, ARDConnection.Configuration(requiresSRP = true)) }
        assertTrue(transport.macs.all { mac -> mac.record { it.logins.isEmpty() } })
        transport.shutDown()
    }

    /**
     * A Mac that offers only the classic VNC password is reached with it, as a last resort: the
     * session runs in clear and says so.
     */
    @Test
    fun aVNCPasswordAloneGivesASessionInClear() = scripted {
        val transport = ScriptedMacTransport(options { copy(securityTypes = listOf(2)) })
        val (connection, established) = connect(transport)
        val mac = transport.latest
        assertEquals(listOf(true), mac.record { it.vncPasswordLogins.toList() })
        assertFalse(mac.record { it.isEncrypted })
        assertFalse(established.isEncrypted)
        assertNull(established.inputKey)
        startStandard(connection)
        val frame = Array(64 * 48) { emptyList<Int>() }
        nextPicture(connection, InflateStream(), frame)
        assertEquals(expected(64, 48), frame.toList())
        assertFalse(mac.record { r -> (r.prelude + r.messages).any { it is Received.Encryption } })
        connection.close()
        transport.shutDown()
    }

    /** The VNC password is never chosen over an account login, nor after a failed one. */
    @Test
    fun aVNCPasswordIsOnlyALastResort() = scripted {
        val transport = ScriptedMacTransport(options { copy(securityTypes = listOf(30, 2)) })
        val (connection, _) = connect(transport)
        assertTrue(transport.latest.record { it.vncPasswordLogins.isEmpty() && it.isEncrypted })
        connection.close()
        transport.shutDown()

        val impostor = ScriptedMacTransport(options { copy(securityTypes = listOf(30, 36, 2), forgesSRPProof = true) })
        assertFailsWith<ARDException.ServerNotAuthenticated> { connect(impostor) }
        assertTrue(impostor.macs.all { mac -> mac.record { it.vncPasswordLogins.isEmpty() && it.logins.isEmpty() } })
        impostor.shutDown()
    }

    // Servers of Apple's protocol that are not Macs

    @Test
    fun aMacIsToldFromOtherServersByItsLogins() {
        assertTrue(ARDConnection.isMac(listOf(SecurityType.diffieHellman, SecurityType.rsa, SecurityType.srp, SecurityType.kerberos)))
        assertTrue(ARDConnection.isMac(listOf(SecurityType.diffieHellman, SecurityType.rsa, SecurityType.srp, SecurityType.vncPassword, SecurityType.kerberos)))
        assertFalse(ARDConnection.isMac(listOf(SecurityType.srp)))
    }

    /**
     * wayshare (Linux) frames SRP and its initialisation its own way and uses the 2048-bit group;
     * started with `--stream-encryption` it runs the session in records as a Mac does, and proves
     * itself as a Mac does. It takes no sealed input, so keys go as plain key events.
     */
    @Test
    fun wayshareIsLoggedInToWithSRPAndRunsInRecords() = scripted {
        val transport = ScriptedMacTransport(wayshare)
        val (connection, established) = connect(transport)
        val server = transport.latest
        assertEquals(listOf(true), server.record { r -> r.srpLogins.map { it.second } })
        assertTrue(established.isEncrypted)
        assertNull(established.inputKey)
        startStandard(connection)
        val frame = Array(64 * 48) { emptyList<Int>() }
        nextPicture(connection, InflateStream(), frame)
        assertEquals(expected(64, 48), frame.toList())

        connection.send(ClientMessage.keyEvent(0xffe9u, true))
        connection.send(ClientMessage.keyEvent(0xffe9u, false))
        fun keys() = server.record { r -> r.messages.filterIsInstance<Received.Key>() }
        until("the key") { keys().size >= 2 }
        assertEquals(listOf(Received.Key(0xffe9u, true), Received.Key(0xffe9u, false)), keys())
        connection.close()
        transport.shutDown()
    }

    /**
     * Without `--stream-encryption` wayshare leaves the session, typing included, in clear. That is
     * the server's choice: the session goes ahead and says it is not encrypted.
     */
    @Test
    fun aServerThatWillNotEncryptTheSessionGivesASessionInClear() = scripted {
        val transport = ScriptedMacTransport(wayshare.copy(wayshareEncrypts = false))
        val (connection, established) = connect(transport)
        val mac = transport.latest
        assertEquals(listOf(true), mac.record { r -> r.srpLogins.map { it.second } })
        assertFalse(mac.record { it.isEncrypted })
        assertFalse(established.isEncrypted)
        assertEquals(SecurityType.srp, established.usedSecurityType, "SRP still proved the server")
        startStandard(connection)
        val frame = Array(64 * 48) { emptyList<Int>() }
        nextPicture(connection, InflateStream(), frame)
        assertEquals(expected(64, 48), frame.toList())
        connection.close()
        transport.shutDown()
    }

    // Encryption cannot be talked away

    /**
     * A Mac always offers to encrypt the session after a login with a key. The list of messages
     * that says so comes after the login, outside its proof, so one without it was changed on the
     * way: nothing more is sent.
     */
    @Test
    fun aMacThatSaysItWillNotEncryptIsRefused() = scripted {
        val transport = ScriptedMacTransport(options { copy(stripsSetEncryption = true) })
        val error = assertFailsWith<ARDException.NotEncrypted> { connect(transport) }
        assertEquals("the Mac says it will not encrypt the session, which a Mac always does", error.detail)
        delay(100.milliseconds)
        assertTrue(transport.macs.all { mac -> mac.record { it.prelude.isEmpty() && it.messages.isEmpty() } })
        transport.shutDown()
    }

    /**
     * A computer whose sessions were encrypted before: a Mac now offering only the classic VNC
     * password, which agrees no key, gets no login at all.
     */
    @Test
    fun whereEncryptionIsRequiredAVNCPasswordIsNotUsed() = scripted {
        val transport = ScriptedMacTransport(options { copy(securityTypes = listOf(2)) })
        assertFailsWith<ARDException.NotEncrypted> { connect(transport, ARDConnection.Configuration(requiresEncryption = true)) }
        assertTrue(transport.macs.all { mac -> mac.record { it.vncPasswordLogins.isEmpty() } })
        transport.shutDown()
    }

    /**
     * The same for a server that will not encrypt the session: refused after the login, before the
     * prelude or anything typed.
     */
    @Test
    fun whereEncryptionIsRequiredAServerInClearIsRefused() = scripted {
        val transport = ScriptedMacTransport(wayshare.copy(wayshareEncrypts = false))
        val error = assertFailsWith<ARDException.NotEncrypted> { connect(transport, ARDConnection.Configuration(requiresEncryption = true)) }
        assertEquals("the server will not encrypt the session", error.detail)
        delay(100.milliseconds)
        assertTrue(transport.macs.all { mac -> mac.record { it.prelude.isEmpty() && it.messages.isEmpty() } })
        transport.shutDown()
    }

    /**
     * A server that is not a Mac says so in its first words: it is left to another back end
     * before anything is sent to it, so a caller asks for no password.
     */
    @Test
    fun aServerThatIsNotAMacIsAnotherProtocolAndNothingIsAsked() = scripted {
        val transport = ScriptedMacTransport(options { copy(version = "RFB 003.008\n") })
        val stream = transport.openStream()
        val connection = ARDConnection(stream)
        assertFailsWith<ARDException.OtherProtocol> { connection.expectAppleServer() }
        delay(50.milliseconds)
        assertEquals(0, stream.availableCount())
        connection.close()
        transport.shutDown()
    }

    @Test
    fun aMacWithNoLoginThisClientKnowsIsUnsupported() = scripted {
        val transport = ScriptedMacTransport(options { copy(securityTypes = listOf(35)) })
        assertFailsWith<ARDException.Unsupported> { connect(transport) }
        transport.shutDown()
    }

    @Test
    fun aRefusalBeforeTheLoginCarriesTheMacsReason() = scripted {
        val transport = ScriptedMacTransport(options { copy(refusal = "Too many viewers.") })
        assertEquals(ARDException.Refused("Too many viewers."), assertFailsWith<ARDException.Refused> { connect(transport) })
        transport.shutDown()
    }

    @Test
    fun aMacThatAnswersInThePlainFormIsUnsupported() = scripted {
        val transport = ScriptedMacTransport(options { copy(answersInPlainForm = true) })
        assertFailsWith<ARDException.Unsupported> { connect(transport) }
        transport.shutDown()
    }

    @Test
    fun aMacThatHangsUpDuringTheHandshakeIsNamedInTheFailure() = scripted {
        val (client, server) = PipeStream.pair()
        server.close()
        assertFailsWith<ARDException.ClosedByPeer> { ARDConnection(client).handshake("tester", "s3cret") }
    }

    /** A Mac that says nothing leaves the login waiting until the caller gives up and closes. */
    @Test
    fun aMacThatGoesQuietDuringTheLoginTimesOut() = scripted {
        val (client, _) = PipeStream.pair()
        val connection = ARDConnection(client)
        assertNull(withTimeoutOrNull(300.milliseconds) { connection.handshake("tester", "s3cret") })
        val attempt = async { runCatching { connection.handshake("tester", "s3cret") } }
        delay(100.milliseconds)
        connection.close()
        assertIs<ARDException.ClosedByPeer>(attempt.await().exceptionOrNull())
    }

    // The session

    @Test
    fun theMacHangingUpEndsTheSessionAndSaysSo() = scripted {
        val transport = ScriptedMacTransport()
        val (connection, _) = connect(transport)
        transport.latest.hangUp()
        while (true) {
            // The stream ends cleanly rather than waiting for ever.
            connection.nextEvent() ?: break
        }
        connection.close()
        transport.shutDown()
    }

    @Test
    fun garbageInsideTheEncryptedStreamEndsTheSessionAsAViolation() = scripted {
        val transport = ScriptedMacTransport()
        val (connection, _) = connect(transport)
        // A well-sealed record carrying a message type no Mac sends.
        transport.latest.send(byteArrayOf(0xee.toByte(), 1, 2, 3, 4, 5, 6, 7))
        assertFailsWith<ARDException.ProtocolViolation> {
            while (true) connection.nextEvent() ?: break
        }
        connection.close()
        transport.shutDown()
    }

    @Test
    fun aBellIsPassedOn() = scripted {
        val transport = ScriptedMacTransport()
        val (connection, _) = connect(transport)
        transport.latest.sendBell()
        while (connection.nextEvent() != ServerEvent.Bell) continue
        connection.close()
        transport.shutDown()
    }

    /**
     * A Mac sends a heartbeat every two seconds. One that goes quiet while the connection stays
     * open (it lost power, the path went away) shows as a silence past the limit, so the session
     * can end as lost and reconnect.
     */
    @Test
    fun aMacThatGoesQuietEndsTheSessionAsLost() = scripted {
        val limit = 1.seconds
        val alive = ScriptedMacTransport(options { copy(heartbeatInterval = 300.milliseconds) })
        val (connection, _) = connect(alive)
        val heartbeats = AtomicInteger(0)
        val reader = launch {
            while (true) {
                val event = connection.nextEvent() ?: break
                if (event == ServerEvent.Status(MiscStatus.heartbeat)) heartbeats.incrementAndGet()
            }
        }
        assertNull(withTimeoutOrNull(2500.milliseconds) { connection.awaitSilence(limit, pollInterval = 50.milliseconds) }, "a Mac that keeps sending its heartbeat was given up")
        assertTrue(heartbeats.get() >= 3)
        reader.cancel()
        connection.close()
        alive.shutDown()

        val quiet = ScriptedMacTransport(options { copy(heartbeatInterval = null) })
        val (silent, _) = connect(quiet)
        val silentReader = launch { while (true) silent.nextEvent() ?: break }
        val started = TimeSource.Monotonic.markNow()
        assertNotNull(withTimeoutOrNull(5.seconds) { silent.awaitSilence(limit, pollInterval = 50.milliseconds) })
        assertTrue(started.elapsedNow() < 3.seconds)
        assertTrue(silent.silence() >= limit)
        silentReader.cancel()
        silent.close()
        quiet.shutDown()
    }

    /** Key and pointer events sealed under the record layer's key, as the session engine sends them. */
    @Test
    fun inputSealedUnderTheRecordKeyReachesTheMac() = scripted {
        val transport = ScriptedMacTransport()
        val (connection, established) = connect(transport)
        val cipher = InputCipher(assertNotNull(established.inputKey))
        connection.send(cipher.message(EncryptedInputEvent.plainFlags, EncryptedInputEvent.keyBlock(0x61u, true, 1000u)))
        connection.send(cipher.message(EncryptedInputEvent.plainFlags, EncryptedInputEvent.pointerBlock(1u, 10u, 20u, 2000u)))
        connection.send(ClientMessage.pointerEvent(0u, 10u, 20u))
        val mac = transport.latest
        until("the input") { mac.record { it.messages.size >= 3 } }
        mac.record { r ->
            assertEquals(listOf(Received.Key(0x61u, true), Received.Pointer(1, 10, 20), Received.Pointer(0, 10, 20)), r.messages)
            assertEquals(listOf(1000u, 2000u), r.sealedInput.map { it.elapsedMicroseconds })
        }
        connection.close()
        transport.shutDown()
    }

    /** What High Performance starts with: a display configuration, then a media offer once the ports are named. */
    @Test
    fun aDisplayConfigurationAndAMediaOfferAreAnswered() = scripted {
        val transport = ScriptedMacTransport()
        val (connection, established) = connect(transport)
        assertTrue(established.serverInit.supportsHighPerformance)
        val mode = VirtualDisplayMode(2880u, 1800u, 1440u, 900u)
        connection.send(ClientMessage.setDisplayConfiguration(listOf(mode), dynamic = true))
        val replies = mutableListOf<MediaReply>()
        var layout: DisplayLayout? = null
        while (replies.none { it is MediaReply.Ports }) {
            val event = assertNotNull(connection.nextEvent()) as? ServerEvent.Rectangle ?: continue
            when (val body = event.rectangle.body) {
                is RectangleBody.DisplayLayout -> layout = body.layout
                is RectangleBody.MediaStream -> replies += MediaReply.parse(body.data)
                else -> {}
            }
        }
        assertEquals(2880, assertNotNull(layout).screens.single().pixelWidth)
        val ports = replies.filterIsInstance<MediaReply.Ports>().single()
        assertEquals(5900, ports.audio.toInt())
        assertEquals(5901, ports.video.toInt())

        fun key(seed: Int) = MediaKey(ByteArray(MediaKey.LENGTH) { (seed + it).toByte() })
        val legKeys = MediaLegKeys(key(120), key(180))
        val offer = MediaOffer(
            sessionID = UUID.randomUUID(),
            flags = MediaOffer.Flags.SIXTY_FRAMES_PER_SECOND,
            audioSSRC = 0x1111_2222u,
            audioKeys = MediaLegKeys(key(1), key(60)),
            videos = listOf(MediaOffer.Video(ssrc = 0x3333_4444u, keys = legKeys, width = 2880u, height = 1800u, codec = MediaVideoCodec.HEVC, tilesPerFrame = 1)),
        )
        connection.send(offer.message())
        while (true) {
            val event = assertNotNull(connection.nextEvent()) as? ServerEvent.Rectangle ?: continue
            val body = event.rectangle.body as? RectangleBody.MediaStream ?: continue
            assertEquals(MediaReply.Answer(1), MediaReply.parse(body.data))
            break
        }
        assertEquals(Received.MediaOffer(listOf(legKeys)), transport.latest.record { r -> r.messages.filterIsInstance<Received.MediaOffer>().single() })
        assertEquals(listOf(listOf(mode)), transport.latest.configurations)
        connection.close()
        transport.shutDown()
    }

    // Session select

    private val consoleUser = options { copy(consoleUser = "Ada") }
    private val selecting = ARDConnection.Configuration(requestsSessionSelect = true)

    @Test
    fun someoneElseAtTheConsoleIsAskedAndTheSessionFollows() = scripted {
        val transport = ScriptedMacTransport(consoleUser)
        val connection = ARDConnection(transport.openStream(), selecting)
        val loggedIn = connection.logIn("tester", "s3cret")
        val offer = assertNotNull(loggedIn.sessionSelect)
        assertEquals("Ada", offer.consoleUser)
        assertTrue(SessionSelectCommand.askConsoleUser in offer.commands)
        assertTrue(SessionSelectCommand.logInAsSelf in offer.commands)
        assertEquals(SessionSelectResult.Accepted, connection.selectSession(SessionSelectCommand.askConsoleUser, "Geppetto", "tester", "s3cret"))
        assertTrue(connection.open().isEncrypted)
        assertEquals(listOf(SessionSelectAnswer(SessionSelectCommand.askConsoleUser, "Geppetto")), transport.latest.record { it.sessionSelectAnswers.toList() })
        assertTrue(transport.latest.record { it.isEncrypted })
        connection.close()
        transport.shutDown()
    }

    @Test
    fun aDeclinedRequestOffersTheChoiceAgainAndLoggingInSendsTheCredentials() = scripted {
        val transport = ScriptedMacTransport(consoleUser.copy(consoleAnswers = listOf(false)))
        val connection = ARDConnection(transport.openStream(), selecting)
        connection.logIn("tester", "s3cret")
        val declined = connection.selectSession(SessionSelectCommand.askConsoleUser, "Grace’s phone", "tester", "s3cret")
        assertIs<SessionSelectResult.Declined>(declined)
        assertEquals("Ada", declined.offer.consoleUser)
        assertEquals(SessionSelectResult.Accepted, connection.selectSession(SessionSelectCommand.logInAsSelf, "Grace’s phone", "tester", "s3cret"))
        connection.open()
        // One connection throughout.
        assertEquals(1, transport.macs.size)
        transport.latest.record { r ->
            assertEquals(listOf(SessionSelectCommand.askConsoleUser, SessionSelectCommand.logInAsSelf), r.sessionSelectAnswers.map { it.command })
            assertTrue(r.sessionSelectAnswers.all { it.viewerName == "Grace’s phone" })
            assertEquals(listOf("tester" to "s3cret"), r.sessionLogins.toList())
        }
        connection.close()
        transport.shutDown()
    }

    /** The handshake convenience cannot answer an offer: it fails rather than choosing. */
    @Test
    fun theHandshakeAloneRefusesAnOffer() = scripted {
        val transport = ScriptedMacTransport(consoleUser)
        assertFailsWith<ARDException.Unsupported> { ARDConnection(transport.openStream(), selecting).handshake("tester", "s3cret") }
        transport.shutDown()
    }

    @Test
    fun waitingForAnAnswerThatNeverComesCanBeCancelledOrRunsOut() = scripted {
        val transport = ScriptedMacTransport(consoleUser.copy(consoleAnswers = emptyList()))
        val connection = ARDConnection(transport.openStream(), selecting)
        connection.logIn("tester", "s3cret")
        val attempt = async { runCatching { connection.selectSession(SessionSelectCommand.askConsoleUser, "Geppetto", "tester", "s3cret") } }
        // Well past any handshake time limit, nothing has given up.
        delay(300.milliseconds)
        assertFalse(attempt.isCompleted)
        val started = TimeSource.Monotonic.markNow()
        attempt.cancel()
        assertTrue(runCatching { attempt.await() }.isFailure)
        assertTrue(started.elapsedNow() < 2.seconds)
        connection.close()

        val patient = ARDConnection(transport.openStream(), selecting)
        patient.logIn("tester", "s3cret")
        assertNull(withTimeoutOrNull(200.milliseconds) { patient.selectSession(SessionSelectCommand.askConsoleUser, "Geppetto", "tester", "s3cret") })
        patient.close()
        transport.shutDown()
    }

    @Test
    fun aDirectConnectionToTheConsoleIsTakenWithoutAsking() = scripted {
        val transport = ScriptedMacTransport(consoleUser.copy(sessionSelectCommands = listOf(SessionSelectCommand.connectToConsole)))
        val connection = ARDConnection(transport.openStream(), selecting)
        val offer = assertNotNull(connection.logIn("tester", "s3cret").sessionSelect)
        assertTrue(SessionSelectCommand.connectToConsole in offer.commands)
        assertFalse(SessionSelectCommand.askConsoleUser in offer.commands)
        assertEquals(SessionSelectResult.Accepted, connection.selectSession(SessionSelectCommand.connectToConsole, "Geppetto", "", ""))
        connection.open()
        assertEquals(listOf(SessionSelectCommand.connectToConsole), transport.latest.record { r -> r.sessionSelectAnswers.map { it.command } })
        connection.close()
        transport.shutDown()
    }

    @Test
    fun aMacWithNobodyElseAtTheConsoleAsksNothing() = scripted {
        val transport = ScriptedMacTransport()
        val connection = ARDConnection(transport.openStream(), selecting)
        assertNull(connection.logIn("tester", "s3cret").sessionSelect)
        assertFailsWith<ARDException.ProtocolViolation> { connection.selectSession(SessionSelectCommand.askConsoleUser, "Geppetto", "", "") }
        connection.open()
        assertTrue(transport.latest.record { it.sessionSelectAnswers.isEmpty() })
        connection.close()
        transport.shutDown()
    }
}
