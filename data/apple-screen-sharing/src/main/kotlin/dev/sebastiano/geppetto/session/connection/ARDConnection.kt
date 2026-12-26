// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDConnection.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin with coroutines. The actor is a Mutex around the reading
// side (handshake and nextEvent), with a lock for the parser so that setPixelFormat, like a
// reentrant actor call, does not wait for a pending read. The key log is not limited to debug
// builds: it is off unless a caller sets it. Adds the control channel's liveness check
// (silence, awaitSilence), which upstream keeps in ARDSessionCore.checkControlHealth.
package dev.sebastiano.geppetto.session.connection

import dev.sebastiano.geppetto.ard.crypto.DiffieHellmanLogin
import dev.sebastiano.geppetto.ard.crypto.RandomSource
import dev.sebastiano.geppetto.ard.crypto.RecordKeys
import dev.sebastiano.geppetto.ard.crypto.RecordOpener
import dev.sebastiano.geppetto.ard.crypto.SRPLogin
import dev.sebastiano.geppetto.ard.crypto.SystemRandomSource
import dev.sebastiano.geppetto.ard.crypto.VNCPasswordLogin
import dev.sebastiano.geppetto.ard.protocol.ClientInitFlags
import dev.sebastiano.geppetto.ard.protocol.ClientMessage
import dev.sebastiano.geppetto.ard.protocol.ClientMessageType
import dev.sebastiano.geppetto.ard.protocol.PixelFormat
import dev.sebastiano.geppetto.ard.protocol.ProtocolVersion
import dev.sebastiano.geppetto.ard.protocol.RectangleBody
import dev.sebastiano.geppetto.ard.protocol.SecurityOffer
import dev.sebastiano.geppetto.ard.protocol.SecurityType
import dev.sebastiano.geppetto.ard.protocol.ServerEvent
import dev.sebastiano.geppetto.ard.protocol.ServerInit
import dev.sebastiano.geppetto.ard.protocol.ServerMessageParser
import dev.sebastiano.geppetto.ard.protocol.SessionSelectAnswer
import dev.sebastiano.geppetto.ard.protocol.SessionSelectCommand
import dev.sebastiano.geppetto.ard.protocol.SessionSelectOffer
import dev.sebastiano.geppetto.ard.protocol.SessionSelectResult
import dev.sebastiano.geppetto.ard.protocol.ViewerMode
import dev.sebastiano.geppetto.ard.protocol.ViewerVersions
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.session.transport.ByteStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One control connection to a Mac: the handshake, the record layer, and the message stream.
 *
 * This is the layer below a session. It knows how to get to an encrypted, authenticated
 * connection and how to exchange messages over it; what the messages are used for is the caller's
 * business.
 *
 * @param ioDispatcher Runs the outbound writer.
 * @param computeDispatcher Runs the login's big-number arithmetic, off the caller's thread.
 * @param timeSource The clock [lastReceivedAt] is read on.
 */
class ARDConnection(
    private val stream: ByteStream,
    private val configuration: Configuration = Configuration(),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    data class Configuration(
        /** Ask for the session-select exchange when someone else is at the console. */
        val requestsSessionSelect: Boolean = false,
        val viewerMode: ViewerMode = ViewerMode.control,
        /** Have the Mac watch its pasteboard and announce changes. */
        val watchesPasteboard: Boolean = true,
        /**
         * Ask for the encrypted record layer. Apple's own viewer leaves the session in clear after
         * the login unless told otherwise; this client always encrypts outside of experiments.
         */
        val encryptsSession: Boolean = true,
        /** Identify the viewer to the Mac. Without it the Mac sends no status notifications. */
        val sendsViewerInfo: Boolean = true,
        /**
         * Log in only with SRP, which proves the Mac holds the password; a Mac offering only
         * type 30 is refused before the password is sent. For a Mac known to offer SRP, where
         * its absence means something in the middle stripped it.
         */
        val requiresSRP: Boolean = false,
        /**
         * Refuse a session that would not be encrypted: logins that agree no key (the classic VNC
         * password) are not used, and a server that will not encrypt the session is refused
         * before anything but the login is sent. For a computer whose sessions were encrypted before.
         */
        val requiresEncryption: Boolean = false,
        /** Source of secret random bytes. Replaced in tests to make exchanges reproducible. */
        val random: RandomSource = SystemRandomSource(),
        /**
         * The login types to choose from, most preferred first. For protocol experiments; the
         * default is [supportedSecurityTypes].
         */
        val securityTypes: List<SecurityType> = supportedSecurityTypes,
        /**
         * Receives the session's secret keys as text lines, so that a capture of this client's own
         * traffic can be decrypted. Never set it in a release build.
         */
        val keyLog: ((String) -> Unit)? = null,
        /** The versions ViewerInfo gives. For protocol experiments. */
        val viewerVersions: ViewerVersions = ClientMessage.viewerVersions,
    )

    /** What the handshake established. */
    data class Established(
        val serverInit: ServerInit,
        val offeredSecurityTypes: List<SecurityType>,
        val usedSecurityType: SecurityType,
        /** Whether the record layer encrypts the session. */
        val isEncrypted: Boolean = true,
        /**
         * The key for `EncryptedInputEvent` messages (the record layer's), when the session is
         * encrypted and the server takes them.
         */
        val inputKey: ByteArray? = null,
    )

    /** What the first half of the handshake established. */
    data class LoggedIn(
        val serverInit: ServerInit,
        val offeredSecurityTypes: List<SecurityType>,
        val usedSecurityType: SecurityType,
        /** Present when someone else is using the Mac's display and the viewer asked to choose. */
        val sessionSelect: SessionSelectOffer?,
    )

    /** Serialises the reading side, as upstream's actor does. */
    private val ioMutex = Mutex()

    /** Guards the parser, which [setPixelFormat] changes while a read may be pending. */
    private val parserLock = Any()

    /**
     * The login's key: what the rekey and session-select credentials are wrapped under. None
     * after a VNC-password login.
     */
    private var wrapKey: ByteArray? = null
    private var loggedIn: LoggedIn? = null
    private val outbound = ARDOutbound(stream, dispatcher = ioDispatcher) {
        // A failed write shows up as a failed read moments later; nothing to do here.
    }
    private val wire = InboundBuffer()
    private val plain = InboundBuffer()
    private var opener: RecordOpener? = null
    private val parser = ServerMessageParser()
    private val isClosed = AtomicBoolean(false)

    @Volatile
    private var isEstablished = false

    @Volatile
    private var lastReceipt: ComparableTimeMark = timeSource.markNow()

    private var hasCheckedServerVersion = false

    /**
     * When bytes last arrived from the Mac. A Mac sends a status message about every two seconds
     * whatever else is going on, so a long silence means the path or the Mac is gone.
     */
    val lastReceivedAt: ComparableTimeMark get() = lastReceipt

    companion object {
        /**
         * Login types this client can perform, most preferred first. SRP proves the Mac as well as
         * the viewer, and never exposes the password; type 30 does neither, and is used only with a
         * Mac that does not offer SRP. (Falling back after a failed SRP login would hand a machine in
         * the middle the password, so it is never done.)
         *
         * Type 2, the classic VNC password, comes last and only where a Mac offers neither of the
         * others. It proves nothing about the Mac, and it agrees no key: a Mac cannot start the record
         * layer after it, so the whole session, input and pasteboard included, travels in clear.
         */
        val supportedSecurityTypes: List<SecurityType> = listOf(SecurityType.srp, SecurityType.diffieHellman, SecurityType.vncPassword)

        /**
         * How often a Mac sends its heartbeat (status 4), in every mode, idle or not. The viewer
         * sends none; it watches for the Mac's.
         */
        val heartbeatInterval: Duration = 2100.milliseconds

        /** How long the Mac may send nothing at all before the connection counts as lost. */
        val controlSilenceLimit: Duration = 15.seconds

        /**
         * Whether a server offering [types] is a Mac rather than another server of Apple's protocol,
         * such as wayshare on Linux. Every Mac seen offers types 30 and 33 beside 36; wayshare offers 36
         * alone (adding 30 only in a development mode this does not cover). The two differ in framing
         * and timing, never in what is checked: a wrong guess costs the login, not the password.
         */
        internal fun isMac(offering: List<SecurityType>): Boolean =
            offering.contains(SecurityType.diffieHellman) || offering.contains(SecurityType.rsa)

        private const val READ_SIZE = 1 shl 18

        /** How much later than asked a check may come before the process counts as having been frozen. */
        private val FROZEN_MARGIN: Duration = 3.seconds
    }

    // Handshake

    /**
     * Runs the whole opening exchange: version, login, initialisation, and the switch to the
     * encrypted record layer. On return, both directions are encrypted and the Mac knows the
     * viewer; the caller picks a mode next. A Mac that offers session select (only when
     * [Configuration.requestsSessionSelect] is set) makes this fail; use [logIn], [selectSession]
     * and [open] for that.
     */
    suspend fun handshake(username: String, password: String): Established {
        val loggedIn = logIn(username, password)
        if (loggedIn.sessionSelect != null) {
            throw ARDException.Unsupported("the Mac asks how to share its display, and nobody is here to answer")
        }
        return open()
    }

    /**
     * Reads the version the server opens with and refuses anything but Apple's 003.889, before
     * anything is sent: what is not a Mac is left to another back end. [logIn] does this itself if
     * it has not been done; doing it first lets a caller ask for the Mac's credentials only once it
     * knows a Mac is answering.
     */
    suspend fun expectAppleServer() {
        ioMutex.withLock { expectAppleServerLocked() }
    }

    private suspend fun expectAppleServerLocked() {
        if (hasCheckedServerVersion) return
        val serverVersion = read { ProtocolVersion.parse(it) }
        if (serverVersion != ProtocolVersion.apple) {
            throw ARDException.OtherProtocol("The computer isn’t a Mac with Screen Sharing (it speaks RFB ${serverVersion.description}).")
        }
        hasCheckedServerVersion = true
    }

    /**
     * The first half of the opening exchange: version, login, ClientInit and ServerInit, and the
     * Mac's session-select offer if it sends one.
     */
    suspend fun logIn(username: String, password: String): LoggedIn = ioMutex.withLock {
        expectAppleServerLocked()
        outbound.send(ProtocolVersion.apple.encoded)

        val offered = when (val offer = read { SecurityOffer.parse(it) }) {
            is SecurityOffer.Refused -> throw ARDException.Refused(offer.reason)
            is SecurityOffer.Types -> offer.types
        }
        // A classic VNC password agrees no key, so a session after it cannot be encrypted.
        val usable = if (configuration.requiresEncryption) {
            configuration.securityTypes.filter { it != SecurityType.vncPassword }
        } else {
            configuration.securityTypes
        }
        val chosen = usable.firstOrNull { it in offered }
        if (chosen == null) {
            if (configuration.requiresEncryption && configuration.securityTypes.any { it in offered }) {
                throw ARDException.NotEncrypted("the server offers only a login after which the session cannot be encrypted (offered $offered)")
            }
            throw ARDException.Unsupported("the server offers no login this client can perform (offered $offered)")
        }
        if (chosen != SecurityType.srp && configuration.requiresSRP) {
            throw ARDException.Unsupported("the server offers no login that proves its identity (offered $offered)")
        }
        // SRP's first message begins with the type byte and goes with it in one write (see
        // logInWithSRP); the other logins wait for the Mac after the type.
        if (chosen != SecurityType.srp) outbound.send(byteArrayOf(chosen.rawValue.toByte()))

        val wrapKey: ByteArray? = when (chosen) {
            SecurityType.srp -> logInWithSRP(username, password)
            SecurityType.vncPassword -> {
                logInWithVNCPassword(password)
                null
            }
            else -> logInWithDiffieHellman(username, password)
        }

        val result = read { it.u32() }
        if (result != 0u) {
            // To a 003.889 viewer the Mac sends the result word alone: no reason follows.
            throw ARDException.AuthenticationFailed
        }

        var flags = ClientInitFlags.shared + ClientInitFlags.extended
        if (configuration.requestsSessionSelect) flags += ClientInitFlags.sessionSelect
        outbound.send(ClientMessage.clientInit(flags))
        val serverInit = read { ServerInit.parse(it, extended = true) }
        val serverFlags = serverInit.flags
            ?: throw ARDException.Unsupported("the server did not answer with Apple's extended initialisation")
        synchronized(parserLock) { parser.pixelFormat = serverInit.pixelFormat }
        var offer: SessionSelectOffer? = null
        if (ServerInit.Flags.sessionSelectFollows in serverFlags) {
            if (!configuration.requestsSessionSelect) {
                throw ARDException.ProtocolViolation("the Mac sent a session-select offer that was not asked for")
            }
            offer = read { SessionSelectOffer.parse(it) }
        }
        this.wrapKey = wrapKey
        val loggedIn = LoggedIn(serverInit, offered, chosen, offer)
        this.loggedIn = loggedIn
        loggedIn
    }

    /**
     * Answers the Mac's session-select offer, and waits for its verdict. Asking the console user
     * waits for as long as they take to answer; close the connection (or cancel) to give up. After
     * [SessionSelectResult.Declined] the offer stands again and may be answered again.
     */
    suspend fun selectSession(
        command: SessionSelectCommand,
        viewerName: String,
        username: String,
        password: String,
    ): SessionSelectResult = ioMutex.withLock {
        if (loggedIn?.sessionSelect == null || isEstablished) {
            throw ARDException.ProtocolViolation("no session-select offer to answer")
        }
        var credentials = ByteArray(0)
        if (command == SessionSelectCommand.logInAsSelf) {
            // The credentials are sealed under the login's key, which a VNC-password login has not.
            val wrapKey = wrapKey ?: throw ARDException.Unsupported("logging in to a session of one's own needs an account login")
            credentials = try {
                DiffieHellmanLogin.sealCredentials(username, password, wrapKey, configuration.random)
            } catch (error: Exception) {
                throw ARDException.CredentialTooLong
            }
        }
        outbound.send(SessionSelectAnswer(command, viewerName, credentials).encoded)
        read { SessionSelectResult.parse(it) }
    }

    /**
     * The second half of the opening exchange: the viewer's prelude and the switch to the
     * encrypted record layer.
     */
    suspend fun open(): Established = ioMutex.withLock {
        val loggedIn = loggedIn
        if (loggedIn == null || isEstablished) throw ARDException.ProtocolViolation("the connection is not logged in")
        val serverInit = loggedIn.serverInit
        // A Mac always offers the record layer. wayshare does only when started with
        // `--stream-encryption`; otherwise the session, typing included, goes in clear, which is
        // the server's choice to make. The session then says it is not encrypted, and the front end
        // marks it as not secure.
        val offersRecords = serverInit.acceptedMessages?.contains(ClientMessageType.setEncryption) == true
        // A Mac always offers the record layer after a login with a key. One that says otherwise
        // was told to by something between it and this device: what follows the login (this
        // ServerInit included) is not covered by the login's proof.
        val wrapKey = wrapKey
        if (wrapKey != null && !offersRecords && isMac(loggedIn.offeredSecurityTypes)) {
            throw ARDException.NotEncrypted("the Mac says it will not encrypt the session, which a Mac always does")
        }
        val encrypts = configuration.encryptsSession && wrapKey != null && offersRecords
        if (configuration.requiresEncryption && !encrypts) {
            throw ARDException.NotEncrypted("the server will not encrypt the session")
        }
        var inputKey: ByteArray? = null

        // The prelude goes out back to back, in clear. Status notifications only flow once the Mac
        // has seen the viewer's identity, mode and pasteboard request, in that order, and the
        // pasteboard request is ignored if it arrives inside the record layer.
        if (configuration.sendsViewerInfo) {
            outbound.send(ClientMessage.viewerInfo(configuration.viewerVersions))
        }
        outbound.send(ClientMessage.setMode(configuration.viewerMode))
        if (configuration.watchesPasteboard) {
            outbound.send(ClientMessage.autoPasteboard(true))
        }
        if (encrypts) {
            outbound.send(ClientMessage.startEncryption())
            // wayshare reads the switch of its own input in a task of its own, and drops the
            // connection if the switch overtakes the keys it is sending: it gets it after them.
            val switchesAtOnce = isMac(loggedIn.offeredSecurityTypes)
            if (switchesAtOnce) outbound.send(ClientMessage.enableInboundDecryption())

            val keys = awaitRekey(wrapKey)
            configuration.keyLog?.invoke("RECORD key=${keys.key.hexString()} iv=${keys.iv.hexString()}")
            opener = mapping { RecordOpener(keys) }
            if (!switchesAtOnce) outbound.send(ClientMessage.enableInboundDecryption())
            outbound.startSealing(keys)
            if (serverInit.acceptedMessages?.contains(ClientMessageType.encryptedInputEvent) == true) inputKey = keys.key
        }
        isEstablished = true

        Established(
            serverInit = serverInit,
            offeredSecurityTypes = loggedIn.offeredSecurityTypes,
            usedSecurityType = loggedIn.usedSecurityType,
            isEncrypted = opener != null,
            inputKey = inputKey,
        )
    }

    /**
     * Security type 36, from the choice of type on. Returns the key the rekey is wrapped under,
     * once the Mac has proved it holds the account's verifier.
     *
     * The type byte and message 1 go in one write, which arrives in one piece. screensharingd
     * parses message 1 according to what it read with the type byte: with nothing, it expects the
     * type again in front of the message; with the message behind it, it expects the length at
     * once. Sent apart, the two could still arrive together (a busy client, a lost segment, a
     * tunnel), and macOS 15.6 then loops on "SRP invalid step" until the daemon is restarted.
     */
    private suspend fun logInWithSRP(username: String, password: String): ByteArray {
        val first = try {
            SRPLogin.firstMessage(username)
        } catch (error: SRPLogin.LoginException.CredentialTooLong) {
            throw ARDException.CredentialTooLong
        }
        outbound.send(first)
        val challenge = read { SRPLogin.Challenge.parse(it) }
        // A tenth of a second of PBKDF2 and three 4096-bit exponentiations: off the caller's thread.
        val random = configuration.random
        val response = try {
            withContext(computeDispatcher) { SRPLogin.respond(challenge, password, random) }
        } catch (error: SRPLogin.LoginException.CredentialTooLong) {
            throw ARDException.CredentialTooLong
        } catch (error: SRPLogin.LoginException.InvalidParameters) {
            throw ARDException.ProtocolViolation(error.reason)
        } catch (error: SRPLogin.LoginException) {
            throw ARDException.ProtocolViolation("SRP login: ${error.message}")
        }
        outbound.send(response.message)
        when (val verdict = read { SRPLogin.parseVerdict(it) }) {
            SRPLogin.Verdict.Refused -> throw ARDException.AuthenticationFailed
            is SRPLogin.Verdict.Accepted -> try {
                SRPLogin.verify(verdict.serverProof, response.expectedServerProof)
            } catch (error: SRPLogin.LoginException) {
                throw ARDException.ServerNotAuthenticated
            }
        }
        return response.wrapKey
    }

    /** Security type 2: the server's 16-byte challenge, encrypted with DES under the password. */
    private suspend fun logInWithVNCPassword(password: String) {
        val challenge = read { it.take(VNCPasswordLogin.CHALLENGE_LENGTH) }
        val response = try {
            VNCPasswordLogin.response(challenge, password)
        } catch (error: Exception) {
            throw ARDException.ProtocolViolation("VNC password login: ${error.message}")
        }
        outbound.send(response)
    }

    /** Security type 30. Returns the key the rekey is wrapped under. */
    private suspend fun logInWithDiffieHellman(username: String, password: String): ByteArray {
        val challenge = read { DiffieHellmanLogin.Challenge.parse(it) }
        // The exchange is a pair of 4096-bit exponentiations: a tenth of a second optimised, seconds
        // unoptimised. It runs off the caller's thread so that it does not hold up timers and every
        // other coroutine there.
        val random = configuration.random
        val response = try {
            withContext(computeDispatcher) { DiffieHellmanLogin.respond(challenge, username, password, random) }
        } catch (error: DiffieHellmanLogin.LoginException.CredentialTooLong) {
            throw ARDException.CredentialTooLong
        } catch (error: DiffieHellmanLogin.LoginException.InvalidParameters) {
            throw ARDException.ProtocolViolation("unusable Diffie-Hellman parameters")
        } catch (error: DiffieHellmanLogin.LoginException) {
            throw ARDException.ProtocolViolation("login cryptography failed: ${error.message}")
        }
        outbound.send(response.message)
        return response.wrapKey
    }

    /**
     * Reads the clear stream until the rekey. Nothing was asked for yet, so all a Mac may send
     * first is a bell or a status notification.
     */
    private suspend fun awaitRekey(wrapKey: ByteArray): RecordKeys {
        while (true) {
            when (val event = nextClearEvent()) {
                ServerEvent.Bell, is ServerEvent.Status, ServerEvent.UpdateEnded, is ServerEvent.Notice -> continue
                is ServerEvent.UpdateBegan -> if (event.rectangleCount > 1) {
                    // Everything after the rekey rectangle is ciphertext, so it must be alone.
                    throw ARDException.ProtocolViolation("the rekey update carries ${event.rectangleCount} rectangles")
                }
                is ServerEvent.Rectangle -> {
                    val body = event.rectangle.body as? RectangleBody.Rekey
                        ?: throw ARDException.ProtocolViolation("rectangle ${event.rectangle.header.encoding.description} arrived before the record layer")
                    return mapping { RecordKeys.unwrap(body.data, wrapKey).keys }
                }
                is ServerEvent.CutText, is ServerEvent.Pasteboard, is ServerEvent.Drag, is ServerEvent.DropDestination,
                is ServerEvent.FileTransfer,
                -> throw ARDException.ProtocolViolation("unexpected message before the record layer")
            }
        }
    }

    private suspend fun nextClearEvent(): ServerEvent {
        while (true) {
            mapping { synchronized(parserLock) { parser.next(wire) } }?.let { return it }
            fill()
        }
    }

    // Messages

    /** Queues a message for the Mac. Never blocks; safe from any thread. */
    fun send(message: ByteArray) {
        outbound.send(message)
    }

    /** Bytes queued for the Mac and not yet written. */
    val queuedBytes: Int get() = outbound.queuedBytes

    /**
     * Waits until fewer than [limit] bytes wait to be written. For bulk senders. Throws when the
     * connection fails or ends, and after 30 s in which nothing was written; cancelling ends it.
     */
    suspend fun waitForSendRoom(limit: Int) {
        outbound.waitForRoom(limit)
    }

    /** Tells the Mac which pixel format to send, and the parser which to expect. */
    fun setPixelFormat(format: PixelFormat) {
        synchronized(parserLock) {
            parser.pixelFormat = format
            outbound.send(ClientMessage.setPixelFormat(format))
        }
    }

    /** The next event from the Mac, or `null` once it has closed the connection cleanly. */
    suspend fun nextEvent(): ServerEvent? = ioMutex.withLock {
        if (!isEstablished) throw ARDException.ProtocolViolation("the handshake has not completed")
        while (true) {
            val event = mapping {
                synchronized(parserLock) {
                    val opener = opener
                    if (opener != null) {
                        opener.open(wire, plain)
                        parser.next(plain)
                    } else {
                        parser.next(wire)
                    }
                }
            }
            if (event != null) {
                if (event is ServerEvent.Rectangle && event.rectangle.body is RectangleBody.Rekey) {
                    // The Mac rotates keys only when asked, and this client asks once. Following
                    // an unrequested rotation would break records already sealed under the old key.
                    throw ARDException.ProtocolViolation("the server re-keyed mid-session")
                }
                return@withLock event
            }
            try {
                fill()
            } catch (error: ARDException.ClosedByPeer) {
                val clean = synchronized(parserLock) { wire.isEmpty && plain.isEmpty && !parser.isInsideUpdate }
                if (clean) return@withLock null
                throw error
            }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    // Liveness

    /**
     * How long nothing has arrived from the Mac, counted from [since] if that is later than the
     * last arrival (for a watch that starts or restarts then).
     */
    fun silence(since: ComparableTimeMark? = null): Duration {
        val last = lastReceipt
        val from = if (since != null && since > last) since else last
        return from.elapsedNow()
    }

    /**
     * Returns once the Mac has sent nothing for [limit], counted as [silence] counts it. A Mac
     * sends its heartbeat every [heartbeatInterval], so a silence of [controlSilenceLimit] means
     * the path or the Mac is gone (it lost power, the network went away) while the socket stays
     * open. Checks every [pollInterval]. Cancel it to stop watching.
     *
     * A check that comes much later than asked means this process was not running (Android
     * freezes an app in the background). What the Mac sent meanwhile is still unread, so the count
     * starts again from that moment instead of ending a connection that may be fine.
     */
    suspend fun awaitSilence(
        limit: Duration = controlSilenceLimit,
        since: ComparableTimeMark? = null,
        pollInterval: Duration = 1.seconds,
    ) {
        var from = since
        var checkedAt = timeSource.markNow()
        var wait = Duration.ZERO
        while (true) {
            val now = timeSource.markNow()
            if (now - checkedAt > wait + FROZEN_MARGIN) from = now
            checkedAt = now
            val silence = silence(from)
            if (silence >= limit) return
            wait = minOf(limit - silence, pollInterval)
            delay(wait)
        }
    }

    /**
     * Closes the connection after sending what is already queued, waiting at most [drainLimit]
     * for it: on a dead path the queue never drains, and closing the stream is what ends the
     * write that waits.
     */
    suspend fun close(drainLimit: Duration = 1.seconds) {
        if (!isClosed.compareAndSet(false, true)) return
        outbound.finish()
        withTimeoutOrNull(drainLimit) { outbound.drained() }
        stream.close()
        outbound.cancel()
    }

    // Reading

    private suspend fun fill() {
        val data = try {
            stream.read(READ_SIZE)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw ARDException.from(error)
        } ?: throw ARDException.ClosedByPeer
        lastReceipt = timeSource.markNow()
        synchronized(parserLock) { wire.append(data) }
    }

    /** Parses one item off the clear stream, reading more as needed. Handshake only. */
    private suspend fun <T : Any> read(parse: (WireReader) -> T): T {
        while (true) {
            mapping { synchronized(parserLock) { wire.parse(parse) } }?.let { return it }
            fill()
        }
    }

    /** Runs [block], turning anything it throws into an [ARDException]. */
    private inline fun <T> mapping(block: () -> T): T = try {
        block()
    } catch (error: ARDException) {
        throw error
    } catch (error: Exception) {
        throw ARDException.from(error)
    }
}

/** Lower-case hexadecimal, for key logs. */
internal fun ByteArray.hexString(): String = joinToString("") { "%02x".format(it) }
