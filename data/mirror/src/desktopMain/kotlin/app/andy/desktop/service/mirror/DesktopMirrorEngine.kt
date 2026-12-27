package app.andy.desktop.service.mirror

import app.andy.desktop.service.CommandRunner
import app.andy.service.DeviceService
import app.andy.desktop.parser.AndroidParsers
import app.andy.desktop.service.emulatorGuestRefreshShellCommands
import app.andy.desktop.service.emulatorVsyncRate
import app.andy.desktop.service.emulator.EMULATOR_IMAGE_BYTES_PER_PIXEL
import app.andy.desktop.service.emulator.EmulatorGrpcClient
import app.andy.desktop.service.emulator.EmulatorMappedFramebuffer
import app.andy.desktop.service.emulator.emulatorGrpcDiscoveryFor
import app.andy.domain.isEmulatorSerial
import app.andy.domain.parseAndroidDeviceLocked
import app.andy.domain.parseWmUserRotation
import app.andy.desktop.service.emulator.readEmulatorGrpcToken
import app.andy.model.DeviceConnectionState
import app.andy.model.MirrorTarget
import app.andy.model.isWirelessAdbSerial
import app.andy.service.CommandResult
import app.andy.service.EncodedVideoAccessUnit
import app.andy.service.MirrorEngine
import app.andy.service.MirrorBackend
import app.andy.service.MirrorBackendKind
import app.andy.service.MirrorFrame
import app.andy.service.MirrorInput
import app.andy.service.MirrorRendererMode
import app.andy.service.MirrorSession
import app.andy.service.MirrorTouchAction
import app.andy.service.MirrorVideoConfig
import app.andy.service.scaledCaptureSize
import app.andy.service.forRemoteTunnel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swscale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.random.Random

private const val EMULATOR_DISPLAY_SIZE_SETTLE_NANOS = 60_000_000_000L
private const val EMULATOR_DISPLAY_SIZE_REFRESH_MIN_NANOS = 1_000_000_000L
private const val EMULATOR_BOOT_WAIT_NANOS = 120_000_000_000L
private const val EMULATOR_BOOT_POLL_MILLIS = 500L
private const val MIRROR_START_MAX_ATTEMPTS = 4
private const val MIRROR_START_RETRY_DELAY_MILLIS = 2_000L
private const val NATIVE_HOST_WAIT_NANOS = 750_000_000L
private const val NATIVE_HOST_WAIT_STEP_MILLIS = 16L
private const val SCRCPY_FRAME_HEADER_BYTES = 12
private const val MAX_SCRCPY_FRAME_BYTES = 16 * 1024 * 1024
/** Matches scrcpy's forward-tunnel connect loop: retry until the server dummy byte arrives. */
private const val SCRCPY_SOCKET_CONNECT_ATTEMPTS = 100
private const val SCRCPY_SOCKET_CONNECT_RETRY_MILLIS = 100L
/** Keep scrcpy warm across AndyShell destination switches (Live ↔ Design ↔ Accessibility). */
private const val MIRROR_RELEASE_GRACE_MILLIS = 500L
/** ~4 fps of CPU frames while no surface presents, matching bug capture's sparse ARGB sampler. */
private const val PAUSED_CPU_FRAME_INTERVAL_NANOS = 250_000_000L
private const val LOCK_STATE_POLL_MILLIS = 500L
private const val REMOTE_LOCK_STATE_POLL_MILLIS = 1_000L
private const val LOCK_STATE_IDLE_POLL_MILLIS = 200L
private const val LOCK_STATE_POWER_RECHECK_MILLIS = 150L
private const val ANDROID_KEYCODE_POWER = 26
private const val OPAQUE_BLACK_ARGB = 0xff000000.toInt()

data class EmulatorDisplaySize(val width: Int, val height: Int)
private data class LockedEmulatorRotation(val quarterTurn: Int, val landscape: Boolean)
data class EmulatorTouchPoint(val x: Int, val y: Int)
data class ScrcpySessionFrame(val width: Int, val height: Int, val clientResized: Boolean)

/** Extracts the big-endian payload length from scrcpy's 8-byte PTS/flags + 4-byte-size header. */
fun scrcpyFramePayloadSize(header: ByteArray): Int {
    require(header.size == SCRCPY_FRAME_HEADER_BYTES) { "Expected a $SCRCPY_FRAME_HEADER_BYTES-byte scrcpy frame header" }
    require(!scrcpyFrameIsSession(header)) { "A scrcpy session header has no payload" }
    val size = ((header[8].toInt() and 0xff) shl 24) or
        ((header[9].toInt() and 0xff) shl 16) or
        ((header[10].toInt() and 0xff) shl 8) or
        (header[11].toInt() and 0xff)
    require(size in 0..MAX_SCRCPY_FRAME_BYTES) { "Invalid scrcpy frame size: $size" }
    return size
}

/** A metadata-only packet that announces the video size; it is never an H.264 access unit. */
fun scrcpyFrameIsSession(header: ByteArray): Boolean {
    require(header.size == SCRCPY_FRAME_HEADER_BYTES) { "Expected a $SCRCPY_FRAME_HEADER_BYTES-byte scrcpy frame header" }
    return header[0].toInt() and 0x80 != 0
}

fun scrcpySessionFrame(header: ByteArray): ScrcpySessionFrame {
    require(scrcpyFrameIsSession(header)) { "Expected a scrcpy session header" }
    fun readUint32(offset: Int): Int =
        ((header[offset].toInt() and 0xff) shl 24) or
            ((header[offset + 1].toInt() and 0xff) shl 16) or
            ((header[offset + 2].toInt() and 0xff) shl 8) or
            (header[offset + 3].toInt() and 0xff)
    val width = readUint32(4)
    val height = readUint32(8)
    require(width > 0 && height > 0) { "Invalid scrcpy session size: ${width}x${height}" }
    return ScrcpySessionFrame(width, height, header[3].toInt() and 1 != 0)
}

private fun MirrorInput.usesTouchCoordinates(): Boolean = when (this) {
    is MirrorInput.Touch,
    is MirrorInput.Tap,
    is MirrorInput.Swipe -> true
    is MirrorInput.Key,
    is MirrorInput.Text,
    MirrorInput.Back,
    MirrorInput.Home,
    MirrorInput.Recents,
    MirrorInput.Power -> false
}

private fun emulatorDisplayAspectDrifted(frame: MirrorFrame, displaySize: EmulatorDisplaySize): Boolean {
    if (frame.width <= 1 || frame.height <= 1 || displaySize.width <= 0 || displaySize.height <= 0) return false
    val frameAspect = frame.width.toDouble() / frame.height
    val displayAspect = displaySize.width.toDouble() / displaySize.height
    return abs(frameAspect - displayAspect) > 0.03
}

fun emulatorRgb888ToArgb(width: Int, height: Int, rgb: ByteBuffer): IntArray {
    val pixels = IntArray(width * height)
    val bytes = rgb.duplicate()
    bytes.position(0)
    for (index in pixels.indices) {
        val red = bytes.get().toInt() and 0xff
        val green = bytes.get().toInt() and 0xff
        val blue = bytes.get().toInt() and 0xff
        pixels[index] = 0xff000000.toInt() or (red shl 16) or (green shl 8) or blue
    }
    return pixels
}

/**
 * Apply the one low-latency encoder key that the Qualcomm Codec2 stack exposes explicitly.
 *
 * The server accepts arbitrary MediaFormat keys, so this must be limited to Qualcomm devices.
 * An explicit developer override remains authoritative, including an explicit `=0` opt-out.
 */
/** Scrcpy's forward-tunnel readiness sentinel (`DesktopConnection` writes a single `0` byte). */
fun isScrcpyForwardDummyByte(value: Int): Boolean = value == 0

/**
 * Whether an on-device `stat -c %s` / `wc -c` probe matches the local scrcpy-server byte
 * length. Existence alone is not enough — Andy ships updated server jars over time.
 */
fun remoteScrcpyServerSizeMatches(localByteCount: Long, remoteSizeStdout: String): Boolean {
    if (localByteCount <= 0L) return false
    val remoteSize = remoteSizeStdout
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("stat:") }
        ?.substringBefore(' ')
        ?.substringBefore('\t')
        ?.toLongOrNull()
    return remoteSize == localByteCount
}

fun videoCodecOptionsForDevice(
    socManufacturer: String?,
    override: String?,
    preferLowLatency: Boolean = false,
): String? {
    val options = override
        ?.split(',')
        ?.map(String::trim)
        ?.filter(String::isNotEmpty)
        ?.toMutableList()
        ?: mutableListOf()
    val isQualcomm = socManufacturer
        ?.trim()
        ?.lowercase()
        ?.let { it == "qti" || it == "qualcomm" }
        ?: false
    val lowLatencyKey = "vendor.qti-ext-enc-low-latency.enable"
    if (isQualcomm && options.none { it.substringBefore('=').trim() == lowLatencyKey }) {
        options += "$lowLatencyKey=1"
    }
    // MediaCodec KEY_LATENCY — prefer the smallest encode pipeline when mirroring over SSH.
    if (preferLowLatency && options.none { it.substringBefore('=').trim() == "latency" }) {
        options += "latency=1"
    }
    return options.takeIf { it.isNotEmpty() }?.joinToString(",")
}

fun scaledEmulatorTouchPoint(
    x: Int,
    y: Int,
    frame: MirrorFrame,
    displaySize: EmulatorDisplaySize?,
): EmulatorTouchPoint {
    val frameWidth = frame.width.coerceAtLeast(1)
    val frameHeight = frame.height.coerceAtLeast(1)
    val effectiveDisplay = effectiveEmulatorTouchDisplaySize(frame, displaySize)
    val targetWidth = effectiveDisplay?.width ?: frameWidth
    val targetHeight = effectiveDisplay?.height ?: frameHeight
    return EmulatorTouchPoint(
        x = (x.coerceIn(0, frameWidth - 1).toLong() * targetWidth / frameWidth)
            .toInt()
            .coerceIn(0, targetWidth - 1),
        y = (y.coerceIn(0, frameHeight - 1).toLong() * targetHeight / frameHeight)
            .toInt()
            .coerceIn(0, targetHeight - 1),
    )
}

/**
 * When [displaySize] still reflects the unrotated physical panel (portrait) but the live
 * [frame] is landscape (or vice versa), map touches using a size that matches the frame
 * aspect and preserves the longer physical edge. Otherwise gRPC injects into the wrong axis.
 */
fun effectiveEmulatorTouchDisplaySize(
    frame: MirrorFrame,
    displaySize: EmulatorDisplaySize?,
): EmulatorDisplaySize? {
    if (displaySize == null) return null
    if (frame.width <= 1 || frame.height <= 1) return displaySize
    if (!emulatorDisplayAspectDrifted(frame, displaySize)) return displaySize
    val longEdge = maxOf(displaySize.width, displaySize.height).coerceAtLeast(1)
    val (width, height) = scaledCaptureSize(frame.width, frame.height, longEdge)
    return EmulatorDisplaySize(width, height)
}

class DesktopMirrorEngine(
    private val runner: CommandRunner,
    private val devices: DeviceService,
    /**
     * When adb runs against a remote server (SSH tunnel), `adb forward tcp:PORT` listens on the
     * remote host. This bridge opens a matching local SSH forward so we can connect to
     * 127.0.0.1:PORT with only network latency (real scrcpy H.264).
     */
    private val forwardBridge: app.andy.service.AdbForwardBridge? = null,
    /**
     * Rewrite adb argv for long-lived ProcessBuilder launches (scrcpy-server shell). [runner]
     * already rewrites commands it executes; this covers the one process we spawn directly.
     */
    private val rewriteAdbCommand: (List<String>) -> List<String> = { it },
    /** Optional override for lock-state polling cadence (used by deterministic tests). */
    private val lockStatePollMillis: Long? = null,
) : MirrorEngine {
    override val session = MutableStateFlow<MirrorSession?>(null)
    override val frames = MutableStateFlow(MirrorFrame(1, 1, intArrayOf(0xff000000.toInt())))
    override val status = MutableStateFlow("Ready for embedded mirror")
    private val encodedVideoFlow = MutableSharedFlow<EncodedVideoAccessUnit>(
        // Absorb brief collector stalls / wireless jitter. DesktopBugService owns the
        // rolling window; capacity 8 (~130ms at 60fps) dropped AUs and truncated recordings.
        extraBufferCapacity = 512,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    override val encodedVideo: SharedFlow<EncodedVideoAccessUnit> = encodedVideoFlow

    /** Best-effort emit for bug capture; never blocks the live decode path. */
    private fun publishEncodedVideo(unit: EncodedVideoAccessUnit) {
        encodedVideoFlow.tryEmit(unit)
    }

    private fun activeGpuPipeline(): GpuMirrorPipeline? =
        connectedStreamKey?.let(GpuMirrorSessions::get)

    /** Serial this engine currently holds a GPU pipeline reference for; null when unheld. */
    private var gpuPipelineKey: String? = null

    /** Idempotent: drops this engine's single pipeline reference (fallback + teardown may both call). */
    private fun releaseGpuPipeline() {
        gpuPipelineKey?.let(GpuMirrorSessions::release)
        gpuPipelineKey = null
    }
    private var videoJob: Job? = null
    private var lockMonitorJob: Job? = null
    private var videoProcess: Process? = null
    private var controlSocket: Socket? = null
    private var controlOutput: BufferedOutputStream? = null
    private var emulatorGrpcClient: EmulatorGrpcClient? = null
    private var videoForwardPort: Int? = null
    private var connectedSerial: String? = null
    /** Serial plus display id; one engine mirrors exactly one display of a device. */
    private var connectedStreamKey: String? = null
    private var connectedConfig: MirrorVideoConfig? = null
    private var connectedAtNanos: Long = 0L
    private var lastEmulatorDisplaySizeRefreshNanos: Long = 0L
    private var nativeHost: java.awt.Canvas? = null
    private val controlLock = Any()
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pendingRelease: Job? = null

    private val presentationHolders = AtomicInteger(0)
    private val presentingState = MutableStateFlow(true)
    override val presenting: StateFlow<Boolean> = presentingState
    @Volatile private var pendingPause: Job? = null
    @Volatile private var deviceLockedState = false
    private val lockProbeTrigger = Channel<Unit>(Channel.CONFLATED)

    /**
     * Starts optimistic: a surface that never claims presentation (tests, unported hosts) must
     * keep painting, so only a real last-holder release can pause the pipeline.
     */
    override fun acquirePresentation() {
        pendingPause?.cancel()
        pendingPause = null
        if (presentationHolders.getAndIncrement() > 0) return
        presentingState.value = true
        lockProbeTrigger.trySend(Unit)
        // scrcpy and the decoder stayed warm, so the current screen is one repaint away.
        // Never reveal native pixels while the mirrored display is off.
        if (!deviceLockedState) {
            val pipeline = activeGpuPipeline()
            if (pipeline != null) {
                pipeline.refreshAllGeometry()
                pipeline.repaintAll()
            } else if (NativeMirrorJni.isMetalInlineOverlayOpen()) {
                NativeMirrorJni.setInlineOverlayVisible(true)
                NativeMirrorJni.repaintLatestFrame()
            }
        }
    }

    override fun releasePresentation() {
        if (presentationHolders.getAndUpdate { (it - 1).coerceAtLeast(0) } != 1) return
        pendingPause?.cancel()
        // Live → Design hands presentation between surfaces, and the old one can dispose before
        // the new one composes. Pausing on that gap would blank Metal and reset bug capture's
        // rolling window on every navigation, so wait out the handoff first.
        pendingPause = engineScope.launch {
            delay(MIRROR_RELEASE_GRACE_MILLIS)
            if (presentationHolders.get() > 0) return@launch
            presentingState.value = false
            // Keep VideoToolbox fed — dropping access units would stall until the next key frame —
            // but stop putting pixels on a screen no surface owns any more.
            if (NativeMirrorJni.isMetalInlineOverlayOpen()) NativeMirrorJni.setInlineOverlayVisible(false)
        }
    }

    override suspend fun connect(serial: String, config: MirrorVideoConfig): CommandResult {
        val effectiveConfig = if (forwardBridge != null) config.forRemoteTunnel() else config
        val handingOff = pendingRelease?.isActive == true
        pendingRelease?.cancel()
        pendingRelease = null

        if (connectedSerial == serial && videoJob?.isActive == true) {
            // Same config, or warm handoff from another live destination — keep scrcpy running.
            if (connectedConfig == effectiveConfig || handingOff) {
                lockProbeTrigger.trySend(Unit)
                if (!deviceLockedState) {
                    rebindPresentationHost(effectiveConfig)
                    activeGpuPipeline()?.repaintAll()
                }
                return CommandResult.success("Embedded mirror already connected for $serial")
            }
            // Explicit quality/preset change while the session is held — restart.
            tearDownSession()
        } else if (videoJob?.isActive == true || connectedSerial != null) {
            tearDownSession()
        }

        deviceLockedState = false
        connectedSerial = serial
        connectedStreamKey = MirrorTarget.id(serial, effectiveConfig.displayId)
        connectedConfig = effectiveConfig
        connectedAtNanos = System.nanoTime()
        lastEmulatorDisplaySizeRefreshNanos = 0L
        if (config.rendererMode == MirrorRendererMode.Legacy) {
            nativeHost = null
        }
        val adb = devices.adbPath() ?: return CommandResult.failure("ADB not found")
        frames.value = MirrorFrame(1, 1, intArrayOf(0xff000000.toInt()))
        val gpuHubAvailable = config.rendererMode != MirrorRendererMode.Legacy && GpuMirrorJni.isAvailable()
        var useGpuHub = false
        if (gpuHubAvailable) {
            val streamKey = MirrorTarget.id(serial, effectiveConfig.displayId)
            useGpuHub = GpuMirrorSessions.acquire(streamKey) != null
            if (useGpuHub) gpuPipelineKey = streamKey
        }
        // SwingPanel realizes its AWT child just after the Compose tree commits. Connection is
        // also started from a LaunchedEffect, so probe briefly instead of racing that lifecycle
        // and permanently selecting the CPU path for an otherwise supported Live surface.
        val host = if (!useGpuHub && config.rendererMode != MirrorRendererMode.Legacy &&
            NativeMirrorJni.isEmbeddedPresentationSupported()
        ) {
            awaitNativeHost()
        } else {
            null
        }
        val nativeAvailable = useGpuHub || host != null
        val unavailableReason by lazy { acceleratedUnavailableReason() }
        if (config.rendererMode == MirrorRendererMode.Accelerated && !nativeAvailable) {
            val reason = unavailableReason
            session.value = MirrorSession(
                serial = serial,
                requestedMode = config.rendererMode,
                backend = MirrorBackend(MirrorBackendKind.Unavailable, fallbackReason = reason),
                failureReason = reason,
            )
            status.value = "Accelerated mirror unavailable · $reason"
            return CommandResult.failure(status.value)
        }
        var useNativeRenderer = config.rendererMode != MirrorRendererMode.Legacy && nativeAvailable
        if (useNativeRenderer && useGpuHub) {
            nativeHost = null
            NativeMirrorJni.setInlineOverlayVisible(false)
        } else if (useNativeRenderer && host != null) {
            // Product GPU path: borderless Metal surface letterboxed over the Live Canvas.
            if (!NativeMirrorJni.openMetalInlineOverlay(host)) {
                val reason = "VideoToolbox/Metal inline overlay initialization failed"
                if (config.rendererMode == MirrorRendererMode.Accelerated) {
                    session.value = MirrorSession(
                        serial = serial,
                        requestedMode = config.rendererMode,
                        backend = MirrorBackend(MirrorBackendKind.Unavailable, fallbackReason = reason),
                        failureReason = reason,
                    )
                    status.value = "Accelerated mirror unavailable · $reason"
                    return CommandResult.failure(status.value)
                }
                useNativeRenderer = false
            } else {
                nativeHost = host
            }
        }
        val fallbackReason = if (!useNativeRenderer && config.rendererMode == MirrorRendererMode.Auto) {
            "$unavailableReason; using legacy CPU presentation"
        } else {
            null
        }
        if (!useNativeRenderer) publishLegacySession(serial, effectiveConfig, fallbackReason = fallbackReason)
        val scrcpyServer = ScrcpyServerLocator.find()
            ?: run {
                releaseGpuPipeline()
                NativeMirrorJni.destroyPresentation()
                nativeHost = null
                return CommandResult.failure("Andy’s bundled scrcpy server is missing. Reinstall Andy or set SCRCPY_SERVER_PATH for local protocol development.")
            }
        val remoteNote = if (forwardBridge != null && effectiveConfig != config) " (remote SSH cap)" else ""
        status.value = legacyStatus(
            "Starting scrcpy-server raw H.264 mirror for $serial (${effectiveConfig.maxSize}px, ${effectiveConfig.bitRate / 1_000_000.0} Mbps$remoteNote)",
        )
        startMirrorVideoJob(adb, serial, scrcpyServer, effectiveConfig, useNativeRenderer)
        startLockStateMonitor(adb, serial, effectiveConfig, useNativeRenderer)
        return CommandResult.success("Embedded mirror starting for $serial")
    }

    override suspend fun restartForDisplayChange(serial: String, config: MirrorVideoConfig): CommandResult {
        val effectiveConfig = if (forwardBridge != null) config.forRemoteTunnel() else config
        val adb = devices.adbPath() ?: return CommandResult.failure("ADB not found")
        if (connectedSerial != serial || videoJob?.isActive != true || connectedConfig != effectiveConfig) {
            return reconnect(serial, config)
        }
        val scrcpyServer = ScrcpyServerLocator.find()
            ?: return CommandResult.failure("Andy’s bundled scrcpy server is missing. Reinstall Andy or set SCRCPY_SERVER_PATH for local protocol development.")
        // scrcpy creates a virtual display and may restore the rotation it observed when its old
        // transport is torn down. Remember the explicit emulator frame requested by Rotate so the
        // new capture cannot start against the restored portrait display.
        val preservedRotation = if (serial.isEmulatorSerial()) {
            readLockedEmulatorRotation(adb, serial)
        } else {
            null
        }
        stopScrcpyTransport(adb, serial)
        emulatorGrpcClient?.close()
        emulatorGrpcClient = null
        lastEmulatorDisplaySizeRefreshNanos = 0L
        frames.value = MirrorFrame(1, 1, intArrayOf(0xff000000.toInt()))
        session.value = session.value?.let { active ->
            active.copy(
                readyForPresentation = false,
                width = 0,
                height = 0,
                stats = active.stats.copy(framesPresented = 0, displayedFps = 0f, decodedFps = 0f),
            )
        }
        connectedAtNanos = System.nanoTime()
        status.value = "Restarting mirror for display change…"
        if (serial.isEmulatorSerial() && effectiveConfig.displayId == 0) {
            ensureEmulatorGrpcClient(serial)
            applyEmulatorGuestRefreshRate(adb, serial, effectiveConfig.maxFps)
            if (preservedRotation != null) {
                val restored = restoreLockedEmulatorRotation(adb, serial, preservedRotation)
                if (!restored.isSuccess) return restored
            }
        }
        val useNativeRenderer =
            config.rendererMode != MirrorRendererMode.Legacy && activeGpuPipeline() != null
        if (useNativeRenderer) {
            activeGpuPipeline()?.resetDecoderStream()
            val capture = captureSize(adb, serial, effectiveConfig.maxSize)
            frames.value = MirrorFrame(capture.width, capture.height, IntArray(0), frameNumber = 1)
            activeGpuPipeline()?.setContentSize(capture.width, capture.height)
        }
        startMirrorVideoJob(adb, serial, scrcpyServer, effectiveConfig, useNativeRenderer)
        activeGpuPipeline()?.refreshAllGeometry()
        activeGpuPipeline()?.repaintAll()
        return CommandResult.success("Mirror restarting for display change")
    }

    private suspend fun stopScrcpyTransport(adb: String, serial: String) {
        val job = videoJob
        videoJob = null
        job?.cancel()
        synchronized(controlLock) {
            runCatching { controlOutput?.close() }
            controlOutput = null
            runCatching { controlSocket?.close() }
            controlSocket = null
        }
        videoProcess?.destroyForcibly()
        videoProcess = null
        videoForwardPort?.let { port ->
            forwardBridge?.beforeForwardClosed(port)
            runner.run(listOf(adb, "-s", serial, "forward", "--remove", "tcp:$port"), 3)
        }
        videoForwardPort = null
        job?.let { runCatching { it.join() } }
    }

    private fun startMirrorVideoJob(
        adb: String,
        serial: String,
        scrcpyServer: File,
        config: MirrorVideoConfig,
        useNativeRenderer: Boolean,
    ) {
        videoJob = engineScope.launch {
            val emulator = serial.isEmulatorSerial()
            val emulatorDefaultDisplay = emulator && config.displayId == 0
            val wireless = isWirelessAdbSerial(serial)
            if (emulator) {
                awaitEmulatorReady(adb, serial)
            }
            if (emulatorDefaultDisplay) {
                ensureEmulatorGrpcClient(serial)
                // -vsync-rate alone leaves renderFrameRate at 60; force peak/min to match Live FPS.
                applyEmulatorGuestRefreshRate(adb, serial, config.maxFps)
            }
            var coldStartAttempt = 0
            while (isActive && connectedSerial == serial) {
                val gpuPipeline = activeGpuPipeline()
                val framesPresentedBefore = if (useNativeRenderer) {
                    gpuPipeline?.framesPresented() ?: NativeMirrorJni.framesPresented()
                } else {
                    frames.value.frameNumber
                }
                runNativeVideoLoop(adb, serial, scrcpyServer, config)
                if (!isActive || connectedSerial != serial) break
                val framesPresentedAfter = if (useNativeRenderer) {
                    activeGpuPipeline()?.framesPresented() ?: NativeMirrorJni.framesPresented()
                } else {
                    frames.value.frameNumber
                }
                val presentedDuringLoop = framesPresentedAfter - framesPresentedBefore
                if (presentedDuringLoop <= 0L) {
                    coldStartAttempt++
                    // Black Live pane: scrcpy often exits before the first decoded frame on cold
                    // boot or flaky wireless ADB tunnels. Cap retries before giving up.
                    if (coldStartAttempt >= MIRROR_START_MAX_ATTEMPTS) break
                    val kind = when {
                        emulator -> "Emulator"
                        wireless -> "Wireless"
                        else -> "Device"
                    }
                    status.value = "$kind mirror not ready yet; retrying ($coldStartAttempt/$MIRROR_START_MAX_ATTEMPTS)…"
                } else {
                    // Healthy stream that later ended or stalled — keep Live alive.
                    coldStartAttempt = 0
                    status.value = "Video stream interrupted; reconnecting…"
                }
                delay(MIRROR_START_RETRY_DELAY_MILLIS)
                if (useNativeRenderer) {
                    rebindPresentationHost(config)
                }
            }
        }
    }

    private fun startLockStateMonitor(
        adb: String,
        serial: String,
        config: MirrorVideoConfig,
        useNativeRenderer: Boolean,
    ) {
        lockMonitorJob?.cancel()
        lockMonitorJob = engineScope.launch {
            val pollInterval = (lockStatePollMillis
                ?: if (forwardBridge != null) REMOTE_LOCK_STATE_POLL_MILLIS else LOCK_STATE_POLL_MILLIS)
                .coerceAtLeast(10L)
            var firstPoll = true
            while (isActive && connectedSerial == serial) {
                if (!firstPoll && !presentingState.value) {
                    withTimeoutOrNull(LOCK_STATE_IDLE_POLL_MILLIS) { lockProbeTrigger.receive() }
                    continue
                }
                firstPoll = false
                val locked = probeDeviceLocked(adb, serial)
                if (locked != null && connectedSerial == serial) {
                    updateDeviceLocked(serial, config, useNativeRenderer, locked)
                }
                withTimeoutOrNull(pollInterval) { lockProbeTrigger.receive() }
            }
        }
    }

    private suspend fun probeDeviceLocked(adb: String, serial: String): Boolean? {
        val result = runner.run(listOf(adb, "-s", serial, "shell", "dumpsys", "window", "policy"), timeoutSeconds = 3)
        if (!result.isSuccess && result.stdout.isBlank()) return null
        return parseAndroidDeviceLocked(result.stdout.ifBlank { result.stderr })
    }

    private fun updateDeviceLocked(
        serial: String,
        config: MirrorVideoConfig,
        useNativeRenderer: Boolean,
        locked: Boolean,
    ) {
        val changed = deviceLockedState != locked
        deviceLockedState = locked
        if (changed) {
            if (locked) {
                hidePresentationForLock()
                clearCpuFramePixelsForLock()
            } else {
                restorePresentationAfterLock()
            }
        }
        val current = session.value
        if (current != null && current.serial == serial) {
            if (current.deviceLocked != locked) {
                session.value = current.copy(deviceLocked = locked)
            }
        } else if (locked && connectedSerial == serial) {
            // Connected to a device whose display is already off: scrcpy emits no frames while the
            // screen is off, so publish a locked session immediately rather than stalling on a spinner.
            val backend = if (useNativeRenderer) {
                MirrorBackend(
                    kind = MirrorBackendKind.NativeHardware,
                    decoder = nativeGpuDecoderLabel(activeGpuPipeline()?.isHardwareReady() == true),
                    renderer = nativeGpuRendererLabel(),
                )
            } else {
                MirrorBackend(
                    kind = MirrorBackendKind.LegacyCpu,
                    decoder = "FFmpeg software decode",
                    renderer = "Swing BufferedImage",
                )
            }
            session.value = MirrorSession(
                serial = serial,
                requestedMode = config.rendererMode,
                backend = backend,
                deviceLocked = true,
            )
        }
    }

    private fun hidePresentationForLock() {
        val pipeline = activeGpuPipeline()
        if (pipeline != null) {
            pipeline.setAllVisible(false)
        } else if (NativeMirrorJni.isMetalInlineOverlayOpen()) {
            NativeMirrorJni.setInlineOverlayVisible(false)
        }
    }

    private fun clearCpuFramePixelsForLock() {
        val current = frames.value
        if (current.argb.isEmpty()) return
        val pixelCount = (current.width * current.height).coerceAtLeast(1)
        frames.value = current.copy(
            argb = IntArray(pixelCount) { OPAQUE_BLACK_ARGB },
            frameNumber = current.frameNumber + 1,
        )
    }

    /**
     * Re-shows the mirror once the display turns back on, but only while a surface still claims
     * presentation. GPU presenters stay hidden behind the lock placeholder; nothing else reveals
     * them because [MirrorPresentationGuard] now skips presenters that were hidden on purpose.
     */
    private fun restorePresentationAfterLock() {
        if (!presentingState.value) return
        val pipeline = activeGpuPipeline()
        if (pipeline != null) {
            pipeline.showAttachedPresenters()
            pipeline.refreshAllGeometry()
            pipeline.repaintAll()
        } else if (NativeMirrorJni.isMetalInlineOverlayOpen()) {
            NativeMirrorJni.setInlineOverlayVisible(true)
            NativeMirrorJni.repaintLatestFrame()
        }
    }

    private fun schedulePowerLockRecheck() {
        engineScope.launch {
            delay(LOCK_STATE_POWER_RECHECK_MILLIS)
            lockProbeTrigger.trySend(Unit)
            delay(300L)
            lockProbeTrigger.trySend(Unit)
        }
    }

    /**
     * Cancels a deferred [disconnect] teardown. Used when this engine is handed to a pop-out pool
     * so a pending grace-period release cannot kill the transferred scrcpy session.
     */
    fun cancelPendingRelease() {
        pendingRelease?.cancel()
        pendingRelease = null
    }

    override suspend fun disconnect(immediate: Boolean) {
        cancelPendingRelease()
        // Compose Desktop may retain a SwingPanel's native peer briefly after its screen leaves
        // composition. The Metal presenter is an independent AppKit surface, so hide it at the
        // session boundary rather than waiting for that peer's removeNotify callback.
        if (activeGpuPipeline() == null) {
            NativeMirrorJni.setInlineOverlayVisible(false)
        }
        if (connectedSerial == null && videoJob == null && session.value == null) {
            return
        }
        if (immediate) {
            tearDownSession()
            return
        }
        // Destination switches dispose the old screen before composing the next. Delay teardown
        // so Live/Design/Accessibility can reclaim the same scrcpy session within the grace window.
        pendingRelease = engineScope.launch {
            delay(MIRROR_RELEASE_GRACE_MILLIS)
            tearDownSession()
        }
    }

    private suspend fun rebindPresentationHost(config: MirrorVideoConfig) {
        if (deviceLockedState) return
        if (config.rendererMode == MirrorRendererMode.Legacy || activeGpuPipeline() != null) return
        if (!NativeMirrorJni.isEmbeddedPresentationSupported()) return
        val host = awaitNativeHost() ?: return
        nativeHost = host
        if (NativeMirrorJni.isMetalInlineOverlayOpen()) {
            // The departing Live host hides the retained presenter immediately so it cannot
            // float above the next destination. Make it visible only after this new host exists.
            NativeMirrorJni.setInlineOverlayVisible(true)
            NativeMirrorJni.updateMetalLayerGeometry(host)
        } else if (!NativeMirrorJni.openMetalInlineOverlay(host) && config.rendererMode == MirrorRendererMode.Accelerated) {
            status.value = "Accelerated mirror unavailable · VideoToolbox/Metal inline overlay initialization failed"
        }
    }

    private suspend fun tearDownSession() {
        val lockJob = lockMonitorJob
        lockMonitorJob = null
        lockJob?.cancel()
        deviceLockedState = false
        val job = videoJob
        videoJob = null
        job?.cancel()
        val serial = connectedSerial
        val adb = devices.adbPath()
        synchronized(controlLock) {
            runCatching { controlOutput?.close() }
            controlOutput = null
            runCatching { controlSocket?.close() }
            controlSocket = null
        }
        emulatorGrpcClient?.close()
        emulatorGrpcClient = null
        NativeMirrorJni.destroyPresentation()
        nativeHost = null
        videoProcess?.destroyForcibly()
        videoProcess = null
        videoForwardPort?.let { port ->
            forwardBridge?.beforeForwardClosed(port)
            if (adb != null && serial != null) {
                runner.run(listOf(adb, "-s", serial, "forward", "--remove", "tcp:$port"), 3)
            }
        }
        videoForwardPort = null
        // Live may have lowered peak/min to maxFps; restore the launch ceiling so the
        // guest is not left throttled after disconnect.
        if (adb != null && serial != null && serial.isEmulatorSerial()) {
            applyEmulatorGuestRefreshRate(adb, serial, emulatorVsyncRate())
        }
        connectedSerial = null
        connectedStreamKey = null
        connectedConfig = null
        connectedAtNanos = 0L
        lastEmulatorDisplaySizeRefreshNanos = 0L
        // Join the video loop before releasing the GPU pipeline / serial gate so a late
        // consumeH264 cannot interleave with the next engine that acquires this serial.
        job?.let { runCatching { it.join() } }
        releaseGpuPipeline()
        frames.value = MirrorFrame(1, 1, intArrayOf(0xff000000.toInt()))
        session.value = null
        status.value = "Disconnected"
    }

    override suspend fun sendInput(input: MirrorInput): CommandResult {
        val isPowerToggle = input is MirrorInput.Power || (input is MirrorInput.Key && input.keyCode == ANDROID_KEYCODE_POWER)
        val result = sendInputInternal(input)
        if (isPowerToggle) schedulePowerLockRecheck()
        return result
    }

    private suspend fun sendInputInternal(input: MirrorInput): CommandResult {
        // Scrcpy control maps 1:1 to stream pixels. Prefer it for touches so a rotated
        // emulator display (logical landscape vs physical panel size) cannot desync gRPC
        // touch scaling from the live frame the user clicked.
        if (input.usesTouchCoordinates()) {
            sendScrcpyControl(input)?.let { return it }
        }
        val serial = connectedSerial
        if (serial != null && serial.isEmulatorSerial() && connectedConfig?.displayId == 0) {
            val client = emulatorGrpcClient ?: ensureEmulatorGrpcClient(serial)
            client?.let { grpc ->
                val grpcResult = withContext(Dispatchers.IO) {
                    val frame = frames.value
                    val adb = devices.adbPath()
                    val touchInput = input.usesTouchCoordinates()
                    if (adb != null && touchInput) {
                        refreshEmulatorDisplaySizeIfNeeded(grpc, adb, serial, frame)
                    }
                    if (touchInput && grpc.displaySize == null) {
                        return@withContext null
                    }
                    grpc.sendInput(input, frame)
                }
                if (grpcResult != null && (grpcResult.isSuccess || !input.usesTouchCoordinates())) {
                    return grpcResult
                }
            }
        }
        sendScrcpyControl(input)?.let { return it }
        val adb = devices.adbPath() ?: return CommandResult.failure("ADB not found")
        val selectedSerial = connectedSerial ?: devices.listDevices().firstOrNull { it.state == DeviceConnectionState.Online }?.serial
            ?: return CommandResult.failure("No online device")
        val command = when (input) {
            is MirrorInput.Touch -> when (input.action) {
                MirrorTouchAction.Up -> listOf(adb, "-s", selectedSerial, "shell", "input", "tap", input.x.toString(), input.y.toString())
                MirrorTouchAction.Down, MirrorTouchAction.Move -> return CommandResult.success("Touch ${input.action.name} ignored without scrcpy control")
            }
            is MirrorInput.Tap -> listOf(adb, "-s", selectedSerial, "shell", "input", "tap", input.x.toString(), input.y.toString())
            is MirrorInput.Swipe -> listOf(adb, "-s", selectedSerial, "shell", "input", "swipe", input.startX.toString(), input.startY.toString(), input.endX.toString(), input.endY.toString(), input.durationMillis.toString())
            is MirrorInput.Key -> listOf(adb, "-s", selectedSerial, "shell", "input", "keyevent", input.keyCode.toString())
            is MirrorInput.Text -> listOf(adb, "-s", selectedSerial, "shell", "input", "text", input.value.replace(" ", "%s"))
            MirrorInput.Back -> listOf(adb, "-s", selectedSerial, "shell", "input", "keyevent", "4")
            MirrorInput.Home -> listOf(adb, "-s", selectedSerial, "shell", "input", "keyevent", "3")
            MirrorInput.Recents -> listOf(adb, "-s", selectedSerial, "shell", "input", "keyevent", "187")
            MirrorInput.Power -> listOf(adb, "-s", selectedSerial, "shell", "input", "keyevent", "26")
        }
        return runner.run(command)
    }

    private suspend fun ensureEmulatorGrpcClient(serial: String): EmulatorGrpcClient? {
        emulatorGrpcClient?.let { return it }
        val discovery = emulatorGrpcDiscoveryFor(serial) ?: return null
        val port = discovery.port ?: return null
        val adb = devices.adbPath() ?: return null
        val displaySize = readEmulatorDisplaySize(adb, serial)
        return EmulatorGrpcClient(
            host = "127.0.0.1",
            port = port,
            token = discovery.token,
            initialDisplaySize = displaySize?.let { EmulatorDisplaySize(it.width, it.height) },
        ).also { emulatorGrpcClient = it }
    }

    private suspend fun refreshEmulatorDisplaySizeIfNeeded(
        client: EmulatorGrpcClient,
        adb: String,
        serial: String,
        frame: MirrorFrame,
    ) {
        val now = System.nanoTime()
        val withinBootSettleWindow = connectedAtNanos > 0L && now - connectedAtNanos < EMULATOR_DISPLAY_SIZE_SETTLE_NANOS
        val shouldRefresh = client.displaySize == null ||
            withinBootSettleWindow ||
            client.displaySize?.let { displaySize -> emulatorDisplayAspectDrifted(frame, displaySize) } == true
        if (!shouldRefresh) return
        if (now - lastEmulatorDisplaySizeRefreshNanos < EMULATOR_DISPLAY_SIZE_REFRESH_MIN_NANOS) return
        lastEmulatorDisplaySizeRefreshNanos = now

        val next = readEmulatorDisplaySize(adb, serial) ?: return
        client.updateDisplaySize(next)
    }

    private suspend fun sendScrcpyControl(input: MirrorInput): CommandResult? {
        if (synchronized(controlLock) { controlOutput } == null) return null
        // Avoid nested IO dispatcher hops per Move — those stack with SSH RTT into visible lag.
        return runCatching {
            val messages = ScrcpyControlMessage.serialize(input, frames.value)
            synchronized(controlLock) {
                val stream = controlOutput ?: return@runCatching CommandResult.failure("scrcpy control closed")
                messages.forEach(stream::write)
                stream.flush()
                // Start the host-input measurement at the point the command has actually
                // entered the scrcpy control socket. Recording it before serialization or a
                // contended control lock would inflate the end-to-end result with host-side
                // queuing that has not yet injected anything into Android.
                if (session.value?.backend?.kind == MirrorBackendKind.NativeHardware) {
                    activeGpuPipeline()?.recordInput() ?: NativeMirrorJni.recordInput()
                }
            }
            CommandResult.success("Input sent")
        }.getOrElse { error ->
            synchronized(controlLock) {
                runCatching { controlOutput?.close() }
                controlOutput = null
                runCatching { controlSocket?.close() }
                controlSocket = null
            }
            CommandResult.failure("scrcpy control failed: ${error.message ?: error::class.simpleName}")
        }
    }

    private fun publishLegacySession(serial: String, config: MirrorVideoConfig, fallbackReason: String?) {
        session.value = MirrorSession(
            serial = serial,
            requestedMode = config.rendererMode,
            backend = MirrorBackend(
                kind = MirrorBackendKind.LegacyCpu,
                decoder = "FFmpeg software decode",
                renderer = "Swing BufferedImage",
                fallbackReason = fallbackReason,
            ),
            failureReason = fallbackReason,
            deviceLocked = deviceLockedState,
        )
    }

    private fun isLinuxDesktop(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("linux")

    private fun nativeGpuBridgeLabel(): String =
        if (isLinuxDesktop()) "NVDEC/Vulkan" else "VideoToolbox/Metal"

    private fun nativeGpuDecoderLabel(hardwareReady: Boolean): String = when {
        isLinuxDesktop() && hardwareReady -> "NVDEC H.264"
        isLinuxDesktop() -> "FFmpeg software decode"
        else -> "VideoToolbox H.264"
    }

    private fun nativeGpuRendererLabel(): String =
        if (isLinuxDesktop()) "Vulkan" else "Metal"

    private fun publishNativeSession(serial: String, config: MirrorVideoConfig) {
        session.value = MirrorSession(
            serial = serial,
            requestedMode = config.rendererMode,
            backend = MirrorBackend(
                kind = MirrorBackendKind.NativeHardware,
                decoder = nativeGpuDecoderLabel(activeGpuPipeline()?.isHardwareReady() == true),
                renderer = nativeGpuRendererLabel(),
            ),
            deviceLocked = deviceLockedState,
        )
    }

    private fun publishNativePresentationStats(
        framesPresented: Long,
        displayedFps: Float? = null,
        p95InputToPresentMillis: Float? = null,
        readyForPresentation: Boolean? = null,
    ) {
        val active = session.value ?: return
        val frame = frames.value
        val nextStats = active.stats.copy(
            displayedFps = displayedFps ?: active.stats.displayedFps,
            decodedFps = displayedFps ?: active.stats.decodedFps,
            framesPresented = framesPresented,
            p95InputToPresentMillis = p95InputToPresentMillis ?: active.stats.p95InputToPresentMillis,
        )
        val width = frame.width.takeIf { it > 1 }
            ?: active.width.takeIf { active.readyForPresentation && it > 1 }
            ?: 0
        val height = frame.height.takeIf { it > 1 }
            ?: active.height.takeIf { active.readyForPresentation && it > 1 }
            ?: 0
        val ready = readyForPresentation ?: active.readyForPresentation
        if (
            nextStats == active.stats &&
            width == active.width &&
            height == active.height &&
            ready == active.readyForPresentation
        ) return
        session.value = active.copy(
            stats = nextStats,
            width = width,
            height = height,
            readyForPresentation = ready,
        )
    }

    private fun publishCpuFrame(frame: MirrorFrame) {
        frames.value = frame
        val active = session.value ?: return
        // LiveScreen collects session into Compose state. Emitting a new session on every
        // decoded frame recomposes the Swing host and flickers the CPU painter. Only push
        // telemetry when size or fps actually changes (fps is sampled ~1 Hz above).
        val displayedFps = frame.displayedFps ?: frame.decodedFps ?: active.stats.displayedFps
        val decodedFps = frame.decodedFps ?: active.stats.decodedFps
        val sizeChanged = active.width != frame.width || active.height != frame.height
        val fpsChanged =
            displayedFps != active.stats.displayedFps || decodedFps != active.stats.decodedFps
        val framesPresented = frame.frameNumber.coerceAtLeast(active.stats.framesPresented)
        if (!sizeChanged && !fpsChanged && framesPresented == active.stats.framesPresented) return
        session.value = active.copy(
            stats = active.stats.copy(
                displayedFps = displayedFps,
                decodedFps = decodedFps,
                framesPresented = framesPresented,
            ),
            width = frame.width,
            height = frame.height,
        )
    }

    /**
     * VideoToolbox can change pixel-buffer dimensions in-place when Android rotates. Scrcpy does
     * not reconnect for that transition, so the decoded buffer is the authoritative size. Keep
     * Compose, touch metadata, and the Metal presenter's fitted geometry on that same size.
     */
    private fun publishNativeDecodedSize(
        width: Int,
        height: Int,
        gpuPipeline: GpuMirrorPipeline?,
    ) {
        if (width <= 1 || height <= 1) return
        val previous = frames.value
        if (previous.width == width && previous.height == height) return
        frames.value = MirrorFrame(
            width = width,
            height = height,
            argb = IntArray(0),
            frameNumber = previous.frameNumber.coerceAtLeast(1),
        )
        session.value?.let { active ->
            session.value = active.copy(width = width, height = height)
        }
        gpuPipeline?.setContentSize(width, height)
            ?: NativeMirrorJni.setPresentationContentSize(width, height)
    }

    private fun legacyStatus(message: String): String = buildString {
        append(message)
        session.value?.backend?.fallbackReason?.let { append(" · $it") }
    }

    private fun acceleratedUnavailableReason(): String = when {
        !GpuMirrorJni.isAvailable() && !NativeMirrorJni.isEmbeddedPresentationSupported() ->
            NativeMirrorJni.embeddedPresentationFailureReason()
        !GpuMirrorJni.isAvailable() && !NativeMirrorJni.isAvailable() ->
            NativeMirrorJni.embeddedPresentationFailureReason()
        NativeMirrorHostRegistry.current() == null -> "No realized native mirror host is available"
        else -> "The native mirror backend could not initialize"
    }

    private suspend fun awaitNativeHost(): java.awt.Canvas? {
        NativeMirrorHostRegistry.current()?.let { return it }
        val deadline = System.nanoTime() + NATIVE_HOST_WAIT_NANOS
        while (System.nanoTime() < deadline) {
            delay(NATIVE_HOST_WAIT_STEP_MILLIS)
            NativeMirrorHostRegistry.current()?.let { return it }
        }
        return null
    }

    /**
     * adb reports emulators Online before SurfaceFlinger / MediaCodec are ready. Connecting
     * scrcpy in that window yields a black Live pane and a wrong capture aspect. Wait for
     * boot_completed and a readable display size first.
     */
    private suspend fun awaitEmulatorReady(adb: String, serial: String) {
        status.value = "Waiting for emulator boot…"
        val deadline = System.nanoTime() + EMULATOR_BOOT_WAIT_NANOS
        while (System.nanoTime() < deadline && connectedSerial == serial) {
            val boot = runner.run(listOf(adb, "-s", serial, "shell", "getprop", "sys.boot_completed"), 3)
            if (boot.stdout.trim() == "1" && readEmulatorDisplaySize(adb, serial) != null) {
                status.value = "Emulator ready — starting mirror"
                return
            }
            delay(EMULATOR_BOOT_POLL_MILLIS)
        }
        status.value = "Emulator boot wait timed out — starting mirror anyway"
    }

    /**
     * Align system peak/min refresh (and preferred mode) with [rateHz] before scrcpy captures.
     * Launch `-vsync-rate` stays at [emulatorVsyncRate] (default 120) as a mode ceiling only —
     * Android still renders at Live maxFps (default 60) until these settings match.
     * [tearDownSession] restores [emulatorVsyncRate] so a low Live cap does not stick.
     */
    private suspend fun applyEmulatorGuestRefreshRate(adb: String, serial: String, rateHz: Int) {
        val rate = rateHz.coerceIn(1, 240)
        // A display mode is a hardware-panel mode, so it must stay in the panel's natural
        // orientation. Passing the rotated logical size (for example 2424x1080) makes Android
        // reject/reset the mode and snap a force-rotated emulator back to portrait during the
        // scrcpy restart.
        val display = readEmulatorPhysicalDisplaySize(adb, serial)
        val commands = emulatorGuestRefreshShellCommands(
            rateHz = rate,
            displayWidth = display?.width ?: 0,
            displayHeight = display?.height ?: 0,
        )
        for (shellArgs in commands) {
            runner.run(listOf(adb, "-s", serial, "shell") + shellArgs, timeoutSeconds = 3)
        }
    }

    override suspend fun screenshot(serial: String): ByteArray? {
        val adb = devices.adbPath() ?: return null
        val result = runner.run(listOf(adb, "-s", serial, "exec-out", "screencap", "-p"), 8)
        return result.stdout.encodeToByteArray().takeIf { result.isSuccess }
    }

    private suspend fun readEmulatorDisplaySize(
        adb: String,
        serial: String,
        displayId: Int = 0,
    ): EmulatorDisplaySize? {
        // Prefer dumpsys window's cur= size — it follows rotation. `wm size` often
        // only prints Physical size (unrotated panel), which keeps Live portrait after rotate.
        val dumpsys = runner.run(listOf(adb, "-s", serial, "shell", "dumpsys", "window", "displays"), 4)
        val displayOutput = dumpsys.stdout.ifBlank { dumpsys.stderr }
        val parsedDisplay = if (displayId == 0) {
            AndroidParsers.parseDisplay0CurrentSize(displayOutput)
        } else {
            AndroidParsers.parseDisplayCurrentSize(displayOutput, displayId)
        }
        parsedDisplay?.let { parsed ->
            val width = parsed.substringBefore('x').toIntOrNull()
            val height = parsed.substringAfter('x').toIntOrNull()
            if (width != null && height != null && width > 0 && height > 0) {
                return EmulatorDisplaySize(width, height)
            }
        }
        // `wm size` only describes the default display; never use it for a secondary panel.
        if (displayId != 0) return null
        val result = runner.run(listOf(adb, "-s", serial, "shell", "wm", "size"), 4)
        if (!result.isSuccess) return null
        val parsed = AndroidParsers.parseWmSize(result.stdout) ?: return null
        val width = parsed.substringBefore('x').toIntOrNull() ?: return null
        val height = parsed.substringAfter('x').toIntOrNull() ?: return null
        if (width <= 0 || height <= 0) return null
        return EmulatorDisplaySize(width, height)
    }

    private suspend fun readEmulatorPhysicalDisplaySize(adb: String, serial: String): EmulatorDisplaySize? {
        val result = runner.run(listOf(adb, "-s", serial, "shell", "wm", "size"), 4)
        if (!result.isSuccess) return null
        val parsed = AndroidParsers.parseWmPhysicalSize(result.stdout) ?: return null
        val width = parsed.substringBefore('x').toIntOrNull() ?: return null
        val height = parsed.substringAfter('x').toIntOrNull() ?: return null
        if (width <= 0 || height <= 0) return null
        return EmulatorDisplaySize(width, height)
    }

    private suspend fun readLockedEmulatorRotation(adb: String, serial: String): LockedEmulatorRotation? {
        val result = runner.run(listOf(adb, "-s", serial, "shell", "wm", "user-rotation"), 4)
        if (!result.isSuccess || result.stdout.trim().equals("free", ignoreCase = true)) return null
        val quarterTurn = parseWmUserRotation(result.stdout.ifBlank { result.stderr }) ?: return null
        val display = readEmulatorDisplaySize(adb, serial) ?: return null
        return LockedEmulatorRotation(quarterTurn, landscape = display.width > display.height)
    }

    private suspend fun restoreLockedEmulatorRotation(
        adb: String,
        serial: String,
        rotation: LockedEmulatorRotation,
    ): CommandResult {
        runner.run(listOf(adb, "-s", serial, "shell", "wm", "fixed-to-user-rotation", "enabled"), 4)
        runner.run(
            listOf(adb, "-s", serial, "shell", "settings", "put", "system", "accelerometer_rotation", "0"),
            4,
        )
        val lock = runner.run(
            listOf(adb, "-s", serial, "shell", "wm", "user-rotation", "lock", rotation.quarterTurn.toString()),
            4,
        )
        if (!lock.isSuccess) {
            return CommandResult.failure(
                lock.stderr.ifBlank { lock.stdout }.ifBlank { "Could not restore emulator rotation" },
            )
        }

        val deadline = System.nanoTime() + 2_500_000_000L
        while (System.nanoTime() < deadline) {
            val display = readEmulatorDisplaySize(adb, serial)
            if (display != null && (display.width > display.height) == rotation.landscape) {
                return CommandResult.success("Restored emulator rotation")
            }
            delay(100)
        }
        return CommandResult.failure("Mirror restart could not preserve emulator rotation")
    }

    private suspend fun runEmulatorGrpcVideoLoop(adb: String, serial: String, client: EmulatorGrpcClient, config: MirrorVideoConfig) = withContext(Dispatchers.IO) {
        var frameNumber = 0L
        var fpsWindowStartedAt = System.nanoTime()
        var fpsWindowFrame = 0L
        var decodedFps = 0f
        var mappedFramebuffer: EmulatorMappedFramebuffer? = null
        try {
            mappedFramebuffer = if (System.getenv("ANDY_EMULATOR_GRPC_MMAP") != "0") {
                runCatching { EmulatorMappedFramebuffer.create(config.maxSize) }.getOrNull()
            } else {
                null
            }
            val transport = if (mappedFramebuffer != null) "MMAP" else "raw"
            status.value = "Emulator gRPC video connected (${config.maxSize}px $transport RGB stream)"
            val screenshots = client.streamScreenshots(config.maxSize, mappedFramebuffer?.handle)
            while (isActive && screenshots.hasNext()) {
                val image = screenshots.next()
                if (image.width <= 0 || image.height <= 0) {
                    continue
                }
                val expectedBytes = image.width * image.height * EMULATOR_IMAGE_BYTES_PER_PIXEL
                val rgb = if (image.pixels.isNotEmpty()) {
                    ByteBuffer.wrap(image.pixels)
                } else {
                    mappedFramebuffer?.frameBytes(expectedBytes)
                }
                if (rgb == null || rgb.remaining() < expectedBytes) {
                    status.value = "Skipping short emulator frame (${rgb?.remaining() ?: 0}/$expectedBytes bytes)"
                    continue
                }
                fpsWindowFrame++
                val now = System.nanoTime()
                val elapsedNanos = now - fpsWindowStartedAt
                if (elapsedNanos >= 1_000_000_000L) {
                    decodedFps = fpsWindowFrame * 1_000_000_000f / elapsedNanos
                    fpsWindowFrame = 0
                    fpsWindowStartedAt = now
                }
                if (!deviceLockedState) {
                    publishCpuFrame(MirrorFrame(
                        width = image.width,
                        height = image.height,
                        argb = emulatorRgb888ToArgb(image.width, image.height, rgb),
                        frameNumber = ++frameNumber,
                        decodedFps = decodedFps.takeIf { it > 0f },
                    ))
                }
            }
            status.value = "Emulator gRPC video stream ended"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (!isActive) return@withContext
            val reason = error.message ?: error::class.simpleName.orEmpty()
            status.value = "Emulator gRPC video failed; falling back to scrcpy: $reason"
            if (emulatorGrpcClient === client) emulatorGrpcClient = null
            runCatching { client.close() }
            val scrcpyServer = ScrcpyServerLocator.find()
            if (scrcpyServer == null) {
                status.value = "Emulator gRPC video failed and scrcpy-server was not found: $reason"
                return@withContext
            }
            runNativeVideoLoop(adb, serial, scrcpyServer, config)
        } finally {
            mappedFramebuffer?.close()
        }
    }

    private suspend fun runNativeVideoLoop(adb: String, serial: String, scrcpyServer: File, config: MirrorVideoConfig) {
        val streamKey = MirrorTarget.id(serial, config.displayId)
        ScrcpySerialGate.withExclusive(
            streamKey,
            serial,
            onWaiting = {
                status.value = "Waiting for another Live session to release $serial…"
            },
        ) {
            runNativeVideoLoopExclusive(adb, serial, streamKey, scrcpyServer, config)
        }
    }

    private suspend fun runNativeVideoLoopExclusive(
        adb: String,
        serial: String,
        streamKey: String,
        scrcpyServer: File,
        config: MirrorVideoConfig,
    ) = withContext(Dispatchers.IO) {
        // cleanup=false leaves on-device servers after a hard kill; drop orphans before a new
        // MediaCodec capture so Samsung / Qualcomm devices do not encode two streams at once.
        // A second display session on the same device must not pkill the live display's server,
        // and simultaneous display startups must still clean up exactly once.
        ScrcpySerialGate.withDeviceStartup(streamKey, serial) {
            runner.run(killOrphanedScrcpyServerCommand(adb, serial), 5)
        }
        val captureSize = captureSize(adb, serial, config.maxSize, config.displayId)
        val forwardPort = allocateLocalPort()
        val scid = Random.nextInt(1, Int.MAX_VALUE).toString(16).padStart(8, '0')
        videoForwardPort = forwardPort
        val remoteServer = "/data/local/tmp/scrcpy-server-andy.jar"
        if (!ensureRemoteScrcpyServer(adb, serial, scrcpyServer, remoteServer)) {
            return@withContext
        }
        val forward = runner.run(listOf(adb, "-s", serial, "forward", "tcp:$forwardPort", "localabstract:scrcpy_$scid"), 5)
        if (!forward.isSuccess) {
            status.value = "Failed to create adb video tunnel: ${forward.stderr.ifBlank { forward.stdout }.take(180)}"
            return@withContext
        }
        if (forwardBridge != null && !forwardBridge.afterForwardOpened(forwardPort)) {
            status.value = "Failed to SSH-bridge scrcpy port $forwardPort to the remote adb host"
            forwardBridge.beforeForwardClosed(forwardPort)
            runner.run(listOf(adb, "-s", serial, "forward", "--remove", "tcp:$forwardPort"), 3)
            return@withContext
        }
        val socManufacturer = runner.run(
            listOf(adb, "-s", serial, "shell", "getprop", "ro.soc.manufacturer"),
            timeoutSeconds = 3,
        ).stdout.trim()
        val codecOptions = videoCodecOptionsForDevice(
            socManufacturer = socManufacturer,
            override = System.getenv("ANDY_MIRROR_VIDEO_CODEC_OPTIONS"),
            preferLowLatency = forwardBridge != null,
        )?.let { listOf("video_codec_options=$it") }.orEmpty()
        val command = listOf(
            adb,
            "-s", serial,
            "shell",
            "CLASSPATH=$remoteServer",
            "app_process",
            "/",
            "com.genymobile.scrcpy.Server",
            "4.0",
            "scid=$scid",
            "tunnel_forward=true",
            "audio=false",
            "cleanup=false",
            // Preserve each MediaCodec output-buffer boundary. Raw Annex-B requires an extra
            // parser to rediscover access units, which can hold real-time frames in a queue.
            "send_device_meta=false",
            "send_stream_meta=false",
            "send_frame_meta=true",
            // Forward tunnels accept locally before the device socket exists. The server's
            // leading 0x00 lets us retry until the abstract socket is actually ready instead
            // of sleeping a fixed settle window.
            "send_dummy_byte=true",
            "max_size=${config.maxSize}",
            "video_bit_rate=${config.bitRate}",
            "max_fps=${config.maxFps}",
            "video_codec=h264",
            "display_id=${config.displayId}",
            "log_level=info",
        ) + codecOptions
        var frameNumber = 0L
        var fpsWindowStartedAt = System.nanoTime()
        var fpsWindowFrame = 0L
        var decodedFps = 0f
        val process = ProcessBuilder(rewriteAdbCommand(command)).redirectErrorStream(false).start()
        videoProcess = process
        val stderr = StringBuilder()
        val serverStderrPump = launch {
            process.errorStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (stderr.length < 4_000) stderr.appendLine(line)
                    if (line.isNotBlank()) status.value = line.take(180)
                }
            }
        }
        val serverStdoutPump = launch {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.isNotBlank()) status.value = line.take(180)
                }
            }
        }
        var socket: Socket? = null
        var codecContext: AVCodecContext? = null
        var packet: AVPacket? = null
        var frame: AVFrame? = null
        var swsContext: SwsContext? = null
        try {
            // First socket only: consume the forward-tunnel dummy byte, then open control.
            socket = awaitScrcpyVideoSocket(forwardPort)
            synchronized(controlLock) {
                controlSocket = connectScrcpySocket(forwardPort).also {
                    it.tcpNoDelay = true
                    // Prefer low latency over throughput on the control channel (SSH/Tailscale).
                    runCatching { it.setTrafficClass(0x10) } // IPTOS_LOWDELAY
                }
                controlOutput = BufferedOutputStream(controlSocket!!.getOutputStream(), 256)
            }
            status.value = "scrcpy-server video connected (${captureSize.width}x${captureSize.height})"
            var usingNativeRenderer =
                config.rendererMode != MirrorRendererMode.Legacy && (nativeHost != null || activeGpuPipeline() != null)
            var nativeHardwareVerified = false
            var nativeStatsWindowStartedAt = System.nanoTime()
            val gpuPipeline = activeGpuPipeline()
            // New Annex-B stream (possibly mid-session reconnect). Drop stale reference frames so
            // VideoToolbox does not paint P-frames against the previous encoder's IDR — the
            // macroblock / ghosted Look that survives until process death on some GPUs.
            gpuPipeline?.resetDecoderStream()
            var nativeStatsWindowFrames = gpuPipeline?.framesPresented() ?: NativeMirrorJni.framesPresented()
            if (usingNativeRenderer) {
                // Metadata only: the Canvas needs source dimensions for coordinate mapping while
                // VideoToolbox/Metal owns the actual pixels.
                frames.value = MirrorFrame(captureSize.width, captureSize.height, IntArray(0), frameNumber = 1)
                gpuPipeline?.setContentSize(captureSize.width, captureSize.height)
                    ?: NativeMirrorJni.setPresentationContentSize(captureSize.width, captureSize.height)
                status.value = "Native ${nativeGpuBridgeLabel()} mirror connected (${captureSize.width}x${captureSize.height})"
            }

            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 1 shl 20))
            val header = ByteArray(SCRCPY_FRAME_HEADER_BYTES)
            while (isActive) {
                try {
                    input.readFully(header)
                } catch (_: EOFException) {
                    break
                }
                if (scrcpyFrameIsSession(header)) {
                    val sessionFrame = scrcpySessionFrame(header)
                    status.value = "scrcpy session ${sessionFrame.width}x${sessionFrame.height}" +
                        if (sessionFrame.clientResized) " (client resized)" else ""
                    // Keep touch-mapping metadata aligned with the live stream size. This matters
                    // most for max_size=0 (native), where the initial estimate must match the
                    // encoder output or scrcpy control injects into a tiny coordinate space.
                    val previous = frames.value
                    val preserveArgb = if (
                        previous.width == sessionFrame.width &&
                        previous.height == sessionFrame.height
                    ) {
                        previous.argb
                    } else {
                        IntArray(0)
                    }
                    frames.value = MirrorFrame(
                        sessionFrame.width,
                        sessionFrame.height,
                        preserveArgb,
                        frameNumber = previous.frameNumber.coerceAtLeast(1),
                    )
                    session.value?.let { active ->
                        session.value = active.copy(
                            width = sessionFrame.width,
                            height = sessionFrame.height,
                        )
                    }
                    if (usingNativeRenderer) {
                        gpuPipeline?.setContentSize(sessionFrame.width, sessionFrame.height)
                            ?: NativeMirrorJni.setPresentationContentSize(sessionFrame.width, sessionFrame.height)
                    }
                    // Session headers are exactly 12 bytes. Treating their height field as a
                    // payload size consumes the next H.264 access unit and desynchronizes the
                    // stream, which is especially visible on Android Emulator startup.
                    continue
                }
                val payloadSize = scrcpyFramePayloadSize(header)
                val payload = ByteArray(payloadSize)
                try {
                    input.readFully(payload)
                } catch (_: EOFException) {
                    break
                }
                val streamWidth = frames.value.width.coerceAtLeast(captureSize.width)
                val streamHeight = frames.value.height.coerceAtLeast(captureSize.height)
                publishEncodedVideo(
                    EncodedVideoAccessUnit(
                        timestampMillis = System.currentTimeMillis(),
                        // Fresh per-AU buffer; collectors that retain must copy.
                        bytes = payload,
                        width = streamWidth,
                        height = streamHeight,
                    ),
                )
                if (usingNativeRenderer) {
                    val pipeline = activeGpuPipeline()
                    if (pipeline != null) {
                        pipeline.recordTransportIngress()
                        if (!pipeline.consumeH264(payload)) {
                            val reason = "Native decoder rejected the H.264 access unit"
                            if (config.rendererMode == MirrorRendererMode.Accelerated) error(reason)
                            usingNativeRenderer = false
                            releaseGpuPipeline()
                            publishLegacySession(
                                serial,
                                config,
                                fallbackReason = "$reason; using legacy CPU presentation",
                            )
                            status.value = "Native mirror failed; falling back to legacy CPU presentation"
                        } else {
                            val linuxSoftwareReady = isLinuxDesktop() && pipeline.hasDecodedFrame()
                            if (!nativeHardwareVerified && (pipeline.isHardwareReady() || linuxSoftwareReady)) {
                                nativeHardwareVerified = true
                                publishNativeSession(serial, config)
                                status.value = "Verified native ${nativeGpuBridgeLabel()} mirror connected (${captureSize.width}x${captureSize.height})"
                            }
                            val now = System.nanoTime()
                            val framesPresented = pipeline.framesPresented()
                            // Decoding, not presentation, owns stream geometry. In particular,
                            // keep metadata current while the Live Canvas is being recreated or
                            // before a Metal presenter attaches after navigation.
                            pipeline.latestFrameSize()?.let { (width, height) ->
                                publishNativeDecodedSize(width, height, pipeline)
                            }
                            if (pipeline.hasDecodedFrame() && session.value?.readyForPresentation == false) {
                                publishNativePresentationStats(
                                    framesPresented,
                                    readyForPresentation = true,
                                )
                            }
                            if (framesPresented > 0L && session.value?.stats?.framesPresented == 0L) {
                                publishNativePresentationStats(framesPresented)
                            }
                            val elapsedNanos = now - nativeStatsWindowStartedAt
                            if (elapsedNanos >= 1_000_000_000L) {
                                val displayedFps = if (elapsedNanos > 0L) {
                                    (framesPresented - nativeStatsWindowFrames).coerceAtLeast(0) * 1_000_000_000f / elapsedNanos
                                } else {
                                    0f
                                }
                                nativeStatsWindowStartedAt = now
                                nativeStatsWindowFrames = framesPresented
                                publishNativePresentationStats(framesPresented, displayedFps)
                            }
                        }
                    } else {
                        NativeMirrorJni.recordTransportIngress()
                        if (!NativeMirrorJni.consumeH264(payload)) {
                            val reason = "VideoToolbox rejected the H.264 access unit"
                            if (config.rendererMode == MirrorRendererMode.Accelerated) error(reason)
                            usingNativeRenderer = false
                            NativeMirrorJni.destroyPresentation()
                            nativeHost = null
                            publishLegacySession(
                                serial,
                                config,
                                fallbackReason = "$reason; using legacy CPU presentation",
                            )
                            status.value = "Native mirror failed; falling back to legacy CPU presentation"
                        } else {
                            if (!nativeHardwareVerified && NativeMirrorJni.isHardwareReady()) {
                                nativeHardwareVerified = true
                                publishNativeSession(serial, config)
                                status.value = "Verified native ${nativeGpuBridgeLabel()} mirror connected (${captureSize.width}x${captureSize.height})"
                            }
                            val now = System.nanoTime()
                            val framesPresented = NativeMirrorJni.framesPresented()
                            NativeMirrorJni.latestFrameSize()?.let { (width, height) ->
                                publishNativeDecodedSize(width, height, gpuPipeline = null)
                            }
                            if (framesPresented > 0L && session.value?.stats?.framesPresented == 0L) {
                                publishNativePresentationStats(
                                    framesPresented,
                                    p95InputToPresentMillis = NativeMirrorJni.p95InputToPresentMillis(),
                                )
                            }
                            val elapsedNanos = now - nativeStatsWindowStartedAt
                            if (elapsedNanos >= 1_000_000_000L) {
                                val displayedFps = if (elapsedNanos > 0L) {
                                    (framesPresented - nativeStatsWindowFrames).coerceAtLeast(0) * 1_000_000_000f / elapsedNanos
                                } else {
                                    0f
                                }
                                nativeStatsWindowStartedAt = now
                                nativeStatsWindowFrames = framesPresented
                                publishNativePresentationStats(
                                    framesPresented,
                                    displayedFps,
                                    NativeMirrorJni.p95InputToPresentMillis(),
                                )
                            }
                        }
                    }
                }
                if (!usingNativeRenderer) {
                    // The JavaCV path is strictly a fallback. Do not even create FFmpeg's
                    // software codec/parser during a native VideoToolbox/Metal session: that
                    // avoids competing decoder state and proves the normal path has no JVM
                    // frame-presentation dependency.
                    if (codecContext == null || packet == null || frame == null) {
                        val codec = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_H264)
                            ?: error("H.264 fallback decoder not available")
                        codecContext = avcodec.avcodec_alloc_context3(codec)
                            ?: error("Unable to allocate H.264 fallback decoder")
                        codecContext.width(captureSize.width)
                        codecContext.height(captureSize.height)
                        if (avcodec.avcodec_open2(codecContext, codec, null as PointerPointer<*>?) < 0) {
                            error("Unable to open H.264 fallback decoder")
                        }
                        packet = avcodec.av_packet_alloc()
                            ?: error("Unable to allocate H.264 fallback packet")
                        frame = avutil.av_frame_alloc()
                            ?: error("Unable to allocate H.264 fallback frame")
                    }
                    val cpuCodecContext = checkNotNull(codecContext)
                    val cpuPacket = checkNotNull(packet)
                    val cpuFrame = checkNotNull(frame)
                    // `send_frame_meta=true` preserves MediaCodec output-buffer boundaries,
                    // so every non-session payload is already a complete Annex-B access unit.
                    // Feeding it directly avoids a second parser queue and accepts a standalone
                    // SPS/PPS config packet, which FFmpeg's parser may legally report as zero
                    // consumed while waiting for a later picture.
                    if (avcodec.av_new_packet(cpuPacket, payload.size) < 0) {
                        error("Unable to allocate H.264 fallback packet payload")
                    }
                    cpuPacket.data().position(0).put(payload, 0, payload.size)
                    val sendResult = avcodec.avcodec_send_packet(cpuCodecContext, cpuPacket)
                    avcodec.av_packet_unref(cpuPacket)
                    if (sendResult >= 0) {
                        val beforeFrameNumber = frameNumber
                        frameNumber = receiveDecodedFrames(cpuCodecContext, cpuFrame, swsContext, frameNumber, decodedFps)
                        swsContext = currentSwsContext
                        if (frameNumber > beforeFrameNumber) {
                            fpsWindowFrame += frameNumber - beforeFrameNumber
                            val now = System.nanoTime()
                            val elapsedNanos = now - fpsWindowStartedAt
                            if (elapsedNanos >= 1_000_000_000L) {
                                decodedFps = fpsWindowFrame * 1_000_000_000f / elapsedNanos
                                fpsWindowFrame = 0
                                fpsWindowStartedAt = now
                            }
                        }
                    }
                }
            }
            val exitCode = runCatching { process.exitValue() }.getOrNull()
            status.value = "Video stream ended${exitCode?.let { " ($it)" }.orEmpty()}"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            status.value = "Video decode failed: ${error.message ?: error::class.simpleName}"
        } finally {
            serverStderrPump.cancel()
            serverStdoutPump.cancel()
            runCatching { socket?.close() }
            synchronized(controlLock) {
                runCatching { controlOutput?.close() }
                controlOutput = null
                runCatching { controlSocket?.close() }
                controlSocket = null
            }
            swsContext?.let { swscale.sws_freeContext(it) }
            frame?.let { avutil.av_frame_free(it) }
            packet?.let { avcodec.av_packet_free(it) }
            // Avoid avcodec_free_context() here for now. JavaCPP/FFmpeg may crash if
            // packet pointers are still referenced during teardown.
            currentDecodedFrameBuffer?.close()
            currentDecodedFrameBuffer = null
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
            }
            forwardBridge?.beforeForwardClosed(forwardPort)
            runner.run(listOf(adb, "-s", serial, "forward", "--remove", "tcp:$forwardPort"), 3)
            if (videoForwardPort == forwardPort) videoForwardPort = null
            videoProcess = null
        }
    }

    private var currentSwsContext: SwsContext? = null
    private var currentDecodedFrameBuffer: DecodedFrameBuffer? = null
    private var lastPausedCpuFrameNanos: Long = 0L

    /**
     * A paused stream still owes bug capture a trickle of ARGB. Legacy CPU sessions have no native
     * decoder to sample from, so the sparse safety net would otherwise go stale during a recording
     * that outlives its Live surface.
     */
    private fun pausedCpuFrameDue(): Boolean {
        val now = System.nanoTime()
        if (now - lastPausedCpuFrameNanos < PAUSED_CPU_FRAME_INTERVAL_NANOS) return false
        lastPausedCpuFrameNanos = now
        return true
    }

    private fun receiveDecodedFrames(
        codecContext: AVCodecContext,
        frame: AVFrame,
        swsContext: SwsContext?,
        frameNumber: Long,
        decodedFps: Float,
    ): Long {
        var nextFrameNumber = frameNumber
        var context = swsContext
        while (true) {
            val receiveResult = avcodec.avcodec_receive_frame(codecContext, frame)
            if (receiveResult < 0) break
            if (deviceLockedState || (!presentingState.value && !pausedCpuFrameDue())) {
                // Draining keeps the decoder's reference frames valid for an instant resume; skip
                // scaling and publishing pixels while the display is off or while no surface is watching.
                avutil.av_frame_unref(frame)
                continue
            }
            val width = frame.width()
            val height = frame.height()
            if (context == null || width != frames.value.width || height != frames.value.height) {
                context?.let { swscale.sws_freeContext(it) }
                context = swscale.sws_getContext(
                    width,
                    height,
                    frame.format(),
                    width,
                    height,
                    avutil.AV_PIX_FMT_BGRA,
                    swscale.SWS_FAST_BILINEAR,
                    null,
                    null,
                    null as DoubleArray?,
                )
            }
            val output = decodedFrameBuffer(width, height)
            val scaledRows = swscale.sws_scale(context, frame.data(), frame.linesize(), 0, height, output.dstData, output.dstLinesize)
            if (scaledRows <= 0) {
                avutil.av_frame_unref(frame)
                continue
            }
            publishCpuFrame(MirrorFrame(width, height, bgraToArgb(output.bgra, width * height), ++nextFrameNumber, decodedFps.takeIf { it > 0f }))
            avutil.av_frame_unref(frame)
        }
        currentSwsContext = context
        return nextFrameNumber
    }

    private fun decodedFrameBuffer(width: Int, height: Int): DecodedFrameBuffer {
        currentDecodedFrameBuffer?.takeIf { it.width == width && it.height == height }?.let { return it }
        currentDecodedFrameBuffer?.close()
        val bgra = BytePointer(width.toLong() * height * 4L)
        val dstData = PointerPointer<BytePointer>(4)
        val dstLinesize = IntPointer(4)
        avutil.av_image_fill_arrays(dstData, dstLinesize, bgra, avutil.AV_PIX_FMT_BGRA, width, height, 1)
        return DecodedFrameBuffer(width, height, bgra, dstData, dstLinesize).also {
            currentDecodedFrameBuffer = it
        }
    }

    private fun bgraToArgb(bytes: BytePointer, pixelCount: Int): IntArray {
        val pixels = IntArray(pixelCount)
        bytes.position(0)
            .limit(pixelCount.toLong() * 4L)
            .asByteBuffer()
            .order(ByteOrder.LITTLE_ENDIAN)
            .asIntBuffer()
            .get(pixels)
        return pixels
    }

    private data class DecodedFrameBuffer(
        val width: Int,
        val height: Int,
        val bgra: BytePointer,
        val dstData: PointerPointer<BytePointer>,
        val dstLinesize: IntPointer,
    ) {
        fun close() {
            bgra.close()
            dstData.close()
            dstLinesize.close()
        }
    }

    /**
     * Skip re-uploading Andy's scrcpy-server when the on-device copy already matches by size.
     * Probe failure or a size mismatch falls through to `adb push`.
     */
    private suspend fun ensureRemoteScrcpyServer(
        adb: String,
        serial: String,
        localServer: File,
        remoteServer: String,
    ): Boolean {
        val localSize = localServer.length()
        val remote = runner.run(
            listOf(adb, "-s", serial, "shell", "stat", "-c", "%s", remoteServer),
            timeoutSeconds = 3,
        )
        if (remote.isSuccess && remoteScrcpyServerSizeMatches(localSize, remote.stdout)) {
            return true
        }
        val push = runner.run(listOf(adb, "-s", serial, "push", localServer.absolutePath, remoteServer), 10)
        if (!push.isSuccess) {
            status.value = "Failed to push scrcpy-server: ${push.stderr.ifBlank { push.stdout }.take(180)}"
            return false
        }
        return true
    }

    private suspend fun captureSize(
        adb: String,
        serial: String,
        maxSize: Int,
        displayId: Int = 0,
    ): CaptureSize {
        // Retry briefly: on first emulator boot wm size often fails or returns before the
        // display mode is final, which previously fell back to 720x1280 and made Live too wide.
        var display = readEmulatorDisplaySize(adb, serial, displayId)
        if (display == null && serial.isEmulatorSerial()) {
            repeat(10) {
                delay(400)
                display = readEmulatorDisplaySize(adb, serial, displayId)
                if (display != null) return@repeat
            }
        }
        val sourceWidth = display?.width ?: 1080
        val sourceHeight = display?.height ?: 2400
        val (width, height) = scaledCaptureSize(sourceWidth, sourceHeight, maxSize)
        return CaptureSize(width = width, height = height)
    }

    private fun allocateLocalPort(): Int {
        return ServerSocket(0).use { it.localPort }
    }

    /**
     * Connect the video socket and wait for scrcpy's forward-tunnel dummy byte. ADB may accept
     * the local TCP connection before `localabstract:scrcpy_*` exists; those attempts close
     * immediately and are retried here instead of sleeping a fixed settle delay.
     */
    private suspend fun awaitScrcpyVideoSocket(port: Int): Socket {
        var lastError: Throwable? = null
        repeat(SCRCPY_SOCKET_CONNECT_ATTEMPTS) {
            coroutineContext.ensureActive()
            var socket: Socket? = null
            try {
                socket = Socket("127.0.0.1", port).also {
                    it.tcpNoDelay = true
                    runCatching { it.setTrafficClass(0x10) }
                }
                val value = socket.getInputStream().read()
                if (isScrcpyForwardDummyByte(value)) {
                    return socket
                }
                lastError = IllegalStateException(
                    if (value < 0) "scrcpy tunnel closed before dummy byte"
                    else "unexpected scrcpy readiness byte: $value",
                )
                socket.close()
                socket = null
            } catch (cancelled: CancellationException) {
                runCatching { socket?.close() }
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                runCatching { socket?.close() }
            }
            delay(SCRCPY_SOCKET_CONNECT_RETRY_MILLIS)
        }
        throw IllegalStateException("Unable to connect scrcpy video socket", lastError)
    }

    private fun connectScrcpySocket(port: Int): Socket {
        var lastError: Throwable? = null
        repeat(SCRCPY_SOCKET_CONNECT_ATTEMPTS) {
            try {
                val socket = Socket("127.0.0.1", port).also {
                    it.tcpNoDelay = true
                    runCatching { it.setTrafficClass(0x10) }
                }
                return socket
            } catch (error: Throwable) {
                lastError = error
                Thread.sleep(SCRCPY_SOCKET_CONNECT_RETRY_MILLIS)
            }
        }
        throw IllegalStateException("Unable to connect scrcpy socket", lastError)
    }

    private data class CaptureSize(val width: Int, val height: Int)
}
