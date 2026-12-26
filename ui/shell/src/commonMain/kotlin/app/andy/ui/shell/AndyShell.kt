package app.andy.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.andy.AndyDestination
import app.andy.availableWhileRemote
import app.andy.showsSideChat
import app.andy.availableWithIosTarget
import app.andy.isToggleableInSidebar
import app.andy.model.DeviceConnectionState
import app.andy.service.AndyServices
import app.andy.service.IosTargetRegistry
import app.andy.service.MirrorEngine
import app.andy.service.OpenAgentTaskRequest
import app.andy.service.TargetCapabilities
import app.andy.ui.actions.ActionsScreen
import app.andy.ui.agents.AgentsScreen
import app.andy.ui.apps.AppsScreen
import app.andy.ui.bugs.BugsScreen
import app.andy.ui.catalog.CatalogScreen
import app.andy.ui.components.ConfirmationDialog
import app.andy.ui.components.FilterPill
import app.andy.ui.components.HorizontalPaneDivider
import app.andy.LocalSuppressHeavyweightSurfaces
import app.andy.ui.components.LocalOpenAgentTask
import app.andy.ui.components.LocalOpenInvestigation
import app.andy.ui.components.LocalProjectDirLauncher
import app.andy.ui.components.ProjectDirLauncher
import app.andy.ui.components.PaneDivider
import app.andy.ui.components.ModalDialogRegistry
import app.andy.ui.components.PendingConfirmation
import app.andy.ui.components.RetainedDestination
import app.andy.ui.controls.ControlsScreen
import app.andy.ui.design.DesignScreen
import app.andy.ui.devices.DevicesScreen
import app.andy.ui.files.FilesScreen
import app.andy.ui.hostfiles.HostFilesScreen
import app.andy.ui.inspector.InspectorScreen
import app.andy.ui.intents.IntentsScreen
import app.andy.ui.live.LiveScreen
import app.andy.ui.logcat.LogcatScreen
import app.andy.ui.network.NetworkScreen
import app.andy.model.FilesTab
import app.andy.model.PerformanceTab
import app.andy.model.ProxyStartOptions
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.RunningAction
import app.andy.ui.agents.ChatComposerInbox
import app.andy.ui.agents.LocalChatComposerInbox
import app.andy.ui.agents.isSessionWorking
import app.andy.service.AvailableUpdate
import app.andy.ui.network.shouldAutoStartProxy
import app.andy.ui.performance.PerformanceScreen
import app.andy.ui.settings.SettingsScreen
import app.andy.ui.settings.UpdateInstallConfirmationDialog
import app.andy.ui.snapshots.SnapshotsScreen
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyTheme
import app.andy.ui.theme.Cyan
import app.andy.ui.theme.Ink
import app.andy.ui.theme.Rust
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@Composable
internal fun AndyShell(
    services: AndyServices,
    requestedDestination: AndyDestination?,
    onDestinationConsumed: () -> Unit,
    requestedOpenAgentTask: OpenAgentTaskRequest?,
    onOpenAgentTaskConsumed: () -> Unit,
    requestPopOutMirror: Boolean,
    onPopOutMirrorRequestConsumed: () -> Unit,
    onPopOutMirror: (String?, String?) -> Unit,
    onPopOutDevice: (String, String) -> Unit,
    poppedOutTargetIds: Set<String> = emptySet(),
    liveMirrorHold: (String) -> Unit = {},
    liveMirrorRelease: (String) -> Unit = {},
    liveMirrorFor: (String) -> MirrorEngine? = { null },
    contentTopPadding: androidx.compose.ui.unit.Dp,
    initialProjectTaskId: String?,
    initialProjectTab: String?,
) {
    val state = rememberShellState(services)
    SideEffect {
        state.onLiveMirrorHold = liveMirrorHold
        state.onLiveMirrorRelease = liveMirrorRelease
    }
    val capabilities = services.capabilities
    // OS notification deep links and in-app contextual launches share one open-chat request.
    val effectiveOpenAgentTask = requestedOpenAgentTask ?: state.pendingAgentTaskOpen
    val consumeOpenAgentTask = {
        state.consumeAgentTaskOpen()
        onOpenAgentTaskConsumed()
    }
    val runningActions by if (capabilities.hostAutomation) {
        services.actionRuns.running.collectAsState()
    } else {
        remember { mutableStateOf(emptyList<RunningAction>()) }
    }
    val agentTasks by if (capabilities.hostAutomation) {
        services.agentRuns.tasks.collectAsState()
    } else {
        remember { mutableStateOf(emptyList<AgentTask>()) }
    }
    val pendingUpdateInstallConfirmation by if (capabilities.updates) {
        services.updates.pendingInstallConfirmation.collectAsState()
    } else {
        remember { mutableStateOf<AvailableUpdate?>(null) }
    }
    LaunchedEffect(state.activeTargetId, state.devices, state.iosTargets) {
        val targetId = state.activeTargetId
        val androidOnline = targetId != null && state.devices.any { it.serial == targetId && it.state == DeviceConnectionState.Online }
        val iosSelected = targetId != null && state.iosTargets.any { it.udid == targetId }
        val selectedAvailable = androidOnline || iosSelected
        if (!selectedAvailable) {
            withContext(NonCancellable) {
                services.mirror.disconnect()
            }
        }
    }

    LaunchedEffect(state.isIosSelection, state.destination, state.targetCapabilities) {
        if (state.isIosSelection && !state.destination.availableWithIosTarget(state.targetCapabilities)) {
            state.navigateTo(AndyDestination.Live)
        }
    }

    val remoteSessionState by services.remoteSession.state.collectAsState()
    val visibleDestinations = remember(
        capabilities.destinations,
        state.workspaceState.disabledDestinations,
        remoteSessionState.isRemote,
    ) {
        capabilities.destinations.filter { destination ->
            val enabled = !destination.isToggleableInSidebar() ||
                destination.name !in state.workspaceState.disabledDestinations
            val remoteOk = !remoteSessionState.isRemote || destination.availableWhileRemote()
            enabled && remoteOk
        }
    }
    LaunchedEffect(state.destination, visibleDestinations) {
        if (state.destination !in visibleDestinations) {
            state.navigateTo(visibleDestinations.firstOrNull() ?: AndyDestination.Settings)
        }
    }

    LaunchedEffect(remoteSessionState.isRemote) {
        // Refresh on both enter-remote and return-to-local so the device list never sticks
        // on the previous host's adb devices.
        state.refreshDevices()
    }

    LaunchedEffect(Unit) {
        state.initialize()
    }

    val runningActionIds = remember(runningActions) { runningActions.map { it.runId } }
    LaunchedEffect(runningActionIds) {
        state.syncActiveRun(runningActions)
        state.pruneDockTerminalTabs(runningActions)
    }
    LaunchedEffect(state.terminalRunId, runningActionIds) {
        state.consumeTerminalRun(runningActions)
    }

    LaunchedEffect(requestedDestination) {
        requestedDestination?.let { requested ->
            val target = when {
                requested == AndyDestination.Tracing -> AndyDestination.Tracing
                requested in visibleDestinations -> requested
                else -> visibleDestinations.firstOrNull() ?: AndyDestination.Settings
            }
            state.navigateTo(target)
            onDestinationConsumed()
        }
    }
    LaunchedEffect(requestedOpenAgentTask) {
        requestedOpenAgentTask?.let { request ->
            state.navigateTo(if (request.projectId == null) AndyDestination.Agents else AndyDestination.Actions)
        }
    }

    LaunchedEffect(requestPopOutMirror) {
        if (!requestPopOutMirror) return@LaunchedEffect
        val serial = state.activeTargetId
        if (serial != null) {
            val selectedDevice = state.devices.firstOrNull { it.serial == serial }
            val iosName = state.iosTargets.firstOrNull { it.udid == serial }?.displayName
            onPopOutMirror(serial, selectedDevice?.displayName ?: iosName ?: serial)
        }
        onPopOutMirrorRequestConsumed()
    }

    LaunchedEffect(
        state.workspaceState.mcpServerEnabled,
        state.workspaceState.mcpServerPort,
        state.workspaceState.networkAccessEnabled,
        state.workspaceState.networkAccessTailscaleOnly,
        state.workspaceState.networkAccessToken,
    ) {
        if (!capabilities.mcp) return@LaunchedEffect
        if (state.workspaceState.mcpServerEnabled) {
            // Restart when bind host, port, or token changes so existing WS sessions
            // drop immediately (token regenerate must invalidate live connections).
            services.mcp.stop()
            services.mcp.start(state.workspaceState.mcpServerPort)
        } else {
            services.mcp.stop()
        }
    }

    LaunchedEffect(state.workspaceLoaded, state.workspaceState.proxyStartOnLaunch, state.workspaceState.proxyPort, state.workspaceState.proxyRules, state.workspaceState.proxySslInsecure, state.workspaceState.proxyUpstreamTrustedCaPath) {
        if (!capabilities.proxy) return@LaunchedEffect
        if (!state.workspaceLoaded || !state.workspaceState.proxyStartOnLaunch) return@LaunchedEffect
        val currentStatus = try {
            withTimeout(200) { services.proxy.status.first() }
        } catch (_: Exception) {
            "Proxy stopped"
        }
        if (shouldAutoStartProxy(currentStatus, state.workspaceState.proxyPort)) {
            services.proxy.ensureCertificateAuthority()
            services.proxy.start(
                state.workspaceState.proxyPort,
                state.workspaceState.proxyRules,
                ProxyStartOptions(
                    sslInsecure = state.workspaceState.proxySslInsecure,
                    upstreamTrustedCaPath = state.workspaceState.proxyUpstreamTrustedCaPath,
                ),
            )
        }
    }

    val mcpRunning by if (capabilities.mcp) {
        services.mcp.running.collectAsState(false)
    } else {
        remember { mutableStateOf(false) }
    }
    val proxyStatus by if (capabilities.proxy) {
        services.proxy.status.collectAsState("Proxy stopped")
    } else {
        remember { mutableStateOf("Proxy unavailable") }
    }
    val proxyRunning = proxyStatus.contains("listening on")

    AndyTheme(
        tintId = state.workspaceState.tintId,
        surfaceModeId = state.workspaceState.surfaceModeId,
    ) {
    CompositionLocalProvider(
        // Modal dialogs need interop surfaces out of the way: Compose AlertDialog paints in the
        // Skia layer below SwingPanel / Metal / WKWebView. Chrome menus use in-layout flyouts
        // that reflow content, so they no longer drive this flag.
        LocalSuppressHeavyweightSurfaces provides ModalDialogRegistry.anyOpen,
        LocalOpenAgentTask provides state::openAgentTask,
        LocalOpenInvestigation provides state::openInvestigation,
        LocalProjectDirLauncher provides remember(state) {
            ProjectDirLauncher(
                actionsFor = state::projectActions,
                openTerminal = state::openTerminalIn,
                runAction = state::runActionIn,
            )
        },
        LocalChatComposerInbox provides remember { ChatComposerInbox() },
    ) {
    Box(
        Modifier.fillMaxSize().background(Ink)
    ) {
        val knownProjectIds = remember(state.actionsConfig.projects) {
            state.actionsConfig.projects.mapTo(mutableSetOf()) { it.id }
        }
        val dockLayoutMenu = DockLayoutMenu(
            layouts = state.savedLayouts,
            canSave = state.canSaveDockLayout,
            atLimit = state.savedLayoutLimitReached,
            defaultName = state::defaultDockLayoutName,
            onSave = state::saveDockLayout,
            onLoad = state::loadDockLayout,
            onDelete = state::deleteDockLayout,
        )
        Row(Modifier.fillMaxSize()) {
            Sidebar(
                current = state.destination,
                destinations = visibleDestinations,
                deviceCount = state.devices.size + state.iosTargets.size,
                iosSelectionActive = state.isIosSelection,
                iosCapabilities = state.targetCapabilities,
                // Project chats are owned by Actions. Keep their unread state out of
                // the standalone Agent destination. Spec/Build/Review completions also
                // count — they surface under Projects rather than the Agents list.
                hasUnreadAgentTasks = agentTasks.any { !it.archived && it.unread && it.projectId == null },
                hasUnreadProjectAgentTasks = agentTasks.any { task ->
                    !task.archived && task.unread &&
                        task.projectId != null && task.projectId in knownProjectIds
                },
                hasActiveProjectAgentTasks = agentTasks.any { task ->
                    task.projectId != null && isSessionWorking(task)
                },
                hasBlockedAgentTasks = agentTasks.any {
                    !it.archived && it.projectId == null && it.status == AgentStatus.Blocked
                },
                hasBlockedProjectAgentTasks = agentTasks.any { task ->
                    !task.archived && task.projectId != null && task.status == AgentStatus.Blocked
                },
                logcatLive = state.logcatState.live,
                onSelect = state::navigateTo,
                expanded = state.workspaceState.workspaceSidebarExpanded,
                onExpandedChange = { expanded -> state.updateWorkspace { it.copy(workspaceSidebarExpanded = expanded) } },
                statusExpanded = state.workspaceState.workspaceStatusExpanded,
                onStatusExpandedChange = { expanded -> state.updateWorkspace { it.copy(workspaceStatusExpanded = expanded) } },
                sdk = state.sdk,
                updates = services.updates.takeIf { capabilities.updates },
                mcpRunning = mcpRunning,
                mcpPort = state.workspaceState.mcpServerPort,
                remoteSession = services.remoteSession.takeIf { capabilities.remoteHosts },
                remoteSessionState = remoteSessionState,
                // SidebarBg paints under the transparent macOS title bar; content clears the traffic lights.
                contentTopPadding = contentTopPadding,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .background(AndyColors.ContentBg)
            ) {
                TopChrome(
                    destination = state.destination,
                    selectedDevice = state.devices.firstOrNull { it.serial == state.selectedSerial },
                    devices = state.devices,
                    iosTargets = state.iosTargets,
                    selectedIosTarget = state.iosTargets.firstOrNull { it.udid == state.selectedIosUdid },
                    dockLayoutMenu = dockLayoutMenu,
                    deviceLabels = state.workspaceState.deviceLabels,
                    onSelectDevice = { state.selectDevice(it) },
                    onSelectIosTarget = { state.selectIosTarget(it) },
                    onRefresh = state::refreshDevices,
                    onStopEmulator = { state.stopEmulator(it) },
                    stoppingEmulatorSerial = state.stoppingEmulatorSerial,
                    showDevicePopOut = capabilities.platform != app.andy.service.AndyPlatform.Web &&
                        state.activeTargetId != null,
                    onPopOutDevice = { targetId, displayName ->
                        if (IosTargetRegistry.isIosTarget(targetId)) {
                            state.selectIosTarget(targetId)
                        } else {
                            state.selectDevice(targetId)
                        }
                        onPopOutDevice(targetId, displayName)
                    },
                    actionConfig = state.actionsConfig,
                    selectedActionProjectId = state.workspaceState.lastActionProjectId,
                    selectedActionId = state.workspaceState.lastActionId,
                    onActionSelectionChange = state::rememberActionSelection,
                    onRunAction = { project, action -> state.runAction(project, action) },
                    onRefreshActions = state::refreshActionsConfig,
                    proxyRunning = proxyRunning,
                    showLocalServers = capabilities.hostAutomation &&
                        state.destination == AndyDestination.Actions,
                    localServersContent = { expanded, onExpandedChange, onAnchorPositioned ->
                        LocalServersMenu(
                            services = services,
                            expanded = expanded,
                            onExpandedChange = onExpandedChange,
                            onLabelPositioned = onAnchorPositioned,
                        )
                    },
                    localServersFlyout = { onDismiss ->
                        LocalServersFlyout(
                            services = services,
                            onOpenInBrowser = state::openUrlInBrowserTab,
                            onDismiss = onDismiss,
                        )
                    },
                    rightPaneOpen = state.docks.right.forDisplay(state.destination.showsSideChat).visible,
                    bottomPaneOpen = state.docks.bottom.forDisplay(state.destination.showsSideChat).visible,
                    projectPaneOpen = state.workspaceState.projectListPaneVisible,
                    dockLandingFor = state.docks.landingFor,
                    onPlacementIconClick = state::onPlacementIconClick,
                    onProjectPaneClick = {
                        state.updateWorkspace {
                            it.copy(projectListPaneVisible = !it.projectListPaneVisible)
                        }
                    },
                    onDismissDockLanding = state::dismissDockLanding,
                    onOpenDockKind = state::openDockKind,
                    onProxyClick = state::openProxySettings,
                    actions = {
                        if (state.destination == AndyDestination.Network) {
                            FilterPill("Rules", state.networkRulesVisible, Rust, toolbar = true) { state.toggleNetworkRulesVisible() }
                            Spacer(Modifier.width(10.dp))
                        } else if (
                            state.destination == AndyDestination.Performance &&
                            state.workspaceState.performanceTab == PerformanceTab.Metrics.name
                        ) {
                            FilterPill("Live", state.performanceLiveVisible, Cyan, toolbar = true) { state.togglePerformanceLiveVisible() }
                            Spacer(Modifier.width(10.dp))
                        }
                    },
                )
                val liveDockPaused: (String?) -> Boolean = { targetId ->
                    when {
                        targetId == null -> false
                        targetId in poppedOutTargetIds -> true
                        state.destination == AndyDestination.Live && state.activeTargetId == targetId -> true
                        else -> false
                    }
                }
                val liveDockPauseMessage: (String?) -> String = { targetId ->
                    when {
                        targetId != null && targetId in poppedOutTargetIds ->
                            "Live view pauses while this device is popped out"
                        state.destination == AndyDestination.Live && state.activeTargetId == targetId ->
                            "Live view pauses while the main Live tab shows this device"
                        else -> "Live view pauses while another tab is open"
                    }
                }
                // When a dock live pane is paused because the main Live destination or a pop-out
                // takes over the same device, drop its pooled-engine hold so the takeover doesn't
                // run two scrcpy sessions on one serial. Restore the hold once it unpauses.
                // Must run during composition (before dock panes read liveMirrorFor) — LaunchedEffect
                // restored the engine after the pane had already committed "Connecting mirror…" with
                // a null engine and never recomposed.
                val pausedLiveTargetIds = state.currentLiveLeafTargetIds().filter(liveDockPaused).toSet()
                state.setPausedLiveTargetIds(pausedLiveTargetIds)
                var rightDockPaneWidth by remember(state.workspaceState.rightDockPaneWidth) {
                    mutableStateOf(state.workspaceState.rightDockPaneWidth)
                }
                var bottomDockPaneHeight by remember(state.workspaceState.bottomDockPaneHeight) {
                    mutableStateOf(state.workspaceState.bottomDockPaneHeight)
                }
                val fullBleedWorkspace = state.destination == AndyDestination.Agents ||
                    state.destination == AndyDestination.Actions
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(AndyColors.ContentBg)
                        .padding(
                            horizontal = if (fullBleedWorkspace) 0.dp else 20.dp,
                            vertical = if (fullBleedWorkspace) 0.dp else 16.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (fullBleedWorkspace) 0.dp else 10.dp),
                ) {
                val showSideChat = state.destination.showsSideChat
                val rightDock = state.docks.right.forDisplay(showSideChat)
                val bottomDock = state.docks.bottom.forDisplay(showSideChat)
                Row(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val actionsActive = state.destination == AndyDestination.Actions
                    val agentsActive = state.destination == AndyDestination.Agents
                    val computerFilesActive = state.destination == AndyDestination.ComputerFiles
                    val performanceActive = state.destination == AndyDestination.Performance
                    val performanceTab = PerformanceTab.entries
                        .firstOrNull { it.name == state.workspaceState.performanceTab }
                        ?: PerformanceTab.Metrics
                    RetainedDestination(active = actionsActive) {
                        ActionsScreen(
                            services = services,
                            config = state.actionsConfig,
                            onConfigChange = { state.persistActionsConfig(it) },
                            agentTasks = agentTasks,
                            showIntroduction = state.workspaceLoaded && !state.workspaceState.projectsIntroductionCompleted,
                            onIntroductionComplete = { state.updateWorkspace { it.copy(projectsIntroductionCompleted = true) } },
                            preferredProjectId = state.workspaceState.lastActionProjectId,
                            onPreferredProjectChange = state::rememberLastProject,
                            workspaceReady = state.workspaceLoaded,
                            active = actionsActive,
                            initialWorkflowTaskId = initialProjectTaskId,
                            initialCanvasLabel = initialProjectTab,
                            requestedAgentTaskId = effectiveOpenAgentTask?.takeIf { it.projectId != null }?.taskId,
                            requestedProjectId = effectiveOpenAgentTask?.projectId,
                            onRequestedAgentTaskConsumed = consumeOpenAgentTask,
                            onNotifyTerminalRun = state::notifyTerminalRun,
                            workspaceState = state.workspaceState,
                            onUpdateWorkspace = { state.updateWorkspace(it) },
                            onViewedTaskChange = state::noteViewedAgentTaskId,
                            activeProjectCanvas = { projectId -> state.activeProjectCanvasFor(projectId) },
                            onOpenProjectCanvas = { projectId, canvas, selectionId ->
                                state.openProjectCanvas(projectId, canvas, selectionId)
                            },
                        )
                    }
                    RetainedDestination(active = agentsActive) {
                        AgentsScreen(
                            services = services, active = agentsActive,
                            requestedTaskId = effectiveOpenAgentTask?.takeIf { it.projectId == null }?.taskId,
                            onRequestedTaskConsumed = consumeOpenAgentTask,
                            workspaceState = state.workspaceState,
                            onViewedTaskChange = state::noteViewedAgentTaskId,
                        )
                    }
                    RetainedDestination(active = computerFilesActive) {
                        HostFilesScreen(
                            service = services.hostFiles,
                            workspaceState = state.workspaceState,
                            onUpdateWorkspace = { state.updateWorkspace(it) },
                        )
                    }
                    RetainedDestination(active = performanceActive) {
                        PerformanceScreen(
                            services = services,
                            serial = state.selectedSerial,
                            device = state.devices.firstOrNull { it.serial == state.selectedSerial },
                            active = performanceActive,
                            selectedTab = performanceTab,
                            onSelectedTabChange = { tab ->
                                state.updateWorkspace { it.copy(performanceTab = tab.name) }
                            },
                            processesPaneWidth = state.workspaceState.performanceProcessesPaneWidth,
                            onProcessesPaneWidthChange = { width -> state.updateWorkspace { it.copy(performanceProcessesPaneWidth = width) } },
                            liveVisible = state.performanceLiveVisible,
                            livePaneWidth = state.workspaceState.performanceLivePaneWidth,
                            onLivePaneWidthChange = { width -> state.updateWorkspace { it.copy(performanceLivePaneWidth = width) } },
                            tracingPresetId = state.workspaceState.tracingPresetId,
                            tracingDurationSeconds = state.workspaceState.tracingDurationSeconds,
                            tracingBufferSizeMb = state.workspaceState.tracingBufferSizeMb,
                            tracingPresetsPaneWidth = state.workspaceState.tracingPresetsPaneWidth,
                            tracingLibraryPaneHeight = state.workspaceState.tracingLibraryPaneHeight,
                            onTracingPresetIdChange = { value -> state.updateWorkspace { it.copy(tracingPresetId = value) } },
                            onTracingDurationSecondsChange = { value -> state.updateWorkspace { it.copy(tracingDurationSeconds = value) } },
                            onTracingBufferSizeMbChange = { value -> state.updateWorkspace { it.copy(tracingBufferSizeMb = value) } },
                            onTracingPresetsPaneWidthChange = { value -> state.updateWorkspace { it.copy(tracingPresetsPaneWidth = value) } },
                            onTracingLibraryPaneHeightChange = { value -> state.updateWorkspace { it.copy(tracingLibraryPaneHeight = value) } },
                        )
                    }
                    when (state.destination) {
                        AndyDestination.Devices -> DevicesScreen(
                            services,
                            state.devices,
                            state.sdk,
                            iosTargets = state.iosTargets,
                            pairedWifiDevices = state.workspaceState.pairedWifiDevices,
                            onRefresh = { state.refreshDevices() },
                            onLive = { state.openLive(it) },
                            onEmulatorStarted = { previousSerials, avdName ->
                                state.openStartedEmulator(previousSerials, avdName)
                            },
                            onBootIosSimulator = { state.bootIosSimulator(it) },
                            onShutdownIosSimulator = { state.shutdownIosSimulator(it) },
                            onOpenIosInSimulatorApp = { state.openIosInSimulatorApp(it) },
                            onStopEmulator = { state.stopEmulator(it) },
                            stoppingEmulatorSerial = state.stoppingEmulatorSerial,
                            stopStatus = state.emulatorStopStatus,
                            startingEmulatorName = state.startingEmulatorName,
                            startStatus = state.emulatorStartStatus,
                            onSavePairedWifi = state::savePairedWifi,
                            onForgetPairedWifi = state::forgetPairedWifi,
                            onReconnectPairedWifi = state::reconnectPairedWifi,
                            onDisconnectWifi = state::disconnectWifi,
                            allowAvdManagement = capabilities.avdManagement && !remoteSessionState.isRemote,
                            allowIosManagement = capabilities.iosDeviceManagement && !remoteSessionState.isRemote,
                            allowWifiPairing = capabilities.wifiPairing && !remoteSessionState.isRemote,
                            transfer = state.transfer,
                            deviceLabels = state.workspaceState.deviceLabels,
                            onSetDeviceLabel = { serial, label -> state.setDeviceLabel(serial, label) },
                            iosDevices = services.iosDevices,
                        )
                        AndyDestination.Catalog -> CatalogScreen(
                            avd = services.avd,
                            iosDevices = services.iosDevices,
                            iosMode = state.isIosSelection,
                        )
                        AndyDestination.Live -> LiveScreen(
                            services = services,
                            serial = state.activeTargetId,
                            device = state.devices.firstOrNull { it.serial == state.selectedSerial },
                            iosTarget = state.iosTargets.firstOrNull { it.udid == state.selectedIosUdid },
                            mirroredElsewhere = state.activeTargetId != null && state.activeTargetId in poppedOutTargetIds,
                            displays = state.selectedSerial?.let { state.deviceDisplays[it] }.orEmpty(),
                            secondaryMirrorFor = liveMirrorFor,
                            onSecondaryMirrorHold = liveMirrorHold,
                            onSecondaryMirrorRelease = liveMirrorRelease,
                            devicePaneWidth = state.workspaceState.liveDevicePaneWidth,
                            onStopEmulator = { state.stopEmulator(it) },
                            stoppingEmulatorSerial = state.stoppingEmulatorSerial,
                            stopStatus = state.emulatorStopStatus,
                            onDevicePaneWidthChange = { width -> state.updateWorkspace { it.copy(liveDevicePaneWidth = width) } },
                            onBugSaved = { state.navigateTo(AndyDestination.Bugs) },
                            onRecordingSaved = { state.navigateTo(AndyDestination.Recordings) },
                            logcatState = state.liveLogcatState,
                            onPopOutMirror = {
                                val targetId = state.activeTargetId ?: return@LiveScreen
                                val selectedDevice = state.devices.firstOrNull { it.serial == targetId }
                                val iosName = state.iosTargets.firstOrNull { it.udid == targetId }?.displayName
                                onPopOutMirror(targetId, selectedDevice?.displayName ?: iosName ?: targetId)
                            },
                            selectedPackage = state.workspaceState.selectedPackage,
                            onSelectedPackageChange = { pkg -> state.updateWorkspace { it.copy(selectedPackage = pkg) } },
                            transfer = state.transfer,
                            autoBugCaptureEnabled = state.workspaceState.autoBugCaptureEnabled,
                            foldableHingeAngle = state.foldableHingeAngle,
                            onFoldableHingeAngleChange = state::updateFoldableHingeAngle,
                            androidAutoSerial = state.androidAutoSerial,
                            onAndroidAutoSerialChange = state::updateAndroidAutoSerial,
                        )
                        AndyDestination.Apps -> AppsScreen(
                            services,
                            state.activeTargetId,
                            state.workspaceState.appsListPaneWidth,
                            state.workspaceState.appsDetailsPaneHeight,
                            onPaneChange = { listWidth, detailsHeight -> state.updateWorkspace { it.copy(appsListPaneWidth = listWidth, appsDetailsPaneHeight = detailsHeight) } },
                        )
                        AndyDestination.Logcat -> LogcatScreen(
                            services = services,
                            serial = state.activeTargetId,
                            state = state.logcatState,
                            selectedPackage = state.workspaceState.selectedPackage,
                            onSelectedPackageChange = { pkg -> state.updateWorkspace { it.copy(selectedPackage = pkg) } },
                            workspaceState = state.workspaceState,
                            onUpdateWorkspace = { state.updateWorkspace(it) },
                            iosMode = state.isIosSelection,
                        )
                        AndyDestination.Intents -> IntentsScreen(
                            services = services,
                            serial = state.activeTargetId,
                            workspaceState = state.workspaceState,
                            onUpdateWorkspace = { state.updateWorkspace(it) },
                            urlSchemesOnly = state.isIosSelection && !state.targetCapabilities.androidIntentModes,
                        )
                        AndyDestination.Files -> FilesScreen(
                            files = services.files,
                            apps = services.apps,
                            sharedPrefs = services.sharedPrefs,
                            appDatabase = services.appDatabase,
                            serial = state.activeTargetId,
                            transfer = state.transfer,
                            selectedPackage = state.workspaceState.selectedPackage,
                            onSelectedPackageChange = { pkg ->
                                state.updateWorkspace { it.copy(selectedPackage = pkg) }
                            },
                            selectedTab = FilesTab.entries
                                .firstOrNull { it.name == state.workspaceState.filesTab }
                                ?: FilesTab.Files,
                            onSelectedTabChange = { tab ->
                                state.updateWorkspace { it.copy(filesTab = tab.name) }
                            },
                            preferencesLabel = if (state.isIosSelection) "User Defaults" else null,
                        )
                        AndyDestination.Network -> NetworkScreen(
                            services = services,
                            sdk = state.sdk,
                            serial = state.selectedSerial,
                            device = state.devices.firstOrNull { it.serial == state.selectedSerial },
                            port = state.workspaceState.proxyPort,
                            rules = state.workspaceState.proxyRules,
                            rulesVisible = state.networkRulesVisible,
                            liveVisible = state.networkLiveVisible,
                            sslInsecure = state.workspaceState.proxySslInsecure,
                            upstreamTrustedCaPath = state.workspaceState.proxyUpstreamTrustedCaPath.orEmpty(),
                            onPortChange = { value -> state.updateWorkspace { it.copy(proxyPort = value) } },
                            onRulesChange = { value -> state.updateWorkspace { it.copy(proxyRules = value) } },
                            onRulesVisibleChange = { state.updateNetworkRulesVisible(it) },
                            onSslInsecureChange = { value -> state.updateWorkspace { it.copy(proxySslInsecure = value) } },
                            onUpstreamTrustedCaPathChange = { value ->
                                state.updateWorkspace { it.copy(proxyUpstreamTrustedCaPath = value.trim().takeIf { path -> path.isNotBlank() }) }
                            },
                        )
                        AndyDestination.Actions, AndyDestination.Agents, AndyDestination.ComputerFiles, AndyDestination.Performance, AndyDestination.Tracing -> Unit
                        AndyDestination.Snapshots -> SnapshotsScreen(
                            avd = services.avd,
                            knownDeviceSerials = { state.devices.map { it.serial }.toSet() },
                            onEmulatorStarted = state::openStartedEmulator,
                            startingEmulatorName = state.startingEmulatorName,
                            startStatus = state.emulatorStartStatus,
                        )
                        AndyDestination.Controls -> ControlsScreen(
                            devices = services.devices,
                            mirror = services.mirror,
                            serial = state.activeTargetId,
                            device = state.devices.firstOrNull { it.serial == state.selectedSerial },
                            avd = services.avd,
                            apps = services.apps,
                            hostFiles = services.hostFiles,
                            hingeAngle = state.foldableHingeAngle,
                            onHingeAngleChange = state::updateFoldableHingeAngle,
                            iosMode = state.isIosSelection,
                            iosDevices = services.iosDevices,
                        )
                        AndyDestination.Design -> DesignScreen(
                            services,
                            state.activeTargetId,
                            state.devices.firstOrNull { it.serial == state.selectedSerial },
                            state.workspaceState.designDevicePaneWidth,
                            onDevicePaneWidthChange = { width -> state.updateWorkspace { it.copy(designDevicePaneWidth = width) } },
                        )
                        AndyDestination.Inspector -> {
                            InspectorScreen(
                                services,
                                state.selectedSerial,
                                state.devices.firstOrNull { it.serial == state.selectedSerial },
                                state.workspaceState.inspectorTreePaneWidth,
                                onTreePaneWidthChange = { width -> state.updateWorkspace { it.copy(inspectorTreePaneWidth = width) } },
                                state = state.inspectorState
                            )
                        }
                        AndyDestination.Bugs -> BugsScreen(
                            services = services,
                            pendingInvestigation = state.pendingInvestigationOpen,
                            onPendingInvestigationConsumed = state::consumeInvestigationOpen,
                        )
                        AndyDestination.Recordings -> BugsScreen(services, recordings = true)
                        AndyDestination.Settings -> SettingsScreen(
                            workspaceState = state.workspaceState,
                            onUpdateWorkspace = { state.updateWorkspace(it) },
                            services = services,
                            initialCategory = state.pendingSettingsCategory,
                            onInitialCategoryConsumed = { state.consumeSettingsCategory() },
                        )
                    }
                }
                if (rightDock.visible) {
                    PaneDivider(
                        onDrag = { dragX -> rightDockPaneWidth = (rightDockPaneWidth - dragX).coerceAtLeast(240f) },
                        onDragEnd = { state.updateWorkspace { it.copy(rightDockPaneWidth = rightDockPaneWidth) } },
                    )
                    ShellDockDrawer(
                        services = services,
                        pane = rightDock,
                        placement = DockPlacement.Right,
                        running = runningActions,
                        serial = state.activeTargetId,
                        device = state.devices.firstOrNull { it.serial == state.selectedSerial },
                        targetDisplayName = state.iosTargets.firstOrNull { it.udid == state.selectedIosUdid }?.displayName,
                        logcat = services.logcat,
                        appsService = services.apps,
                        selectedPackage = state.workspaceState.selectedPackage,
                        onSelectedPackageChange = { pkg -> state.updateWorkspace { it.copy(selectedPackage = pkg) } },
                        logcatState = state.logcatState,
                        onSelectTab = { state.selectDockTab(DockPlacement.Right, it) },
                        onCloseTab = { state.closeDockTab(DockPlacement.Right, it) },
                        onRenameTab = { tabId, title -> state.renameDockTab(DockPlacement.Right, tabId, title) },
                        onOpenKind = { kind, newTerminal -> state.openDockKind(DockPlacement.Right, kind, newTerminal) },
                        onClose = { state.closeDock(DockPlacement.Right) },
                        onFitLivePaneWidth = { width ->
                            rightDockPaneWidth = width
                            state.updateWorkspace { it.copy(rightDockPaneWidth = width) }
                        },
                        terminalPaneCallbacks = TerminalPaneCallbacks(
                            onSelectTab = { tabId, leafId, innerTabId -> state.selectLeafTab(DockPlacement.Right, tabId, leafId, innerTabId) },
                            onCloseTab = { tabId, innerTabId -> state.closeLeafTab(DockPlacement.Right, tabId, innerTabId) },
                            onRenameTab = { tabId, innerTabId, title -> state.renameLeafTab(DockPlacement.Right, tabId, innerTabId, title) },
                            onAddTab = { tabId, leafId -> state.openNewTerminalTabInLeaf(DockPlacement.Right, tabId, leafId) },
                            onSplit = { tabId, leafId, axis -> state.splitLeaf(DockPlacement.Right, tabId, leafId, axis) },
                            onCloseLeaf = { tabId, leafId -> state.closeLeaf(DockPlacement.Right, tabId, leafId) },
                            onFocusLeaf = { tabId, leafId -> state.focusTerminalLeaf(DockPlacement.Right, tabId, leafId) },
                            onWeightsChanged = { tabId, splitId, weights -> state.updateSplitWeights(DockPlacement.Right, tabId, splitId, weights) },
                            onAddPaneKind = { kind -> state.openDockKind(DockPlacement.Right, kind, newTerminal = true) },
                        ),
                        livePaneCallbacks = LivePaneCallbacks(
                            onSelectTarget = { tabId, leafId, targetId ->
                                state.setLiveTabTarget(tabId, targetId, leafId)
                            },
                            onFocusLeaf = { tabId, leafId ->
                                state.focusLiveLeaf(DockPlacement.Right, tabId, leafId)
                            },
                            onSplit = { tabId, leafId, axis ->
                                state.splitLiveLeaf(DockPlacement.Right, tabId, leafId, axis)
                            },
                            onCloseLeaf = { tabId, leafId ->
                                state.closeLiveLeaf(DockPlacement.Right, tabId, leafId)
                            },
                            onWeightsChanged = { tabId, splitId, weights ->
                                state.updateLiveSplitWeights(DockPlacement.Right, tabId, splitId, weights)
                            },
                        ),
                        devices = state.devices,
                        iosTargets = state.iosTargets,
                        deviceLabels = state.workspaceState.deviceLabels,
                        deviceDisplays = state.deviceDisplays,
                        liveMirrorFor = liveMirrorFor,
                        liveTabPaused = liveDockPaused,
                        liveTabPauseMessage = liveDockPauseMessage,
                        takenIosKinds = state::takenIosKinds,
                        browserPaneOf = { tabId -> state.browserPanes[tabId] ?: BrowserPaneState() },
                        onBrowserNav = { tabId, command -> state.browserNav(tabId, command) },
                        onBrowserNavStateChanged = { tabId, title, url, canBack, canForward, loading ->
                            state.updateBrowserNavState(tabId, url, title, canBack, canForward, loading)
                        },
                        workspaceState = state.workspaceState,
                        onUpdateWorkspace = { state.updateWorkspace(it) },
                        actionsConfig = state.actionsConfig,
                        onActionsConfigChange = state::persistActionsConfig,
                        onOpenProjectCanvas = { projectId, canvas, selectionId ->
                            state.openProjectCanvas(projectId, canvas, selectionId)
                        },
                        onProjectCanvasSelectionChange = state::updateProjectCanvasSelection,
                        onNotifyTerminalRun = state::notifyTerminalRun,
                        onStartSideChat = { tabId, prompt, launch ->
                            state.startSideChat(DockPlacement.Right, tabId, prompt, launch)
                        },
                        sideChatLaunchingIds = state.sideChatLaunchingIds,
                        showChatTabs = showSideChat,
                        viewedAgentTaskId = state.viewedAgentTaskId,
                        modifier = Modifier.width(rightDockPaneWidth.dp).fillMaxHeight(),
                        terminalThemeId = state.workspaceState.terminalThemeId,
                        layoutMenu = dockLayoutMenu,
                    )
                }
                }
                if (bottomDock.visible) {
                    HorizontalPaneDivider(
                        onDrag = { dragY -> bottomDockPaneHeight = (bottomDockPaneHeight - dragY).coerceAtLeast(120f) },
                        onDragEnd = { state.updateWorkspace { it.copy(bottomDockPaneHeight = bottomDockPaneHeight) } },
                    )
                    ShellDockDrawer(
                        services = services,
                        pane = bottomDock,
                        placement = DockPlacement.Bottom,
                        running = runningActions,
                        serial = state.activeTargetId,
                        device = state.devices.firstOrNull { it.serial == state.selectedSerial },
                        targetDisplayName = state.iosTargets.firstOrNull { it.udid == state.selectedIosUdid }?.displayName,
                        logcat = services.logcat,
                        appsService = services.apps,
                        selectedPackage = state.workspaceState.selectedPackage,
                        onSelectedPackageChange = { pkg -> state.updateWorkspace { it.copy(selectedPackage = pkg) } },
                        logcatState = state.logcatState,
                        onSelectTab = { state.selectDockTab(DockPlacement.Bottom, it) },
                        onCloseTab = { state.closeDockTab(DockPlacement.Bottom, it) },
                        onRenameTab = { tabId, title -> state.renameDockTab(DockPlacement.Bottom, tabId, title) },
                        onOpenKind = { kind, newTerminal -> state.openDockKind(DockPlacement.Bottom, kind, newTerminal) },
                        onClose = { state.closeDock(DockPlacement.Bottom) },
                        terminalPaneCallbacks = TerminalPaneCallbacks(
                            onSelectTab = { tabId, leafId, innerTabId -> state.selectLeafTab(DockPlacement.Bottom, tabId, leafId, innerTabId) },
                            onCloseTab = { tabId, innerTabId -> state.closeLeafTab(DockPlacement.Bottom, tabId, innerTabId) },
                            onRenameTab = { tabId, innerTabId, title -> state.renameLeafTab(DockPlacement.Bottom, tabId, innerTabId, title) },
                            onAddTab = { tabId, leafId -> state.openNewTerminalTabInLeaf(DockPlacement.Bottom, tabId, leafId) },
                            onSplit = { tabId, leafId, axis -> state.splitLeaf(DockPlacement.Bottom, tabId, leafId, axis) },
                            onCloseLeaf = { tabId, leafId -> state.closeLeaf(DockPlacement.Bottom, tabId, leafId) },
                            onFocusLeaf = { tabId, leafId -> state.focusTerminalLeaf(DockPlacement.Bottom, tabId, leafId) },
                            onWeightsChanged = { tabId, splitId, weights -> state.updateSplitWeights(DockPlacement.Bottom, tabId, splitId, weights) },
                            onAddPaneKind = { kind -> state.openDockKind(DockPlacement.Bottom, kind, newTerminal = true) },
                        ),
                        livePaneCallbacks = LivePaneCallbacks(
                            onSelectTarget = { tabId, leafId, targetId ->
                                state.setLiveTabTarget(tabId, targetId, leafId)
                            },
                            onFocusLeaf = { tabId, leafId ->
                                state.focusLiveLeaf(DockPlacement.Bottom, tabId, leafId)
                            },
                            onSplit = { tabId, leafId, axis ->
                                state.splitLiveLeaf(DockPlacement.Bottom, tabId, leafId, axis)
                            },
                            onCloseLeaf = { tabId, leafId ->
                                state.closeLiveLeaf(DockPlacement.Bottom, tabId, leafId)
                            },
                            onWeightsChanged = { tabId, splitId, weights ->
                                state.updateLiveSplitWeights(DockPlacement.Bottom, tabId, splitId, weights)
                            },
                        ),
                        devices = state.devices,
                        iosTargets = state.iosTargets,
                        deviceLabels = state.workspaceState.deviceLabels,
                        deviceDisplays = state.deviceDisplays,
                        liveMirrorFor = liveMirrorFor,
                        liveTabPaused = liveDockPaused,
                        liveTabPauseMessage = liveDockPauseMessage,
                        takenIosKinds = state::takenIosKinds,
                        browserPaneOf = { tabId -> state.browserPanes[tabId] ?: BrowserPaneState() },
                        onBrowserNav = { tabId, command -> state.browserNav(tabId, command) },
                        onBrowserNavStateChanged = { tabId, title, url, canBack, canForward, loading ->
                            state.updateBrowserNavState(tabId, url, title, canBack, canForward, loading)
                        },
                        workspaceState = state.workspaceState,
                        onUpdateWorkspace = { state.updateWorkspace(it) },
                        actionsConfig = state.actionsConfig,
                        onActionsConfigChange = state::persistActionsConfig,
                        onOpenProjectCanvas = { projectId, canvas, selectionId ->
                            state.openProjectCanvas(projectId, canvas, selectionId)
                        },
                        onProjectCanvasSelectionChange = state::updateProjectCanvasSelection,
                        onNotifyTerminalRun = state::notifyTerminalRun,
                        onStartSideChat = { tabId, prompt, launch ->
                            state.startSideChat(DockPlacement.Bottom, tabId, prompt, launch)
                        },
                        sideChatLaunchingIds = state.sideChatLaunchingIds,
                        showChatTabs = showSideChat,
                        viewedAgentTaskId = state.viewedAgentTaskId,
                        modifier = Modifier.fillMaxWidth().height(bottomDockPaneHeight.dp),
                        terminalThemeId = state.workspaceState.terminalThemeId,
                        layoutMenu = dockLayoutMenu,
                    )
                }
                }
            }
        }
    }
    pendingUpdateInstallConfirmation?.let { update ->
        UpdateInstallConfirmationDialog(
            update = update,
            onDismiss = { services.updates.respondToInstallConfirmation(false) },
            onConfirm = { services.updates.respondToInstallConfirmation(true) }
        )
    }
    state.transfer.confirmationTitle?.let { title ->
        ConfirmationDialog(
            confirmation = PendingConfirmation(
                title = title,
                message = state.transfer.confirmationMessage,
                confirmLabel = "Replace",
                onConfirm = { state.transfer.acceptConfirmation() },
            ),
            onDismiss = { state.transfer.dismissConfirmation() },
            onConfirm = { state.transfer.acceptConfirmation() },
        )
    }
    }
    }
}
