// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDEngine.swift,
// ARDSessionCore.swift and AppleScreenSharingBackend.swift (upstream 854290c), High Performance parts only.
// Changed: translated from Swift to Kotlin with coroutines, and cut down to one session object for
// one virtual display (one picture leg). The engine actor is a single-threaded dispatcher; the
// core's shared state is a lock around the input state. Standard mode, sound, HDR, the step down to
// the constrained profile, file transfer, touches and gestures are left out.
// Decoding is the caller's: pictures are handed over as Annex B access units, and the caller
// acknowledges the ones that decoded. The session-select prompt is a state the caller answers with
// [HighPerformanceSession.chooseOwnSession]. The display updates are armed as the live run of
// marionettectl on 2026-12-08 armed them (one pixel a second) unless [HighPerformanceSession.Options.armsWholeScreen]
// is set. Key repeat (225 ms, then every 30 ms) follows MarionetteKit's SessionModel.swift.
package dev.sebastiano.geppetto.session.engine

import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.ard.core.X11Keysym
import dev.sebastiano.geppetto.ard.crypto.InputCipher
import dev.sebastiano.geppetto.ard.media.AccessUnit
import dev.sebastiano.geppetto.ard.media.MediaFailure
import dev.sebastiano.geppetto.ard.media.MediaKey
import dev.sebastiano.geppetto.ard.media.MediaLegKeys
import dev.sebastiano.geppetto.ard.media.MediaOffer
import dev.sebastiano.geppetto.ard.media.MediaReply
import dev.sebastiano.geppetto.ard.media.MediaVideoCodec
import dev.sebastiano.geppetto.ard.protocol.ClientMessage
import dev.sebastiano.geppetto.ard.protocol.CursorCache
import dev.sebastiano.geppetto.ard.protocol.DisplayLayout
import dev.sebastiano.geppetto.ard.protocol.EncryptedInputEvent
import dev.sebastiano.geppetto.ard.protocol.Encoding
import dev.sebastiano.geppetto.ard.protocol.MiscStatus
import dev.sebastiano.geppetto.ard.protocol.PixelFormat
import dev.sebastiano.geppetto.ard.protocol.RectangleBody
import dev.sebastiano.geppetto.ard.protocol.SecurityType
import dev.sebastiano.geppetto.ard.protocol.ServerEvent
import dev.sebastiano.geppetto.ard.protocol.ClipboardItem
import dev.sebastiano.geppetto.ard.protocol.PasteboardArchive
import dev.sebastiano.geppetto.ard.protocol.PasteboardData
import dev.sebastiano.geppetto.ard.protocol.PasteboardTooLargeException
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.protocol.SessionSelectCommand
import dev.sebastiano.geppetto.ard.protocol.SessionSelectResult
import dev.sebastiano.geppetto.ard.protocol.VirtualDisplayMode
import dev.sebastiano.geppetto.ard.core.PixelPoint
import dev.sebastiano.geppetto.session.connection.ARDConnection
import dev.sebastiano.geppetto.session.connection.ARDException
import dev.sebastiano.geppetto.session.media.MediaLegStatistics
import dev.sebastiano.geppetto.session.media.MediaStreamEvent
import dev.sebastiano.geppetto.session.media.MediaStreamReceiver
import dev.sebastiano.geppetto.session.transport.ByteStream
import dev.sebastiano.geppetto.session.transport.DirectTransportProvider
import dev.sebastiano.geppetto.session.transport.Endpoint
import dev.sebastiano.geppetto.session.transport.TcpByteStream
import dev.sebastiano.geppetto.session.transport.TransportException
import dev.sebastiano.geppetto.session.transport.TransportProvider
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Why the picture stands still for a moment. */
enum class PicturePause {
    /** The Mac makes a display of another size. */
    RESIZE,

    /** The stream starts again on the same connection: pictures stopped arriving, or the app was in the background. */
    RESTART,
}

/**
 * One High Performance session with a Mac: it logs in, makes one virtual display of the size asked
 * for, negotiates the media stream for it and hands its pictures over, and carries the viewer's
 * input to the Mac.
 *
 * Everything runs in one [CoroutineScope] on [dispatcher]. The negotiation state is confined to one
 * thread of it, as upstream's actor confines it; input may be sent from any thread.
 *
 * Call [start] once. [close] ends the session; it is safe to call more than once and from any thread.
 *
 * @param onPicture Called with each reassembled picture, on the picture leg's own thread. It must
 *   return quickly: decode elsewhere, then [acknowledge] what decoded.
 * @param onSound Called with each packet of the Mac's sound (AAC-ELD, 48 kHz stereo, 480 samples) and its
 *   RTP timestamp, in order, on the sound leg's own thread. It must return quickly.
 * @param diagnostics Notes on what the session is doing, for a log that the user may send to the
 *   developers. They never carry secrets, typed text, file names or who is at the Mac. The reason a
 *   session ended may name the Mac's address, which the log's owner hides.
 * @param details Notes that may name people and files. For debug builds only; never keep them.
 */
class HighPerformanceSession(
    private val endpoint: Endpoint,
    private val username: String,
    password: String,
    val options: Options = Options(),
    private val connector: Connector = Connector.direct,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diagnostics: ((String) -> Unit)? = null,
    private val details: ((String) -> Unit)? = null,
    private val onSound: ((ByteArray, UInt) -> Unit)? = null,
    private val onPicture: (Picture) -> Unit,
) {
    /** What the session is doing. Mirrors the app's `SessionState`. */
    sealed interface State {
        data object Connecting : State

        data object SigningIn : State

        /** Someone else is using the Mac; [chooseOwnSession] goes on with a session of this account's own. */
        data class SomeoneElseSignedIn(val consoleUser: String) : State

        /** Signed in; the display and its stream are being set up. */
        data object StartingVideo : State

        /** Pictures of a display of this size are arriving. */
        data class Streaming(val width: Int, val height: Int) : State

        /**
         * The session is over. [canRetry] is false where trying again cannot help (a wrong password).
         * [connectionLost] is true when it worked and then the way to the Mac broke.
         */
        data class Ended(
            val reason: String,
            val canRetry: Boolean,
            val credentialsRejected: Boolean = false,
            val connectionLost: Boolean = false,
        ) : State
    }

    /** One picture, as the depacketizer reassembled it. */
    class Picture(
        /** The picture's NAL units, each behind a four-byte start code. */
        val annexB: ByteArray,
        val rtpTimestamp: UInt,
        val isKeyframe: Boolean,
        /** A refresh picture: predicted from an acknowledged picture, a place a decoder may restart from. */
        val isRefresh: Boolean,
        /** The size of the display the stream was offered for. */
        val width: Int,
        val height: Int,
        val ssrc: UInt,
        val unit: AccessUnit,
    )

    enum class PointerButton(val mask: Int) {
        // The Mac's numbering: bit 0 left, bit 1 right, bit 2 centre.
        Primary(0x01),
        Secondary(0x02),
        Middle(0x04),
    }

    data class Options(
        /** The virtual display's size in points, and its scale (1 or 2). */
        val pointWidth: Int = 1440,
        val pointHeight: Int = 900,
        val scale: Int = 2,
        /**
         * The pixel formats offered, as [MediaOffer.Video.pixelFormats]: `0x1` (`'420f'`) by default,
         * because Android's decoders take only 4:2:0.
         */
        val pixelFormats: ULong = 0x1uL,
        /** The name the Mac shows the person at its console. */
        val viewerName: String = "Geppetto for Android",
        /** Acknowledge each picture once it is reassembled, for a caller that does not decode. */
        val acknowledgesOnAssembly: Boolean = false,
        /**
         * Arm the Mac's automatic updates over the whole display at interval 0, as Apple's viewer and
         * upstream's engine do, so cursor shapes come at once. Off by default: the run that streamed
         * from a real Mac armed one pixel once a second.
         */
        val armsWholeScreen: Boolean = false,
        /**
         * Log in only with SRP and only to a Mac that encrypts the session, for a Mac that did both
         * before. Anything weaker is refused before the password is sent.
         */
        val requiresProof: Boolean = false,
        /** Bitrate range requested from macOS AVConference (FULL 20-60 Mbps vs CONSTRAINED 0.33-6 Mbps). */
        val bandwidthProfile: MediaOffer.BandwidthProfile = MediaOffer.BandwidthProfile.FULL,
        val timing: Timing = Timing(),
    )

    /** The time limits the session runs by. Tests shorten them. */
    data class Timing(
        /**
         * A Mac silently discards keyboard and pointer events for about two seconds after a login.
         * Input before this much time has passed since the handshake is held and sent, in order.
         */
        val inputSettlingTime: Duration = 2600.milliseconds,
        /** How long input is held after the layout of a display change arrives. */
        val displayChangeInputHold: Duration = 1.seconds,
        /** How long the Mac may take to lay out a display configuration and name its ports. */
        val displayChangeTimeout: Duration = 15.seconds,
        /** The same for the session's first configuration, after which the opening displays are asked for. */
        val firstDisplayConfigurationTimeout: Duration = 8.seconds,
        /** How long the Mac may take to answer a media offer. It answers within a third of a second. */
        val offerTimeout: Duration = 10.seconds,
        val mediaSilenceLimit: Duration = 8.seconds,
        val mediaRepairLimit: Duration = 15.seconds,
        /** How long after an answer the picture leg may stay without one authentic datagram. */
        val mediaArrivalLimit: Duration = 3.seconds,
        /** How long the Mac may send nothing at all before the connection counts as lost. */
        val controlSilenceLimit: Duration = 15.seconds,
        val closeDrainLimit: Duration = 1.seconds,
        /** A stall within this long of a restart for an earlier one ends the session. */
        val stallRestartMemory: Duration = 60.seconds,
        /** How long the pointer rests after a move before it is nudged for the cursor shape; `null` never nudges. */
        val pointerNudgeDelay: Duration? = 150.milliseconds,
        val keyRepeatDelay: Duration = 225.milliseconds,
        val keyRepeatInterval: Duration = 30.milliseconds,
        /** Reaching the Mac and logging in. */
        val handshakeTimeout: Duration = 30.seconds,
        /** Logging in to a session of one's own may be a first login, with a home folder to set up. */
        val sessionLoginTimeout: Duration = 60.seconds,
        /** From the login to the first picture. */
        val firstPictureTimeout: Duration = 20.seconds,
        /** How often the stream's health is looked at. */
        val healthCheckInterval: Duration = 1.seconds,
    )

    /** The control connection and the datagram path to one Mac. */
    class Connected(val stream: ByteStream, val transport: TransportProvider)

    /** Opens the connection to the Mac. Replaced in tests. */
    fun interface Connector {
        suspend fun connect(endpoint: Endpoint): Connected

        companion object {
            val direct = Connector { endpoint ->
                val stream = TcpByteStream.connect(endpoint)
                Connected(stream, DirectTransportProvider(stream.connectedPeer))
            }
        }
    }

    private val _state = MutableStateFlow<State>(State.Connecting)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _cursor = MutableStateFlow(CursorState())

    /** The Mac's cursor: its shape, where it is, and whether it shows. */
    val cursor: StateFlow<CursorState> = _cursor.asStateFlow()

    private val _picturePause = MutableStateFlow<PicturePause?>(null)

    /**
     * Why there are no new pictures for a moment, or `null` while they arrive. The last picture stays
     * on screen. Only known pauses count: a path that fails first has to be silent for a while.
     */
    val picturePause: StateFlow<PicturePause?> = _picturePause.asStateFlow()

    private val _pasteboardChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Emits when the Mac says its pasteboard changed. A Mac also announces its pasteboard again,
     * unchanged, after clicks and copy shortcuts, so a change here is not always new contents.
     */
    val pasteboardChanges: SharedFlow<Unit> = _pasteboardChanges.asSharedFlow()

    /**
     * Screen Sharing's own file transfer: send files to the Mac, and fetch files from it by path.
     * Transfers run one at a time.
     */
    val fileTransfers = FileTransfers(
        send = { message -> if (!isFinished.get()) connection?.send(message) },
        waitForSendRoom = { limit -> (connection ?: throw IllegalStateException("not connected")).waitForSendRoom(limit) },
        diagnostics = { note(it) },
        details = { detail(it) },
    )

    private val pasteboardWaiters = ConcurrentHashMap<UInt, CompletableDeferred<List<ClipboardItem>>>()
    private val nextPasteboardToken = AtomicInteger(1)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Confines the negotiation's state, as upstream's actor does. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val engine = dispatcher.limitedParallelism(1)
    private val clock = TimeSource.Monotonic
    private val random = SecureRandom()
    private val isFinished = AtomicBoolean(false)
    private val ownSessionChosen = CompletableDeferred<Unit>()
    private val closed = CompletableDeferred<Unit>()

    @Volatile
    private var connection: ARDConnection? = null

    /** Kept only until the login, and the session select after it, are over. */
    @Volatile
    private var password: String? = password

    @Volatile
    private var receiver: MediaStreamReceiver? = null

    fun note(text: String) {
        diagnostics?.invoke(text)
    }

    /** A note that may name a person or a file. */
    private fun detail(text: String) {
        details?.invoke(text)
    }

    // Start

    /** Connects, logs in and starts the stream. Call once. */
    fun start() {
        scope.launch(engine) { run() }
    }

    /** Goes on with a session of this account's own, when the state is [State.SomeoneElseSignedIn]. */
    fun chooseOwnSession() {
        ownSessionChosen.complete(Unit)
    }

    private suspend fun run() {
        // A stream opened just as the session was cancelled or timed out would otherwise stay open.
        var opened: Connected? = null
        try {
            val connected = try {
                withTimeout(options.timing.handshakeTimeout) { connector.connect(endpoint).also { opened = it } }
            } catch (error: TimeoutCancellationException) {
                finish(State.Ended("The Mac at $endpoint did not answer.", canRetry = true))
                return
            }
            val connection = ARDConnection(
                connected.stream,
                ARDConnection.Configuration(
                    requestsSessionSelect = true,
                    requiresSRP = options.requiresProof,
                    requiresEncryption = options.requiresProof,
                ),
            )
            this.connection = connection
            if (isFinished.get()) {
                connection.close()
                return
            }
            timed { connection.expectAppleServer() }
            setState(State.SigningIn)
            val loggedIn = timed { connection.logIn(username, password.orEmpty()) }
            // Kept only for a session of the account's own, which logs in again.
            if (loggedIn.sessionSelect == null) password = null
            var pictureTimeout = options.timing.firstPictureTimeout
            val offer = loggedIn.sessionSelect
            if (offer != null) {
                note("the Mac offers a choice of session (commands 0x${offer.commands.rawValue.toString(16)}): someone else is at the console")
                detail("${offer.consoleUser} is at the console")
                if (SessionSelectCommand.logInAsSelf !in offer.commands || loggedIn.usedSecurityType == SecurityType.vncPassword) {
                    finish(State.Ended("${offer.consoleUser} is using this Mac, and it offers no session of this account's own.", canRetry = false), logged = "someone else uses the Mac, and it offers no session of this account's own")
                    return
                }
                setState(State.SomeoneElseSignedIn(offer.consoleUser))
                ownSessionChosen.await()
                setState(State.SigningIn)
                val result = withTimeout(options.timing.sessionLoginTimeout) {
                    connection.selectSession(SessionSelectCommand.logInAsSelf, options.viewerName, username, password.orEmpty())
                }
                password = null
                if (result != SessionSelectResult.Accepted) {
                    finish(State.Ended("The Mac declined a session of this account's own.", canRetry = true))
                    return
                }
                pictureTimeout = maxOf(pictureTimeout, options.timing.sessionLoginTimeout)
            }
            val established = timed { connection.open() }
            macProvedItself = established.usedSecurityType == SecurityType.srp && established.isEncrypted
            if (!established.serverInit.supportsHighPerformance) {
                finish(State.Ended("${established.serverInit.name} does not offer High Performance mode.", canRetry = false), logged = "the Mac does not offer High Performance mode")
                return
            }
            note("signed in with ${established.usedSecurityType.description}, ${if (established.isEncrypted) "encrypted" else "not encrypted"}")
            inputCipher = established.inputKey?.let { runCatching { InputCipher(it) }.getOrNull() }
            synchronized(inputLock) {
                inputHeldUntil = clock.markNow() + options.timing.inputSettlingTime
                // Input sent before the login waits on the first, far-off hold; wait for this one instead.
                inputFlush?.cancel()
                inputFlush = null
                if (heldInput.isNotEmpty()) scheduleInputFlush()
            }
            transport = connected.transport
            establishedAt = clock.markNow()
            firstPictureDeadline = establishedAt + pictureTimeout
            setState(State.StartingVideo)
            beginHighPerformance()
            scope.launch(engine) { watchControl(connection) }
            scope.launch(engine) { watchMedia() }
            while (true) {
                val event = connection.nextEvent() ?: break
                handle(event)
            }
            finish(State.Ended("The Mac closed the connection.", canRetry = true))
        } catch (error: TimeoutCancellationException) {
            finish(State.Ended("The Mac took too long to answer.", canRetry = true))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            finish(ended(ARDException.from(error)))
        } finally {
            // Once there is a connection, finish() closes it; before that, this is the only owner.
            val stream = opened?.stream
            if (stream != null && connection == null) withContext(NonCancellable) { runCatching { stream.close() } }
        }
    }

    private suspend fun <T> timed(block: suspend () -> T): T = withTimeout(options.timing.handshakeTimeout) { block() }

    /** The way to the Mac broke. Before the first picture that is a failed start, and not a lost connection. */
    private fun lost(reason: String) = State.Ended(reason, canRetry = true, connectionLost = mediaWatchEpoch != null)

    private fun ended(error: ARDException): State.Ended = when (error) {
        is ARDException.Unsupported, is ARDException.NotEncrypted -> if (options.requiresProof) {
            State.Ended(
                "This Mac proved who it was before, but not this time. Something on the network may be " +
                    "pretending to be it, so your password was not sent. If you reinstalled or replaced the Mac, " +
                    "edit its address or remove it and add it again.",
                canRetry = false,
            )
        } else {
            State.Ended(error.message ?: "The session failed.", canRetry = false)
        }
        ARDException.AuthenticationFailed -> State.Ended(
            "The user name or password is incorrect, or this account is not allowed to share the screen.",
            canRetry = false, credentialsRejected = true,
        )
        ARDException.CredentialTooLong -> State.Ended(
            "The user name and password must each be shorter than 64 bytes.",
            canRetry = false, credentialsRejected = true,
        )
        ARDException.ClosedByPeer -> State.Ended("The Mac closed the connection.", canRetry = true)
        is ARDException.Transport -> lost(error.error.explanation.ifEmpty { "The connection failed." })
        is ARDException.Refused -> State.Ended(error.reason, canRetry = true)
        is ARDException.OtherProtocol -> State.Ended(error.detail, canRetry = false)
        else -> State.Ended(error.message ?: "The session failed.", canRetry = true)
    }

    // High Performance negotiation (ARDEngine)

    /** What the negotiation knows. Touched only on [engine]. */
    private class Negotiation(
        var offer: MediaOffer,
        var desired: VirtualDisplayMode,
    ) {
        /** What was last asked for; `null` when that is unknown (a request the Mac never answered). */
        var applied: VirtualDisplayMode? = null
        var ports: MediaStreamReceiver.Ports? = null
        var boundPorts: MediaStreamReceiver.Ports? = null

        /** The Mac has named its ports since the last answer, so it will take another offer. */
        var portsAnnounced = false
        var offerOutstanding = false

        /** A display configuration is out and the Mac has not yet named ports for it. */
        var changeOutstanding = false

        /** A layout has arrived since the latest display configuration was sent. */
        var layoutSinceChange = false

        /** The Mac has accepted an offer. */
        var hasStreamed = false

        /** The Mac moved the session to other displays while a request was out. */
        var reassertPending = false
        var reassertsWithoutVirtualLayout = 0
        var unansweredOffers = 0

        /** Tags the change or offer now out, so that the timer of an earlier one does nothing. */
        var requestSerial = 0L
    }

    private var negotiation: Negotiation? = null
    private var layout: DisplayLayout? = null
    private var cursors = CursorCache()
    private var transport: TransportProvider? = null
    private var establishedAt = clock.markNow()
    private var firstPictureDeadline = clock.markNow()

    @Volatile
    private var answeredAt: TimeSource.Monotonic.ValueTimeMark? = null

    /** The size of the display the stream now running was offered for. */
    @Volatile
    private var streamSize: Pair<Int, Int> = 0 to 0

    /** Whether the Mac signed in with SRP and encrypts the session; set once the handshake is done. */
    @Volatile
    var macProvedItself: Boolean = false
        private set

    @Volatile
    private var mediaWatchEpoch: TimeSource.Monotonic.ValueTimeMark? = null

    /** The viewer wants no stream for now (the app is in the background). Touched only on [engine]. */
    private var paused = false
    private var streamRestartedForStallAt: TimeSource.Monotonic.ValueTimeMark? = null

    private fun mode(pointWidth: Int, pointHeight: Int, scale: Int): VirtualDisplayMode =
        VirtualDisplayMode.fitting(pointWidth = pointWidth, pointHeight = pointHeight, scale = scale)

    private fun beginHighPerformance() {
        val connection = connection ?: return
        val desired = mode(options.pointWidth, options.pointHeight, options.scale)
        val offer = renewed(makeOffer())
        val state = Negotiation(offer, desired)
        negotiation = state
        note("asking for HEVC pictures, pixel formats 0x${options.pixelFormats.toString(16)}")
        // A Mac takes 1.5–2 s and a new stream for each configuration, so the first is already the
        // session's own size.
        connection.send(ClientMessage.setDisplayConfiguration(listOf(desired), dynamic = true))
        connection.send(ClientMessage.setEncodings(Encoding.highPerformance))
        note("asked for a virtual display: ${describe(desired)}")
        state.applied = desired
        state.changeOutstanding = true
        startTimer(Request.CHANGE, options.timing.firstDisplayConfigurationTimeout)
    }

    private fun makeOffer(): MediaOffer {
        val unkeyed = MediaKey(ByteArray(MediaKey.LENGTH))
        return MediaOffer(
            sessionID = UUID.randomUUID(),
            flags = MediaOffer.Flags.SIXTY_FRAMES_PER_SECOND + MediaOffer.Flags.OMIT_CURSOR,
            audioSSRC = 0u,
            audioKeys = MediaLegKeys(unkeyed, unkeyed),
            videos = listOf(
                MediaOffer.Video(
                    ssrc = 0u, keys = MediaLegKeys(unkeyed, unkeyed), width = 0u, height = 0u,
                    codec = MediaVideoCodec.HEVC,
                    // 4 tiles broke the stream on a real Mac (2026-12-07): the whole display in one picture.
                    tilesPerFrame = 1,
                    pixelFormats = options.pixelFormats,
                ),
            ),
            bandwidthProfile = options.bandwidthProfile,
        )
    }

    /** The offer with new SSRCs and keys on every leg: each offer starts a stream of its own. */
    private fun renewed(offer: MediaOffer): MediaOffer {
        fun key() = MediaKey(ByteArray(MediaKey.LENGTH).also { random.nextBytes(it) })
        fun keys() = MediaLegKeys(viewerToServer = key(), serverToViewer = key())
        fun ssrc(): UInt {
            while (true) {
                val value = random.nextInt().toUInt()
                if (value != 0u) return value
            }
        }
        return offer.copy(
            audioSSRC = ssrc(),
            audioKeys = keys(),
            videos = offer.videos.map { it.copy(ssrc = ssrc(), keys = keys()) },
        )
    }

    /** The opening display: a mode every Mac makes, asked for in place of a first configuration the Mac did not take up. */
    private fun sendOpeningDisplay() {
        val state = negotiation ?: return
        val connection = connection ?: return
        val opening = VirtualDisplayMode.opening
        connection.send(ClientMessage.setDisplayConfiguration(listOf(opening), dynamic = false))
        note("asked for a virtual display at the opening size: ${describe(opening)}")
        state.desired = opening
        state.applied = opening
        state.changeOutstanding = true
        state.layoutSinceChange = false
        state.requestSerial += 1
        startTimer(Request.CHANGE)
    }

    private fun describe(mode: VirtualDisplayMode): String =
        "${mode.pointWidth} × ${mode.pointHeight} pt (${mode.pixelWidth} × ${mode.pixelHeight} px)"

    private suspend fun handle(event: ServerEvent) {
        when (event) {
            is ServerEvent.Status -> handle(event.status)
            is ServerEvent.Rectangle -> handle(event.rectangle)
            is ServerEvent.Notice -> {
                // What a notice holds is not known well enough to keep it.
                note("a notice from the Mac: ${event.notice.javaClass.simpleName}")
                detail("${event.notice}")
            }
            is ServerEvent.Pasteboard -> deliverPasteboard(event.data)
            is ServerEvent.FileTransfer -> fileTransfers.receive(event.message)
            is ServerEvent.Drag -> detail("drag from the Mac: ${event.drag}")
            is ServerEvent.DropDestination -> detail("drop destination: ${event.destination}")
            else -> {}
        }
    }

    private fun handle(status: MiscStatus) {
        if (status != MiscStatus.heartbeat) note("status ${status.rawValue}")
        when (status) {
            MiscStatus.pointerHidden, MiscStatus.pointerShown -> {
                val shown = status == MiscStatus.pointerShown
                _cursor.update { it.copy(isVisible = shown) }
            }
            MiscStatus.sessionEndedByUser -> note("the person at the Mac ended screen sharing")
            // A login or logout moved the session to another user's displays. A virtual display
            // belongs to the user session it was made in, so ask for ours again.
            MiscStatus.userSessionChanged -> reassertVirtualDisplays()
            MiscStatus.pasteboardChanged -> _pasteboardChanges.tryEmit(Unit)
            else -> {}
        }
    }

    private suspend fun handle(rectangle: dev.sebastiano.geppetto.ard.protocol.Rectangle) {
        val header = rectangle.header
        when (val body = rectangle.body) {
            is RectangleBody.DisplayLayout -> {
                val newLayout = body.layout
                note(
                    "layout: " + newLayout.screens.joinToString { "${it.pixelWidth} × ${it.pixelHeight}" } +
                        ", flags 0x" + newLayout.flags.rawValue.toString(16),
                )
                apply(newLayout)
            }
            is RectangleBody.MediaStream -> handle(MediaReply.parse(body.data))
            is RectangleBody.CursorImage -> {
                val update = cursors.apply(body.cacheID, header.x, header.y, header.width, header.height, body.deflated)
                if (update is CursorCache.Update.Shape) _cursor.update { it.copy(image = update.image) }
            }
            RectangleBody.CursorPosition -> movePointerFromRemote(header.x, header.y)
            is RectangleBody.Rekey -> throw ARDException.ProtocolViolation("the server re-keyed mid-session")
            is RectangleBody.Unusable -> note("stepped over ${header.encoding.description}: ${body.reason}")
            // In High Performance the picture is the media stream; whatever arrives this way is stepped over.
            else -> {}
        }
    }

    private suspend fun apply(newLayout: DisplayLayout) {
        val connection = connection ?: return
        layout = newLayout
        val isVirtual = DisplayLayout.Flags.onVirtualDisplay in newLayout.flags
        val screen = newLayout.screens.firstOrNull()
        synchronized(inputLock) {
            geometry = screen?.let {
                Geometry(
                    width = it.pixelWidth, height = it.pixelHeight, originX = it.pixelLeft, originY = it.pixelTop,
                    serverScale = if (it.serverScale > 0) it.serverScale else 1.0,
                    density = if (it.density > 0) it.density else 1.0,
                )
            }
            restingPointer = null
        }
        connection.setPixelFormat(PixelFormat.bgrx)
        armUpdates(newLayout)
        connection.send(ClientMessage.autoPasteboard(true))
        val state = negotiation ?: return
        if (isVirtual) {
            if (!state.layoutSinceChange && state.changeOutstanding) {
                // The Mac re-centres its pointer on the new displays and discards input meanwhile.
                holdInputAfterDisplayChange(clock.markNow() + options.timing.displayChangeInputHold)
            }
            state.layoutSinceChange = true
            state.reassertsWithoutVirtualLayout = 0
        } else if (state.reassertsWithoutVirtualLayout < 1) {
            state.reassertsWithoutVirtualLayout += 1
            reassertVirtualDisplays()
        } else {
            note("the layout is not of this session's display, and asking for it again did not bring it back")
        }
        offerIfReady()
    }

    /**
     * Arms the Mac's automatic updates. The picture never travels this way in High Performance;
     * the arming paces cursor shapes and layouts.
     */
    private fun armUpdates(layout: DisplayLayout) {
        val connection = connection ?: return
        if (options.armsWholeScreen) {
            val width = layout.framebufferWidth.coerceIn(0, 0xFFFF).toUShort()
            val height = layout.framebufferHeight.coerceIn(0, 0xFFFF).toUShort()
            connection.send(ClientMessage.framebufferUpdateRequest(true, 0u, 0u, width, height))
            connection.send(ClientMessage.autoFramebufferUpdate(Duration.ZERO, width, height))
        } else {
            // One pixel a second keeps cursor shapes and layouts coming without the Mac ever
            // sending the picture this way (as measured on 2026-12-08).
            connection.send(ClientMessage.autoFramebufferUpdate(1.seconds, 1u, 1u))
        }
    }

    private suspend fun handle(reply: MediaReply) {
        val state = negotiation ?: return
        when (reply) {
            is MediaReply.Ports -> {
                val video = reply.video
                val all = listOf(reply.audio, video)
                // Media comes from these ports to the same port numbers here, so each must be one
                // this side can bind, and no two the same.
                if (!all.all { it.toInt() >= 1024 } || all.toSet().size != all.size) {
                    note("the Mac named unusable media ports: sound ${reply.audio}, pictures $video")
                    finish(State.Ended("The Mac named media ports this device cannot use (sound ${reply.audio}, pictures $video).", canRetry = false))
                    return
                }
                if (state.offerOutstanding) {
                    // A Mac repeats its port message while it waits; the offer that is out is for them.
                    note("the Mac named its media ports again while an offer is out")
                    return
                }
                state.ports = MediaStreamReceiver.Ports(audio = reply.audio, video = listOf(video))
                state.portsAnnounced = true
                // Ports are named once a configuration has taken effect.
                state.changeOutstanding = false
                note("the Mac named its media ports: sound ${reply.audio}, pictures $video")
                if (!offerIfReady() && state.reassertPending) {
                    state.reassertPending = false
                    sendDisplayChange(isReassertion = true)
                }
            }
            is MediaReply.Answer -> {
                if (!state.offerOutstanding) {
                    note("the Mac answered an offer that is not out")
                    return
                }
                note("the Mac accepted the media offer")
                state.offerOutstanding = false
                state.portsAnnounced = false
                state.unansweredOffers = 0
                answeredAt = clock.markNow()
                // Apple's viewer sends its encoding list again after every answer.
                connection?.send(ClientMessage.setEncodings(Encoding.highPerformance))
                state.hasStreamed = true
                if (state.desired != state.applied) {
                    sendDisplayChange()
                } else if (state.reassertPending) {
                    state.reassertPending = false
                    sendDisplayChange(isReassertion = true)
                }
            }
            is MediaReply.Failure -> {
                note("the Mac refused the media offer: ${reply.failure}")
                val reason = when (reply.failure) {
                    MediaFailure.HeldByAnotherViewer -> "Another viewer is using this Mac's High Performance stream."
                    // Seen when another program held the Mac's UDP port 5900: Tailscale in userspace mode does.
                    MediaFailure.NoConfiguration ->
                        "The Mac could not start sound and picture. Another app on the Mac may be using the ports for them. " +
                            "If you connect over a VPN, check the Mac's VPN address."
                    is MediaFailure.Other -> "The Mac could not start the media stream (${reply.failure})."
                }
                finish(State.Ended(reason, canRetry = true))
            }
            is MediaReply.Unknown -> note("unknown media-stream message ${reply.type}")
        }
    }

    /**
     * Offers the stream when the Mac has named its ports for the display now laid out and no earlier
     * offer is unanswered. A second offer while one is starting breaks the Mac's capture.
     */
    private suspend fun offerIfReady(): Boolean {
        if (paused) return false
        val state = negotiation ?: return false
        val layout = layout ?: return false
        val ports = state.ports ?: return false
        val connection = connection ?: return false
        if (!state.portsAnnounced || state.offerOutstanding || DisplayLayout.Flags.onVirtualDisplay !in layout.flags) return false
        val screen = layout.screens.firstOrNull() ?: return false
        // Ports may come before the layout they are for. Without a layout since the request, the
        // one showing is the right one only if it already has the size asked for.
        if (!state.layoutSinceChange) {
            val applied = state.applied ?: return false
            if (screen.pixelWidth.toUInt() != applied.pixelWidth || screen.pixelHeight.toUInt() != applied.pixelHeight) return false
        }
        // The size of the stream is the framebuffer's, which is the one display's.
        val width = layout.framebufferWidth.coerceIn(0, 0xFFFF)
        val height = layout.framebufferHeight.coerceIn(0, 0xFFFF)
        val fresh = renewed(state.offer)
        val offer = fresh.copy(videos = fresh.videos.map { it.copy(width = width.toUShort(), height = height.toUShort()) })
        state.portsAnnounced = false
        state.offerOutstanding = true
        state.requestSerial += 1

        var current = receiver
        if (current != null && state.boundPorts != ports) {
            note("the Mac's media ports changed; binding the new ones")
            current.stop()
            receiver = null
            current = null
        }
        if (current == null) {
            current = try {
                bindReceiver(ports, offer)
            } catch (error: TransportException) {
                state.offerOutstanding = false
                val reason = if (error is TransportException.AddressInUse) {
                    "Another High Performance session from this device to this Mac is using its media ports."
                } else {
                    error.explanation
                }
                finish(State.Ended(reason, canRetry = true))
                return false
            }
            receiver = current
            // finish() may have run on another thread while the ports were bound; it has then
            // already let go of the receiver it saw, which was not this one.
            if (isFinished.get()) {
                current.stop()
                receiver = null
                return false
            }
            state.boundPorts = ports
        }
        state.offer = offer
        try {
            current.beginStream(offer)
        } catch (error: Exception) {
            state.offerOutstanding = false
            throw ARDException.ProtocolViolation("the media keys could not be set up: $error")
        }
        current.setPictureSize(0, offer.videos[0].width, offer.videos[0].height)
        streamSize = width to height
        answeredAt = null
        connection.send(offer.message())
        mediaWatchEpoch = mediaWatchEpoch?.let { clock.markNow() }
        note("offered media for $width × $height")
        startTimer(Request.OFFER)
        return true
    }

    /** Binds the media ports. A port released a moment ago may still be closing; that is retried briefly. */
    private suspend fun bindReceiver(ports: MediaStreamReceiver.Ports, offer: MediaOffer): MediaStreamReceiver {
        val transport = transport ?: throw TransportException.Unsupported("no datagram path")
        var attempt = 0
        while (true) {
            try {
                val created = MediaStreamReceiver(
                    transport, ports, offer,
                    acknowledgesOnAssembly = options.acknowledgesOnAssembly,
                    timeSource = clock,
                    diagnostics = diagnostics,
                ) { event -> handleMedia(event) }
                created.start()
                return created
            } catch (error: TransportException.AddressInUse) {
                attempt += 1
                if (attempt >= 5) throw error
                delay(20.milliseconds)
            }
        }
    }

    /**
     * Sends the desired display configuration. The change stops the stream, and the Mac answers with
     * a layout and its ports, on which the stream is offered again.
     */
    private fun sendDisplayChange(isReassertion: Boolean = false) {
        val state = negotiation ?: return
        val connection = connection ?: return
        connection.send(ClientMessage.setDisplayConfiguration(listOf(state.desired), dynamic = true))
        if (!isReassertion && mediaWatchEpoch != null) mediaWatchEpoch = clock.markNow()
        note((if (isReassertion) "asked again for a virtual display: " else "asked for a virtual display: ") + describe(state.desired))
        val sameDisplay = isReassertion && (state.applied == null || state.applied == state.desired)
        state.applied = state.desired
        state.changeOutstanding = true
        // Only a change while pictures arrive is one the user sees; the first display has its own
        // progress card.
        if (state.hasStreamed) {
            // Asking for the same display starts the stream again. During a resize that is still the resize.
            _picturePause.update { if (sameDisplay && it != PicturePause.RESIZE) PicturePause.RESTART else PicturePause.RESIZE }
        }
        state.layoutSinceChange = false
        state.requestSerial += 1
        startTimer(Request.CHANGE)
        // Input sent while the Mac makes the display is lost with the old one; it waits for the
        // new layout, and a while after it.
        holdInputAfterDisplayChange(clock.markNow() + options.timing.displayChangeTimeout)
    }

    /** Asks for the session's display again, now or once the request that is out is answered. */
    private fun reassertVirtualDisplays() {
        val state = negotiation ?: return
        if (!state.hasStreamed) return
        if (state.changeOutstanding || state.offerOutstanding) {
            state.reassertPending = true
            return
        }
        sendDisplayChange(isReassertion = true)
    }

    private enum class Request { CHANGE, OFFER }

    private fun startTimer(request: Request, limit: Duration? = null) {
        val serial = negotiation?.requestSerial ?: return
        val wait = limit ?: if (request == Request.CHANGE) options.timing.displayChangeTimeout else options.timing.offerTimeout
        scope.launch(engine) {
            delay(wait)
            expire(request, serial)
        }
    }

    private fun expire(request: Request, serial: Long) {
        val state = negotiation ?: return
        if (isFinished.get() || state.requestSerial != serial) return
        when (request) {
            Request.CHANGE -> {
                if (!state.changeOutstanding) return
                // The Mac ignored the configuration (some sizes it silently refuses).
                note("the Mac did not take up the display configuration in time")
                val unanswered = state.applied
                state.changeOutstanding = false
                state.applied = null
                state.reassertPending = false
                // Unless the change is asked for again below, the old stream goes on.
                _picturePause.value = null
                holdInputAfterDisplayChange(clock.markNow())
                if (!state.hasStreamed && unanswered != VirtualDisplayMode.opening) {
                    sendOpeningDisplay()
                } else if (state.hasStreamed && state.desired != unanswered) {
                    sendDisplayChange()
                }
            }
            Request.OFFER -> {
                if (!state.offerOutstanding) return
                note("the Mac did not answer the media offer in ${options.timing.offerTimeout}")
                state.offerOutstanding = false
                state.unansweredOffers += 1
                if (state.unansweredOffers > 1 || !state.hasStreamed) {
                    finish(State.Ended("The Mac did not start the picture stream.", canRetry = true))
                } else {
                    // A configuration brings fresh ports, and with them a fresh offer.
                    sendDisplayChange(isReassertion = true)
                }
            }
        }
    }

    /** Asks the Mac for a display of this size, as after a rotation or a resize. */
    fun requestDisplaySize(pointWidth: Int, pointHeight: Int, scale: Int) {
        scope.launch(engine) {
            val state = negotiation ?: return@launch
            val wanted = mode(pointWidth, pointHeight, scale)
            state.desired = wanted
            if (wanted == state.applied && !state.changeOutstanding && !state.offerOutstanding) return@launch
            // Earlier requests are superseded: only the newest size is worth applying. One that
            // arrives while a request is out is sent once that one is answered.
            if (state.hasStreamed && !state.changeOutstanding && !state.offerOutstanding) sendDisplayChange()
        }
    }

    /**
     * Stops the picture and sound stream while nobody can see it, so the Mac encodes and sends
     * nothing. The connection stays open; [resumeMedia] starts a new stream.
     *
     * There is no message that pauses a stream. A display configuration ends it, and the Mac then
     * waits with its ports named until an offer comes. Measured on a real Mac (2026-12-14): closing
     * the media ports alone, or dropping the media-stream encoding, left it sending about 250
     * datagrams a second; after the configuration it sent none.
     */
    fun pauseMedia() {
        scope.launch(engine) {
            if (paused || isFinished.get()) return@launch
            paused = true
            note("pausing the stream while the app is in the background")
            receiver?.stop()
            receiver = null
            negotiation?.boundPorts = null
            // A new display configuration ends the Mac's stream; the Mac then names its ports and
            // waits for an offer, which is not sent until the stream is wanted again.
            reassertVirtualDisplays()
        }
    }

    /** Starts a new stream after [pauseMedia], on fresh ports, as after a stall. */
    fun resumeMedia() {
        scope.launch(engine) {
            if (!paused || isFinished.get()) return@launch
            paused = false
            note("starting the stream again after a pause")
            val now = clock.markNow()
            // The watchdog judges the new stream from now, with its usual limits.
            if (mediaWatchEpoch != null) mediaWatchEpoch = now else firstPictureDeadline = now + options.timing.firstPictureTimeout
            answeredAt = null
            streamRestartedForStallAt = null
            // Ports the Mac named during the pause take an offer at once; otherwise ask for new ones.
            if (!offerIfReady()) reassertVirtualDisplays()
        }
    }

    /** Starts the stream afresh on the same connection: new ports and a new offer. */
    fun restartStream() {
        scope.launch(engine) { reassertVirtualDisplays() }
    }

    // Media (on the picture leg's thread)

    private fun handleMedia(event: MediaStreamEvent) {
        when (event) {
            is MediaStreamEvent.Picture -> {
                if (isFinished.get()) return
                val unit = event.unit
                val (width, height) = streamSize
                if (unit.isKeyframe) note("keyframe, ${unit.nalUnits.sumOf { it.size }} bytes")
                // The new display's stream starts with a keyframe; pictures still in flight from the
                // old one do not end the change.
                if (unit.isKeyframe) _picturePause.value = null
                setState(State.Streaming(width, height))
                if (mediaWatchEpoch == null) mediaWatchEpoch = clock.markNow()
                onPicture(Picture(unit.annexB, unit.timestamp, unit.isKeyframe, unit.isRefresh, width, height, unit.ssrc, unit))
            }
            is MediaStreamEvent.PictureLoss -> note("packets lost; asked the Mac for a picture to restart from")
            is MediaStreamEvent.Failed -> {
                note("media stream failed: ${event.error.explanation}")
                finish(lost(event.error.explanation.ifEmpty { "The picture stream failed." }))
            }
            is MediaStreamEvent.Audio -> if (!isFinished.get()) onSound?.invoke(event.payload, event.timestamp)
        }
    }

    /**
     * Tells the Mac the picture with this RTP timestamp decoded, so that it may predict a refresh
     * picture from it. [ssrc] is the decoded picture's own [Picture.ssrc]: an acknowledgement for a
     * stream the Mac has replaced since is ignored. Like the two requests below, it returns at once
     * and is sent on the session's dispatcher, so any thread may call it, the main thread included.
     */
    fun acknowledge(ssrc: UInt, rtpTimestamp: UInt) {
        sendFromSession { it.acknowledge(0, ssrc, rtpTimestamp) }
    }

    /** Asks for a keyframe, for a decoder that cannot go on. */
    fun requestKeyframe() {
        sendFromSession { it.requestKeyframe(0) }
    }

    /** Asks for a picture to go on from, for a decoder that dropped one but holds what it decoded before. */
    fun requestRefresh() {
        sendFromSession { it.requestRefresh(0) }
    }

    /** Sends to the Mac's media ports off the caller's thread, which may be one that must not touch the network. */
    private fun sendFromSession(send: (MediaStreamReceiver) -> Unit) {
        if (isFinished.get()) return
        scope.launch {
            val current = receiver ?: return@launch
            try {
                send(current)
            } catch (error: Exception) {
                // A request lost on the way is repeated by the receiver; an acknowledgement is only a hint.
                note("a request to the Mac's media ports failed: $error")
            }
        }
    }

    /** The picture leg's counters, once the stream has been offered. */
    val videoStatistics: MediaLegStatistics? get() = receiver?.videoStatistics(0)

    val audioStatistics: MediaLegStatistics? get() = receiver?.audioStatistics

    // Liveness

    /** Ends a session whose Mac has sent nothing for too long. */
    private suspend fun watchControl(connection: ARDConnection) {
        connection.awaitSilence(limit = options.timing.controlSilenceLimit, since = establishedAt, pollInterval = minOf(1.seconds, options.timing.controlSilenceLimit / 4))
        note("nothing has arrived from the Mac for ${options.timing.controlSilenceLimit}; the connection is gone")
        finish(lost("The Mac stopped responding."))
    }

    /** Watches the picture leg: blocked at the start, stalled or broken for good later. */
    private suspend fun watchMedia() {
        var checkedAt = clock.markNow()
        // The picture leg's counts when the stream was last started again, to measure loss since.
        var countsAtRestart = 0L to 0L
        var checksSinceTraffic = 0
        while (scope.isActive && !isFinished.get()) {
            delay(options.timing.healthCheckInterval)
            val now = clock.markNow()
            // A check far later than asked means this process was frozen (Android does that to an
            // app in the background). Its unread packets say nothing about the path: start counting again.
            val gap = now - checkedAt
            checkedAt = now
            // A paused stream sends nothing, which says nothing about the path.
            if (paused) continue
            if (gap > options.timing.healthCheckInterval + FROZEN_MARGIN) {
                note("this process was not running for $gap; watching the pictures again from now")
                if (mediaWatchEpoch != null) mediaWatchEpoch = now
                // A session still starting gets back the time it lost.
                firstPictureDeadline += gap
                answeredAt = answeredAt?.plus(gap)
                streamRestartedForStallAt = null
                continue
            }
            val receiver = receiver
            val statistics = receiver?.videoStatistics(0)
            val epoch = mediaWatchEpoch
            if (epoch == null) {
                // Starting: the attempt's own limits.
                val answered = answeredAt
                if (answered != null && statistics != null && now - answered >= options.timing.mediaArrivalLimit) {
                    val heard = statistics.lastAuthenticPacket
                    if (heard == null || heard <= answered) {
                        note("nothing arrived in ${options.timing.mediaArrivalLimit} after the answer: the media path is blocked")
                        finish(State.Ended("The Mac's pictures do not reach this device. A firewall or VPN may block them.", canRetry = true))
                        return
                    }
                }
                if (now >= firstPictureDeadline) {
                    note("no picture in time; ${describeStart()}")
                    val lost = statistics?.lostShareSince() ?: 0.0
                    finish(State.Ended(heavyLossReason(lost) ?: "No picture arrived from the Mac. If another remote desktop app is connected to it, close that app and try again.", canRetry = true))
                    return
                }
                continue
            }
            if (++checksSinceTraffic >= CHECKS_PER_TRAFFIC_NOTE) {
                checksSinceTraffic = 0
                noteTraffic()
            }
            if (statistics == null) continue
            val cause = when (statistics.health(now, epoch, options.timing.mediaSilenceLimit, options.timing.mediaRepairLimit)) {
                MediaLegStatistics.Health.HEALTHY -> continue
                MediaLegStatistics.Health.SILENT -> "nothing has arrived for ${options.timing.mediaSilenceLimit}; the media path is gone"
                MediaLegStatistics.Health.UNREPAIRED -> "no whole picture for ${options.timing.mediaRepairLimit}; the path loses too much"
            }
            note(cause)
            val last = streamRestartedForStallAt
            if (last == null || now - last >= options.timing.stallRestartMemory) {
                streamRestartedForStallAt = now
                mediaWatchEpoch = now
                countsAtRestart = statistics.packets to statistics.expectedPackets
                note("starting the stream again on the same connection")
                reassertVirtualDisplays()
            } else {
                val lost = statistics.lostShareSince(countsAtRestart.first, countsAtRestart.second)
                finish(lost(heavyLossReason(lost) ?: "The Mac's pictures stopped."))
                return
            }
        }
    }

    /** How far the start got, for a session that never showed a picture. On [engine]. */
    private fun describeStart(): String {
        val state = negotiation ?: return "nothing was negotiated"
        val layout = layout
        val own = layout != null && DisplayLayout.Flags.onVirtualDisplay in layout.flags
        return "layout ${if (layout == null) "never came" else if (own) "is of this session's display" else "is not of this session's display"}, " +
            "new layout since the request: ${state.layoutSinceChange}, ports known: ${state.ports != null}, " +
            "ports waiting for an offer: ${state.portsAnnounced}, offer unanswered: ${state.offerOutstanding}, " +
            "an offer was accepted: ${state.hasStreamed}, display request open: ${state.changeOutstanding}"
    }

    /** Counts of what came and went, never what it was. */
    private fun noteTraffic() {
        val picture = receiver?.videoStatistics(0)
        val (presses, held) = synchronized(inputLock) { buttonPresses to heldInput.size }
        if (picture == null && presses == 0) return
        note(
            "traffic: ${picture?.packets ?: 0} of ${picture?.expectedPackets ?: 0} picture packets, ${picture?.pictures ?: 0} pictures, " +
                "${picture?.keyframes ?: 0} keyframes, ${picture?.losses ?: 0} restarts after a loss, ${picture?.rejected ?: 0} rejected, " +
                "${picture?.bandwidthEstimate ?: 0} kbit/s; $presses clicks sent, $held input messages held back",
        )
    }

    /**
     * Why pictures fail on a path that loses [lostShare] of them: a keyframe is sent as dozens of
     * packets and needs every one. `null` when the loss is too small to blame.
     */
    private fun heavyLossReason(lostShare: Double): String? {
        if (lostShare < MediaLegStatistics.HEAVY_LOSS) return null
        note("${(lostShare * 100).roundToInt()}% of picture packets were lost")
        return lossReason(lostShare)
    }

    // Input (ARDSessionCore)

    /** Where the display sits in what the Mac addresses pointer events in. */
    private data class Geometry(
        val width: Int,
        val height: Int,
        val originX: Int,
        val originY: Int,
        /** Server-side scaling in force; the Mac reads pointer positions in unscaled pixels. */
        val serverScale: Double,
        /** Pixels per point. */
        val density: Double,
    )

    private class RestingPointer(val at: Pair<Int, Int>, val nudge: Pair<Int, Int>, val movedAt: TimeSource.Monotonic.ValueTimeMark)

    private val inputLock = Any()

    @Volatile
    private var inputCipher: InputCipher? = null
    private var geometry: Geometry? = null
    private var inputHeldUntil: TimeSource.Monotonic.ValueTimeMark = clock.markNow() + 1000.seconds
    private var displayChangeHoldUntil: TimeSource.Monotonic.ValueTimeMark? = null
    private val heldInput = ArrayList<ByteArray>()
    private var inputFlush: Job? = null
    private val keysDown = LinkedHashSet<UInt>()
    private var buttonsDown = 0
    private var lastPointer = 0 to 0
    private var lastInputAt: TimeSource.Monotonic.ValueTimeMark? = null
    private var restingPointer: RestingPointer? = null
    private var pointerNudge: Job? = null
    private var keyRepeat: Job? = null
    private var scrollRemainder = 0.0 to 0.0

    /** How many times a button went down, for the log. Under [inputLock]. */
    private var buttonPresses = 0

    private val inputOpensAt: TimeSource.Monotonic.ValueTimeMark
        get() = displayChangeHoldUntil?.let { maxOf(it, inputHeldUntil) } ?: inputHeldUntil

    /** Moves the Mac's pointer to ([x], [y]) in the display's pixels. */
    fun movePointer(x: Int, y: Int) = pointer(buttonsAfter = null, x, y)

    fun pressPointer(button: PointerButton, x: Int, y: Int) = pointer(buttonsAfter = { it or button.mask }, x, y)

    fun releasePointer(button: PointerButton, x: Int, y: Int) = pointer(buttonsAfter = { it and button.mask.inv() }, x, y)

    private fun pointer(buttonsAfter: ((Int) -> Int)?, x: Int, y: Int) {
        val messages = ArrayList<ByteArray>()
        synchronized(inputLock) {
            if (isFinished.get()) return
            val position = wirePosition(x, y) ?: lastPointer
            val buttons = buttonsAfter?.invoke(buttonsDown) ?: buttonsDown
            val isMove = buttons == buttonsDown
            if (buttons and buttonsDown.inv() != 0) buttonPresses += 1
            val moved = position != lastPointer
            lastPointer = position
            buttonsDown = buttons
            messages += pointerMessage(buttons, position.first, position.second)
            // Not after a press or release: a move between the clicks of a double click would change what it does.
            if (!isMove || buttons != 0) {
                restingPointer = null
            } else if (moved && options.timing.pointerNudgeDelay != null) {
                restingPointer = nudge(position)?.let { RestingPointer(position, it, clock.markNow()) }
                if (restingPointer != null) schedulePointerNudge()
            }
            deliverInput(messages)
        }
        val geometry = synchronized(inputLock) { geometry }
        if (geometry != null) {
            _cursor.update { it.copy(position = PixelPoint(x.toDouble(), y.toDouble())) }
        }
    }

    /** Scrolls by ([dx], [dy]) points, with the Mac's sign: positive scrolls up and to the left. */
    fun scroll(dx: Float, dy: Float) {
        synchronized(inputLock) {
            if (isFinished.get()) return
            restingPointer = null
            val x = dx + scrollRemainder.first
            val y = dy + scrollRemainder.second
            val wholeX = x.toInt()
            val wholeY = y.toInt()
            scrollRemainder = (x - wholeX) to (y - wholeY)
            if (wholeX == 0 && wholeY == 0) return
            val (px, py) = lastPointer
            deliverInput(listOf(ClientMessage.scroll(deltaX = wholeX, deltaY = wholeY, x = px.toUShort(), y = py.toUShort())))
        }
    }

    /**
     * Presses or releases one X11 keysym. A key that stays down repeats, as macOS repeats it: the
     * Mac does not repeat a key a viewer holds. A second press of a key already down is ignored.
     */
    fun key(keysym: Int, down: Boolean) {
        val symbol = keysym.toUInt()
        synchronized(inputLock) {
            if (isFinished.get()) return
            if (down) {
                if (!keysDown.add(symbol)) return
                deliverInput(listOf(keyMessage(symbol, true)))
                keyRepeat?.cancel()
                keyRepeat = if (repeats(symbol)) startRepeating(symbol) else null
            } else {
                if (!keysDown.remove(symbol)) return
                keyRepeat?.cancel()
                keyRepeat = null
                deliverInput(listOf(keyMessage(symbol, false)))
            }
        }
    }

    /** Types [text]: each character's keysyms pressed and released in turn. */
    fun type(text: String) {
        synchronized(inputLock) {
            if (isFinished.get()) return
            val messages = ArrayList<ByteArray>()
            var index = 0
            while (index < text.length) {
                val end = text.offsetByCodePoints(index, 1)
                val character = text.substring(index, end)
                index = end
                for (keysym in X11Keysym.keysyms(character, X11Keysym.ModifierStyle.mac)) {
                    messages += keyMessage(keysym, true)
                    messages += keyMessage(keysym, false)
                }
            }
            deliverInput(messages)
        }
    }

    // Pasteboard

    /**
     * Asks the Mac for its pasteboard and waits for the reply, for a while: a fetch nobody answers
     * fails after [PASTEBOARD_FETCH_LIMIT].
     */
    suspend fun fetchPasteboard(): List<ClipboardItem> {
        val connection = connection ?: throw IllegalStateException("not connected")
        val token = nextPasteboardToken.getAndIncrement().toUInt()
        val waiter = CompletableDeferred<List<ClipboardItem>>()
        pasteboardWaiters[token] = waiter
        try {
            connection.send(ClientMessage.pasteboardFetch(token))
            return withTimeout(PASTEBOARD_FETCH_LIMIT) { waiter.await() }
        } finally {
            pasteboardWaiters.remove(token)
        }
    }

    private fun deliverPasteboard(data: PasteboardData) {
        val waiter = pasteboardWaiters.remove(data.token) ?: return
        try {
            waiter.complete(PasteboardArchive.items(data))
        } catch (error: WireException) {
            waiter.completeExceptionally(error)
        }
    }

    /**
     * Puts [items] on the Mac's pasteboard. Throws [PasteboardTooLargeException] when even their
     * text is more than a Mac is sent.
     */
    fun sendPasteboard(items: List<ClipboardItem>) {
        if (isFinished.get()) return
        val message = PasteboardArchive.message(items)
        connection?.send(message)
    }

    /** Lets go of every key and button held on the Mac. */
    fun releaseAll() {
        synchronized(inputLock) { deliverInput(releaseEverything()) }
    }

    private fun repeats(keysym: UInt): Boolean {
        // Modifiers (Shift through Hyper) and the lock keys never repeat.
        if (keysym in 0xffe1u..0xffeeu) return false
        if (keysym == 0xff7fu || keysym == 0xff14u) return false
        return true
    }

    private fun startRepeating(keysym: UInt): Job = scope.launch {
        delay(options.timing.keyRepeatDelay)
        while (isActive) {
            synchronized(inputLock) {
                if (isFinished.get() || keysym !in keysDown) return@launch
                // While input is held, a repeat would only pile up and arrive as a burst: skip it.
                if (connection != null && heldInput.isEmpty() && clock.markNow() >= inputOpensAt) {
                    deliverInput(listOf(keyMessage(keysym, true)))
                }
            }
            delay(options.timing.keyRepeatInterval)
        }
    }

    /** The position in what the Mac reads pointer events in, or `null` before there is a display. */
    private fun wirePosition(x: Int, y: Int): Pair<Int, Int>? {
        val geometry = geometry ?: return null
        val localX = x.coerceIn(0, maxOf(0, geometry.width - 1))
        val localY = y.coerceIn(0, maxOf(0, geometry.height - 1))
        val wireX = ((geometry.originX + localX) / geometry.serverScale).toInt().coerceIn(0, 0xFFFF)
        val wireY = ((geometry.originY + localY) / geometry.serverScale).toInt().coerceIn(0, 0xFFFF)
        return wireX to wireY
    }

    /**
     * Where to nudge the pointer from: one point along an axis on which it is not at the display's
     * edge, and not onto an edge, so that it neither leaves nor enters a hot corner.
     */
    private fun nudge(position: Pair<Int, Int>): Pair<Int, Int>? {
        val geometry = geometry ?: return null
        val point = maxOf(1, Math.round(geometry.density).toInt())
        fun inside(origin: Int, length: Int): IntRange? {
            val first = Math.floor(origin / geometry.serverScale).toInt()
            val last = Math.floor((origin + length - 1) / geometry.serverScale).toInt()
            if (last - first < 2) return null
            return (first + 1) until last
        }
        fun step(value: Int, range: IntRange?): Int? {
            if (range == null || value !in range) return null
            return listOf(value + point, value - point).firstOrNull { it in range }
        }
        step(position.first, inside(geometry.originX, geometry.width))?.let { return it to position.second }
        step(position.second, inside(geometry.originY, geometry.height))?.let { return position.first to it }
        return null
    }

    /**
     * Moves the Mac's pointer a point aside and straight back once it has rested after a move, so
     * that the Mac sends the cursor shape the move led to.
     *
     * A Mac's agent looks for a new cursor shape only when it sees a mouse move, and it sees each
     * move before the app under the pointer has changed the cursor for it. Without a further move,
     * the shape the last move of a gesture led to never reaches the viewer.
     */
    private fun schedulePointerNudge() {
        val delayTime = options.timing.pointerNudgeDelay ?: return
        if (pointerNudge?.isActive == true) return
        pointerNudge = scope.launch {
            var due = delayTime
            while (true) {
                delay(due)
                val later: Duration? = synchronized(inputLock) {
                    val rest = restingPointer ?: return@launch
                    val sinceMove = rest.movedAt.elapsedNow()
                    // A newer move put the deadline back.
                    if (sinceMove < delayTime) return@synchronized delayTime - sinceMove
                    restingPointer = null
                    if (isFinished.get() || buttonsDown != 0 || lastPointer != rest.at) return@launch
                    val messages = listOf(
                        pointerMessage(0, rest.nudge.first, rest.nudge.second),
                        pointerMessage(0, rest.at.first, rest.at.second),
                    )
                    deliverInput(messages)
                    null
                }
                due = later ?: return@launch
            }
        }
    }

    private fun movePointerFromRemote(x: UShort, y: UShort) {
        val point = x.toInt() to y.toInt()
        val scale = synchronized(inputLock) {
            // The Mac reports this viewer's own moves too, once they have taken effect.
            if (point == lastPointer) return
            lastPointer = point
            restingPointer = null
            geometry?.serverScale ?: 1.0
        }
        _cursor.update { current ->
            current.copy(
                position = PixelPoint(point.first * scale, point.second * scale),
                remoteMoves = current.remoteMoves + 1uL,
            )
        }
    }

    /** Sends input messages now, or holds them until the Mac takes input. Order is kept either way. Under [inputLock]. */
    private fun deliverInput(messages: List<ByteArray>) {
        if (messages.isEmpty()) return
        val connection = connection
        val now = clock.markNow()
        if (connection == null || now < inputOpensAt || heldInput.isNotEmpty()) {
            heldInput += messages
            scheduleInputFlush()
            return
        }
        for (message in messages) connection.send(message)
    }

    /** Holds input around a display change until [instant], replacing the hold of an earlier one. */
    private fun holdInputAfterDisplayChange(instant: TimeSource.Monotonic.ValueTimeMark) {
        synchronized(inputLock) {
            displayChangeHoldUntil = instant
            inputFlush?.cancel()
            inputFlush = null
            if (heldInput.isNotEmpty()) scheduleInputFlush()
        }
    }

    /** Under [inputLock]. */
    private fun scheduleInputFlush() {
        if (inputFlush?.isActive == true) return
        val wait = inputOpensAt - clock.markNow()
        inputFlush = scope.launch {
            delay(maxOf(wait, 1.milliseconds))
            flushHeldInput()
        }
    }

    private fun flushHeldInput() {
        synchronized(inputLock) {
            inputFlush = null
            if (isFinished.get()) return
            val connection = connection
            // The hold may have been extended meanwhile, or the connection may not be up yet.
            if (connection == null || clock.markNow() < inputOpensAt) {
                if (heldInput.isNotEmpty()) scheduleInputFlush()
                return
            }
            for (message in heldInput) connection.send(message)
            heldInput.clear()
        }
    }

    private fun releaseEverything(): List<ByteArray> {
        restingPointer = null
        keyRepeat?.cancel()
        keyRepeat = null
        val messages = ArrayList<ByteArray>()
        for (keysym in keysDown) messages += keyMessage(keysym, false)
        keysDown.clear()
        if (buttonsDown != 0) {
            buttonsDown = 0
            messages += pointerMessage(0, lastPointer.first, lastPointer.second)
        }
        return messages
    }

    /** The microseconds since the key or pointer event before this one, as an encrypted event carries them. */
    private fun elapsedMicroseconds(): UInt {
        val now = clock.markNow()
        val last = lastInputAt
        lastInputAt = now
        if (last == null) return 0u
        return (now - last).inWholeMicroseconds.coerceIn(0, UInt.MAX_VALUE.toLong()).toUInt()
    }

    /** One key event on the wire: encrypted when the session can, as Screen Sharing.app sends it. */
    private fun keyMessage(keysym: UInt, isDown: Boolean): ByteArray {
        val cipher = inputCipher ?: return ClientMessage.keyEvent(keysym, isDown)
        val block = EncryptedInputEvent.keyBlock(keysym, isDown, elapsedMicroseconds())
        return cipher.message(EncryptedInputEvent.plainFlags, block)
    }

    private fun pointerMessage(buttonMask: Int, x: Int, y: Int): ByteArray {
        val mask = buttonMask.toUByte()
        val cipher = inputCipher ?: return ClientMessage.pointerEvent(mask, x.toUShort(), y.toUShort())
        val block = EncryptedInputEvent.pointerBlock(mask, x.toUShort(), y.toUShort(), elapsedMicroseconds())
        return cipher.message(EncryptedInputEvent.plainFlags, block)
    }

    // Teardown

    /** Ends the session: lets go of held input, stops the stream and closes the connection. */
    fun close() {
        finish(State.Ended("Disconnected.", canRetry = true))
    }

    /** Waits until the connection of a session that has ended is closed. */
    suspend fun awaitClosed() {
        closed.await()
    }

    /** Moves to [new], unless the session has already ended: an ended session stays ended. */
    private fun setState(new: State) {
        _state.update { if (it is State.Ended) it else new }
    }

    /** Ends the session. [logged] replaces the reason in the log when the reason names a person. */
    private fun finish(reason: State.Ended, logged: String = reason.reason) {
        if (!isFinished.compareAndSet(false, true)) return
        noteTraffic()
        note("session ended: $logged")
        _picturePause.value = null
        val releases = synchronized(inputLock) {
            val releases = releaseEverything()
            inputFlush?.cancel()
            pointerNudge?.cancel()
            heldInput.clear()
            releases
        }
        val connection = connection
        // Let go of held keys and buttons before the connection closes.
        if (connection != null) for (message in releases) connection.send(message)
        receiver?.stop()
        receiver = null
        password = null
        for (waiter in pasteboardWaiters.values) waiter.cancel()
        pasteboardWaiters.clear()
        fileTransfers.close()
        _state.value = reason
        ownSessionChosen.cancel()
        // Closing runs outside the session's scope, which is cancelled here.
        CoroutineScope(Dispatchers.IO).launch {
            try {
                connection?.close(options.timing.closeDrainLimit)
            } finally {
                closed.complete(Unit)
            }
        }
        scope.coroutineContext[Job]?.cancel()
    }
}

/** How much later than asked a health check may come before the process counts as having been frozen. */
private val FROZEN_MARGIN = 3.seconds

/** Health checks between two notes of the traffic: about half a minute. */
private const val CHECKS_PER_TRAFFIC_NOTE = 30

/**
 * What a viewer is told when [lostShare] of the Mac's picture packets never reach it. It says what
 * was measured and no more: where on the path they are lost is not known from this side.
 */
internal fun lossReason(lostShare: Double): String {
    val percent = (lostShare * 100).roundToInt().coerceIn(1, 100)
    return "About $percent% of the Mac's picture packets never reached this device, so no whole picture could be shown."
}

/** How long a pasteboard fetch waits for the Mac's answer. */
private val PASTEBOARD_FETCH_LIMIT = 10.seconds
