// SPDX-License-Identifier: Apache-2.0
// Uses the Apache-2.0 Apple RFB 003.889 protocol layer adapted from Geppetto / Marionette.
package com.joetr.andy.mobile.data.screen

import android.util.Log
import com.joetr.andy.mobile.data.vnc.Framebuffer
import com.joetr.andy.mobile.data.vnc.VncStreamQuality
import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.ard.core.PixelPoint
import dev.sebastiano.geppetto.ard.core.X11Keysym
import dev.sebastiano.geppetto.ard.crypto.InputCipher
import dev.sebastiano.geppetto.ard.protocol.ClientMessage
import dev.sebastiano.geppetto.ard.protocol.ClipboardItem
import dev.sebastiano.geppetto.ard.protocol.CursorCache
import dev.sebastiano.geppetto.ard.protocol.DisplayLayout
import dev.sebastiano.geppetto.ard.protocol.EncryptedInputEvent
import dev.sebastiano.geppetto.ard.protocol.Encoding
import dev.sebastiano.geppetto.ard.protocol.InflateStream
import dev.sebastiano.geppetto.ard.protocol.MiscStatus
import dev.sebastiano.geppetto.ard.protocol.PasteboardArchive
import dev.sebastiano.geppetto.ard.protocol.PasteboardData
import dev.sebastiano.geppetto.ard.protocol.PasteboardTooLargeException
import dev.sebastiano.geppetto.ard.protocol.PixelFormat
import dev.sebastiano.geppetto.ard.protocol.RectangleBody
import dev.sebastiano.geppetto.ard.protocol.SecurityType
import dev.sebastiano.geppetto.ard.protocol.ServerEvent
import dev.sebastiano.geppetto.ard.protocol.SessionSelectCommand
import dev.sebastiano.geppetto.ard.protocol.SessionSelectResult
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.session.connection.ARDConnection
import dev.sebastiano.geppetto.session.connection.ARDException
import dev.sebastiano.geppetto.session.engine.PicturePause
import dev.sebastiano.geppetto.session.transport.Endpoint
import dev.sebastiano.geppetto.session.transport.TcpByteStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Apple Screen Sharing **Standard (Mirror) mode** over `RFB 003.889`:
 * - Streams the Mac's **actual physical display(s)** and **keeps the Mac's screen ON**
 *   (unlike High Performance virtual display mode, which blanks physical displays on macOS).
 * - Uses full **SRP-6a authentication**, **AES-128-CBC Record Layer encryption**, and
 *   **EncryptedInputEvent** with TOFU downgrade protection.
 * - Supports server-side Retina scaling (`setServerScaling`), real multi-monitor switching
 *   (`DisplayLayout` + `setDisplay`), push-based `autoFramebufferUpdate`, smooth `event2`
 *   scrolling, and bidirectional rich `PasteboardArchive` clipboard sync.
 */
class AppleStandardSession(
    private val host: String,
    private val port: Int,
    private val displayName: String,
    private val username: String,
    password: String,
    initialQuality: VncStreamQuality,
    private val requireProof: Boolean,
    private val onMacProvedItself: () -> Unit,
    private val onDiagnostic: (String) -> Unit = {},
) : RemoteScreenSession {
    override val isHighPerformance: Boolean = false
    override val picturePause: StateFlow<PicturePause?> = MutableStateFlow(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clock = TimeSource.Monotonic
    private val isClosed = AtomicBoolean(false)
    private val ownSessionChosen = CompletableDeferred<Unit>()

    private val _state = MutableStateFlow<ScreenSessionState>(
        ScreenSessionState.Connecting("$host:$port (Apple Mirror)"),
    )
    override val state: StateFlow<ScreenSessionState> = _state.asStateFlow()

    private val _cursor = MutableStateFlow(CursorState(isCompositedInFrames = true))
    override val cursor: StateFlow<CursorState> = _cursor.asStateFlow()

    private val _framebuffer = MutableStateFlow<Framebuffer?>(null)
    override val framebuffer: StateFlow<Framebuffer?> = _framebuffer.asStateFlow()

    private val _frameVersion = MutableStateFlow(0L)
    override val frameVersion: StateFlow<Long> = _frameVersion.asStateFlow()

    private val _displays = MutableStateFlow<List<RemoteDisplayInfo>>(emptyList())
    override val displays: StateFlow<List<RemoteDisplayInfo>> = _displays.asStateFlow()

    private val _activeDisplayId = MutableStateFlow<UInt?>(null)
    override val activeDisplayId: StateFlow<UInt?> = _activeDisplayId.asStateFlow()

    private val _clipboardChanges = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val remoteClipboardChanges: Flow<Unit> = _clipboardChanges.asSharedFlow()

    @Volatile
    private var connection: ARDConnection? = null

    @Volatile
    private var secretPassword: String? = password

    @Volatile
    private var hasStreamed = false

    @Volatile
    private var isEncryptedSession = false

    private val inputLock = Any()

    @Volatile
    private var inputCipher: InputCipher? = null
    private var serverScale: Double = 1.0
    private var lastPointer = 0 to 0
    private var buttonsDown = 0
    private val keysDown = LinkedHashSet<UInt>()
    private var lastInputAt: TimeSource.Monotonic.ValueTimeMark? = null
    private var scrollRemainder = 0.0 to 0.0
    private var keyRepeat: Job? = null

    private var requestedServerScale: Double = serverScaleForQuality(initialQuality)
    private var desktopNameResolved: String = displayName
    private val cursors = CursorCache()
    private val zlibInflater = InflateStream()
    private val pasteboardWaiters = ConcurrentHashMap<UInt, CompletableDeferred<List<ClipboardItem>>>()
    private val nextPasteboardToken = AtomicInteger(1)

    init {
        scope.launch { runSession() }
    }

    private suspend fun runSession() {
        var openedStream: TcpByteStream? = null
        try {
            val stream = withTimeout(HANDSHAKE_TIMEOUT) {
                TcpByteStream.connect(Endpoint(host, port.toUShort())).also { openedStream = it }
            }
            val conn = ARDConnection(
                stream = stream,
                configuration = ARDConnection.Configuration(
                    requestsSessionSelect = true,
                    requiresSRP = requireProof,
                    requiresEncryption = requireProof,
                ),
            )
            connection = conn
            if (isClosed.get()) {
                conn.close()
                return
            }

            withTimeout(HANDSHAKE_TIMEOUT) { conn.expectAppleServer() }
            _state.value = ScreenSessionState.SigningIn

            val loggedIn = withTimeout(HANDSHAKE_TIMEOUT) {
                conn.logIn(username, secretPassword.orEmpty())
            }
            if (loggedIn.sessionSelect == null) secretPassword = null

            val offer = loggedIn.sessionSelect
            if (offer != null) {
                if (SessionSelectCommand.logInAsSelf !in offer.commands ||
                    loggedIn.usedSecurityType == SecurityType.vncPassword
                ) {
                    finish(
                        ScreenSessionState.Ended(
                            reason = "${offer.consoleUser} is using this Mac, and it offers no session of this account's own.",
                            canRetry = false,
                        ),
                    )
                    return
                }
                _state.value = ScreenSessionState.SomeoneElseSignedIn(offer.consoleUser)
                ownSessionChosen.await()
                _state.value = ScreenSessionState.SigningIn
                val result = withTimeout(SESSION_LOGIN_TIMEOUT) {
                    conn.selectSession(
                        command = SessionSelectCommand.logInAsSelf,
                        viewerName = VIEWER_NAME,
                        username = username,
                        password = secretPassword.orEmpty(),
                    )
                }
                secretPassword = null
                if (result != SessionSelectResult.Accepted) {
                    finish(
                        ScreenSessionState.Ended(
                            reason = "The Mac declined a session of this account's own.",
                            canRetry = true,
                        ),
                    )
                    return
                }
            }

            val established = withTimeout(HANDSHAKE_TIMEOUT) { conn.open() }
            val proved = established.usedSecurityType == SecurityType.srp && established.isEncrypted
            isEncryptedSession = established.isEncrypted
            if (proved) onMacProvedItself()
            onDiagnostic(
                "mirror signed in with ${established.usedSecurityType.description}, " +
                    if (established.isEncrypted) "encrypted" else "unencrypted",
            )
            inputCipher = established.inputKey?.let { runCatching { InputCipher(it) }.getOrNull() }
            desktopNameResolved = established.serverInit.name.ifBlank { displayName }

            val initW = established.serverInit.framebufferWidth.toInt().coerceAtLeast(1)
            val initH = established.serverInit.framebufferHeight.toInt().coerceAtLeast(1)
            resizeFramebuffer(initW, initH)

            conn.setPixelFormat(PixelFormat.bgrx)
            conn.send(ClientMessage.setEncodings(Encoding.standardFull))
            if (requestedServerScale < 0.999) {
                conn.send(ClientMessage.setServerScaling(requestedServerScale))
            }
            armFramebufferUpdates(conn, initW, initH)

            val watchdog = scope.launch {
                conn.awaitSilence(limit = CONTROL_SILENCE_LIMIT)
                if (!isClosed.get()) {
                    finish(
                        ScreenSessionState.Ended(
                            reason = "The Mac stopped responding.",
                            canRetry = true,
                            connectionLost = hasStreamed,
                        ),
                    )
                }
            }

            try {
                var dirtyInUpdate = false
                while (scope.isActive && !isClosed.get()) {
                    val event = conn.nextEvent() ?: break
                    when (event) {
                        is ServerEvent.UpdateBegan -> {
                            dirtyInUpdate = false
                        }
                        is ServerEvent.Rectangle -> {
                            if (handleRectangle(conn, event.rectangle)) {
                                dirtyInUpdate = true
                            }
                        }
                        ServerEvent.UpdateEnded -> {
                            if (dirtyInUpdate) {
                                hasStreamed = true
                                _frameVersion.value = _frameVersion.value + 1L
                                dirtyInUpdate = false
                            }
                        }
                        is ServerEvent.Status -> handleStatus(event.status)
                        is ServerEvent.Pasteboard -> deliverPasteboard(event.data)
                        else -> Unit
                    }
                }
            } finally {
                watchdog.cancel()
            }

            finish(
                ScreenSessionState.Ended(
                    reason = "The Mac closed the connection.",
                    canRetry = true,
                    connectionLost = hasStreamed,
                ),
            )
        } catch (_: TimeoutCancellationException) {
            finish(
                ScreenSessionState.Ended(
                    reason = "The Mac took too long to answer.",
                    canRetry = true,
                    connectionLost = hasStreamed,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            finish(mapError(ARDException.from(e)))
        } finally {
            val s = openedStream
            if (s != null && connection == null) {
                withContext(NonCancellable) { runCatching { s.close() } }
            }
        }
    }

    private fun handleStatus(status: MiscStatus) {
        when (status) {
            MiscStatus.pasteboardChanged -> _clipboardChanges.tryEmit(Unit)
            MiscStatus.pointerHidden -> _cursor.update { it.copy(isVisible = false) }
            MiscStatus.pointerShown -> _cursor.update { it.copy(isVisible = true) }
            MiscStatus.sessionEndedByUser -> onDiagnostic("Mac user ended screen sharing")
            else -> Unit
        }
    }

    /** Returns true if framebuffer pixels were updated. */
    private fun handleRectangle(
        conn: ARDConnection,
        rectangle: dev.sebastiano.geppetto.ard.protocol.Rectangle,
    ): Boolean {
        val h = rectangle.header
        return when (val body = rectangle.body) {
            is RectangleBody.Raw -> {
                val fb = _framebuffer.value ?: return false
                blitBgrxToFramebuffer(
                    bgrx = body.data,
                    fb = fb,
                    rx = h.x.toInt(),
                    ry = h.y.toInt(),
                    rw = h.width.toInt(),
                    rh = h.height.toInt(),
                )
                true
            }
            is RectangleBody.Zlib -> {
                val fb = _framebuffer.value ?: return false
                val rw = h.width.toInt()
                val rh = h.height.toInt()
                val expected = rw * rh * 4
                if (expected <= 0) return false
                val inflated = zlibInflater.inflateExactly(body.data, expected)
                blitBgrxToFramebuffer(
                    bgrx = inflated,
                    fb = fb,
                    rx = h.x.toInt(),
                    ry = h.y.toInt(),
                    rw = rw,
                    rh = rh,
                )
                true
            }
            is RectangleBody.DisplayLayout -> {
                applyLayout(conn, body.layout)
                false
            }
            RectangleBody.DesktopSize -> {
                val newW = h.width.toInt().coerceAtLeast(1)
                val newH = h.height.toInt().coerceAtLeast(1)
                if (resizeFramebuffer(newW, newH)) {
                    armFramebufferUpdates(conn, newW, newH)
                }
                false
            }
            is RectangleBody.CursorImage -> {
                val update = cursors.apply(body.cacheID, h.x, h.y, h.width, h.height, body.deflated)
                if (update is CursorCache.Update.Shape) {
                    _cursor.update { it.copy(image = update.image) }
                }
                false
            }
            RectangleBody.CursorPosition -> {
                val scale = synchronized(inputLock) { serverScale }
                _cursor.update {
                    it.copy(
                        position = PixelPoint(h.x.toDouble() * scale, h.y.toDouble() * scale),
                        remoteMoves = it.remoteMoves + 1uL,
                    )
                }
                false
            }
            is RectangleBody.Unusable -> {
                onDiagnostic("stepped over ${h.encoding.description}: ${body.reason}")
                false
            }
            else -> false
        }
    }

    private fun applyLayout(conn: ARDConnection, layout: DisplayLayout) {
        val activeScreen = layout.currentScreen?.let { id ->
            layout.screens.firstOrNull { it.id == id }
        } ?: layout.screens.firstOrNull()

        synchronized(inputLock) {
            serverScale = activeScreen?.serverScale?.takeIf { it > 0.0 && it <= 1.0 } ?: 1.0
        }

        _displays.value = layout.screens.mapIndexed { idx, s ->
            RemoteDisplayInfo(
                id = s.id,
                label = if (DisplayLayout.Screen.Flags.main in s.flags && layout.screens.size > 1) {
                    "Main (${idx + 1})"
                } else {
                    "Display ${idx + 1}"
                },
                width = s.pixelWidth,
                height = s.pixelHeight,
                isMain = DisplayLayout.Screen.Flags.main in s.flags,
            )
        }
        _activeDisplayId.value = layout.currentScreen

        val newW = layout.framebufferWidth.coerceAtLeast(1)
        val newH = layout.framebufferHeight.coerceAtLeast(1)
        val resized = resizeFramebuffer(newW, newH)
        if (resized || !hasStreamed) {
            armFramebufferUpdates(conn, newW, newH)
        }
    }

    private fun resizeFramebuffer(width: Int, height: Int): Boolean {
        val current = _framebuffer.value
        val changed = current == null || current.width != width || current.height != height
        if (changed) {
            _framebuffer.value = Framebuffer(width, height)
        }
        _state.value = ScreenSessionState.Streaming(
            width = width,
            height = height,
            desktopName = desktopNameResolved,
            highPerformance = false,
            encrypted = isEncryptedSession,
            keepsMacScreenOn = true,
        )
        return changed
    }

    private fun armFramebufferUpdates(conn: ARDConnection, width: Int, height: Int) {
        val w = width.coerceIn(1, 0xFFFF).toUShort()
        val h = height.coerceIn(1, 0xFFFF).toUShort()
        conn.send(ClientMessage.framebufferUpdateRequest(incremental = false, x = 0u, y = 0u, width = w, height = h))
        conn.send(ClientMessage.autoFramebufferUpdate(interval = Duration.ZERO, width = w, height = h))
    }

    override fun logInAsSelf() {
        ownSessionChosen.complete(Unit)
    }

    override fun selectDisplay(displayId: UInt?) {
        if (isClosed.get()) return
        connection?.send(ClientMessage.setDisplay(displayId))
    }

    override fun updateLegacyQuality(quality: VncStreamQuality) {
        val nextScale = serverScaleForQuality(quality)
        if (kotlin.math.abs(nextScale - requestedServerScale) < 0.01) return
        requestedServerScale = nextScale
        if (isClosed.get()) return
        connection?.send(ClientMessage.setServerScaling(nextScale))
    }

    override suspend fun remoteClipboard(): SharedClip? {
        val conn = connection ?: return null
        val token = nextPasteboardToken.getAndIncrement().toUInt()
        val waiter = CompletableDeferred<List<ClipboardItem>>()
        pasteboardWaiters[token] = waiter
        val items = try {
            conn.send(ClientMessage.pasteboardFetch(token))
            withTimeout(PASTEBOARD_FETCH_LIMIT) { waiter.await() }
        } catch (_: Throwable) {
            return null
        } finally {
            pasteboardWaiters.remove(token)
        }
        val text = items.firstNotNullOfOrNull { it.text }
        val html = items.firstNotNullOfOrNull { item ->
            item.representations[SharedClip.HTML]?.let(::decodeHtmlBytes)
        }
        val image = items.firstNotNullOfOrNull { item ->
            listOf(SharedClip.PNG, SharedClip.JPEG).firstNotNullOfOrNull { type ->
                item.representations[type]?.let { type to it }
            }
        }
        return SharedClip(text, html, image?.second, image?.first).takeUnless { it.isEmpty }
    }

    override fun sendClipboard(clip: SharedClip) {
        if (isClosed.get()) return
        val representations = LinkedHashMap<String, ByteArray>()
        clip.text?.takeIf { it.isNotEmpty() }?.let {
            representations[ClipboardItem.PLAIN_TEXT] = it.encodeToByteArray()
        }
        clip.html?.takeIf { it.isNotEmpty() }?.let {
            representations[SharedClip.HTML] = it.encodeToByteArray()
        }
        if (clip.image != null && clip.imageType != null) {
            representations[clip.imageType] = clip.image
        }
        if (representations.isEmpty()) return
        try {
            connection?.send(PasteboardArchive.message(listOf(ClipboardItem(representations))))
        } catch (_: PasteboardTooLargeException) {
            onDiagnostic("clipboard item too large to send to Mac")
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

    override fun movePointer(x: Int, y: Int) = sendPointer(buttonsAfter = null, x = x, y = y)

    override fun pressPointer(button: RemotePointerButton, x: Int, y: Int) =
        sendPointer(buttonsAfter = { it or button.appleMask() }, x = x, y = y)

    override fun releasePointer(button: RemotePointerButton, x: Int, y: Int) =
        sendPointer(buttonsAfter = { it and button.appleMask().inv() }, x = x, y = y)

    private fun sendPointer(buttonsAfter: ((Int) -> Int)?, x: Int, y: Int) {
        val msg = synchronized(inputLock) {
            if (isClosed.get()) return
            val fb = _framebuffer.value
            val clampedX = if (fb != null) x.coerceIn(0, (fb.width - 1).coerceAtLeast(0)) else x.coerceAtLeast(0)
            val clampedY = if (fb != null) y.coerceIn(0, (fb.height - 1).coerceAtLeast(0)) else y.coerceAtLeast(0)
            val wireX = (clampedX / serverScale).toInt().coerceIn(0, 0xFFFF)
            val wireY = (clampedY / serverScale).toInt().coerceIn(0, 0xFFFF)
            val buttons = buttonsAfter?.invoke(buttonsDown) ?: buttonsDown
            lastPointer = wireX to wireY
            buttonsDown = buttons
            pointerMessage(buttons, wireX, wireY)
        }
        connection?.send(msg)
    }

    override fun scroll(dx: Float, dy: Float) {
        val msg = synchronized(inputLock) {
            if (isClosed.get()) return
            val x = dx + scrollRemainder.first
            val y = dy + scrollRemainder.second
            val wholeX = x.toInt()
            val wholeY = y.toInt()
            scrollRemainder = (x - wholeX) to (y - wholeY)
            if (wholeX == 0 && wholeY == 0) return
            val (px, py) = lastPointer
            ClientMessage.scroll(deltaX = wholeX, deltaY = wholeY, x = px.toUShort(), y = py.toUShort())
        }
        connection?.send(msg)
    }

    override fun key(keysym: Int, down: Boolean) {
        val symbol = keysym.toUInt()
        val msg = synchronized(inputLock) {
            if (isClosed.get()) return
            if (down) {
                if (!keysDown.add(symbol)) return
                keyRepeat?.cancel()
                keyRepeat = if (repeats(symbol)) startRepeating(symbol) else null
                keyMessage(symbol, true)
            } else {
                if (!keysDown.remove(symbol)) return
                keyRepeat?.cancel()
                keyRepeat = null
                keyMessage(symbol, false)
            }
        }
        connection?.send(msg)
    }

    override fun type(text: String) {
        val messages = synchronized(inputLock) {
            if (isClosed.get()) return
            val out = ArrayList<ByteArray>()
            var index = 0
            while (index < text.length) {
                val end = text.offsetByCodePoints(index, 1)
                val ch = text.substring(index, end)
                index = end
                for (keysym in X11Keysym.keysyms(ch, X11Keysym.ModifierStyle.mac)) {
                    out += keyMessage(keysym, true)
                    out += keyMessage(keysym, false)
                }
            }
            out
        }
        val conn = connection ?: return
        for (m in messages) conn.send(m)
    }

    override fun releaseAll() {
        val messages = synchronized(inputLock) { releaseEverythingLocked() }
        val conn = connection ?: return
        for (m in messages) conn.send(m)
    }

    override fun close() {
        finish(ScreenSessionState.Ended("Disconnected", canRetry = true))
    }

    private fun finish(ended: ScreenSessionState.Ended) {
        if (!isClosed.compareAndSet(false, true)) return
        val releases = synchronized(inputLock) { releaseEverythingLocked() }
        val conn = connection
        if (conn != null) {
            for (m in releases) conn.send(m)
        }
        secretPassword = null
        pasteboardWaiters.values.forEach { it.cancel() }
        pasteboardWaiters.clear()
        ownSessionChosen.cancel()
        runCatching { zlibInflater.close() }
        _state.value = ended
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { conn?.close(1.seconds) }
        }
        scope.cancel()
    }

    private fun releaseEverythingLocked(): List<ByteArray> {
        keyRepeat?.cancel()
        keyRepeat = null
        val out = ArrayList<ByteArray>()
        for (ks in keysDown) out += keyMessage(ks, false)
        keysDown.clear()
        if (buttonsDown != 0) {
            buttonsDown = 0
            out += pointerMessage(0, lastPointer.first, lastPointer.second)
        }
        return out
    }

    private fun startRepeating(keysym: UInt): Job = scope.launch {
        delay(KEY_REPEAT_DELAY)
        while (isActive) {
            val msg = synchronized(inputLock) {
                if (isClosed.get() || keysym !in keysDown) return@launch
                keyMessage(keysym, true)
            }
            connection?.send(msg)
            delay(KEY_REPEAT_INTERVAL)
        }
    }

    private fun repeats(keysym: UInt): Boolean {
        if (keysym in 0xffe1u..0xffeeu) return false
        if (keysym == 0xff7fu || keysym == 0xff14u) return false
        return true
    }

    private fun elapsedMicroseconds(): UInt {
        val now = clock.markNow()
        val prev = lastInputAt
        lastInputAt = now
        if (prev == null) return 0u
        return (now - prev).inWholeMicroseconds.coerceIn(0L, UInt.MAX_VALUE.toLong()).toUInt()
    }

    private fun keyMessage(keysym: UInt, down: Boolean): ByteArray {
        val cipher = inputCipher ?: return ClientMessage.keyEvent(keysym, down)
        val block = EncryptedInputEvent.keyBlock(keysym, down, elapsedMicroseconds())
        return cipher.message(EncryptedInputEvent.plainFlags, block)
    }

    private fun pointerMessage(buttonMask: Int, x: Int, y: Int): ByteArray {
        val mask = buttonMask.toUByte()
        val cipher = inputCipher ?: return ClientMessage.pointerEvent(mask, x.toUShort(), y.toUShort())
        val block = EncryptedInputEvent.pointerBlock(mask, x.toUShort(), y.toUShort(), elapsedMicroseconds())
        return cipher.message(EncryptedInputEvent.plainFlags, block)
    }

    private fun RemotePointerButton.appleMask(): Int = when (this) {
        RemotePointerButton.Primary -> 0x01
        RemotePointerButton.Secondary -> 0x02
        RemotePointerButton.Middle -> 0x04
    }

    private fun mapError(error: ARDException): ScreenSessionState.Ended {
        Log.w(TAG, "AppleStandardSession ended with error: ${error.message}")
        return when (error) {
            is ARDException.Unsupported, is ARDException.NotEncrypted -> if (requireProof) {
                ScreenSessionState.Ended(
                    reason = "This Mac proved who it was before, but not this time. Your password was not sent.",
                    canRetry = false,
                )
            } else {
                ScreenSessionState.Ended(error.message ?: "Mirror mode failed.", canRetry = false)
            }
            ARDException.AuthenticationFailed -> ScreenSessionState.Ended(
                reason = "The user name or password is incorrect, or this account is not allowed to share the screen.",
                canRetry = false,
                credentialsRejected = true,
            )
            ARDException.CredentialTooLong -> ScreenSessionState.Ended(
                reason = "The user name and password must each be shorter than 64 bytes.",
                canRetry = false,
                credentialsRejected = true,
            )
            ARDException.ClosedByPeer -> ScreenSessionState.Ended(
                reason = "The Mac closed the connection.",
                canRetry = true,
                connectionLost = hasStreamed,
            )
            is ARDException.Transport -> ScreenSessionState.Ended(
                reason = error.error.explanation.ifEmpty { "The connection failed." },
                canRetry = true,
                connectionLost = hasStreamed,
            )
            is ARDException.Refused -> ScreenSessionState.Ended(error.reason, canRetry = true)
            is ARDException.OtherProtocol -> ScreenSessionState.Ended(error.detail, canRetry = false)
            else -> ScreenSessionState.Ended(
                reason = error.message ?: "The session failed.",
                canRetry = true,
                connectionLost = hasStreamed,
            )
        }
    }

    companion object {
        private const val TAG = "AndyAppleMirror"
        private const val VIEWER_NAME = "Andy for Android"
        private val HANDSHAKE_TIMEOUT = 30.seconds
        private val SESSION_LOGIN_TIMEOUT = 60.seconds
        private val CONTROL_SILENCE_LIMIT = 15.seconds
        private val PASTEBOARD_FETCH_LIMIT = 10.seconds
        private val KEY_REPEAT_DELAY = 225.milliseconds
        private val KEY_REPEAT_INTERVAL = 30.milliseconds

        internal fun serverScaleForQuality(quality: VncStreamQuality): Double = when (quality) {
            VncStreamQuality.Compact -> 0.5
            VncStreamQuality.Balanced -> 0.75
            VncStreamQuality.Smooth -> 1.0
        }

        /**
         * Blits a `PixelFormat.bgrx` (`[B, G, R, X]`) rectangle into an `ARGB_8888` [Framebuffer],
         * clipping safely to framebuffer bounds.
         */
        internal fun blitBgrxToFramebuffer(
            bgrx: ByteArray,
            fb: Framebuffer,
            rx: Int,
            ry: Int,
            rw: Int,
            rh: Int,
        ) {
            if (rw <= 0 || rh <= 0) return
            val fbW = fb.width
            val fbH = fb.height
            val pixels = fb.pixels
            val copyW = minOf(rw, fbW - rx)
            val copyH = minOf(rh, fbH - ry)
            if (copyW <= 0 || copyH <= 0 || rx < 0 || ry < 0) return
            val rowStrideBytes = rw * 4
            for (row in 0 until copyH) {
                val srcRow = row * rowStrideBytes
                val dstRow = (ry + row) * fbW + rx
                if (srcRow + copyW * 4 > bgrx.size) break
                var si = srcRow
                var di = dstRow
                for (col in 0 until copyW) {
                    val b = bgrx[si].toInt() and 0xFF
                    val g = bgrx[si + 1].toInt() and 0xFF
                    val r = bgrx[si + 2].toInt() and 0xFF
                    pixels[di] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    si += 4
                    di++
                }
            }
        }
    }
}
