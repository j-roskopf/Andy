package com.joetr.andy.mobile.ui

import android.app.Activity
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.andy.ui.components.AndyHorizontalDivider
import app.andy.ui.components.Button
import app.andy.ui.components.EmptyState
import app.andy.ui.components.FilterPill
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.Spinner
import app.andy.ui.components.SpinnerSize
import app.andy.ui.components.TextButton
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.andyTokens
import com.joetr.andy.mobile.data.HostRepository
import com.joetr.andy.mobile.data.SavedHost
import com.joetr.andy.mobile.data.ScreenDisplayMode
import com.joetr.andy.mobile.data.ScreenPointerMode
import com.joetr.andy.mobile.data.networkaccess.NetworkAccessClient
import com.joetr.andy.mobile.data.screen.AppleHighPerformanceSession
import com.joetr.andy.mobile.data.screen.AppleStandardSession
import com.joetr.andy.mobile.data.screen.HevcRenderer
import com.joetr.andy.mobile.data.screen.LegacyRfbSession
import com.joetr.andy.mobile.data.screen.RemoteDisplayInfo
import com.joetr.andy.mobile.data.screen.RemotePointerButton
import com.joetr.andy.mobile.data.screen.RemoteScreenSession
import com.joetr.andy.mobile.data.screen.ScreenSessionService
import com.joetr.andy.mobile.data.screen.ScreenSessionState
import com.joetr.andy.mobile.data.screen.VirtualDisplaySize
import com.joetr.andy.mobile.data.screen.attemptOnCurrentNetwork
import com.joetr.andy.mobile.data.screen.displayRequestFor
import com.joetr.andy.mobile.data.screen.networkChanges
import com.joetr.andy.mobile.data.screen.reconnectLoop
import com.joetr.andy.mobile.data.screen.resolveBestAddress
import com.joetr.andy.mobile.data.secrets.BiometricConfirm
import com.joetr.andy.mobile.data.secrets.KeystoreSecretStore
import com.joetr.andy.mobile.data.vnc.VncStreamQuality
import com.joetr.andy.mobile.ui.screen.ClipboardSyncEffect
import com.joetr.andy.mobile.ui.screen.HardwareKeyHandler
import com.joetr.andy.mobile.ui.screen.MacShortcutSet
import com.joetr.andy.mobile.ui.screen.PictureSurfaceHolder
import com.joetr.andy.mobile.ui.screen.PreciseLoupeOverlay
import com.joetr.andy.mobile.ui.screen.RemoteImeBridge
import com.joetr.andy.mobile.ui.screen.ScreenKeyboardController
import com.joetr.andy.mobile.ui.screen.ScreenPointerOverlay
import com.joetr.andy.mobile.ui.screen.ScreenPointerState
import com.joetr.andy.mobile.ui.screen.ScreenViewport
import com.joetr.andy.mobile.ui.screen.TouchTap
import com.joetr.andy.mobile.ui.screen.isSecondTap
import com.joetr.andy.mobile.ui.screen.rememberRemoteImeController
import com.joetr.andy.mobile.ui.screen.screenMouseInput
import com.joetr.andy.mobile.ui.screen.screenTouchInput
import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.session.engine.PicturePause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_LEGACY_ZOOM = 20f
private const val LEGACY_DOUBLE_TAP_DP = 40f

private data class LegacyViewTransform(val viewport: IntSize, val zoom: Float, val pan: Offset)
private enum class LegacyGesture { Tap, LongPress, Pan, Multi }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenViewerScreen(
    host: SavedHost?,
    repository: HostRepository,
    viewModel: ScreenViewModel,
    networkClient: NetworkAccessClient?,
    onNeedHost: () -> Unit,
    onEditHost: (String) -> Unit,
    fullScreen: Boolean,
    onFullScreenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    keyboardOpen: Boolean = false,
    onKeyboardOpenChange: (Boolean) -> Unit = {},
) {
    val tokens = andyTokens()
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var internalKeyboardOpen by remember { mutableStateOf(false) }
    val isKeyboardOpen = keyboardOpen || internalKeyboardOpen
    val setKeyboardOpen: (Boolean) -> Unit = { open ->
        internalKeyboardOpen = open
        onKeyboardOpenChange(open)
    }

    BackHandler(enabled = isKeyboardOpen) {
        setKeyboardOpen(false)
    }

    if (host == null) {
        EmptyState(
            title = "No host selected",
            description = "Add a Mac or Linux laptop on Hosts, then open its screen from here.",
            actions = { Button(onClick = onNeedHost) { Text("Go to Hosts") } },
            modifier = modifier
                .fillMaxSize()
                .padding(AndySpace.Space6),
        )
        return
    }

    val screenPrefs by repository.screenPrefs.collectAsStateWithLifecycle()
    val localNetwork = rememberLocalNetworkAccess()
    val localNetworkGranted = localNetwork.granted
    val playSoundFlow = remember(repository) {
        MutableStateFlow(repository.screenPrefs.value.playSound)
    }
    LaunchedEffect(screenPrefs.playSound) {
        playSoundFlow.value = screenPrefs.playSound
    }

    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val sessionState by (activeSession?.state ?: remember { MutableStateFlow<ScreenSessionState>(ScreenSessionState.Idle) })
        .collectAsStateWithLifecycle()
    val cursorState by (activeSession?.cursor ?: remember { MutableStateFlow(CursorState()) })
        .collectAsStateWithLifecycle()
    val picturePause by (activeSession?.picturePause ?: remember { MutableStateFlow<PicturePause?>(null) })
        .collectAsStateWithLifecycle()
    val framebuffer by (activeSession?.framebuffer ?: remember { MutableStateFlow(null) })
        .collectAsStateWithLifecycle()
    val remoteDisplays by (activeSession?.displays ?: remember { MutableStateFlow<List<RemoteDisplayInfo>>(emptyList()) })
        .collectAsStateWithLifecycle()
    val activeRemoteDisplayId by (activeSession?.activeDisplayId ?: remember { MutableStateFlow<UInt?>(null) })
        .collectAsStateWithLifecycle()
    var showGestureHint by remember { mutableStateOf(true) }
    var hostIsAppleServer by remember(host.id) { mutableStateOf(host.macProvedItself) }

    // Track activity foreground visibility for reconnectLoop.
    val visibleFlow = remember { MutableStateFlow(true) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> visibleFlow.value = true
                Lifecycle.Event.ON_PAUSE -> visibleFlow.value = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // High Performance viewport & pointer state.
    val hpViewport = remember { ScreenViewport(maxZoom = 8f) }
    val pointerState = remember { ScreenPointerState(screenPrefs.pointerMode) }
    LaunchedEffect(screenPrefs.pointerMode) { pointerState.mode = screenPrefs.pointerMode }
    val pictureSurfaceHolder = remember { PictureSurfaceHolder() }
    var hpContainerSize by remember { mutableStateOf(IntSize(1080, 2200)) }

    // Legacy RFB draw-phase transform state.
    val framePresenter = viewModel.presenter
    val zoomState = remember { mutableFloatStateOf(1f) }
    val panState = remember { mutableStateOf(Offset.Zero) }
    val viewportState = remember { mutableStateOf(IntSize.Zero) }
    var selectedDisplay by remember { mutableStateOf<Int?>(0) }
    var streamQuality by remember { mutableStateOf(repository.vncStreamQuality()) }

    // Keyboard & shortcuts state.
    var bufferMode by remember { mutableStateOf(repository.vncKeyboardBufferMode()) }
    var bufferText by remember { mutableStateOf("") }
    var showFunctionKeys by remember { mutableStateOf(false) }
    var showShortcutsSheet by remember { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf(MacShortcutSet.defaults()) }
    var focusPlainKeys by remember { mutableStateOf(false) }
    var keyboardOpenedByHelper by remember { mutableStateOf(false) }
    var helperUsername by remember { mutableStateOf<String?>(null) }
    var reconnecting by remember { mutableStateOf(false) }
    var connectNonce by remember { mutableIntStateOf(0) }

    val imeController = rememberRemoteImeController()
    val keyboardController = remember { ScreenKeyboardController { viewModel.activeSession.value } }
    val hardwareKeyHandler = remember { HardwareKeyHandler() }
    val bufferFocusRequester = remember { FocusRequester() }
    val softKeyboard = LocalSoftwareKeyboardController.current

    // Keep foreground service in sync with streaming sessions, and honour notification Disconnect.
    LaunchedEffect(sessionState, host.displayName) {
        when (sessionState) {
            is ScreenSessionState.Connecting,
            ScreenSessionState.SigningIn,
            ScreenSessionState.StartingVideo,
            -> {
                ScreenSessionService.start(context, host.displayName)
                ScreenSessionService.setConnected(context, host.displayName, connected = false)
            }
            is ScreenSessionState.Streaming -> {
                ScreenSessionService.start(context, host.displayName)
                ScreenSessionService.setConnected(context, host.displayName, connected = true)
            }
            is ScreenSessionState.Ended, ScreenSessionState.Idle -> {
                if (!reconnecting) ScreenSessionService.stop(context)
            }
            is ScreenSessionState.SomeoneElseSignedIn -> Unit
        }
    }
    LaunchedEffect(Unit) {
        ScreenSessionService.disconnects.collect {
            reconnecting = false
            viewModel.replaceSession(null)
            ScreenSessionService.stop(context)
        }
    }

    // Resolve an active NetworkAccessClient for Phase 3 `andyd` helper synergy.
    val activeNetworkClient = remember(networkClient, host.id) {
        networkClient ?: run {
            viewModel.sessionManager.restoreFromStoredSession()
            viewModel.sessionManager.client
        }
    }

    // Phase 3: Fetch Mac capabilities (symbolic hotkeys, LAN/VPN addresses, username) from `andyd`.
    LaunchedEffect(activeNetworkClient, host.id) {
        val client = activeNetworkClient ?: return@LaunchedEffect
        val caps = runCatching { client.getScreenHelperCapabilities() }.getOrNull() ?: return@LaunchedEffect
        if (caps.supported) {
            caps.username.takeIf { it.isNotBlank() }?.let { helperUsername = it }
            val altAddrs = caps.addresses.map { it.address }.filter { it.isNotBlank() }
            if (altAddrs.isNotEmpty()) {
                repository.updateAlternateAddresses(host.id, altAddrs)
            }
            caps.symbolicHotKeys?.let { hotKeysJson ->
                shortcuts = MacShortcutSet.fromSymbolicHotKeysJson(hotKeysJson.toString())
            }
        }
    }

    // Phase 3: Observe Mac Accessibility focus changes over `andyd` WebSocket.
    LaunchedEffect(activeNetworkClient, host.id, screenPrefs.autoFocusKeyboard) {
        val client = activeNetworkClient ?: return@LaunchedEffect
        runCatching {
            client.observeScreenFocus().collect { event ->
                focusPlainKeys = event.prefersPlainKeys()
                if (!screenPrefs.autoFocusKeyboard) return@collect
                if (event.textInput) {
                    if (!isKeyboardOpen) {
                        keyboardOpenedByHelper = true
                        setKeyboardOpen(true)
                    }
                    // Reveal focused text field above the soft keyboard when zoomed in.
                    event.frame?.let { f ->
                        val densityScale = 2f
                        hpViewport.reveal(
                            Rect(
                                left = f.x * densityScale,
                                top = f.y * densityScale,
                                right = (f.x + f.w) * densityScale,
                                bottom = (f.y + f.h) * densityScale,
                            ),
                            margin = 96f,
                        )
                    }
                } else if (keyboardOpenedByHelper) {
                    keyboardOpenedByHelper = false
                    setKeyboardOpen(false)
                }
            }
        }
    }

    // Resolve password (prompting biometric confirmation if Keystore-locked).
    suspend fun resolvePassword(target: SavedHost): String? {
        val lockMode = repository.vncPasswordLockMode(target.id)
        if (lockMode == KeystoreSecretStore.LockMode.UserAuth) {
            val act = activity ?: return null
            val cipher = repository.cipherToOpenVncPassword(target.id) ?: return null
            val confirmed = suspendCancellableCoroutine<javax.crypto.Cipher?> { cont ->
                BiometricConfirm.confirm(
                    activity = act,
                    title = "Unlock ${target.displayName}",
                    subtitle = "Confirm to connect to Screen Sharing",
                    cipher = cipher,
                ) { unlocked ->
                    if (cont.isActive) cont.resume(unlocked)
                }
            } ?: return null
            return repository.vncPasswordWithCipher(target, confirmed)
        }
        return repository.vncPassword(target)
    }

    // Connect + automatic HP->Mirror/Legacy fallback + automatic reconnect on dropped connection.
    LaunchedEffect(host.id, host.address, host.vncPort, host.vncUsername, connectNonce, screenPrefs.displayMode, screenPrefs.constrainedBandwidth, localNetworkGranted) {
        reconnecting = false
        framePresenter.clear()
        zoomState.floatValue = 1f
        panState.value = Offset.Zero
        selectedDisplay = 0
        hpViewport.fit()
        streamQuality = repository.vncStreamQuality()
        if (!localNetworkGranted) {
            viewModel.replaceSession(null)
            return@LaunchedEffect
        }

        val password = resolvePassword(host)

        suspend fun openOnce(forceMirror: Boolean = false): ScreenSessionState {
            val (resolvedHost, banner) = resolveBestAddress(host)
            val isAppleBanner = banner?.startsWith("RFB 003.889") == true
            if (isAppleBanner) hostIsAppleServer = true
            val hasAccountCreds = host.vncUsername.isNotBlank() && !password.isNullOrBlank()
            val canUseHp = !forceMirror &&
                screenPrefs.displayMode == ScreenDisplayMode.VirtualHevc &&
                isAppleBanner &&
                HevcRenderer.hasHardwareHevcDecoder() &&
                hasAccountCreds
            val canUseAppleMirror = isAppleBanner && hasAccountCreds

            val session: RemoteScreenSession = when {
                canUseHp -> {
                    val displaySize = VirtualDisplaySize.parse(screenPrefs.displaySize)
                    val initialReq = displayRequestFor(
                        size = displaySize,
                        windowWidthPx = hpContainerSize.width.coerceAtLeast(720),
                        windowHeightPx = hpContainerSize.height.coerceAtLeast(1280),
                    )
                    AppleHighPerformanceSession(
                        host = resolvedHost,
                        port = host.vncPort,
                        displayName = host.displayName,
                        username = host.vncUsername,
                        password = password,
                        initialDisplay = initialReq,
                        requireProof = host.macProvedItself,
                        constrainedBandwidth = screenPrefs.constrainedBandwidth,
                        keepsNetworkInBackground = { ScreenSessionService.isRunning },
                        playSound = playSoundFlow,
                        onMacProvedItself = {
                            scope.launch { repository.markMacProvedItself(host.id) }
                        },
                    )
                }
                canUseAppleMirror -> {
                    AppleStandardSession(
                        host = resolvedHost,
                        port = host.vncPort,
                        displayName = host.displayName,
                        username = host.vncUsername,
                        password = password,
                        initialQuality = streamQuality,
                        requireProof = host.macProvedItself,
                        onMacProvedItself = {
                            scope.launch { repository.markMacProvedItself(host.id) }
                        },
                    )
                }
                else -> {
                    val hpHint = if (isAppleBanner && host.vncUsername.isBlank()) {
                        "Standard VNC · Add your Mac username for SRP encryption & HEVC mode"
                    } else {
                        null
                    }
                    LegacyRfbSession(
                        host = resolvedHost,
                        port = host.vncPort,
                        displayName = host.displayName,
                        username = host.vncUsername,
                        password = password,
                        quality = streamQuality,
                        hint = hpHint,
                    )
                }
            }
            viewModel.replaceSession(session)
            // Attach Surface if already created.
            pictureSurfaceHolder.view?.holder?.surface?.takeIf { it.isValid }?.let {
                session.setSurface(it)
            }
            val outcome = session.state.first {
                it is ScreenSessionState.Streaming || it is ScreenSessionState.Ended
            }
            if (outcome is ScreenSessionState.Ended && outcome.unsupportedHighPerformance && !forceMirror) {
                return openOnce(forceMirror = true)
            }
            return outcome
        }

        val firstOutcome = openOnce()
        // Wait for an active streaming session to drop before starting auto-reconnect.
        var terminal: ScreenSessionState.Ended? = firstOutcome as? ScreenSessionState.Ended
        while (true) {
            val currentSession = viewModel.activeSession.value ?: break
            if (terminal == null) {
                terminal = currentSession.state.first { it is ScreenSessionState.Ended } as ScreenSessionState.Ended
            }
            val ended = terminal
            if (!ended.connectionLost || !ended.canRetry || ended.credentialsRejected) break

            reconnecting = true
            val netFlow = networkChanges(context)
            reconnectLoop(
                visible = visibleFlow,
                shouldContinue = { state ->
                    state is ScreenSessionState.Ended && state.canRetry && !state.credentialsRejected
                },
                attempt = {
                    attemptOnCurrentNetwork(
                        isStuck = {
                            val s = viewModel.activeSession.value?.state?.value
                            s is ScreenSessionState.Connecting || s is ScreenSessionState.StartingVideo
                        },
                        otherNetwork = { netFlow.first() },
                        onNetworkChanged = {
                            ScreenSessionState.Ended("Network changed", canRetry = true, connectionLost = true)
                        },
                        attempt = { openOnce() },
                    )
                },
                otherNetwork = { netFlow.first() },
            )
            reconnecting = false
            val after = viewModel.activeSession.value?.state?.value
            if (after is ScreenSessionState.Streaming) {
                terminal = null
            } else {
                break
            }
        }
    }

    // Dynamic virtual display resize on rotation / fold / window size change (High Performance).
    // Do not resize the Mac's virtual display merely because the soft keyboard popped up.
    LaunchedEffect(activeSession, hpContainerSize, screenPrefs.displaySize, isKeyboardOpen) {
        val session = activeSession ?: return@LaunchedEffect
        if (!session.isHighPerformance || isKeyboardOpen) return@LaunchedEffect
        if (hpContainerSize.width <= 0 || hpContainerSize.height <= 0) return@LaunchedEffect
        delay(200)
        val req = displayRequestFor(
            size = VirtualDisplaySize.parse(screenPrefs.displaySize),
            windowWidthPx = hpContainerSize.width,
            windowHeightPx = hpContainerSize.height,
        )
        session.requestDisplaySize(req.pointWidth, req.pointHeight, req.scale)
    }

    // Update High Performance viewport content size when stream dimensions arrive.
    LaunchedEffect(sessionState) {
        val streaming = sessionState as? ScreenSessionState.Streaming ?: return@LaunchedEffect
        if (streaming.highPerformance && streaming.width > 0 && streaming.height > 0) {
            hpViewport.content = Size(streaming.width.toFloat(), streaming.height.toFloat())
        }
    }

    // Update HP viewport obscured bottom height when IME is open.
    val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
    LaunchedEffect(imeBottomPx, isKeyboardOpen) {
        hpViewport.obscuredBottom = if (isKeyboardOpen) imeBottomPx + with(density) { 48.dp.toPx() } else 0f
    }

    // Bidirectional clipboard sync while streaming.
    ClipboardSyncEffect(
        session = activeSession,
        enabled = screenPrefs.clipboardSync && sessionState is ScreenSessionState.Streaming,
    )

    // Mirror / Legacy RFB resampling pipeline.
    val deskW = framebuffer?.width ?: 0
    val deskH = framebuffer?.height ?: 0
    val hasAuthoritativeDisplays = remoteDisplays.isNotEmpty()
    val displayCount = if (hasAuthoritativeDisplays) remoteDisplays.size else inferDisplayCount(deskW, deskH)
    LaunchedEffect(displayCount, hasAuthoritativeDisplays) {
        if (hasAuthoritativeDisplays) {
            selectedDisplay = null
        } else {
            val current = selectedDisplay
            selectedDisplay = when {
                displayCount <= 1 -> null
                current == null -> 0
                else -> current.coerceIn(0, displayCount - 1)
            }
        }
    }
    val crop = remember(deskW, deskH, selectedDisplay, hasAuthoritativeDisplays) {
        if (hasAuthoritativeDisplays) {
            DisplayCrop(null, 0, 0, deskW.coerceAtLeast(1), deskH.coerceAtLeast(1))
        } else {
            displayCrop(deskW, deskH, selectedDisplay)
        }
    }

    LaunchedEffect(activeSession, framePresenter, crop) {
        val session = activeSession ?: return@LaunchedEffect
        if (session.isHighPerformance) return@LaunchedEffect
        combine(
            session.framebuffer,
            session.frameVersion,
            snapshotFlow { LegacyViewTransform(viewportState.value, zoomState.floatValue, panState.value) },
        ) { fb, _, transform -> fb to transform }
            .conflate()
            .collect { (fb, transform) ->
                if (fb == null) {
                    framePresenter.clear()
                    return@collect
                }
                val mapping = computeMapping(transform.viewport, crop, transform.zoom, transform.pan)
                withContext(Dispatchers.Default) {
                    framePresenter.present(fb, mapping, transform.viewport)
                }
            }
    }

    // Immersive bars handling.
    val immersive = fullScreen && !isKeyboardOpen
    LaunchedEffect(immersive) {
        val window = view.findActivityWindowOrNull() ?: return@LaunchedEffect
        val controller = WindowInsetsControllerCompat(window, view)
        if (immersive) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            val changingConfig = activity?.isChangingConfigurations == true
            viewModel.activeSession.value?.releaseAll()
            hardwareKeyHandler.clear()
            if (!changingConfig) {
                viewModel.disconnect()
                ScreenSessionService.stop(context)
            }
            val window = view.findActivityWindowOrNull() ?: return@onDispose
            WindowInsetsControllerCompat(window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Soft keyboard show/hide coordination.
    LaunchedEffect(isKeyboardOpen, bufferMode) {
        if (isKeyboardOpen) {
            delay(40)
            if (bufferMode) {
                runCatching {
                    bufferFocusRequester.requestFocus()
                    softKeyboard?.show()
                }
            } else {
                imeController.show()
            }
        } else {
            keyboardController.clearLatches()
            imeController.hide()
            softKeyboard?.hide()
        }
    }

    fun sendBufferedText() {
        if (bufferText.isEmpty()) return
        val toSend = bufferText
        bufferText = ""
        keyboardController.type(toSend)
    }

    val isHpActive = activeSession?.isHighPerformance == true

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Hidden zero-chrome IME & hardware keyboard focus bridge (always attached while viewing).
        RemoteImeBridge(
            controller = imeController,
            keyboard = keyboardController,
            onHardwareKey = { nativeEvent ->
                val session = viewModel.activeSession.value ?: return@RemoteImeBridge false
                hardwareKeyHandler.handle(session, nativeEvent)
            },
            holdFocus = !bufferMode && !showShortcutsSheet,
            plainKeys = focusPlainKeys,
            modifier = Modifier.size(1.dp),
        )

        if (!fullScreen && !isKeyboardOpen) {
            ViewerHeader(
                host = host,
                state = sessionState,
                reconnecting = reconnecting,
                crop = crop,
                selectedDisplay = selectedDisplay,
                fullScreen = fullScreen,
                keyboardOpen = isKeyboardOpen,
                pointerMode = screenPrefs.pointerMode,
                soundEnabled = screenPrefs.playSound,
                isHighPerformance = isHpActive,
                onTogglePointerMode = {
                    val next = if (screenPrefs.pointerMode == ScreenPointerMode.Direct) {
                        ScreenPointerMode.Trackpad
                    } else {
                        ScreenPointerMode.Direct
                    }
                    scope.launch { repository.updateScreenPrefs { it.copy(pointerMode = next) } }
                },
                onToggleSound = {
                    scope.launch { repository.updateScreenPrefs { it.copy(playSound = !it.playSound) } }
                },
                onOpenShortcuts = { showShortcutsSheet = true },
                onToggleFullScreen = { onFullScreenChange(!fullScreen) },
                onToggleKeyboard = {
                    keyboardOpenedByHelper = false
                    setKeyboardOpen(!isKeyboardOpen)
                },
                onReconnect = { connectNonce++ },
            )

            // Display mode, Zoom Fit/Fill, Quality, and Multi-monitor chips
            if (sessionState is ScreenSessionState.Streaming) {
                val canSwitchAppleMode = hostIsAppleServer && host.vncUsername.isNotBlank() && HevcRenderer.hasHardwareHevcDecoder()
                val legacyFitZoom = fitZoom(viewportState.value, crop)
                val showChipsRow = canSwitchAppleMode || !isHpActive || hpViewport.isZoomed || hpViewport.fillZoom > 1.05f
                if (showChipsRow) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(tokens.palette.windowBg.copy(alpha = 0.96f))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
                        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (canSwitchAppleMode) {
                            DisplayChip(
                                label = if (screenPrefs.displayMode == ScreenDisplayMode.Mirror) {
                                    "Mirror · Screen on"
                                } else {
                                    "HEVC · Screen off"
                                },
                                selected = true,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val next = if (screenPrefs.displayMode == ScreenDisplayMode.Mirror) {
                                        ScreenDisplayMode.VirtualHevc
                                    } else {
                                        ScreenDisplayMode.Mirror
                                    }
                                    scope.launch { repository.updateScreenPrefs { it.copy(displayMode = next) } }
                                },
                            )
                        }
                        if (isHpActive) {
                            if (hpViewport.isZoomed) {
                                DisplayChip(
                                    label = "Fit (${(hpViewport.zoom * 100).roundToInt()}%)",
                                    selected = false,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        hpViewport.fit()
                                    },
                                )
                            } else if (hpViewport.fillZoom > 1.05f) {
                                DisplayChip(
                                    label = "Fill screen",
                                    selected = false,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        hpViewport.zoomToFill()
                                    },
                                )
                            }
                        } else {
                            val isFittedOut = zoomState.floatValue < 0.99f
                            val isZoomedIn = zoomState.floatValue > 1.05f
                            if (isFittedOut) {
                                DisplayChip(
                                    label = "Fill screen",
                                    selected = false,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        zoomState.floatValue = 1f
                                        panState.value = Offset.Zero
                                    },
                                )
                            } else if (isZoomedIn || legacyFitZoom < 0.98f) {
                                DisplayChip(
                                    label = if (isZoomedIn) "Fit (${(zoomState.floatValue * 100).roundToInt()}%)" else "Fit all",
                                    selected = false,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        zoomState.floatValue = if (isZoomedIn) 1f else legacyFitZoom
                                        panState.value = Offset.Zero
                                    },
                                )
                            }
                            Text(
                                "Quality",
                                color = tokens.palette.textTertiary,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            VncStreamQuality.entries.forEach { quality ->
                                DisplayChip(
                                    label = quality.label,
                                    selected = streamQuality == quality,
                                    onClick = {
                                        if (streamQuality == quality) return@DisplayChip
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        streamQuality = quality
                                        repository.saveVncStreamQuality(quality)
                                        activeSession?.updateLegacyQuality(quality)
                                    },
                                )
                            }
                            if (hasAuthoritativeDisplays && remoteDisplays.size > 1) {
                                Spacer(Modifier.width(AndySpace.Space1))
                                DisplayChip(
                                    label = "All",
                                    selected = activeRemoteDisplayId == null,
                                    onClick = {
                                        activeSession?.selectDisplay(null)
                                        zoomState.floatValue = 1f
                                        panState.value = Offset.Zero
                                    },
                                )
                                remoteDisplays.forEach { disp ->
                                    DisplayChip(
                                        label = disp.label,
                                        selected = activeRemoteDisplayId == disp.id,
                                        onClick = {
                                            activeSession?.selectDisplay(disp.id)
                                            zoomState.floatValue = 1f
                                            panState.value = Offset.Zero
                                        },
                                    )
                                }
                            } else if (!hasAuthoritativeDisplays && displayCount > 1) {
                                Spacer(Modifier.width(AndySpace.Space1))
                                DisplayChip(
                                    label = "All",
                                    selected = selectedDisplay == null,
                                    onClick = {
                                        selectedDisplay = null
                                        zoomState.floatValue = 1f
                                        panState.value = Offset.Zero
                                    },
                                )
                                repeat(displayCount) { index ->
                                    DisplayChip(
                                        label = "Display ${index + 1}",
                                        selected = selectedDisplay == index,
                                        onClick = {
                                            selectedDisplay = index
                                            zoomState.floatValue = 1f
                                            panState.value = Offset.Zero
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (showGestureHint) {
                    val hint = when {
                        isHpActive && screenPrefs.pointerMode == ScreenPointerMode.Trackpad ->
                            "Drag cursor · Pinch zoom · 2-finger scroll · 3-finger Spaces"
                        isHpActive && hpViewport.canPan ->
                            "Drag to pan · Pinch zoom · 2-finger scroll · Tap click · Hold precise"
                        isHpActive ->
                            "Pinch to zoom & pan · Tap click · 2-finger scroll · Hold precise"
                        canPan(viewportState.value, crop, zoomState.floatValue) ->
                            "Drag to pan · Pinch zoom · 2-finger scroll · Tap click · Hold drag"
                        else ->
                            "Pinch to zoom · 2-finger scroll · Tap click · 2-finger tap right-click"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(tokens.palette.windowBg.copy(alpha = 0.92f))
                            .clickable { showGestureHint = false }
                            .padding(horizontal = AndySpace.Space3, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                    ) {
                        Text(
                            text = hint,
                            color = tokens.palette.textTertiary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "Hide",
                            color = tokens.palette.textTertiary,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }

        // Main Remote Screen Surface / Canvas area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onSizeChanged { newSize ->
                    hpContainerSize = newSize
                    hpViewport.container = Size(newSize.width.toFloat(), newSize.height.toFloat())
                    val old = viewportState.value
                    val zoom = zoomState.floatValue
                    if (old.width > 0 && old.height > 0 && (old.width != newSize.width || old.height != newSize.height)) {
                        val remote = computeMapping(old, crop, zoom, panState.value)
                            .toRemoteClamped(old.width / 2f, old.height / 2f)
                        val newZoom = zoomPreservingAbsoluteScale(
                            oldViewport = old,
                            newViewport = newSize,
                            crop = crop,
                            oldZoom = zoom,
                            minZoom = fitZoom(newSize, crop),
                            maxZoom = MAX_LEGACY_ZOOM,
                        )
                        viewportState.value = newSize
                        zoomState.floatValue = newZoom
                        panState.value = if (remote != null) {
                            panShowingRemoteAt(newSize, crop, newZoom, remote.first, remote.second, newSize.width / 2f, newSize.height / 2f)
                        } else {
                            clampPan(newSize, crop, newZoom, panState.value)
                        }
                    } else {
                        viewportState.value = newSize
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (isHpActive) {
                val bounds = hpViewport.bounds
                val streamingState = sessionState as? ScreenSessionState.Streaming
                val contentIntSize = IntSize(
                    (streamingState?.width ?: 1440).coerceAtLeast(1),
                    (streamingState?.height ?: 900).coerceAtLeast(1),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(activeSession, contentIntSize, shortcuts) {
                            val session = activeSession ?: return@pointerInput
                            screenTouchInput(
                                session = session,
                                pointer = pointerState,
                                viewport = hpViewport,
                                contentSize = contentIntSize,
                                onSwipe = { action ->
                                    shortcuts.comboFor(action)?.send(session)
                                },
                                onPreciseStart = {
                                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                },
                                onPointerClick = {
                                    keyboardController.cursorMoved()
                                },
                            )
                        }
                        .pointerInput(activeSession, contentIntSize) {
                            val session = activeSession ?: return@pointerInput
                            screenMouseInput(
                                session = session,
                                isOnPicture = { hpViewport.bounds.contains(it) },
                                toRemote = { x, y ->
                                    val c = hpViewport.toContent(Offset(x, y))
                                    c.x.toInt().coerceIn(0, contentIntSize.width - 1) to
                                        c.y.toInt().coerceIn(0, contentIntSize.height - 1)
                                },
                            )
                        },
                ) {
                    val widthDp = with(density) { bounds.width.coerceAtLeast(1f).toDp() }
                    val heightDp = with(density) { bounds.height.coerceAtLeast(1f).toDp() }
                    AndroidView(
                        factory = { ctx ->
                            SurfaceView(ctx).also { sv ->
                                pictureSurfaceHolder.view = sv
                                sv.holder.addCallback(
                                    object : SurfaceHolder.Callback {
                                        override fun surfaceCreated(holder: SurfaceHolder) {
                                            viewModel.activeSession.value?.setSurface(holder.surface)
                                        }
                                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) = Unit
                                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                                            viewModel.activeSession.value?.clearSurface(holder.surface)
                                        }
                                    },
                                )
                            }
                        },
                        update = { sv ->
                            pictureSurfaceHolder.view = sv
                            if (sv.holder.surface.isValid) {
                                viewModel.activeSession.value?.setSurface(sv.holder.surface)
                            }
                        },
                        onRelease = { sv ->
                            if (pictureSurfaceHolder.view === sv) pictureSurfaceHolder.view = null
                            viewModel.activeSession.value?.clearSurface(sv.holder.surface)
                        },
                        modifier = Modifier
                            .offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
                            .size(widthDp, heightDp),
                    )
                    ScreenPointerOverlay(cursor = cursorState, viewport = hpViewport)
                    PreciseLoupeOverlay(
                        pointer = pointerState,
                        cursor = cursorState,
                        viewport = hpViewport,
                        surfaceHolder = pictureSurfaceHolder,
                    )
                }
            } else {
                // Legacy RFB Canvas renderer
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(activeSession, crop) {
                            val session = activeSession ?: return@pointerInput
                            val touchSlop = viewConfiguration.touchSlop
                            val longPressMs = viewConfiguration.longPressTimeoutMillis
                            val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis
                            val doubleTapDist = LEGACY_DOUBLE_TAP_DP * this.density
                            val screenDensity = this.density
                            var lastTap: TouchTap? = null
                            awaitEachGesture {
                                lastTap = handleLegacyViewerGesture(
                                    session = session,
                                    crop = crop,
                                    viewportState = viewportState,
                                    zoomState = zoomState,
                                    panState = panState,
                                    touchSlop = touchSlop,
                                    density = screenDensity,
                                    longPressMs = longPressMs,
                                    doubleTapMs = doubleTapMs,
                                    doubleTapDist = doubleTapDist,
                                    previousTap = lastTap,
                                    haptics = haptics,
                                    view = view,
                                )
                            }
                        },
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val presented = framePresenter.frame.value ?: return@Canvas
                        val mapping = computeMapping(
                            viewportState.value,
                            crop,
                            zoomState.floatValue,
                            panState.value,
                        )
                        drawPresentedFrame(presented, mapping)
                    }
                }
            }

            // Connection / Signing-in / SessionSelect / Error / PicturePause overlays
            when (val current = sessionState) {
                is ScreenSessionState.Connecting,
                ScreenSessionState.SigningIn,
                ScreenSessionState.StartingVideo,
                -> {
                    val statusText = when (current) {
                        is ScreenSessionState.Connecting -> "Connecting to ${current.detail}…"
                        ScreenSessionState.SigningIn -> "Authenticating (SRP-6a)…"
                        ScreenSessionState.StartingVideo -> "Starting Mac HEVC virtual display…"
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
                        modifier = Modifier
                            .clip(AndyShape.Sheet)
                            .background(tokens.palette.surfacePopover)
                            .border(1.dp, tokens.palette.borderMedium, AndyShape.Sheet)
                            .padding(AndySpace.Space5),
                    ) {
                        Spinner(
                            spinnerSize = SpinnerSize.Xl,
                            contentDescription = statusText,
                        )
                        Text(statusText, color = tokens.palette.textPrimary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                is ScreenSessionState.SomeoneElseSignedIn -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
                        modifier = Modifier
                            .padding(AndySpace.Space5)
                            .clip(AndyShape.Sheet)
                            .background(tokens.palette.surfacePopover)
                            .border(1.dp, tokens.palette.borderMedium, AndyShape.Sheet)
                            .padding(AndySpace.Space4),
                    ) {
                        Text(
                            "${current.consoleUser} is using this Mac",
                            color = tokens.palette.textPrimary,
                            fontFamily = DisplayFont,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "Start an independent virtual session for your account without interrupting them.",
                            color = tokens.palette.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = { activeSession?.logInAsSelf() }) {
                            Text("Start my own session")
                        }
                    }
                }
                is ScreenSessionState.Ended -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
                        modifier = Modifier
                            .padding(AndySpace.Space5)
                            .clip(AndyShape.Sheet)
                            .background(tokens.palette.surfacePopover)
                            .border(1.dp, tokens.palette.borderMedium, AndyShape.Sheet)
                            .padding(AndySpace.Space4),
                    ) {
                        if (reconnecting) {
                            Spinner(
                                spinnerSize = SpinnerSize.Xl,
                                contentDescription = "Reconnecting",
                            )
                            Text(
                                "Connection lost · Reconnecting…",
                                color = tokens.palette.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else {
                            Text(current.reason, color = tokens.error, style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2)) {
                                if (current.canRetry) {
                                    Button(onClick = { connectNonce++ }) { Text("Reconnect") }
                                }
                                OutlinedButton(onClick = { onEditHost(host.id) }) { Text("Edit host") }
                            }
                        }
                    }
                }
                is ScreenSessionState.Streaming -> {
                    // Picture pause indicator (resize / restart)
                    picturePause?.let { pause ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .padding(top = AndySpace.Space3)
                                .clip(AndyShape.Sheet)
                                .background(tokens.palette.surfacePopover)
                                .border(1.dp, tokens.palette.borderMedium, AndyShape.Sheet)
                                .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
                        ) {
                            Spinner(
                                spinnerSize = SpinnerSize.Md,
                                contentDescription = if (pause == PicturePause.RESIZE) "Resizing" else "Restarting",
                            )
                            Text(
                                if (pause == PicturePause.RESIZE) "Resizing virtual display…" else "Restarting stream…",
                                color = tokens.palette.textPrimary,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }

                    // 1-tap HEVC upgrade banner if Mac is RFB 3.889 and username is blank
                    val hintText = current.hint
                    if (hintText != null && !fullScreen && !isKeyboardOpen) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(AndySpace.Space2)
                                .clip(AndyShape.Interactive)
                                .background(tokens.palette.surfacePopover)
                                .border(1.dp, tokens.accent.copy(alpha = 0.4f), AndyShape.Interactive)
                                .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
                        ) {
                            Text(
                                text = hintText,
                                color = tokens.palette.textPrimary,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.weight(1f),
                            )
                            val detectedUser = helperUsername
                            if (detectedUser != null) {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            repository.upsert(host.copy(vncUsername = detectedUser))
                                            connectNonce++
                                        }
                                    },
                                ) {
                                    Text("Use $detectedUser")
                                }
                            } else {
                                TextButton(onClick = { onEditHost(host.id) }) {
                                    Text("Set user")
                                }
                            }
                        }
                    }
                }
                ScreenSessionState.Idle -> if (!localNetworkGranted) {
                    LocalNetworkAccessCard(onAllow = localNetwork.request)
                } else {
                    Spinner(
                        spinnerSize = SpinnerSize.Xl,
                        contentDescription = "Connecting",
                    )
                }
            }

            // Fullscreen floating mini-toolbar
            if (fullScreen && !isKeyboardOpen) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(AndySpace.Space3)
                        .clip(AndyShape.Interactive)
                        .background(tokens.palette.surfacePopover)
                        .border(1.dp, tokens.palette.borderMedium, AndyShape.Interactive)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if ((isHpActive && hpViewport.isZoomed) ||
                        (!isHpActive && (zoomState.floatValue > 1.05f || zoomState.floatValue < 0.99f))
                    ) {
                        IconButton(
                            onClick = {
                                if (isHpActive) {
                                    hpViewport.fit()
                                } else {
                                    zoomState.floatValue = 1f
                                    panState.value = Offset.Zero
                                }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            LucideIcon(
                                Lucide.Target,
                                contentDescription = "Reset zoom",
                                tint = tokens.palette.textPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    IconButton(onClick = { showShortcutsSheet = true }, modifier = Modifier.size(36.dp)) {
                        LucideIcon(
                            Lucide.Sparkles,
                            contentDescription = "Mac shortcuts",
                            tint = tokens.palette.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            keyboardOpenedByHelper = false
                            setKeyboardOpen(!isKeyboardOpen)
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        LucideIcon(
                            Lucide.Keyboard,
                            contentDescription = "Keyboard",
                            tint = if (isKeyboardOpen) tokens.accent else tokens.palette.textPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = { onFullScreenChange(false) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        LucideIcon(
                            Lucide.Minimize,
                            contentDescription = "Show toolbar",
                            tint = tokens.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        // Keyboard extra-keys row (and optional Buffer compose box)
        if (isKeyboardOpen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.palette.windowBg)
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
            ) {
                ModifierAndExtraKeyRow(
                    keyboard = keyboardController,
                    bufferMode = bufferMode,
                    showFunctionKeys = showFunctionKeys,
                    onToggleBufferMode = {
                        val next = !bufferMode
                        bufferMode = next
                        repository.saveVncKeyboardBufferMode(next)
                    },
                    onToggleFunctionKeys = { showFunctionKeys = !showFunctionKeys },
                    onOpenShortcuts = { showShortcutsSheet = true },
                    onDone = {
                        keyboardOpenedByHelper = false
                        setKeyboardOpen(false)
                    },
                )
                if (bufferMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                    ) {
                        BasicTextField(
                            value = bufferText,
                            onValueChange = { bufferText = it },
                            modifier = Modifier
                                .weight(1f)
                                .clip(AndyShape.Interactive)
                                .background(tokens.palette.surfacePopover)
                                .border(1.dp, tokens.palette.borderMedium, AndyShape.Interactive)
                                .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2)
                                .focusRequester(bufferFocusRequester),
                            textStyle = TextStyle(color = tokens.palette.textPrimary, fontSize = 16.sp),
                            singleLine = false,
                            maxLines = 4,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                autoCorrectEnabled = !focusPlainKeys,
                                imeAction = ImeAction.Send,
                            ),
                            keyboardActions = KeyboardActions(onSend = { sendBufferedText() }),
                            decorationBox = { inner ->
                                if (bufferText.isEmpty()) {
                                    Text("Compose text to send all at once…", color = tokens.palette.textTertiary)
                                }
                                inner()
                            },
                        )
                        Button(
                            onClick = ::sendBufferedText,
                            enabled = bufferText.isNotEmpty(),
                            shape = AndyShape.Interactive,
                            contentPadding = PaddingValues(horizontal = AndySpace.Space3, vertical = 0.dp),
                        ) {
                            LucideIcon(
                                Lucide.Send,
                                contentDescription = "Send",
                                modifier = Modifier.size(14.dp),
                                tint = tokens.onAccent,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Send")
                        }
                    }
                }
            }
        }
    }

    // Mac Shortcuts Bottom Sheet
    if (showShortcutsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showShortcutsSheet = false },
            containerColor = tokens.palette.surfacePopover,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AndySpace.Space4, vertical = AndySpace.Space2),
                verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Mac Shortcuts",
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = DisplayFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (shortcuts.source == com.joetr.andy.mobile.ui.screen.ShortcutSource.Mac) {
                            "Synced from Mac"
                        } else {
                            "macOS defaults"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.palette.textTertiary,
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    verticalArrangement = Arrangement.spacedBy(AndySpace.Space1),
                    contentPadding = PaddingValues(bottom = AndySpace.Space6),
                ) {
                    items(shortcuts.shortcuts, key = { it.first.name }) { (action, combo) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AndyShape.Interactive)
                                .background(tokens.palette.surfacePopover)
                                .border(1.dp, tokens.palette.borderMedium, AndyShape.Interactive)
                                .clickable {
                                    activeSession?.let { combo.send(it) }
                                    showShortcutsSheet = false
                                }
                                .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                action.label,
                                color = tokens.palette.textPrimary,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                combo.text,
                                color = tokens.accent,
                                fontFamily = MonoFont,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerHeader(
    host: SavedHost,
    state: ScreenSessionState,
    reconnecting: Boolean,
    crop: DisplayCrop,
    selectedDisplay: Int?,
    fullScreen: Boolean,
    keyboardOpen: Boolean,
    pointerMode: ScreenPointerMode,
    soundEnabled: Boolean,
    isHighPerformance: Boolean,
    onTogglePointerMode: () -> Unit,
    onToggleSound: () -> Unit,
    onOpenShortcuts: () -> Unit,
    onToggleFullScreen: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onReconnect: () -> Unit,
) {
    val tokens = andyTokens()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.palette.windowBg.copy(alpha = 0.96f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = AndySpace.Space2, vertical = AndySpace.Space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    host.displayName,
                    color = tokens.palette.textPrimary,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when (state) {
                        is ScreenSessionState.Streaming -> {
                            val badge = buildString {
                                when {
                                    state.highPerformance -> append("HEVC")
                                    state.encrypted -> append("Mirror")
                                    else -> append("VNC")
                                }
                                if (state.encrypted) append(" · SRP")
                                append(" · ")
                                if (state.highPerformance || state.encrypted) {
                                    append("${state.width}×${state.height}")
                                } else {
                                    val label = selectedDisplay?.let { "Display ${it + 1}" } ?: "All"
                                    append("$label · ${crop.width}×${crop.height}")
                                }
                            }
                            badge
                        }
                        is ScreenSessionState.Connecting -> "Connecting to ${state.detail}…"
                        ScreenSessionState.SigningIn -> "Signing in…"
                        is ScreenSessionState.SomeoneElseSignedIn -> "${state.consoleUser} is signed in"
                        ScreenSessionState.StartingVideo -> "Starting video…"
                        is ScreenSessionState.Ended -> if (reconnecting) "Reconnecting…" else state.reason
                        ScreenSessionState.Idle -> "Idle"
                    },
                    color = tokens.palette.textTertiary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isHighPerformance) {
                IconButton(onClick = onTogglePointerMode, modifier = Modifier.size(40.dp)) {
                    LucideIcon(
                        if (pointerMode == ScreenPointerMode.Trackpad) Lucide.SquareDashedMousePointer else Lucide.Target,
                        contentDescription = if (pointerMode == ScreenPointerMode.Trackpad) "Trackpad mode" else "Direct mode",
                        modifier = Modifier.size(18.dp),
                        tint = if (pointerMode == ScreenPointerMode.Trackpad) tokens.accent else tokens.palette.textPrimary,
                    )
                }
                IconButton(onClick = onToggleSound, modifier = Modifier.size(40.dp)) {
                    LucideIcon(
                        if (soundEnabled) Lucide.Volume2 else Lucide.Volume1,
                        contentDescription = if (soundEnabled) "Mute Mac audio" else "Unmute Mac audio",
                        modifier = Modifier.size(18.dp),
                        tint = if (soundEnabled) tokens.accent else tokens.palette.textTertiary,
                    )
                }
            }
            IconButton(onClick = onOpenShortcuts, modifier = Modifier.size(40.dp)) {
                LucideIcon(
                    Lucide.Sparkles,
                    contentDescription = "Mac shortcuts",
                    modifier = Modifier.size(18.dp),
                    tint = tokens.palette.textPrimary,
                )
            }
            IconButton(onClick = onToggleKeyboard, modifier = Modifier.size(40.dp)) {
                LucideIcon(
                    Lucide.Keyboard,
                    contentDescription = if (keyboardOpen) "Hide keyboard" else "Show keyboard",
                    modifier = Modifier.size(20.dp),
                    tint = if (keyboardOpen) tokens.accent else tokens.palette.textPrimary,
                )
            }
            IconButton(onClick = onToggleFullScreen, modifier = Modifier.size(40.dp)) {
                LucideIcon(
                    if (fullScreen) Lucide.Minimize else Lucide.Maximize,
                    contentDescription = if (fullScreen) "Exit full screen" else "Enter full screen",
                    modifier = Modifier.size(20.dp),
                    tint = if (fullScreen) tokens.accent else tokens.palette.textPrimary,
                )
            }
            IconButton(onClick = onReconnect, modifier = Modifier.size(40.dp)) {
                LucideIcon(
                    Lucide.RefreshCw,
                    contentDescription = "Reconnect",
                    modifier = Modifier.size(18.dp),
                    tint = tokens.palette.textPrimary,
                )
            }
        }
        AndyHorizontalDivider(color = tokens.palette.border)
    }
}

@Composable
private fun ModifierAndExtraKeyRow(
    keyboard: ScreenKeyboardController,
    bufferMode: Boolean,
    showFunctionKeys: Boolean,
    onToggleBufferMode: () -> Unit,
    onToggleFunctionKeys: () -> Unit,
    onOpenShortcuts: () -> Unit,
    onDone: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = AndySpace.Space2, vertical = AndySpace.Space1),
        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KeyCap("Done", onClick = onDone)
        KeyCap(if (bufferMode) "Buffer" else "Live", active = bufferMode, onClick = onToggleBufferMode)
        KeyCap("Esc") { keyboard.tap(ScreenKeyboardController.ESCAPE) }
        KeyCap("Tab") { keyboard.tap(ScreenKeyboardController.TAB) }
        ScreenKeyboardController.ModifierKey.entries.forEach { mod ->
            val latch = keyboard.latch(mod)
            KeyCap(
                label = mod.symbol,
                active = latch != ScreenKeyboardController.LatchState.Off,
                locked = latch == ScreenKeyboardController.LatchState.Locked,
                onClick = { keyboard.toggle(mod) },
            )
        }
        KeyCap("←") { keyboard.tap(ScreenKeyboardController.LEFT) }
        KeyCap("↑") { keyboard.tap(ScreenKeyboardController.UP) }
        KeyCap("↓") { keyboard.tap(ScreenKeyboardController.DOWN) }
        KeyCap("→") { keyboard.tap(ScreenKeyboardController.RIGHT) }
        KeyCap("Fn", active = showFunctionKeys, onClick = onToggleFunctionKeys)
        KeyCap("Shortcuts", onClick = onOpenShortcuts)
    }
    if (showFunctionKeys) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = AndySpace.Space2, vertical = AndySpace.Space1),
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyCap("Del⌦") { keyboard.tap(ScreenKeyboardController.DELETE) }
            KeyCap("Home") { keyboard.tap(0xff50) }
            KeyCap("End") { keyboard.tap(0xff57) }
            KeyCap("PgUp") { keyboard.tap(0xff55) }
            KeyCap("PgDn") { keyboard.tap(0xff56) }
            for (n in 1..12) {
                KeyCap("F$n") { keyboard.tap(ScreenKeyboardController.F1 + (n - 1)) }
            }
        }
    }
}

@Composable
private fun KeyCap(
    label: String,
    active: Boolean = false,
    locked: Boolean = false,
    onClick: () -> Unit,
) {
    val tokens = andyTokens()
    val bg = when {
        locked -> tokens.accent
        active -> tokens.accentSubtle
        else -> tokens.palette.surfacePopover
    }
    val fg = when {
        locked -> tokens.onAccent
        active -> tokens.palette.textPrimary
        else -> tokens.palette.textSecondary
    }
    val border = when {
        locked -> tokens.accent
        active -> tokens.accent.copy(alpha = 0.45f)
        else -> tokens.palette.borderMedium
    }
    Text(
        text = label,
        color = fg,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(AndyShape.Interactive)
            .background(bg)
            .border(1.dp, border, AndyShape.Interactive)
            .clickable(onClick = onClick)
            .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
    )
}

@Composable
private fun DisplayChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val tokens = andyTokens()
    FilterPill(
        text = label,
        selected = selected,
        color = tokens.palette.textSecondary,
        onClick = onClick,
    )
}

@Suppress("LongParameterList")
private suspend fun AwaitPointerEventScope.handleLegacyViewerGesture(
    session: RemoteScreenSession,
    crop: DisplayCrop,
    viewportState: MutableState<IntSize>,
    zoomState: MutableFloatState,
    panState: MutableState<Offset>,
    touchSlop: Float,
    density: Float,
    longPressMs: Long,
    doubleTapMs: Long,
    doubleTapDist: Float,
    previousTap: TouchTap?,
    haptics: HapticFeedback,
    view: android.view.View,
): TouchTap? {
    fun mapping() = computeMapping(viewportState.value, crop, zoomState.floatValue, panState.value)
    fun applyPanDelta(delta: Offset) {
        if (!canPan(viewportState.value, crop, zoomState.floatValue)) return
        panState.value = clampPan(viewportState.value, crop, zoomState.floatValue, panState.value + delta)
    }

    val down = awaitFirstDown(requireUnconsumed = false)
    var lastPos = down.position
    var lastTime = down.uptimeMillis

    val classification = withTimeoutOrNull(longPressMs) {
        while (true) {
            val event = awaitPointerEvent()
            event.changes.firstOrNull()?.let { lastTime = it.uptimeMillis }
            val pressed = event.changes.filter { it.pressed }
            when {
                pressed.size >= 2 -> return@withTimeoutOrNull LegacyGesture.Multi
                pressed.isEmpty() -> {
                    event.changes.firstOrNull()?.let { lastPos = it.position }
                    return@withTimeoutOrNull LegacyGesture.Tap
                }
                else -> {
                    lastPos = pressed.first().position
                    if ((lastPos - down.position).getDistance() > touchSlop) {
                        return@withTimeoutOrNull LegacyGesture.Pan
                    }
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        LegacyGesture.Tap
    } ?: LegacyGesture.LongPress

    if (classification == LegacyGesture.Tap) {
        val currentTap = TouchTap(lastPos, lastTime)
        // Pin double/triple-taps within 40dp to the exact coordinates of the first tap.
        val clickPos = if (isSecondTap(previousTap, currentTap, doubleTapMs, doubleTapDist)) {
            previousTap!!.position
        } else {
            lastPos
        }
        mapping().toRemote(clickPos.x, clickPos.y)?.let { (x, y) ->
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            session.pressPointer(RemotePointerButton.Primary, x, y)
            session.releasePointer(RemotePointerButton.Primary, x, y)
        }
        return TouchTap(clickPos, lastTime)
    }

    var mode = classification
    var mouseDown = false
    var longPressArmed = false
    val pinch = LegacyPinchState()
    var maxFingers = if (mode == LegacyGesture.Multi) 2 else 1
    var multiMoved = false
    var multiCentroid = down.position

    when (mode) {
        LegacyGesture.LongPress -> {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            longPressArmed = true
            lastPos = down.position
        }
        LegacyGesture.Pan -> applyPanDelta(lastPos - down.position)
        else -> Unit
    }

    while (true) {
        val event = awaitPointerEvent()
        event.changes.firstOrNull()?.let { lastTime = it.uptimeMillis }
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) {
            if (longPressArmed && !mouseDown) {
                event.changes.firstOrNull()?.let { lastPos = it.position }
                mapping().toRemote(lastPos.x, lastPos.y)?.let { (x, y) ->
                    session.pressPointer(RemotePointerButton.Secondary, x, y)
                    session.releasePointer(RemotePointerButton.Secondary, x, y)
                }
            } else if (mode == LegacyGesture.Multi && maxFingers == 2 && !multiMoved && lastTime - down.uptimeMillis < longPressMs) {
                mapping().toRemote(multiCentroid.x, multiCentroid.y)?.let { (x, y) ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    session.pressPointer(RemotePointerButton.Secondary, x, y)
                    session.releasePointer(RemotePointerButton.Secondary, x, y)
                }
            }
            break
        }
        maxFingers = max(maxFingers, pressed.size)
        if (pressed.size >= 2) {
            if (mouseDown) {
                mapping().toRemoteClamped(lastPos.x, lastPos.y)?.let { (x, y) ->
                    session.releasePointer(RemotePointerButton.Primary, x, y)
                }
                mouseDown = false
            }
            longPressArmed = false
            mode = LegacyGesture.Multi
            multiCentroid = event.calculateCentroid(useCurrent = true)
            if (pinch.apply(event, pressed, session, crop, viewportState.value, zoomState, panState, touchSlop, density, haptics)) {
                multiMoved = true
            }
            continue
        }
        val change = pressed.first()
        val pos = change.position
        when {
            mouseDown -> {
                lastPos = pos
                mapping().toRemoteClamped(lastPos.x, lastPos.y)?.let { (x, y) ->
                    session.movePointer(x, y)
                }
                if (change.positionChanged()) change.consume()
            }
            longPressArmed -> {
                lastPos = pos
                if ((pos - down.position).getDistance() > touchSlop) {
                    longPressArmed = false
                    mapping().toRemote(down.position.x, down.position.y)?.let { (x, y) ->
                        mouseDown = true
                        session.pressPointer(RemotePointerButton.Primary, x, y)
                    }
                    mapping().toRemoteClamped(pos.x, pos.y)?.let { (x, y) ->
                        mouseDown = true
                        session.movePointer(x, y)
                    }
                }
                if (change.positionChanged()) change.consume()
            }
            mode == LegacyGesture.Pan -> {
                applyPanDelta(pos - lastPos)
                lastPos = pos
                if (change.positionChanged()) change.consume()
            }
            mode == LegacyGesture.Multi -> {
                if (change.positionChanged()) change.consume()
            }
        }
    }

    if (mouseDown) {
        mapping().toRemoteClamped(lastPos.x, lastPos.y)?.let { (x, y) ->
            session.releasePointer(RemotePointerButton.Primary, x, y)
        }
    }
    return null
}

private class LegacyPinchState {
    private enum class MultiMode { Undecided, Pinch, Scroll }

    private var mode = MultiMode.Undecided
    private var startCentroidSize = 0f
    private var startCentroid = Offset.Zero
    private var hitMinZoom = false
    private var hitMaxZoom = false

    @Suppress("LongParameterList")
    fun apply(
        event: PointerEvent,
        pressed: List<PointerInputChange>,
        session: RemoteScreenSession,
        crop: DisplayCrop,
        viewport: IntSize,
        zoomState: MutableFloatState,
        panState: MutableState<Offset>,
        touchSlop: Float,
        density: Float,
        haptics: HapticFeedback,
    ): Boolean {
        val panChange = event.calculatePan()
        val centroid = event.calculateCentroid(useCurrent = true)
        val centroidSize = event.calculateCentroidSize()
        if (mode == MultiMode.Undecided) {
            if (startCentroidSize == 0f) {
                startCentroidSize = centroidSize
                startCentroid = centroid
                return false
            }
            val spanDelta = abs(centroidSize - startCentroidSize)
            val centroidDelta = (centroid - startCentroid).getDistance()
            mode = when {
                spanDelta > touchSlop * 0.65f -> MultiMode.Pinch
                centroidDelta > touchSlop -> MultiMode.Scroll
                else -> return false
            }
        }
        if (mode == MultiMode.Scroll) {
            computeMapping(viewport, crop, zoomState.floatValue, panState.value)
                .toRemoteClamped(centroid.x, centroid.y)
                ?.let { (x, y) ->
                    session.movePointer(x, y)
                    session.scroll(panChange.x / density, panChange.y / density)
                }
            pressed.forEach { if (it.positionChanged()) it.consume() }
            return true
        }
        val minZoom = fitZoom(viewport, crop)
        val oldZoom = zoomState.floatValue
        val rawZoom = oldZoom * event.calculateZoom()
        val newZoom = rawZoom.coerceIn(minZoom, MAX_LEGACY_ZOOM)
        if (rawZoom < minZoom && !hitMinZoom) {
            hitMinZoom = true
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } else if (rawZoom > MAX_LEGACY_ZOOM && !hitMaxZoom) {
            hitMaxZoom = true
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } else if (newZoom > minZoom && newZoom < MAX_LEGACY_ZOOM) {
            hitMinZoom = false
            hitMaxZoom = false
        }
        val before = computeMapping(viewport, crop, oldZoom, panState.value)
        val scale = newZoom / oldZoom
        val left = centroid.x - (centroid.x - before.left) * scale
        val top = centroid.y - (centroid.y - before.top) * scale
        zoomState.floatValue = newZoom
        panState.value = clampPan(
            viewport,
            crop,
            newZoom,
            panForCorner(viewport, crop, newZoom, left, top) + panChange,
        )
        pressed.forEach { if (it.positionChanged()) it.consume() }
        return true
    }
}

private fun android.view.View.findActivityWindowOrNull(): android.view.Window? {
    var ctx = context
    while (ctx is android.content.ContextWrapper) {
        if (ctx is Activity) return ctx.window
        ctx = ctx.baseContext
    }
    return null
}
