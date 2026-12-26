// SPDX-License-Identifier: Apache-2.0
// High Performance bridge adapted from Geppetto (https://github.com/rock3r/geppetto-android).
package com.joetr.andy.mobile.data.screen

import android.util.Log
import android.view.Surface
import com.joetr.andy.mobile.data.SavedHost
import com.joetr.andy.mobile.data.VncReachability
import com.joetr.andy.mobile.data.vnc.Framebuffer
import com.joetr.andy.mobile.data.vnc.RfbClient
import com.joetr.andy.mobile.data.vnc.VncConnectionState
import com.joetr.andy.mobile.data.vnc.VncStreamQuality
import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.ard.media.MediaOffer
import dev.sebastiano.geppetto.ard.protocol.ClipboardItem
import dev.sebastiano.geppetto.ard.protocol.PasteboardTooLargeException
import dev.sebastiano.geppetto.session.engine.DecodeStallDetector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.PicturePause
import dev.sebastiano.geppetto.session.transport.Endpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

enum class RemotePointerButton {
    Primary,
    Secondary,
    Middle,
}

data class SharedClip(
    val text: String? = null,
    val html: String? = null,
    val image: ByteArray? = null,
    val imageType: String? = null,
) {
    val isEmpty: Boolean
        get() = text.isNullOrEmpty() && html.isNullOrEmpty() && image == null

    val signature: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update((text.orEmpty()).toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update((html.orEmpty()).toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update((imageType.orEmpty()).toByteArray(Charsets.UTF_8))
        digest.update(0)
        if (image != null) digest.update(image)
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    override fun equals(other: Any?): Boolean =
        other is SharedClip && text == other.text && html == other.html &&
            imageType == other.imageType &&
            ((image == null && other.image == null) ||
                (image != null && other.image != null && image.contentEquals(other.image)))

    override fun hashCode(): Int {
        var r = text?.hashCode() ?: 0
        r = 31 * r + (html?.hashCode() ?: 0)
        r = 31 * r + (imageType?.hashCode() ?: 0)
        r = 31 * r + (image?.contentHashCode() ?: 0)
        return r
    }

    companion object {
        const val HTML = "public.html"
        const val PNG = "public.png"
        const val JPEG = "public.jpeg"
    }
}

data class RemoteDisplayInfo(
    val id: UInt,
    val label: String,
    val width: Int,
    val height: Int,
    val isMain: Boolean,
)

sealed interface ScreenSessionState {
    data object Idle : ScreenSessionState
    data class Connecting(val detail: String) : ScreenSessionState
    data object SigningIn : ScreenSessionState
    data class SomeoneElseSignedIn(val consoleUser: String) : ScreenSessionState
    data object StartingVideo : ScreenSessionState
    data class Streaming(
        val width: Int,
        val height: Int,
        val desktopName: String,
        val highPerformance: Boolean,
        val encrypted: Boolean,
        val keepsMacScreenOn: Boolean = !highPerformance,
        val hint: String? = null,
    ) : ScreenSessionState

    data class Ended(
        val reason: String,
        val canRetry: Boolean,
        val credentialsRejected: Boolean = false,
        val connectionLost: Boolean = false,
        val unsupportedHighPerformance: Boolean = false,
    ) : ScreenSessionState
}

/**
 * Common session contract implemented by both Apple High Performance (HEVC/SRTP/SRP-6a)
 * and generic RFB 3.8 (ZRLE/zlib/ARD-30) backends.
 */
interface RemoteScreenSession {
    val state: StateFlow<ScreenSessionState>
    val isHighPerformance: Boolean
    val cursor: StateFlow<CursorState>
    val picturePause: StateFlow<PicturePause?>
    val framebuffer: StateFlow<Framebuffer?>
    val frameVersion: StateFlow<Long>
    val displays: StateFlow<List<RemoteDisplayInfo>>
        get() = EmptyDisplaysFlow
    val activeDisplayId: StateFlow<UInt?>
        get() = EmptyActiveDisplayFlow
    val remoteClipboardChanges: Flow<Unit>

    fun setSurface(surface: Surface?) = Unit
    fun clearSurface(surface: Surface) = Unit
    fun logInAsSelf() = Unit
    fun selectDisplay(displayId: UInt?) = Unit
    fun requestDisplaySize(widthPoints: Int, heightPoints: Int, scale: Int) = Unit
    fun updateLegacyQuality(quality: VncStreamQuality) = Unit
    suspend fun remoteClipboard(): SharedClip? = null
    fun sendClipboard(clip: SharedClip) = Unit
    fun movePointer(x: Int, y: Int)
    fun pressPointer(button: RemotePointerButton, x: Int, y: Int)
    fun releasePointer(button: RemotePointerButton, x: Int, y: Int)
    fun scroll(dx: Float, dy: Float)
    fun key(keysym: Int, down: Boolean)
    fun type(text: String)
    fun releaseAll()
    fun close()
}

/**
 * Apple Screen Sharing High Performance session: RFB 003.889 + SRP-6a + AES-128-CBC record layer
 * + EncryptedInputEvent + SRTP HEVC (420f) via [HevcRenderer] + AAC-ELD audio via [SoundPlayer].
 */
class AppleHighPerformanceSession(
    private val host: String,
    private val port: Int,
    private val displayName: String,
    private val username: String,
    password: String,
    initialDisplay: DisplayRequest,
    private val requireProof: Boolean,
    private val constrainedBandwidth: Boolean,
    private val keepsNetworkInBackground: () -> Boolean,
    private val playSound: StateFlow<Boolean>,
    private val onMacProvedItself: () -> Unit,
    private val onDiagnostic: (String) -> Unit = {},
) : RemoteScreenSession {
    override val isHighPerformance: Boolean = true
    override val framebuffer: StateFlow<Framebuffer?> = MutableStateFlow(null)
    override val frameVersion: StateFlow<Long> = MutableStateFlow(0L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<ScreenSessionState>(
        ScreenSessionState.Connecting("$host:$port (Apple High Performance)"),
    )
    override val state: StateFlow<ScreenSessionState> = _state.asStateFlow()

    private val lock = Any()
    private var surface: Surface? = null
    private var inBackground = false
    private var pauseJob: Job? = null
    private val stall = DecodeStallDetector()
    private val inFlight = LinkedHashMap<Long, UInt>()
    private var pictureSize = 0 to 0
    private var provedReported = false

    @Volatile
    private var isClosed = false

    @Volatile
    private var failed: ScreenSessionState.Ended? = null

    private val renderer = HevcRenderer(
        onDecoded = { rtpTimestamp ->
            val ssrc = synchronized(lock) {
                stall.noteDelivered()
                inFlight.remove(rtpTimestamp)
            }
            if (ssrc != null) engine.acknowledge(ssrc, rtpTimestamp.toUInt())
        },
        onFailure = { error ->
            Log.w(TAG, "HEVC decoder error; requesting keyframe", error)
            onDiagnostic("decoder failed; requesting keyframe: ${error.message}")
            forgetInFlight()
            engine.requestKeyframe()
        },
        onGaveUp = { error ->
            Log.w(TAG, "HEVC decoder failed repeatedly; ending session", error)
            onDiagnostic("decoder gave up: ${error.message}")
            failed = ScreenSessionState.Ended(
                reason = "This phone could not decode the Mac's HEVC stream.",
                canRetry = true,
                unsupportedHighPerformance = true,
            )
            _state.value = failed!!
            close()
        },
    )

    private val sound = SoundPlayer()

    private val engine: HighPerformanceSession = HighPerformanceSession(
        endpoint = Endpoint(host, port.toUShort()),
        username = username,
        password = password,
        options = HighPerformanceSession.Options(
            pointWidth = initialDisplay.pointWidth,
            pointHeight = initialDisplay.pointHeight,
            scale = initialDisplay.scale,
            // 420f: Android hardware HEVC decoders support 4:2:0, not 4:4:4.
            pixelFormats = 0x1uL,
            viewerName = "Andy for Android",
            requiresProof = requireProof,
            bandwidthProfile = if (constrainedBandwidth) {
                MediaOffer.BandwidthProfile.CONSTRAINED
            } else {
                MediaOffer.BandwidthProfile.FULL
            },
        ),
        dispatcher = Dispatchers.IO,
        diagnostics = { line ->
            onDiagnostic(line)
            Log.d(TAG, line)
        },
        onSound = sound::play,
    ) { picture -> showPicture(picture) }

    init {
        scope.launch {
            engine.state.collect { engineState ->
                if (!provedReported && engine.macProvedItself) {
                    provedReported = true
                    onMacProvedItself()
                }
                _state.value = failed ?: mapState(engineState)
            }
        }
        synchronized(lock) {
            pauseJob = scope.launch {
                delay(BACKGROUND_LIMIT)
                endInBackground()
            }
        }
        scope.launch {
            playSound.collect { enabled -> sound.setMuted(!enabled) }
        }
        engine.start()
    }

    override val cursor: StateFlow<CursorState> get() = engine.cursor
    override val picturePause: StateFlow<PicturePause?> get() = engine.picturePause
    override val remoteClipboardChanges: Flow<Unit> get() = engine.pasteboardChanges

    private fun mapState(s: HighPerformanceSession.State): ScreenSessionState = when (s) {
        HighPerformanceSession.State.Connecting ->
            ScreenSessionState.Connecting("$host:$port")
        HighPerformanceSession.State.SigningIn -> ScreenSessionState.SigningIn
        is HighPerformanceSession.State.SomeoneElseSignedIn ->
            ScreenSessionState.SomeoneElseSignedIn(s.consoleUser)
        HighPerformanceSession.State.StartingVideo -> ScreenSessionState.StartingVideo
        is HighPerformanceSession.State.Streaming -> ScreenSessionState.Streaming(
            width = s.width,
            height = s.height,
            desktopName = displayName,
            highPerformance = true,
            encrypted = engine.macProvedItself,
        )
        is HighPerformanceSession.State.Ended -> {
            val background = synchronized(lock) { inBackground }
            val unsupportedHp = s.reason.contains("does not offer High Performance", ignoreCase = true) ||
                s.reason.contains("isn’t a Mac", ignoreCase = true) ||
                s.reason.contains("isn't a Mac", ignoreCase = true)
            val reason = if (background && s.canRetry && !keepsNetworkInBackground()) {
                "Android paused background networking, so the session ended."
            } else {
                s.reason
            }
            ScreenSessionState.Ended(
                reason = reason,
                canRetry = s.canRetry,
                credentialsRejected = s.credentialsRejected,
                connectionLost = s.connectionLost || (background && s.canRetry),
                unsupportedHighPerformance = unsupportedHp,
            )
        }
    }

    private fun showPicture(picture: HighPerformanceSession.Picture) {
        if (isClosed) return
        val hasSurface = synchronized(lock) { surface != null }
        if (!hasSurface) return
        val size = picture.width to picture.height
        val resized = synchronized(lock) {
            val changed = size != pictureSize
            pictureSize = size
            changed
        }
        if (resized) forgetInFlight()
        renderer.setSize(picture.width, picture.height)
        val timestamp = picture.rtpTimestamp.toLong()
        synchronized(lock) {
            inFlight[timestamp] = picture.ssrc
            while (inFlight.size > MAX_IN_FLIGHT) inFlight.remove(inFlight.keys.first())
            stall.noteSubmitted()
        }
        val fed = renderer.feed(picture.annexB, timestamp, picture.isKeyframe)
        if (!fed) {
            synchronized(lock) {
                inFlight.remove(timestamp)
                stall.noteRefused()
            }
            engine.requestKeyframe()
            return
        }
        val stalled = synchronized(lock) {
            stall.isStalled(TimeSource.Monotonic.markNow()).also { if (it) inFlight.clear() }
        }
        if (stalled) {
            Log.w(TAG, "HEVC decoder stalled; resetting chain and requesting keyframe")
            renderer.resetChain()
            engine.requestKeyframe()
        }
    }

    override fun setSurface(surface: Surface?) {
        synchronized(lock) {
            if (this.surface != null && surface == null) {
                inBackground = true
                pauseJob?.cancel()
                pauseJob = scope.launch {
                    delay(PAUSE_AFTER)
                    engine.pauseMedia()
                    sound.stop()
                    delay(BACKGROUND_LIMIT - PAUSE_AFTER)
                    endInBackground()
                }
            }
            if (surface != null) {
                inBackground = false
                pauseJob?.cancel()
                pauseJob = null
                engine.resumeMedia()
            }
            this.surface = surface
        }
        renderer.setSurface(surface)
        forgetInFlight()
        if (surface != null) {
            engine.requestKeyframe()
        }
    }

    override fun clearSurface(surface: Surface) {
        val matches = synchronized(lock) { this.surface === surface }
        if (matches) setSurface(null)
    }

    private fun endInBackground() {
        if (isClosed) return
        failed = ScreenSessionState.Ended(
            reason = "Session ended after 3 minutes in the background so your Mac's screen is free.",
            canRetry = true,
        )
        _state.value = failed!!
        close()
    }

    override fun logInAsSelf() = engine.chooseOwnSession()

    override fun requestDisplaySize(widthPoints: Int, heightPoints: Int, scale: Int) {
        engine.requestDisplaySize(widthPoints, heightPoints, scale)
    }

    override suspend fun remoteClipboard(): SharedClip? {
        val items = engine.fetchPasteboard()
        val text = items.firstNotNullOfOrNull { it.text }
        val html = items.firstNotNullOfOrNull { item ->
            item.representations[SharedClip.HTML]?.let(::decodeHtmlBytes)
        }
        val image = items.firstNotNullOfOrNull { item ->
            listOf(SharedClip.PNG, SharedClip.JPEG).firstNotNullOfOrNull { type ->
                item.representations[type]?.let { type to it }
            }
        }
        val clip = SharedClip(text, html, image?.second, image?.first)
        return clip.takeUnless { it.isEmpty }
    }

    override fun sendClipboard(clip: SharedClip) {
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
            engine.sendPasteboard(listOf(ClipboardItem(representations)))
        } catch (_: PasteboardTooLargeException) {
            onDiagnostic("clipboard item too large to send to Mac")
        }
    }

    override fun movePointer(x: Int, y: Int) = engine.movePointer(x, y)

    override fun pressPointer(button: RemotePointerButton, x: Int, y: Int) =
        engine.pressPointer(button.toEngine(), x, y)

    override fun releasePointer(button: RemotePointerButton, x: Int, y: Int) =
        engine.releasePointer(button.toEngine(), x, y)

    override fun scroll(dx: Float, dy: Float) = engine.scroll(dx, dy)

    override fun key(keysym: Int, down: Boolean) = engine.key(keysym, down)

    override fun type(text: String) = engine.type(text)

    override fun releaseAll() = engine.releaseAll()

    override fun close() {
        if (isClosed) return
        isClosed = true
        pauseJob?.cancel()
        engine.close()
        renderer.close()
        sound.close()
        scope.launch {
            engine.awaitClosed()
            scope.cancel()
        }
    }

    private fun forgetInFlight() = synchronized(lock) {
        inFlight.clear()
        stall.forgetPending()
    }

    private fun RemotePointerButton.toEngine(): HighPerformanceSession.PointerButton = when (this) {
        RemotePointerButton.Primary -> HighPerformanceSession.PointerButton.Primary
        RemotePointerButton.Secondary -> HighPerformanceSession.PointerButton.Secondary
        RemotePointerButton.Middle -> HighPerformanceSession.PointerButton.Middle
    }

    private companion object {
        const val TAG = "AndyAppleHP"
        const val MAX_IN_FLIGHT = 64
        val PAUSE_AFTER = 2.seconds
        val BACKGROUND_LIMIT = 3.minutes
    }
}

/**
 * Legacy RFB 3.8 session wrapping Andy's pure-Kotlin [RfbClient] for Linux VNC servers,
 * Intel Macs, or macOS VNC-password-only setups.
 */
class LegacyRfbSession(
    private val host: String,
    private val port: Int,
    private val displayName: String,
    private val username: String,
    private val password: String?,
    private val quality: VncStreamQuality,
    private val hint: String? = null,
) : RemoteScreenSession {
    override val isHighPerformance: Boolean = false
    override val cursor: StateFlow<CursorState> = MutableStateFlow(CursorState(isCompositedInFrames = true))
    override val picturePause: StateFlow<PicturePause?> = MutableStateFlow(null)

    private val client = RfbClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ScreenSessionState>(
        ScreenSessionState.Connecting("$host:$port (Standard VNC)"),
    )
    override val state: StateFlow<ScreenSessionState> = _state.asStateFlow()
    override val framebuffer: StateFlow<Framebuffer?> get() = client.framebuffer
    override val frameVersion: StateFlow<Long> get() = client.frameVersion

    private val _clipboardChanges = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val remoteClipboardChanges: Flow<Unit> = _clipboardChanges.asSharedFlow()

    @Volatile
    private var latestServerCutText: String? = null

    private var buttonsDown = 0
    private var lastX = 0
    private var lastY = 0
    private var scrollAccumY = 0f

    init {
        scope.launch {
            client.serverCutText.collect { text ->
                latestServerCutText = text
                _clipboardChanges.tryEmit(Unit)
            }
        }
        scope.launch {
            client.state.collect { vncState ->
                _state.value = when (vncState) {
                    VncConnectionState.Disconnected ->
                        ScreenSessionState.Ended("Disconnected", canRetry = true)
                    is VncConnectionState.Connecting ->
                        ScreenSessionState.Connecting(vncState.target)
                    is VncConnectionState.Connected -> {
                        val fb = client.framebuffer.value
                        ScreenSessionState.Streaming(
                            width = fb?.width ?: 1,
                            height = fb?.height ?: 1,
                            desktopName = vncState.desktopName.ifBlank { displayName },
                            highPerformance = false,
                            encrypted = false,
                            hint = hint,
                        )
                    }
                    is VncConnectionState.Error -> {
                        val authFail = vncState.message.contains("auth", ignoreCase = true) ||
                            vncState.message.contains("password", ignoreCase = true)
                        ScreenSessionState.Ended(
                            reason = vncState.message,
                            canRetry = !authFail,
                            credentialsRejected = authFail,
                            connectionLost = !authFail,
                        )
                    }
                }
            }
        }
        scope.launch {
            runCatching {
                client.connect(
                    host = host,
                    port = port,
                    password = password,
                    username = username,
                    quality = quality,
                )
            }
        }
    }

    override fun updateLegacyQuality(quality: VncStreamQuality) {
        client.updateQuality(quality)
    }

    override suspend fun remoteClipboard(): SharedClip? =
        latestServerCutText?.takeIf { it.isNotEmpty() }?.let { SharedClip(text = it) }

    override fun sendClipboard(clip: SharedClip) {
        val text = clip.text?.takeIf { it.isNotEmpty() } ?: return
        client.postCutText(text)
    }

    override fun movePointer(x: Int, y: Int) {
        lastX = x
        lastY = y
        client.postPointer(x, y, buttonsDown)
    }

    override fun pressPointer(button: RemotePointerButton, x: Int, y: Int) {
        lastX = x
        lastY = y
        buttonsDown = buttonsDown or button.rfbMask()
        client.postPointer(x, y, buttonsDown)
    }

    override fun releasePointer(button: RemotePointerButton, x: Int, y: Int) {
        lastX = x
        lastY = y
        buttonsDown = buttonsDown and button.rfbMask().inv()
        client.postPointer(x, y, buttonsDown)
    }

    override fun scroll(dx: Float, dy: Float) {
        scrollAccumY += dy
        while (abs(scrollAccumY) >= LEGACY_SCROLL_STEP) {
            val mask = if (scrollAccumY > 0f) WHEEL_UP else WHEEL_DOWN
            client.postPointer(lastX, lastY, buttonsDown or mask)
            client.postPointer(lastX, lastY, buttonsDown)
            scrollAccumY -= if (scrollAccumY > 0f) LEGACY_SCROLL_STEP else -LEGACY_SCROLL_STEP
        }
    }

    override fun key(keysym: Int, down: Boolean) = client.postKey(down, keysym)

    override fun type(text: String) = client.postText(text)

    override fun releaseAll() {
        buttonsDown = 0
        client.releaseAll()
    }

    override fun close() {
        runCatching { client.close() }
        scope.cancel()
    }

    private fun RemotePointerButton.rfbMask(): Int = when (this) {
        RemotePointerButton.Primary -> 1
        RemotePointerButton.Middle -> 2
        RemotePointerButton.Secondary -> 4
    }

    private companion object {
        const val WHEEL_UP = 8
        const val WHEEL_DOWN = 16
        const val LEGACY_SCROLL_STEP = 18f
    }
}

/**
 * Resolves the fastest reachable address for [host], giving the primary address a brief
 * head start before racing any `andyd`-learned alternate LAN/VPN addresses.
 */
internal suspend fun resolveBestAddress(host: SavedHost): Pair<String, String?> {
    val primary = host.vncHost()
    val port = host.vncPort
    val primaryBanner = VncReachability.probeRfbBanner(primary, port, timeoutMs = 1_500)
    if (primaryBanner != null) return primary to primaryBanner

    val alternates = host.alternateAddresses
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals(primary, ignoreCase = true) }
        .distinct()
    if (alternates.isEmpty()) return primary to null

    return coroutineScope {
        val jobs = alternates.map { candidate ->
            async(Dispatchers.IO) {
                val banner = VncReachability.probeRfbBanner(candidate, port, timeoutMs = 2_500)
                if (banner != null) candidate to banner else null
            }
        }
        var winner: Pair<String, String?>? = null
        val remaining = jobs.toMutableList()
        while (remaining.isNotEmpty() && winner == null) {
            val result = select {
                remaining.forEach { deferred ->
                    deferred.onAwait { value -> deferred to value }
                }
            }
            remaining.remove(result.first)
            if (result.second != null) {
                winner = result.second
            }
        }
        remaining.forEach { it.cancel() }
        winner ?: (primary to null)
    }
}

internal fun decodeHtmlBytes(bytes: ByteArray): String = when {
    bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
        String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
        String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    else -> bytes.decodeToString()
}

private val EmptyDisplaysFlow: StateFlow<List<RemoteDisplayInfo>> = MutableStateFlow(emptyList())
private val EmptyActiveDisplayFlow: StateFlow<UInt?> = MutableStateFlow(null)
