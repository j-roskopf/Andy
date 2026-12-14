package app.andy.ui.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.model.AndroidDevice
import app.andy.model.AndroidDisplay
import app.andy.model.BugCaptureDraft
import app.andy.model.BugReport
import app.andy.model.DeviceConnectionState
import app.andy.model.DeviceKind
import app.andy.model.IosDeveloperModeStatus
import app.andy.model.IosTarget
import app.andy.model.IosTargetKind
import app.andy.model.IosTargetState
import app.andy.model.MirrorTarget
import app.andy.currentTimeMillis
import app.andy.onExternalFileDrop
import app.andy.service.AndyPlatform
import app.andy.service.AndyServices
import app.andy.service.CommandResult
import app.andy.service.DhuSessionPhase
import app.andy.service.MirrorEngine
import app.andy.service.MirrorInput
import app.andy.service.MirrorRendererMode
import app.andy.service.MirrorSession
import app.andy.service.MirrorVideoConfig
import app.andy.service.RemoteMirrorTuning
import app.andy.service.forRemoteTunnel
import app.andy.service.TargetCapabilities
import app.andy.transfer.DeviceTransferCoordinator
import app.andy.transfer.LocalDropKind
import app.andy.transfer.classifyLocalPaths
import app.andy.model.VirtualDevice
import app.andy.ui.components.PaneDivider
import app.andy.ui.controls.FoldableDisplayProfile
import app.andy.ui.controls.foldableDisplayProfile
import app.andy.ui.controls.foldablePostureForAngle
import app.andy.ui.controls.isFoldableEmulator
import app.andy.ui.controls.parseWmSizePx
import app.andy.ui.controls.readLogicalDisplaySize
import app.andy.ui.controls.rotateDeviceDisplay
import app.andy.ui.controls.setFoldableHingeAngle
import app.andy.ui.controls.setFoldablePosture
import app.andy.ui.controls.sizeForPosture
import app.andy.service.DeviceService
import app.andy.ui.logcat.LogcatState
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.Green
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.Yellow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon

private fun transferStatusColor(status: String): Color = when {
    status.startsWith("App installed") ||
        status.startsWith("App replaced") ||
        status.startsWith("Installed ") ||
        status.startsWith("Replaced ") -> Green
    status.contains("failed", ignoreCase = true) ||
        status.contains("rejected", ignoreCase = true) ||
        status.contains("not allowed", ignoreCase = true) -> Rust
    status == "Cancelled" || status.startsWith("Wait for") -> Yellow
    else -> TextSecondary
}

/** Minimum width reserved for Live's stream/settings/logcat column beside the device. */
internal val LiveSidePanelMinWidth = 360.dp

/** Pane divider + padding between the device column and side panel. */
internal val LivePaneDividerAllowance = 12.dp

internal fun mirrorVideoConfig(
    maxSize: String,
    bitRateMbps: String,
    maxFps: String,
    rendererMode: MirrorRendererMode = MirrorRendererMode.Auto,
    codec: String = LiveMirrorSettings.config.value.codec,
): MirrorVideoConfig {
    val parsedMaxSize = maxSize.toIntOrNull()
    return MirrorVideoConfig(
        maxSize = when (parsedMaxSize) {
            0 -> 0
            null -> 720
            else -> parsedMaxSize.coerceIn(240, 4_320)
        },
        bitRate = ((bitRateMbps.toFloatOrNull()?.coerceIn(0.5f, 80f) ?: 4f) * 1_000_000).toInt(),
        maxFps = maxFps.toIntOrNull()?.coerceIn(15, 120) ?: 60,
        codec = codec.ifBlank { "h264" },
        rendererMode = rendererMode,
    )
}

internal fun MirrorSession.liveTelemetry(): String = buildString {
    append(backend.decoder)
    append(" / ")
    append(backend.renderer)
    if (backend.isHardwareBacked) append(" · GPU accelerated") else append(" · inline CPU")
    if (stats.displayedFps > 0f) append(" · ${stats.displayedFps.toInt()} fps")
    if (stats.droppedFrames > 0) append(" · ${stats.droppedFrames} dropped")
    stats.p95InputToPresentMillis?.let { append(" · ${app.andy.formatDecimal(it, 1)} ms P95") }
    backend.fallbackReason?.let { append(" · $it") }
}

internal enum class LiveStreamChipTone { Neutral, Active, Warning }

internal data class LiveStreamChip(
    val label: String,
    val tone: LiveStreamChipTone = LiveStreamChipTone.Neutral,
)

internal fun liveStreamChips(
    session: MirrorSession?,
    frame: app.andy.service.MirrorFrame?,
    mirrorStatus: String,
): List<LiveStreamChip> {
    val chips = mutableListOf<LiveStreamChip>()
    val width = session?.width?.takeIf { it > 1 } ?: frame?.width?.takeIf { it > 1 }
    val height = session?.height?.takeIf { it > 1 } ?: frame?.height?.takeIf { it > 1 }
    if (width != null && height != null) {
        chips += LiveStreamChip("${width}×${height}")
    }
    if (session?.deviceLocked == true) {
        chips += LiveStreamChip("Locked")
    } else {
        val fps = session?.stats?.displayedFps?.takeIf { it > 0f }
            ?: frame?.displayedFps?.takeIf { it > 0f }
        if (fps != null) {
            chips += LiveStreamChip("${fps.toInt()} fps", LiveStreamChipTone.Active)
        }
    }
    session?.let { active ->
        if (active.backend.decoder != "Unavailable") {
            chips += LiveStreamChip(active.backend.decoder)
        }
        if (active.backend.renderer != "Unavailable") {
            chips += LiveStreamChip(active.backend.renderer)
        }
        chips += LiveStreamChip(
            if (active.backend.isHardwareBacked) "GPU" else "CPU",
            if (active.backend.isHardwareBacked) LiveStreamChipTone.Active else LiveStreamChipTone.Neutral,
        )
        if (active.stats.droppedFrames > 0) {
            chips += LiveStreamChip("${active.stats.droppedFrames} dropped", LiveStreamChipTone.Warning)
        }
        active.stats.p95InputToPresentMillis?.let { latency ->
            chips += LiveStreamChip("${app.andy.formatDecimal(latency, 1)} ms P95")
        }
        active.backend.fallbackReason?.let { reason ->
            chips += LiveStreamChip(reason, LiveStreamChipTone.Warning)
        }
    }
    if (chips.isEmpty() && mirrorStatus.isNotBlank()) {
        chips += LiveStreamChip(mirrorStatus)
    }
    return chips
}

private sealed interface LiveRecordingState {
    data object Idle : LiveRecordingState
    data class Countdown(val seconds: Int) : LiveRecordingState
    data object Recording : LiveRecordingState
    data object Saving : LiveRecordingState
}

@Composable
fun LiveScreen(
    services: AndyServices,
    serial: String?,
    device: AndroidDevice?,
    iosTarget: IosTarget? = null,
    /** True when this device is currently shown in a pop-out window and should not mirror here. */
    mirroredElsewhere: Boolean = false,
    /** Logical displays exposed by [serial]; extras beyond display 0 are stacked below the primary. */
    displays: List<AndroidDisplay> = emptyList(),
    secondaryMirrorFor: (targetId: String) -> MirrorEngine? = { null },
    onSecondaryMirrorHold: (targetId: String) -> Unit = {},
    onSecondaryMirrorRelease: (targetId: String) -> Unit = {},
    devicePaneWidth: Float,
    onStopEmulator: (AndroidDevice) -> Unit,
    stoppingEmulatorSerial: String?,
    stopStatus: String,
    onDevicePaneWidthChange: (Float) -> Unit,
    onBugSaved: () -> Unit,
    onRecordingSaved: () -> Unit,
    logcatState: LogcatState,
    onPopOutMirror: () -> Unit,
    selectedPackage: String?,
    onSelectedPackageChange: (String?) -> Unit,
    transfer: DeviceTransferCoordinator,
    /** Rolling bug capture opt-in from Settings → Live. */
    autoBugCaptureEnabled: Boolean = false,
    foldableHingeAngle: Float = 180f,
    onFoldableHingeAngleChange: (Float) -> Unit = {},
    /** Android Auto intent, hoisted to the shell so DHU outlives Live's composition. */
    androidAutoSerial: String? = null,
    onAndroidAutoSerialChange: (String?) -> Unit = {},
) {
    val isIosTarget = iosTarget != null
    val caps = when {
        iosTarget != null -> TargetCapabilities.of(iosTarget)
        else -> TargetCapabilities.Android
    }
    val mirrorReady = when {
        isIosTarget -> iosTarget.isLiveReady
        else -> serial != null && device?.state == DeviceConnectionState.Online
    }
    // Only iOS Simulator hands off to an external host app (Simulator.app). Android emulators
    // and physical devices use an Andy pop-out window (emulators are launched window-hidden).
    val mirroredInExternalApp =
        mirroredElsewhere && iosTarget?.kind == IosTargetKind.Simulator
    val scope = rememberCoroutineScope()
    var developerModeStatus by remember(iosTarget?.udid) { mutableStateOf<IosDeveloperModeStatus?>(null) }
    LaunchedEffect(iosTarget?.udid, caps.requiresDeveloperMode) {
        if (iosTarget?.kind != IosTargetKind.Physical) {
            developerModeStatus = null
            return@LaunchedEffect
        }
        developerModeStatus = runCatching { services.iosDevices.developerModeStatus(iosTarget.udid) }.getOrNull()
    }
    var mirrorStatus by remember { mutableStateOf("Disconnected") }
    var connectResult by remember { mutableStateOf("") }
    val remoteSessionState by services.remoteSession.state.collectAsState()
    val isRemoteSession = remoteSessionState.isRemote
    val isWeb = services.capabilities.platform == AndyPlatform.Web
    val acceleratedMirror = services.capabilities.acceleratedMirror
    val preferred = LiveMirrorSettings.config.value
    var maxSize by remember {
        mutableStateOf(if (preferred.maxSize == 0) "0" else preferred.maxSize.toString())
    }
    var bitRateMbps by remember {
        mutableStateOf(
            preferred.bitRate.takeIf { it > 0 }?.let { mbps ->
                val value = mbps / 1_000_000f
                if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
            } ?: if (isWeb) "12" else "8",
        )
    }
    var maxFps by remember { mutableStateOf(preferred.maxFps.toString()) }
    var rendererMode by remember(acceleratedMirror) {
        mutableStateOf(if (acceleratedMirror) preferred.rendererMode else MirrorRendererMode.Legacy)
    }
    // A surface recreated for a different target must not inherit presentation stats from the
    // previous connection. In particular, returning to the same iOS serial after Android could
    // reuse framesPresented > 0, hide the loading overlay, and expose a black presenter while the
    // new SimulatorKit session was still attaching.
    var mirrorSession by remember(serial) { mutableStateOf<MirrorSession?>(null) }
    var bugDialogVisible by remember { mutableStateOf(false) }
    var bugSaveStatus by remember { mutableStateOf("") }
    var liveActionStatus by remember { mutableStateOf("") }
    var clipDialogVisible by remember { mutableStateOf(false) }
    var screenshotEditorBytes by remember { mutableStateOf<ByteArray?>(null) }
    var completedRecording by remember { mutableStateOf<BugReport?>(null) }
    var recordingState by remember { mutableStateOf<LiveRecordingState>(LiveRecordingState.Idle) }
    var recordingRequestId by remember { mutableStateOf(0) }
    var recordingStartedAtMillis by remember { mutableStateOf<Long?>(null) }
    var recordingElapsedMillis by remember { mutableStateOf(0L) }
    var localDevicePaneWidth by remember(devicePaneWidth) { mutableStateOf(devicePaneWidth) }
    var userResizedDevicePane by remember(serial) { mutableStateOf(false) }
    var minDevicePaneWidth by remember(serial) { mutableStateOf(360f) }
    var maxDevicePaneWidth by remember(serial) { mutableStateOf(1800f) }
    var currentFittedPaneWidth by remember(serial) { mutableStateOf(devicePaneWidth) }
    // Android Auto DHU: off by default; the intent lives in the shell so leaving Live (or any
    // other navigation that drops this composition) keeps the head unit running. It is cleared on
    // an intentional target switch — not on transient USB AOA offline, which briefly nulls
    // `serial` and must not cancel an in-flight DHU.
    // DHU runs in its own desktop-head-unit window (no Andy embed / pointer forwarding).
    val androidAutoForSerial = androidAutoSerial
    val androidAutoEnabled = androidAutoForSerial != null
    val dhuReadiness by services.dhu.readiness.collectAsState()
    val dhuSession by services.dhu.session.collectAsState()
    val dhuConsole by services.dhu.console.collectAsState()
    val showAndroidAuto = caps.androidAuto && !isWeb &&
        (serial != null || androidAutoForSerial != null) &&
        (device != null || androidAutoForSerial != null)
    val androidAutoReadyHint = remember(dhuReadiness, dhuSession) {
        when {
            !dhuReadiness.ready && dhuReadiness.checks.isNotEmpty() ->
                dhuReadiness.blocking.firstOrNull()?.let { "${it.label}: ${it.remediation ?: it.detail}" }
            dhuSession?.phase == DhuSessionPhase.Running ->
                "DHU running in its own window — interact there; console below"
            dhuSession?.phase == DhuSessionPhase.Starting ->
                "Starting Desktop Head Unit…"
            else -> null
        }
    }

    val sendMirrorInput = rememberMirrorInputSender(services, serial)
    fun sendHardware(input: MirrorInput) {
        sendMirrorInput(input)
    }
    fun handleApkDrop(paths: List<String>) {
        if (serial == null) {
            liveActionStatus = "Select an online device"
            return
        }
        when (classifyLocalPaths(paths)) {
            LocalDropKind.Empty -> Unit
            LocalDropKind.Apks -> {
                transfer.tryStart(scope, "Installing…") {
                    installAll(services.apps, serial, paths)
                }
            }
            LocalDropKind.Files, LocalDropKind.Mixed -> {
                liveActionStatus = "Live accepts APK files only — drop rejected"
            }
        }
    }
    fun runLiveAction(label: String, block: suspend () -> CommandResult) {
        if (serial == null) {
            liveActionStatus = "Select an online device"
            return
        }
        scope.launch {
            val result = block()
            liveActionStatus = "$label: " + if (result.isSuccess) result.stdout.ifBlank { "ok" } else result.stderr.ifBlank { result.stdout }
        }
    }
    LaunchedEffect(transfer.status) {
        if (transfer.status.isNotBlank()) liveActionStatus = transfer.status
    }
    // Keying on the target keeps a mid-countdown disconnect from starting a recording:
    // the old coroutine is cancelled and the new one bails out below.
    LaunchedEffect(recordingRequestId, serial, device?.state, iosTarget?.udid, mirrorReady) {
        if (recordingRequestId == 0) return@LaunchedEffect
        val targetReady = when {
            iosTarget != null -> mirrorReady
            else -> serial != null && device?.state == DeviceConnectionState.Online
        }
        if (!targetReady || serial == null) return@LaunchedEffect
        if (recordingState !is LiveRecordingState.Countdown) return@LaunchedEffect
        for (seconds in 3 downTo 1) {
            recordingState = LiveRecordingState.Countdown(seconds)
            delay(1_000)
        }
        runCatching { services.bugs.beginRecording() }
            .onSuccess {
                recordingStartedAtMillis = currentTimeMillis()
                recordingElapsedMillis = 0L
                recordingState = LiveRecordingState.Recording
                liveActionStatus = "Recording screen and inputs"
            }
            .onFailure { error ->
                recordingState = LiveRecordingState.Idle
                liveActionStatus = error.message ?: "Could not start recording"
            }
    }
    LaunchedEffect(recordingStartedAtMillis, recordingState) {
        val startedAt = recordingStartedAtMillis ?: return@LaunchedEffect
        while (recordingState == LiveRecordingState.Recording) {
            recordingElapsedMillis = (currentTimeMillis() - startedAt).coerceAtLeast(0L)
            delay(1_000)
        }
    }
    fun reconnectMirror(config: MirrorVideoConfig, force: Boolean = false, displayChange: Boolean = false) {
        LiveMirrorSettings.update(config)
        if (serial == null) return
        scope.launch {
            val result = when {
                displayChange -> services.mirror.restartForDisplayChange(serial, config)
                force -> services.mirror.reconnect(serial, config)
                else -> services.mirror.connect(serial, config)
            }
            connectResult = if (result.isSuccess) result.stdout else result.stderr
        }
    }
    fun applyPreset(size: String, mbps: String, fps: String = if (isRemoteSession) RemoteMirrorTuning.MAX_FPS.toString() else "60") {
        maxSize = size
        bitRateMbps = mbps
        maxFps = fps
        reconnectMirror(mirrorVideoConfig(size, mbps, fps, rendererMode))
    }
    fun mirrorConfig(): MirrorVideoConfig = mirrorVideoConfig(maxSize, bitRateMbps, maxFps, rendererMode)
        .let { if (isRemoteSession) it.forRemoteTunnel() else it }
        .also { LiveMirrorSettings.update(it) }
    LaunchedEffect(isRemoteSession) {
        if (!isRemoteSession) return@LaunchedEffect
        val current = mirrorVideoConfig(maxSize, bitRateMbps, maxFps, rendererMode)
        val tuned = current.forRemoteTunnel()
        if (current == tuned) return@LaunchedEffect
        maxSize = tuned.maxSize.toString()
        bitRateMbps = (tuned.bitRate / 1_000_000f).let { value ->
            if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
        }
        maxFps = tuned.maxFps.toString()
        if (serial != null && mirrorReady && !mirroredElsewhere) {
            reconnectMirror(tuned, force = true)
        }
    }
    LaunchedEffect(Unit) {
        services.mirror.status.collectLatest { mirrorStatus = it }
    }
    LaunchedEffect(services.mirror, serial) {
        services.mirror.session.collectLatest { session ->
            mirrorSession = session?.takeIf { it.serial == serial }
        }
    }
    LaunchedEffect(serial, device?.state, iosTarget?.udid, mirrorReady, mirroredElsewhere, androidAutoEnabled) {
        recordingState = LiveRecordingState.Idle
        recordingStartedAtMillis = null
        recordingElapsedMillis = 0L
        // Bug capture is owned by DesktopBugService's mirror.session observer so the rolling
        // 30s buffer survives Live ↔ Design (and other mirror pages) without clearing on leave.
        if (mirrorReady && serial != null && !mirroredElsewhere) {
            val result = services.mirror.connect(serial, mirrorConfig())
            connectResult = if (result.isSuccess) result.stdout else result.stderr
        } else {
            // When this device is mirrored elsewhere, do not disconnect the primary engine here.
            // iOS Simulator handoff / shared-primary pop-outs keep Live's session warm; Android
            // pop-outs of the Live device take over that engine into the pop-out pool instead.
            withContext(NonCancellable) {
                when {
                    mirroredElsewhere -> Unit
                    // Transient offline while AA USB renegotiates — reconnect when mirrorReady returns.
                    androidAutoEnabled -> Unit
                    else -> services.mirror.disconnect(immediate = false)
                }
            }
        }
    }
    // Live only *starts* DHU — stopping belongs to whoever clears the intent, so navigating away
    // from Live (which cancels this effect) leaves the head unit running.
    // Key on androidAutoForSerial only — do not restart when `serial` briefly goes null.
    LaunchedEffect(androidAutoForSerial, mirroredElsewhere) {
        val targetSerial = androidAutoForSerial ?: return@LaunchedEffect
        if (mirroredElsewhere) {
            // The pop-out window owns the mirror; drop AA rather than leave the toggle on with no
            // session behind it.
            onAndroidAutoSerialChange(null)
            return@LaunchedEffect
        }
        // Wait for mirror without keying on mirrorReady — USB accessory reset drops ADB briefly
        // and must not cancel/stop an in-flight DHU start.
        snapshotFlow {
            val online = serial == targetSerial && device?.state == DeviceConnectionState.Online
            Triple(
                online,
                mirrorSession?.takeIf { it.serial == targetSerial }?.readyForPresentation == true,
                connectResult,
            )
        }.first { (online, presenting, connect) ->
            online && (presenting || connect.isNotBlank())
        }
        val phase = services.dhu.session.value?.phase
        val sessionSerial = services.dhu.session.value?.serial
        // Returning to Live with the head unit already up adopts that session instead of
        // restarting it.
        if (sessionSerial == targetSerial &&
            (phase == DhuSessionPhase.Starting || phase == DhuSessionPhase.Running)
        ) {
            return@LaunchedEffect
        }
        services.dhu.refreshReadiness(targetSerial)
        // Non-cancellable: leaving Live mid-start must not abandon a half-launched head unit.
        val result = withContext(NonCancellable) { services.dhu.start(targetSerial) }
        if (!result.isSuccess && result.stderr.isNotBlank()) {
            liveActionStatus = "Android Auto: ${result.stderr}"
        }
    }
    LaunchedEffect(serial, androidAutoForSerial) {
        val readinessSerial = serial ?: androidAutoForSerial
        if (showAndroidAuto && readinessSerial != null) {
            services.dhu.refreshReadiness(readinessSerial)
        }
    }
    val showLogcat = caps.logs
    val showMirrorStreamControls = caps.mirrorStreamControls
    val iosSinglePane = isIosTarget
    var virtualDevices by remember { mutableStateOf<List<VirtualDevice>>(emptyList()) }
    LaunchedEffect(device?.kind, device?.displayName) {
        virtualDevices = if (device?.kind == DeviceKind.Emulator) {
            runCatching { services.avd.listVirtualDevices() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }
    val foldable = caps.foldable && isFoldableEmulator(device, virtualDevices)
    val foldableProfile = remember(foldable, device?.displayName, virtualDevices) {
        if (!foldable) return@remember null
        val avdName = device?.displayName?.trim().orEmpty()
        val avd = virtualDevices.firstOrNull { it.name.equals(avdName, ignoreCase = true) }
        foldableDisplayProfile(avd)
    }
    var foldableCaptureHint by remember(serial) { mutableStateOf<MirrorSourceSize?>(null) }
    fun hintForFoldableAngle(angle: Float, profile: FoldableDisplayProfile?): MirrorSourceSize? {
        val size = profile?.sizeForPosture(foldablePostureForAngle(angle)) ?: return null
        return MirrorSourceSize(size.first, size.second)
    }
    fun applyRotateAndRefresh() {
        if (serial == null) return
        scope.launch {
            val before = runCatching { services.devices.readLogicalDisplaySize(serial) }.getOrNull()
            val result = services.devices.rotateDeviceDisplay(
                serial = serial,
                isEmulator = device?.kind == DeviceKind.Emulator || serial.startsWith("emulator-"),
            )
            liveActionStatus = "Rotate: " + if (result.isSuccess) {
                result.stdout.ifBlank { "ok" }
            } else {
                result.stderr.ifBlank { result.stdout }
            }
            if (result.isSuccess) {
                val confirmed = awaitLogicalOrientationChange(services.devices, serial, before)
                if (confirmed != null) {
                    // The logical display, not the requested sensor turn, owns the outer frame.
                    // Orientation-locked apps stay in their existing aspect; unlocked apps resize
                    // here while the decoded stream catches up.
                    foldableCaptureHint = MirrorSourceSize(confirmed.first, confirmed.second)
                    userResizedDevicePane = false
                }
            } else {
                foldableCaptureHint = null
            }
        }
    }
    fun applyFoldableAndRefresh(label: String, angle: Float, block: suspend () -> CommandResult) {
        if (serial == null) return
        // Resize the Live host immediately to the expected outer/inner geometry.
        foldableCaptureHint = hintForFoldableAngle(angle, foldableProfile) ?: foldableCaptureHint
        userResizedDevicePane = false
        scope.launch {
            val result = block()
            liveActionStatus = if (result.isSuccess) {
                result.stdout.ifBlank { label }
            } else {
                result.stderr.ifBlank { result.stdout }.ifBlank { "$label failed" }
            }
            if (result.isSuccess) {
                // Same stream settings would otherwise no-op connect(); force a full restart
                // so scrcpy picks up the new display mode.
                delay(250)
                reconnectMirror(mirrorConfig(), displayChange = true)
            }
        }
    }
    LaunchedEffect(mirrorSession, foldableCaptureHint, foldableHingeAngle, foldableProfile) {
        val hint = foldableCaptureHint ?: return@LaunchedEffect
        val session = mirrorSession ?: return@LaunchedEffect
        if (!session.readyForPresentation || session.width <= 1 || session.height <= 1) return@LaunchedEffect
        val stream = MirrorSourceSize(session.width, session.height)
        val profile = foldableProfile
        if (profile == null) {
            // Drop rotate hint once the live stream matches the confirmed post-rotate aspect.
            val hintAspect = hint.width.toFloat() / hint.height.toFloat()
            val streamAspect = stream.width.toFloat() / stream.height.toFloat()
            if (kotlin.math.abs(hintAspect - streamAspect) < 0.06f) {
                foldableCaptureHint = null
            }
            return@LaunchedEffect
        }
        val posture = foldablePostureForAngle(foldableHingeAngle)
        if (foldableStreamMatchesPosture(stream, posture, profile)) {
            foldableCaptureHint = null
        }
    }
    val secondaryDisplays = if (isIosTarget) {
        emptyList()
    } else {
        displays.filter { it.id != 0 && it.isEnabled && it.isPhysicalPanel }
    }
    val primaryPaneWeight = displays.firstOrNull { it.id == 0 }?.height?.toFloat()?.takeIf { it > 1f } ?: 1f
    val secondaryTargets = serial?.let { realSerial ->
        secondaryDisplays.map { MirrorTarget.id(realSerial, it.id) }
    }.orEmpty()
    // Hold refcounted engines for the mirrored secondary panels; released when the Live
    // destination leaves composition so the pool does not keep them alive forever.
    val secondaryEngines = remember(serial, secondaryTargets) {
        secondaryTargets.associateWith { targetId ->
            onSecondaryMirrorHold(targetId)
            secondaryMirrorFor(targetId)
        }
    }
    DisposableEffect(secondaryEngines) {
        onDispose { secondaryEngines.keys.forEach(onSecondaryMirrorRelease) }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (iosTarget?.kind == IosTargetKind.Physical) {
        PhysicalIosDeveloperModeBanner(developerModeStatus)
    }
    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(0.dp)) {
        MirrorFrameContent(services.mirror, serial) { frameFlow, frame ->
            val dialogsOpen = bugDialogVisible || clipDialogVisible || completedRecording != null || screenshotEditorBytes != null
            val devicePaneModifier = if (iosSinglePane) {
                Modifier.weight(1f).fillMaxHeight()
            } else {
                Modifier.fillMaxHeight()
            }
            BoxWithConstraints(devicePaneModifier) {
                val fittedDevicePaneWidth = liveDevicePaneFittedWidth(
                    maxPaneHeight = maxHeight,
                    device = device,
                    frame = frame,
                    showHardwareControls = caps.hardwareButtons,
                    showDeviceHeader = serial != null,
                    showChromeControls = caps.chromeControls,
                    session = mirrorSession,
                    captureHint = foldableCaptureHint,
                    foldableProfile = foldableProfile,
                    foldableHingeAngle = foldableHingeAngle,
                    showSideToolbar = caps.hardwareButtons || isIosTarget,
                )
                // Landscape height-fit can ask for more than the row width. Keep enough room
                // for the Live side panel (stream settings / logcat) instead of eating it.
                val maxLeftForSidePanel = (maxWidth - LiveSidePanelMinWidth - LivePaneDividerAllowance)
                    .coerceAtLeast(400.dp)
                val cappedFittedWidth = minOf(fittedDevicePaneWidth, maxLeftForSidePanel)
                val dragMinWidth = liveDevicePaneMinWidth(
                    showSideToolbar = caps.hardwareButtons || isIosTarget,
                ).coerceAtMost(cappedFittedWidth)
                minDevicePaneWidth = dragMinWidth.value
                maxDevicePaneWidth = maxLeftForSidePanel.value
                currentFittedPaneWidth = cappedFittedWidth.value
                // While a foldable open/close hint is active, follow the fitted outer/inner
                // width even if the user previously dragged the divider wider.
                val devicePaneWidthDp = if (userResizedDevicePane && foldableCaptureHint == null) {
                    // Allow shrinking below the height-fit width — LiveDevicePane width-fits
                    // the mirror so the device frame scales down with the column.
                    localDevicePaneWidth.dp.coerceIn(dragMinWidth, maxLeftForSidePanel)
                } else {
                    cappedFittedWidth
                }
                val dhuActive = showAndroidAuto && androidAutoEnabled
                val leftWidth = devicePaneWidthDp
                Column(
                    Modifier
                        .then(
                            if (iosSinglePane) Modifier.fillMaxSize()
                            else Modifier.width(leftWidth).padding(end = 6.dp),
                        )
                        .fillMaxHeight(),
                ) {
                    Box(Modifier.weight(primaryPaneWeight).fillMaxWidth()) {
                        LiveDevicePane(
                            serial = serial,
                            device = device,
                            displayName = iosTarget?.displayName ?: device?.displayName,
                            frame = frame,
                            frameFlow = frameFlow,
                            mirrorStatus = mirrorStatus,
                            mirrorSession = mirrorSession,
                            connectResult = when {
                                mirrorSession?.failureReason != null -> mirrorSession?.failureReason.orEmpty()
                                else -> connectResult
                            },
                            showAndroidNavButtons = caps.navButtons,
                            showHardwareControls = caps.hardwareButtons,
                            showCaptureControls = isIosTarget,
                            showClipTextControl = caps.input,
                            passThroughInput = caps.input,
                            modifier = Modifier.fillMaxSize().onExternalFileDrop(enabled = serial != null) { handleApkDrop(it) },
                            onPower = { sendHardware(MirrorInput.Power) },
                            onVolumeUp = { sendHardware(MirrorInput.Key(24)) },
                            onVolumeDown = { sendHardware(MirrorInput.Key(25)) },
                            onRotate = { applyRotateAndRefresh() },
                            onCaptureScreenshot = {
                                if (serial == null) {
                                    liveActionStatus = "Select an online device"
                                } else {
                                    scope.launch {
                                        val bytes = services.artifacts.captureScreenshotForEditing(serial)
                                        if (bytes != null) {
                                            services.bugs.recordScreenshot(bytes, "Screenshot")
                                            screenshotEditorBytes = bytes
                                        } else {
                                            liveActionStatus = "Screenshot: " + runCatching {
                                                services.artifacts.saveScreenshot(serial, "andy-$serial.png")
                                            }.getOrNull()?.let { result ->
                                                if (result.isSuccess) result.stdout.ifBlank { "ok" } else result.stderr.ifBlank { result.stdout }
                                            }.orEmpty()
                                        }
                                    }
                                }
                            },
                            onBugReport = { bugDialogVisible = true },
                            bugCaptureEnabled = autoBugCaptureEnabled,
                            onRecord = {
                                when (recordingState) {
                                    LiveRecordingState.Idle -> {
                                        recordingState = LiveRecordingState.Countdown(3)
                                        recordingRequestId++
                                    }
                                    LiveRecordingState.Recording -> {
                                        recordingState = LiveRecordingState.Saving
                                        scope.launch {
                                            runCatching { services.bugs.saveRecording(device) }
                                                .onSuccess { recording ->
                                                    recordingState = LiveRecordingState.Idle
                                                    recordingStartedAtMillis = null
                                                    recordingElapsedMillis = 0L
                                                    liveActionStatus = recording.videoCaptureWarning
                                                        ?.let { "Saved ${recording.title} — $it" }
                                                        ?: "Saved ${recording.title}"
                                                    completedRecording = recording
                                                }
                                                .onFailure { error ->
                                                    recordingState = LiveRecordingState.Recording
                                                    liveActionStatus = error.message ?: "Could not save recording"
                                                }
                                        }
                                    }
                                    is LiveRecordingState.Countdown, LiveRecordingState.Saving -> Unit
                                }
                            },
                            recordLabel = when (val state = recordingState) {
                                LiveRecordingState.Idle -> "Record"
                                is LiveRecordingState.Countdown -> state.seconds.toString()
                                LiveRecordingState.Recording -> "Stop"
                                LiveRecordingState.Saving -> "Saving"
                            },
                            recordEnabled = recordingState !is LiveRecordingState.Countdown && recordingState != LiveRecordingState.Saving,
                            recordingCountdown = (recordingState as? LiveRecordingState.Countdown)?.seconds,
                            recordingActive = recordingState == LiveRecordingState.Recording || recordingState == LiveRecordingState.Saving,
                            recordingDuration = recordingElapsedMillis.takeIf { recordingState == LiveRecordingState.Recording }?.let(::formatRecordingDuration),
                            showRecord = true,
                            onClipText = { clipDialogVisible = true },
                            onPopOut = onPopOutMirror,
                            showPopOut = !isWeb && !mirroredElsewhere,
                            mirroredElsewhere = mirroredElsewhere,
                            mirroredInExternalApp = mirroredInExternalApp,
                            surfaceOccluded = dialogsOpen,
                            foldableEnabled = foldable,
                            foldableHingeAngle = foldableHingeAngle,
                            foldableProfile = foldableProfile,
                            foldableCaptureHint = foldableCaptureHint,
                            onInput = sendMirrorInput,
                            onConnect = {
                                reconnectMirror(mirrorConfig())
                            },
                        )
                    }
                    secondaryDisplays.forEach { display ->
                        val targetId = serial?.let { MirrorTarget.id(it, display.id) } ?: return@forEach
                        val engine = secondaryEngines[targetId]
                        Spacer(Modifier.height(8.dp))
                        Box(
                            Modifier
                                .weight(display.height.toFloat().coerceAtLeast(1f))
                                .fillMaxWidth(),
                        ) {
                            if (engine == null) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        "Connecting display ${display.id}…",
                                        color = TextSecondary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            } else {
                                // The stack shares one column width, but a portrait secondary panel
                                // must not be letterboxed inside a landscape-width pane. Match the
                                // preview area to the display aspect and center it in the column.
                                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    val displayAspect =
                                        display.width.toFloat() / display.height.toFloat().coerceAtLeast(1f)
                                    val paneWidth = (maxHeight * displayAspect).coerceAtMost(maxWidth)
                                    // The primary pane's mirror is pushed right by its side toolbar.
                                    // Offset this pane by the same allowance so both screen centers
                                    // line up instead of starting at the same left edge.
                                    val alignToPrimaryToolbar =
                                        liveDevicePaneToolbarAllowance(caps.hardwareButtons || isIosTarget)
                                    Box(
                                        Modifier
                                            .padding(start = alignToPrimaryToolbar)
                                            .width(paneWidth)
                                            .fillMaxHeight(),
                                    ) {
                                        DeviceLivePanel(
                                            services = services,
                                            serial = serial,
                                            device = device,
                                            displayName = "${device?.displayName ?: serial} · Display ${display.id}",
                                            targetId = targetId,
                                            mirror = engine,
                                            modifier = Modifier.fillMaxSize(),
                                            showChromeControls = false,
                                            showDeviceHeader = false,
                                            showPopOut = false,
                                            showContainerChrome = false,
                                            deviceBorderWidth = 0.dp,
                                            deviceCornerRadius = 0.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (dhuActive) {
                        Spacer(Modifier.height(8.dp))
                        DhuConsolePanel(
                            dhu = services.dhu,
                            console = dhuConsole,
                            session = dhuSession,
                            readiness = dhuReadiness,
                            onRetry = {
                                scope.launch { services.dhu.start(androidAutoForSerial) }
                            },
                            onStop = { onAndroidAutoSerialChange(null) },
                        )
                    }
                }
            }
        }
        if (!iosSinglePane) {
        PaneDivider(
            onDrag = { dragX ->
                if (!userResizedDevicePane) {
                    // Start from the on-screen fitted width, not a stale workspace default.
                    localDevicePaneWidth = currentFittedPaneWidth
                }
                userResizedDevicePane = true
                localDevicePaneWidth = (localDevicePaneWidth + dragX).coerceIn(minDevicePaneWidth, maxDevicePaneWidth)
            },
            onDragEnd = {
                if (userResizedDevicePane) onDevicePaneWidthChange(localDevicePaneWidth)
            },
        )
        LiveSidePanel(
            serial = serial,
            device = device,
            displayName = device?.displayName,
            showLogcat = showLogcat,
            showMirrorStreamControls = showMirrorStreamControls,
            showAndroidAuto = showAndroidAuto,
            androidAutoEnabled = androidAutoEnabled,
            onAndroidAutoEnabledChange = { enabled ->
                if (enabled) {
                    serial?.let { onAndroidAutoSerialChange(it) }
                } else {
                    onAndroidAutoSerialChange(null)
                }
            },
            androidAutoReadyHint = androidAutoReadyHint,
            acceleratedMirror = acceleratedMirror,
            isWeb = isWeb,
            isRemoteSession = isRemoteSession,
            maxSize = maxSize,
            bitRateMbps = bitRateMbps,
            maxFps = maxFps,
            rendererMode = rendererMode,
            onMaxSizeChange = { maxSize = it },
            onBitRateMbpsChange = { bitRateMbps = it },
            onMaxFpsChange = { maxFps = it },
            onRendererModeChange = { mode ->
                rendererMode = mode
                reconnectMirror(mirrorVideoConfig(maxSize, bitRateMbps, maxFps, mode))
            },
            onApplyPreset = { size, mbps, fps -> applyPreset(size, mbps, fps) },
            onReconnectMirror = { reconnectMirror(mirrorConfig()) },
            foldable = foldable,
            foldableHingeAngle = foldableHingeAngle,
            onFoldablePostureSelected = { posture ->
                onFoldableHingeAngleChange(posture.defaultAngle)
                applyFoldableAndRefresh("Posture ${posture.label}", posture.defaultAngle) {
                    services.devices.setFoldablePosture(serial!!, posture)
                }
            },
            transferBusy = transfer.busy,
            onCancelTransfer = { transfer.cancel() },
            liveActionStatus = liveActionStatus,
            liveActionStatusColor = transferStatusColor(liveActionStatus),
            onSaveBug = { bugDialogVisible = true },
            bugCaptureEnabled = autoBugCaptureEnabled,
            onStopEmulator = { device?.let(onStopEmulator) },
            stoppingEmulator = stoppingEmulatorSerial == serial,
            stopStatus = stopStatus,
            bugSaveStatus = bugSaveStatus,
            logcat = services.logcat,
            appsService = services.apps,
            selectedPackage = selectedPackage,
            onSelectedPackageChange = onSelectedPackageChange,
            logcatState = logcatState,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(start = 6.dp),
        )
        }
    }
    if (clipDialogVisible) {
        ClipTextDialog(
            onDismiss = { clipDialogVisible = false },
            onSend = { text ->
                sendHardware(MirrorInput.Text(text))
                liveActionStatus = "Clip text: sent"
                clipDialogVisible = false
            },
        )
    }
    screenshotEditorBytes?.let { bytes ->
        ScreenshotEditorSheet(
            pngBytes = bytes,
            artifacts = services.artifacts,
            bugs = services.bugs,
            suggestedName = "andy-${serial ?: "screenshot"}.png",
            onDismiss = { screenshotEditorBytes = null },
        )
    }
    completedRecording?.let { recording ->
        RecordingExportSheet(
            report = recording,
            bugs = services.bugs,
            recordingExport = services.recordingExport,
            onDismiss = {
                completedRecording = null
                onRecordingSaved()
            },
            onRenamed = { newTitle -> completedRecording = recording.copy(title = newTitle) },
        )
    }
    if (bugDialogVisible) {
        BugCaptureDialog(
            onDismiss = { bugDialogVisible = false },
            onSave = { draft ->
                scope.launch {
                    runCatching { services.bugs.saveBug(draft, device) }
                        .onSuccess { report ->
                            bugSaveStatus = report.videoCaptureWarning
                                ?.let { "Saved ${report.title} — $it" }
                                ?: "Saved ${report.title}"
                            bugDialogVisible = false
                            onBugSaved()
                        }
                        .onFailure { error ->
                            bugSaveStatus = error.message ?: "Failed to save bug"
                        }
                }
            },
        )
    }
    }
}

/**
 * Physical iOS honesty banner (Phase 6.1): mirroring only needs USB + "Trust This Computer",
 * but everything else here (input, logs, files, apps) needs Developer Mode enabled on-device.
 */
@Composable
private fun PhysicalIosDeveloperModeBanner(status: IosDeveloperModeStatus?) {
    val enabled = status?.enabled == true
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (enabled) AndyColors.Neutral800 else Yellow.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = when {
                enabled ->
                    "Developer Mode enabled — apps, files, and crash logs available. " +
                        "Input and Controls remain simulator-only."
                else ->
                    "Live mirroring only needs USB + \"Trust This Computer\". Input is view-only on " +
                        "physical devices; Apps and Files need Developer Mode: " +
                        "Settings → Privacy & Security → Developer Mode, then restart the device."
            },
            color = if (enabled) Green else Yellow,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f),
        )
        status?.message?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

private fun formatRecordingDuration(elapsedMillis: Long): String {
    val totalSeconds = (elapsedMillis / 1_000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

/**
 * Waits until `dumpsys window` reports a flipped portrait/landscape aspect after [rotate],
 * so scrcpy restart does not reconnect on the pre-rotate size.
 */
internal suspend fun awaitLogicalOrientationChange(
    devices: DeviceService,
    serial: String,
    previous: Pair<Int, Int>?,
    timeoutMillis: Long = 3_000L,
    pollMillis: Long = 100L,
): Pair<Int, Int>? {
    val previousLandscape = previous != null && previous.first > previous.second
    val deadline = currentTimeMillis() + timeoutMillis
    var latest = previous
    while (currentTimeMillis() < deadline) {
        val next = runCatching { devices.readLogicalDisplaySize(serial) }.getOrNull()
        if (next != null) {
            latest = next
            val nextLandscape = next.first > next.second
            if (previous == null || nextLandscape != previousLandscape) {
                return next
            }
        }
        delay(pollMillis)
    }
    return latest
}

@Composable
internal fun NavIconBack(color: Color, modifier: Modifier = Modifier) {
    LucideIcon(Lucide.ChevronLeft, color, modifier.size(16.dp))
}

@Composable
internal fun NavIconHome(color: Color, modifier: Modifier = Modifier) {
    LucideIcon(Lucide.Circle, color, modifier.size(16.dp))
}

@Composable
internal fun NavIconRecents(color: Color, modifier: Modifier = Modifier) {
    LucideIcon(Lucide.Square, color, modifier.size(16.dp))
}
