// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/AppleScreenSharingTests/ScriptedMacTests.swift (upstream 854290c):
// the High Performance tests of ScriptedHighPerformanceTests, and the High Performance parts of
// ScriptedMacTests.
// Changed: translated from Swift to Kotlin, driven through HighPerformanceSession instead of
// AppleScreenSharingBackend. The scripted Mac sends a fake HEVC stream over UDP on loopback
// (ScriptedMediaPath) where upstream encodes H.264 into an in-memory channel; the session hands
// pictures over undecoded, so "a display is live" becomes "the session is streaming at its size".
// One end-to-end test runs over TCP with SRP and session select.
//
// Ported: theSessionsDisplaysAreNegotiatedAndShown, updatesAreArmedForTheWholeScreen (as the
// one-pixel arming measured on a real Mac), everyOfferCarriesNewKeys, aStalledStreamIsStartedAgainOnceBeforeTheSessionEnds,
// portsNamedBeforeTheLayoutWorkToo, aRepeatedPortMessageBringsNoUnaskedOffer,
// anUnansweredFirstConfigurationFallsBackToTheOpeningDisplays, unusablePortsFailTheAttempt,
// aResizeWhileAChangeIsOutstandingEndsAtTheNewestSize, aChangeTheMacNeverAnswersTimesOutAndLaterResizesStillWork,
// aRefusedFirstOfferFailsTheAttempt, aUserSessionChangeBringsTheSessionDisplaysBack,
// aLayoutThatIsNotTheSessionsIsReassertedOnlyOnce, inputIsHeldAroundADisplayChange,
// teardownLetsGoOfHeldInputAndClosesBeforeReturning, aSessionEndedByAProtocolViolationStillLetsGoOfHeldKeys,
// mediaThatNeverArrivesIsReportedAsBlockedSoon, inputIsHeldUntilTheMacWillTakeItThenArrivesInOrder.
// Added: the end-to-end test, the pointer nudge, viewer-side key repeat, sealed input,
// acknowledgements, and the paused stream (in place of returningFromTheBackgroundStartsAFreshStream).
//
// Left out, because this session does not have what they test: theComputersOwnDisplaysAreMadeAsVirtualOnesOfTheirSize
// and virtualDisplaysAreAskedForLikeTheMacsOwnScreens (the session always asks for a size),
// sustainedLossStepsDownThenEnds and
// the HDR tests (no constrained profile, no HDR), aSecondDisplayWithoutAPortFailsAtOnce,
// twoDisplaysEachGetAStream and aSecondLegThatNeverArrivesIsNoticed (one display only),
// resizesInARowSupersedeEachOther, aDisplayIsLiveAgainOnceAChangeTheMacNeverAnswersTimesOut and
// aDisplayStaysReconfiguringWhenTheMacNeverBringsItBack (no per-display state),
// aRefusalMidSessionEndsTheSession (covered by the refused first offer), movesOnABackedUpConnectionCollapseButClicksAreKept
// (no move coalescing), aButtonReleaseFromAnOldLayoutStillReachesTheMac (positions carry no layout generation).
package dev.sebastiano.geppetto.session.engine

import dev.sebastiano.geppetto.ard.protocol.DisplayLayout
import dev.sebastiano.geppetto.ard.protocol.Encoding
import dev.sebastiano.geppetto.ard.protocol.VirtualDisplayMode
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.State
import dev.sebastiano.geppetto.session.media.until
import dev.sebastiano.geppetto.session.testing.ScriptedMac
import dev.sebastiano.geppetto.session.testing.ScriptedMac.Received
import dev.sebastiano.geppetto.session.testing.ScriptedMacServer
import dev.sebastiano.geppetto.session.testing.ScriptedMacTransport
import dev.sebastiano.geppetto.session.testing.ScriptedMediaPath
import dev.sebastiano.geppetto.session.transport.Endpoint
import dev.sebastiano.geppetto.session.transport.TcpByteStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class HighPerformanceSessionTest {
    companion object {
        val smallMode = VirtualDisplayMode(pixelWidth = 320u, pixelHeight = 200u, pointWidth = 320u, pointHeight = 200u)

        fun mode(width: Int, height: Int): VirtualDisplayMode = VirtualDisplayMode.fitting(width, height, 1)

        /** Timing for tests: no hold after the login unless a test wants one. */
        val quick = HighPerformanceSession.Timing(inputSettlingTime = Duration.ZERO, displayChangeInputHold = 100.milliseconds)
    }

    /** A scripted Mac with a media path, and a session to it. */
    private inner class Harness(
        script: (ScriptedMac.HighPerformanceScript) -> ScriptedMac.HighPerformanceScript = { it },
        timing: HighPerformanceSession.Timing = quick,
        macOptions: ScriptedMac.Options = ScriptedMac.Options(),
        sendsMedia: Boolean = true,
        acknowledges: Boolean = true,
    ) {
        val media = ScriptedMediaPath().also { it.sendsMedia = sendsMedia }
        val transport = ScriptedMacTransport(
            macOptions.copy(highPerformance = script(macOptions.highPerformance.copy(ports = media.namedPorts))),
        )
        val pictures = CopyOnWriteArrayList<HighPerformanceSession.Picture>()
        val notes = CopyOnWriteArrayList<String>()
        val session: HighPerformanceSession = HighPerformanceSession(
            Endpoint("scripted-mac", 5900u), "tester", "s3cret",
            HighPerformanceSession.Options(pointWidth = 320, pointHeight = 200, scale = 1, timing = timing),
            connector = {
                val stream = transport.openStream()
                transport.latest.onMediaStreamStarted = { keys -> media.start(keys) }
                HighPerformanceSession.Connected(stream, media.transport)
            },
            diagnostics = { notes += it },
        ) { picture ->
            pictures += picture
            if (acknowledges) sessionRef.get()?.acknowledge(picture.ssrc, picture.rtpTimestamp)
        }
        private val sessionRef = AtomicReference(session)

        val mac: ScriptedMac get() = transport.latest

        fun start(): Harness {
            session.start()
            harnesses += this
            return this
        }

        fun streaming(width: Int = 320, height: Int = 200, timeout: Duration = 10.seconds) {
            until("streaming at $width × $height (now ${session.state.value}; ${runCatching { negotiation(mac) }.getOrNull()}; notes ${notes.takeLast(12)})", timeout) { session.state.value == State.Streaming(width, height) }
        }

        fun ended(timeout: Duration = 10.seconds): State.Ended {
            until("the session to end (now ${session.state.value})", timeout) { session.state.value is State.Ended }
            return session.state.value as State.Ended
        }

        fun shutDown() {
            session.close()
            runBlocking { withTimeout(5.seconds) { session.awaitClosed() } }
            transport.shutDown()
            media.close()
        }
    }

    private val harnesses = CopyOnWriteArrayList<Harness>()

    @AfterTest
    fun tearDown() {
        for (harness in harnesses) runCatching { harness.shutDown() }
        // Whatever a test did, the log that a user may send names nobody and holds no password.
        for (note in harnesses.flatMap { it.notes }) {
            for (secret in listOf("s3cret", "tester", "Ada")) check(secret !in note) { "the log says $secret: $note" }
        }
    }

    @Test
    fun theLogDoesNotNameThePersonAtTheMac() {
        val harness = Harness(macOptions = ScriptedMac.Options(consoleUser = "Ada")).start()
        until("the choice of session") { harness.session.state.value is State.SomeoneElseSignedIn }
        assertEquals(State.SomeoneElseSignedIn("Ada"), harness.session.state.value)
        assertTrue(harness.notes.any { "someone else is at the console" in it })
        // tearDown() checks that no note names them.
    }

    /** "c" for each display configuration and "o" for each offer, in the order the Mac got them. */
    private fun negotiation(mac: ScriptedMac): String = mac.record { record ->
        record.messages.mapNotNull {
            when (it) {
                is Received.DisplayConfiguration -> "c"
                is Received.MediaOffer -> "o"
                else -> null
            }
        }.joinToString("")
    }

    private fun keys(mac: ScriptedMac): List<Received> = mac.record { r -> r.messages.filterIsInstance<Received.Key>() }

    private fun pointers(mac: ScriptedMac): List<Received> = mac.record { r -> r.messages.filterIsInstance<Received.Pointer>() }

    /** The whole way, over TCP: SRP, session select, open, layout, ports, offer, answer, pictures, acknowledgements. */
    @Test
    fun aSessionGoesFromTheLoginOverTcpToAcknowledgedPictures() {
        val media = ScriptedMediaPath()
        val options = ScriptedMac.Options(
            securityTypes = listOf(30, 33, 35, 36),
            consoleUser = "Ada",
            highPerformance = ScriptedMac.HighPerformanceScript(ports = media.namedPorts),
        )
        val server = ScriptedMacServer(options) { mac -> mac.onMediaStreamStarted = { keys -> media.start(keys) } }
        val pictures = CopyOnWriteArrayList<HighPerformanceSession.Picture>()
        val acknowledged = CopyOnWriteArrayList<UInt>()
        val reference = AtomicReference<HighPerformanceSession?>(null)
        val session = HighPerformanceSession(
            Endpoint("127.0.0.1", server.port.toUShort()), "tester", "s3cret",
            HighPerformanceSession.Options(pointWidth = 320, pointHeight = 200, scale = 1, timing = quick),
            connector = { endpoint ->
                HighPerformanceSession.Connected(TcpByteStream.connect(endpoint), media.transport)
            },
        ) { picture ->
            pictures += picture
            // As a decoder would, once the picture decoded.
            acknowledged += picture.rtpTimestamp
            reference.get()?.acknowledge(picture.ssrc, picture.rtpTimestamp)
        }
        reference.set(session)
        try {
            session.start()
            until("the session-select prompt (now ${session.state.value})", 60.seconds) { session.state.value is State.SomeoneElseSignedIn }
            assertEquals(State.SomeoneElseSignedIn("Ada"), session.state.value)
            session.chooseOwnSession()
            until("streaming (now ${session.state.value})", 20.seconds) { session.state.value == State.Streaming(320, 200) }
            until("a keyframe") { pictures.any { it.isKeyframe } }
            until("the Mac to see an acknowledgement") { media.acknowledgements.any { it in acknowledged } }

            val mac = server.transport.latest
            mac.record { r ->
                assertEquals(listOf("tester" to true), r.srpLogins.toList())
                assertEquals(listOf("tester" to "s3cret"), r.sessionLogins.toList())
                assertTrue(r.isEncrypted)
                assertTrue(Received.SetPixelFormat in r.messages)
                assertTrue(Received.AutoUpdate(1_000_000u, 1, 1) in r.messages)
                // The encodings again after the answer.
                val highPerformance = Encoding.highPerformance.map { it.rawValue }
                assertEquals(2, r.messages.count { it == Received.Encodings(highPerformance) })
            }
            assertEquals(listOf(listOf(smallMode)), mac.configurations)
            assertEquals(1, mac.offerCount)
            val keyframe = pictures.first { it.isKeyframe }
            assertEquals(listOf(32, 33, 34, 19), keyframe.unit.nalUnits.map { (it[0].toInt() shr 1) and 0x3f })
            assertTrue(keyframe.annexB.copyOf(4).contentEquals(byteArrayOf(0, 0, 0, 1)))
            assertEquals(320 to 200, keyframe.width to keyframe.height)
        } finally {
            session.close()
            runBlocking { withTimeout(5.seconds) { session.awaitClosed() } }
            server.close()
            media.close()
        }
    }

    @Test
    fun theSessionsDisplayIsNegotiatedAndShown() {
        val harness = Harness().start()
        harness.streaming()
        assertEquals(listOf(listOf(smallMode)), harness.mac.configurations)
        assertEquals(1, harness.mac.offerCount)
        until("a picture") { harness.pictures.isNotEmpty() }
        assertTrue(harness.pictures.first().isKeyframe)
    }

    /** One pixel once a second, as the run against a real Mac armed it. */
    @Test
    fun updatesAreArmedForOnePixelEverySecond() {
        val harness = Harness().start()
        harness.streaming()
        val arming = harness.mac.record { r -> r.messages.filterIsInstance<Received.AutoUpdate>() }
        assertEquals(Received.AutoUpdate(1_000_000u, 1, 1), arming.last())
    }

    @Test
    fun everyOfferCarriesNewKeys() {
        val harness = Harness().start()
        harness.streaming()
        harness.session.requestDisplaySize(400, 300, 1)
        harness.streaming(400, 300)
        val offered = harness.mac.record { r -> r.messages.filterIsInstance<Received.MediaOffer>() }
        assertEquals(2, offered.size)
        assertEquals(2, offered.map { it.videoKeys.first().serverToViewer }.toSet().size)
        assertEquals(mode(400, 300), harness.mac.configurations.last().single())
        until("the new stream's pictures") { harness.media.streamCount == 2 && harness.pictures.any { it.width == 400 } }
    }

    @Test
    fun picturesAreAcknowledgedToTheMac() {
        val harness = Harness().start()
        harness.streaming()
        until("an acknowledgement") { harness.media.acknowledgements.isNotEmpty() }
        val sent = harness.media.sent.map { it.first }
        assertTrue(harness.media.acknowledgements.all { it in sent })
    }

    @Test
    fun aStalledStreamIsStartedAgainOnceBeforeTheSessionEnds() {
        val harness = Harness(timing = quick.copy(mediaSilenceLimit = 700.milliseconds, healthCheckInterval = 100.milliseconds)).start()
        harness.streaming()
        assertEquals(null, harness.session.picturePause.value)
        harness.media.stopMedia()
        until("the pause, which is not a resize", 5.seconds) { harness.session.picturePause.value == PicturePause.RESTART }
        until("a fresh stream", 5.seconds) { negotiation(harness.mac) == "coco" }
        until("its pictures") { harness.media.streamCount == 2 }
        until("the end of the pause") { harness.session.picturePause.value == null }
        assertFalse(harness.session.state.value is State.Ended)
        harness.media.stopMedia()
        val ended = harness.ended()
        assertTrue(ended.connectionLost, "$ended")
        assertEquals("The Mac's pictures stopped.", ended.reason)
    }

    /**
     * In the background the stream is paused: a new configuration ends the Mac's stream, and no
     * offer follows until the viewer wants pictures again. Silence meanwhile ends nothing.
     */
    @Test
    fun aPausedStreamGetsNoOfferUntilItResumes() {
        val harness = Harness(timing = quick.copy(mediaSilenceLimit = 700.milliseconds, healthCheckInterval = 100.milliseconds)).start()
        harness.streaming()
        harness.session.pauseMedia()
        until("the configuration that ends the stream") { negotiation(harness.mac) == "coc" }
        Thread.sleep(1_500)
        assertEquals("coc", negotiation(harness.mac))
        assertFalse(harness.session.state.value is State.Ended)
        harness.session.resumeMedia()
        until("an offer on the ports already named") { negotiation(harness.mac) == "coco" }
        until("the new stream's pictures") { harness.media.streamCount == 2 }
        assertFalse(harness.session.state.value is State.Ended)
    }

    @Test
    fun portsNamedBeforeTheLayoutWorkToo() {
        val harness = Harness(script = { it.copy(portsBeforeLayout = true) }).start()
        harness.streaming()
        assertEquals("co", negotiation(harness.mac))
    }

    /** A Mac repeats its port message while it waits. One offer per configuration all the same. */
    @Test
    fun aRepeatedPortMessageBringsNoUnaskedOffer() {
        val harness = Harness(script = { it.copy(repeatedPortMessages = 2) }).start()
        harness.streaming()
        Thread.sleep(300)
        assertEquals("co", negotiation(harness.mac))
    }

    @Test
    fun anUnansweredFirstConfigurationFallsBackToTheOpeningDisplay() {
        val harness = Harness(
            script = { it.copy(unansweredConfigurations = setOf(0)) },
            timing = quick.copy(firstDisplayConfigurationTimeout = 600.milliseconds),
        ).start()
        harness.streaming(3840, 2160)
        assertEquals(listOf(listOf(smallMode), listOf(VirtualDisplayMode.opening)), harness.mac.configurations)
        harness.session.requestDisplaySize(320, 200, 1)
        harness.streaming()
        assertEquals(listOf(smallMode), harness.mac.configurations.last())
    }

    /** Media comes from the Mac's ports to the same port numbers here: ones this side cannot bind end the attempt. */
    @Test
    fun unusablePortsFailTheAttempt() {
        for (ports in listOf(listOf(5900, 5900, 5902), listOf(0, 5901, 5902), listOf(5900, 80, 5902))) {
            val harness = Harness(script = { it.copy(ports = ports) }).start()
            val ended = harness.ended()
            assertTrue(ended.reason.startsWith("The Mac named media ports this device cannot use"), ended.reason)
            assertFalse(ended.canRetry)
        }
    }

    @Test
    fun aResizeWhileAChangeIsOutstandingEndsAtTheNewestSize() {
        val harness = Harness(script = { it.copy(layoutDelay = 200.milliseconds) }).start()
        harness.streaming()
        harness.session.requestDisplaySize(400, 300, 1)
        Thread.sleep(50)
        assertEquals(PicturePause.RESIZE, harness.session.picturePause.value)
        harness.session.requestDisplaySize(480, 320, 1)
        harness.streaming(480, 320)
        assertEquals(mode(480, 320), harness.mac.configurations.last().single())
    }

    @Test
    fun aChangeTheMacNeverAnswersTimesOutAndLaterResizesStillWork() {
        val harness = Harness(
            script = { it.copy(unansweredConfigurations = setOf(1)) },
            timing = quick.copy(displayChangeTimeout = 600.milliseconds),
        ).start()
        harness.streaming()
        harness.session.requestDisplaySize(400, 300, 1)
        until("the change to time out") { harness.notes.any { it.startsWith("the Mac did not take up the display configuration") } }
        harness.session.requestDisplaySize(480, 320, 1)
        harness.streaming(480, 320)
        assertEquals(mode(480, 320), harness.mac.configurations.last().single())
    }

    @Test
    fun aRefusedFirstOfferFailsTheAttempt() {
        val busy = Harness(script = { it.copy(refusedOffers = mapOf(0 to (1u to 1u))) }).start()
        assertEquals("Another viewer is using this Mac's High Performance stream.", busy.ended().reason)
        val unavailable = Harness(script = { it.copy(refusedOffers = mapOf(0 to (2u to 0u))) }).start()
        assertTrue("check the Mac's VPN address" in unavailable.ended().reason, unavailable.ended().reason)
        assertTrue(unavailable.notes.any { "NoConfiguration" in it }, "the log says which failure")
        val unknown = Harness(script = { it.copy(refusedOffers = mapOf(0 to (7u to 3u))) }).start()
        assertTrue(unknown.ended().reason.startsWith("The Mac could not start the media stream"))
    }

    /** A login or logout moves the session to another user's displays; the session's own is asked for again. */
    @Test
    fun aUserSessionChangeBringsTheSessionDisplayBack() {
        val harness = Harness(script = { it.copy(layoutDelay = 150.milliseconds) }).start()
        harness.streaming()
        harness.mac.sendStatus(17)
        until("the display to be asked for again") { negotiation(harness.mac) == "coco" }
        harness.session.requestDisplaySize(400, 300, 1)
        until("the resize to be sent") { harness.mac.configurations.size == 3 }
        harness.mac.sendStatus(17)
        until("the display to be asked for again after the resize") { negotiation(harness.mac) == "cocococo" }
        assertEquals(mode(400, 300), harness.mac.configurations.last().single())
    }

    /** After a logout the Mac shows the Login Window, which is not the session's. Asked for once only. */
    @Test
    fun aLayoutThatIsNotTheSessionsIsReassertedOnlyOnce() {
        val harness = Harness(script = { it.copy(physicalFromConfiguration = 1) }).start()
        harness.streaming()
        harness.mac.sendStatus(17)
        Thread.sleep(800)
        assertTrue(harness.mac.configurations.size <= 3)
        assertFalse(harness.session.state.value is State.Ended)
    }

    /** A Mac discards input for a while after a login: input meanwhile is held, and arrives in order. */
    @Test
    fun inputIsHeldUntilTheMacWillTakeItThenArrivesInOrder() {
        val harness = Harness(timing = quick.copy(inputSettlingTime = 700.milliseconds)).start()
        until("the session to start") { harness.session.state.value == State.StartingVideo || harness.session.state.value is State.Streaming }
        val started = TimeSource.Monotonic.markNow()
        harness.session.key(0x61, true)
        harness.session.key(0x61, false)
        harness.session.key(0x62, true)
        harness.session.key(0x62, false)
        Thread.sleep(200)
        assertTrue(keys(harness.mac).isEmpty(), "input reached the Mac while it was not taking it")
        until("the held input") { keys(harness.mac).size == 4 }
        assertTrue(started.elapsedNow() >= 400.milliseconds)
        assertEquals(
            listOf(Received.Key(0x61u, true), Received.Key(0x61u, false), Received.Key(0x62u, true), Received.Key(0x62u, false)),
            keys(harness.mac),
        )
    }

    /** Input from before the login waits for the hold after the login, not for the first, far-off one. */
    @Test
    fun inputFromBeforeTheLoginArrivesOnceTheMacTakesInput() {
        val harness = Harness(timing = quick.copy(inputSettlingTime = 300.milliseconds))
        harness.session.key(0x61, true)
        harness.session.key(0x61, false)
        harness.start()
        until("the input from before the login") { runCatching { keys(harness.mac).size == 2 }.getOrDefault(false) }
        assertEquals(listOf(Received.Key(0x61u, true), Received.Key(0x61u, false)), keys(harness.mac))
    }

    /** Once the session has ended, nothing the engine still has in hand brings it back. */
    @Test
    fun anEndedSessionStaysEnded() {
        val harness = Harness().start()
        harness.streaming()
        harness.session.close()
        val ended = harness.ended()
        assertFalse(ended.connectionLost, "$ended")
        // Pictures and requests after the end change nothing.
        harness.session.requestKeyframe()
        harness.session.acknowledge(0u, 0u)
        Thread.sleep(300)
        assertEquals(ended, harness.session.state.value)
    }

    /** A Mac discards input from a display change until a while after its layout. */
    @Test
    fun inputIsHeldAroundADisplayChange() {
        val harness = Harness(
            script = { it.copy(layoutDelay = 300.milliseconds) },
            timing = quick.copy(displayChangeInputHold = 400.milliseconds),
        ).start()
        harness.streaming()
        harness.session.requestDisplaySize(400, 300, 1)
        until("the change to be sent") { harness.mac.configurations.size == 2 }
        val sent = TimeSource.Monotonic.markNow()
        harness.session.key(0x61, true)
        harness.session.key(0x61, false)
        Thread.sleep(250)
        assertTrue(keys(harness.mac).isEmpty(), "input reached the Mac while it was making the display")
        until("the held input") { keys(harness.mac).size == 2 }
        // The layout came about 300 ms after the change, and the hold lasts 400 ms after it.
        assertTrue(sent.elapsedNow() >= 600.milliseconds, "held for only ${sent.elapsedNow()}")
        assertEquals(listOf(Received.Key(0x61u, true), Received.Key(0x61u, false)), keys(harness.mac))
    }

    /** Whatever ends the session, keys and buttons held on the Mac are let go while the connection still carries them. */
    @Test
    fun teardownLetsGoOfHeldInputAndClosesBeforeReturning() {
        val harness = Harness().start()
        harness.streaming()
        harness.session.key(0xffeb, true)
        harness.session.pressPointer(HighPerformanceSession.PointerButton.Primary, 5, 6)
        until("the presses") { Received.Pointer(1, 5, 6) in pointers(harness.mac) }
        harness.session.close()
        runBlocking { withTimeout(5.seconds) { harness.session.awaitClosed() } }
        until("the Mac to read to the close") { harness.mac.record { it.viewerClosed } }
        val input = harness.mac.record { r -> r.messages.filter { it is Received.Key || it is Received.Pointer } }
        assertTrue(Received.Key(0xffebu, false) in input.takeLast(2), "$input")
        assertTrue(Received.Pointer(0, 5, 6) in input.takeLast(2), "$input")
    }

    @Test
    fun aSessionEndedByAProtocolViolationStillLetsGoOfHeldKeys() {
        val harness = Harness().start()
        harness.streaming()
        harness.session.key(0xffe1, true)
        until("the press") { Received.Key(0xffe1u, true) in keys(harness.mac) }
        harness.mac.send(byteArrayOf(0xee.toByte(), 1, 2, 3))
        harness.ended()
        until("the release") { Received.Key(0xffe1u, false) in keys(harness.mac) }
    }

    /** When nothing at all arrives after the answer, something blocks the datagrams: the session says so soon. */
    @Test
    fun mediaThatNeverArrivesIsReportedAsBlockedSoon() {
        val started = TimeSource.Monotonic.markNow()
        val harness = Harness(sendsMedia = false, timing = quick.copy(mediaArrivalLimit = 1.seconds, healthCheckInterval = 100.milliseconds)).start()
        val ended = harness.ended()
        assertFalse(ended.connectionLost, "$ended")
        assertTrue(ended.reason.startsWith("The Mac's pictures do not reach this device"), ended.reason)
        assertTrue(started.elapsedNow() < 8.seconds)
    }

    /** After a move the pointer is nudged a point aside and back, so the Mac sends the cursor shape the move led to. */
    @Test
    fun aRestingPointerIsNudgedForItsCursorShape() {
        val harness = Harness().start()
        harness.streaming()
        harness.session.movePointer(100, 50)
        until("the nudge") { pointers(harness.mac).size >= 3 }
        Thread.sleep(300)
        assertEquals(
            listOf(Received.Pointer(0, 100, 50), Received.Pointer(0, 101, 50), Received.Pointer(0, 100, 50)),
            pointers(harness.mac),
        )
        // Not after a press.
        harness.session.pressPointer(HighPerformanceSession.PointerButton.Primary, 100, 50)
        harness.session.releasePointer(HighPerformanceSession.PointerButton.Primary, 100, 50)
        Thread.sleep(300)
        assertEquals(5, pointers(harness.mac).size)
    }

    /** The Mac does not repeat a key a viewer holds: the viewer repeats it, after a delay. */
    @Test
    fun aHeldKeyRepeatsButAModifierDoesNot() {
        val harness = Harness(timing = quick.copy(keyRepeatDelay = 100.milliseconds, keyRepeatInterval = 30.milliseconds)).start()
        harness.streaming()
        harness.session.key(0xffe1, true)
        harness.session.key(0x61, true)
        harness.session.key(0x61, true) // a second press of a key already down is the repeat's business
        Thread.sleep(300)
        harness.session.key(0x61, false)
        harness.session.key(0xffe1, false)
        until("the releases") { Received.Key(0xffe1u, false) in keys(harness.mac) }
        val received = keys(harness.mac)
        val downs = received.count { it == Received.Key(0x61u, true) }
        assertTrue(downs in 4..12, "$downs presses of a")
        assertEquals(1, received.count { it == Received.Key(0xffe1u, true) })
        assertEquals(Received.Key(0x61u, false), received[received.size - 2])
    }

    /** A Mac that takes them gets every key and pointer event sealed under the record layer's key. */
    @Test
    fun inputIsSealedWhereTheMacTakesIt() {
        val harness = Harness().start()
        harness.streaming()
        harness.session.type("hi")
        until("the typing") { keys(harness.mac).size == 4 }
        assertEquals(4, harness.mac.record { it.sealedInput.size })
        assertEquals(
            listOf(Received.Key(0x68u, true), Received.Key(0x68u, false), Received.Key(0x69u, true), Received.Key(0x69u, false)),
            keys(harness.mac),
        )
    }

    @Test
    fun aWrongPasswordEndsWithTheCredentialsRejected() {
        val harness = Harness(macOptions = ScriptedMac.Options(password = "other")).start()
        val ended = harness.ended()
        assertTrue(ended.credentialsRejected)
        assertFalse(ended.canRetry)
    }

    @Test
    fun theLayoutFlagsDecideWhetherTheStreamIsOffered() {
        // A layout that is not of a virtual display never gets an offer.
        val harness = Harness(script = { it.copy(layoutFlags = DisplayLayout.Flags.onConsole) }).start()
        Thread.sleep(600)
        assertEquals(0, harness.mac.offerCount)
        assertIs<State.StartingVideo>(harness.session.state.value)
    }

    @Test fun heavyLossIsNamedWithItsShare() {
        assertEquals(
            "About 29% of the Mac's picture packets never reached this device, so no whole picture could be shown.",
            lossReason(0.286),
        )
    }
}
