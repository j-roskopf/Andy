package app.andy.ui.shell

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.AndyDestination
import app.andy.availableWithIosTarget
import app.andy.service.TargetCapabilities
import app.andy.andy.generated.resources.Res
import app.andy.andy.generated.resources.andy_robot
import app.andy.model.SdkDiscovery
import app.andy.service.AppUpdateService
import app.andy.service.AppUpdateState
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.components.StatusRow
import app.andy.ui.agents.ProjectActivityIndicator
import app.andy.ui.agents.UnreadDot
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyLayout
import app.andy.ui.theme.AndyMotion
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.Red
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

/**
 * Global sidebar — true-black rail, quiet icon rows, selected row fill with no
 * accent stripe, and settings/system controls anchored to the footer.
 */
@Composable
internal fun Sidebar(
    current: AndyDestination,
    destinations: List<AndyDestination>,
    deviceCount: Int,
    iosSelectionActive: Boolean = false,
    iosCapabilities: TargetCapabilities = TargetCapabilities.Simulator,
    hasUnreadAgentTasks: Boolean,
    hasUnreadProjectAgentTasks: Boolean,
    hasActiveProjectAgentTasks: Boolean,
    hasBlockedAgentTasks: Boolean,
    hasBlockedProjectAgentTasks: Boolean,
    logcatLive: Boolean,
    onSelect: (AndyDestination) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    statusExpanded: Boolean,
    onStatusExpandedChange: (Boolean) -> Unit,
    sdk: SdkDiscovery,
    updates: AppUpdateService?,
    mcpRunning: Boolean,
    mcpPort: Int,
    remoteSession: app.andy.service.RemoteSessionService? = null,
    remoteSessionState: app.andy.service.RemoteSessionState = app.andy.service.RemoteSessionState(),
    /** Clears traffic-light / title-bar chrome while keeping SidebarBg full-bleed underneath. */
    contentTopPadding: Dp = 0.dp,
) {
    val updateState by if (updates != null) {
        updates.state.collectAsState()
    } else {
        remember { mutableStateOf<AppUpdateState>(AppUpdateState.Idle) }
    }
    val scope = rememberCoroutineScope()
    var hostPanelOpen by remember { mutableStateOf(false) }

    fun setHostPanelOpen(open: Boolean) {
        hostPanelOpen = open
        if (open) onStatusExpandedChange(false)
    }

    fun setStatusExpanded(open: Boolean) {
        onStatusExpandedChange(open)
        if (open) hostPanelOpen = false
    }
    val spatialSpec = tween<Dp>(
        durationMillis = AndyMotion.SpatialMs,
        easing = FastOutSlowInEasing,
    )
    val fadeSpec = tween<Float>(
        durationMillis = AndyMotion.FastMs,
        easing = FastOutSlowInEasing,
    )
    val sidebarWidth by animateDpAsState(
        targetValue = if (expanded) AndyLayout.SidebarWidth else AndyLayout.SidebarCollapsedWidth,
        animationSpec = spatialSpec,
        label = "workspaceSidebarWidth",
    )
    val labelAlpha by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = fadeSpec,
        label = "workspaceSidebarLabelAlpha",
    )
    val labelGap by animateDpAsState(
        targetValue = if (expanded) 8.dp else 0.dp,
        animationSpec = spatialSpec,
        label = "workspaceSidebarLabelGap",
    )

    val settingsDestination = destinations.firstOrNull { it == AndyDestination.Settings }
    val mainDestinations = destinations.filterNot { it == AndyDestination.Settings }

    Column(
        Modifier
            .width(sidebarWidth)
            .fillMaxHeight()
            .background(AndyColors.SidebarBg)
            .padding(top = contentTopPadding),
    ) {
        // Titlebar: panel toggle at the leading edge, compact brand lockup beside it.
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (expanded) Arrangement.spacedBy(4.dp) else Arrangement.Center,
        ) {
            SidebarToggleButton(expanded = expanded, onClick = { onExpandedChange(!expanded) })
            if (labelAlpha > 0.01f) {
                AndyRobotIcon(Modifier.size(20.dp))
                Text(
                    "Andy",
                    color = TextPrimary.copy(alpha = labelAlpha),
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    letterSpacing = (-0.1).sp,
                )
            }
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            // Keep nav rows compact; Material's 48dp min touch target would balloon every row.
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                mainDestinations.forEach { item ->
                    SidebarNavItem(
                        item = item,
                        active = item == current,
                        expanded = expanded,
                        labelAlpha = labelAlpha,
                        labelGap = labelGap,
                        disabledForIos = iosSelectionActive && !item.availableWithIosTarget(iosCapabilities),
                        iosSelectionActive = iosSelectionActive,
                        deviceCount = deviceCount,
                        logcatLive = logcatLive,
                        hasBlockedAgentTasks = hasBlockedAgentTasks,
                        hasBlockedProjectAgentTasks = hasBlockedProjectAgentTasks,
                        hasUnreadAgentTasks = hasUnreadAgentTasks,
                        hasUnreadProjectAgentTasks = hasUnreadProjectAgentTasks,
                        hasActiveProjectAgentTasks = hasActiveProjectAgentTasks,
                        onSelect = onSelect,
                    )
                }
            }
        }

        // Footer: theme/status chrome stays low-key above a pinned settings row.
        Column(Modifier.padding(horizontal = 8.dp)) {
            if (expanded) {
                SidebarCollapsiblePanel(
                    title = "System",
                    detail = "v${app.andy.updates.AndyBuildInfo.versionName}",
                    expanded = statusExpanded,
                    onExpandedChange = ::setStatusExpanded,
                    showTopDivider = false,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "H.264 embedded",
                        color = AndyColors.TextTertiary,
                        fontFamily = DisplayFont,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                    if (updates != null) {
                        StatusRow("ADB server", if (sdk.hasAdb) "ready" else "missing", sdk.hasAdb)
                        StatusRow("AVD tools", if (sdk.hasEmulatorTools) "ready" else "missing", sdk.hasEmulatorTools)
                        StatusRow("Proxy CA", "local", true)
                        StatusRow("MCP server", if (mcpRunning) "running :$mcpPort" else "stopped", mcpRunning)
                    } else {
                        StatusRow("Web ADB", if (deviceCount > 0) "connected" else "disconnected", deviceCount > 0)
                        StatusRow("Local only", "port 10000", true)
                    }

                    if (updates != null) {
                        val updateText = when (updateState) {
                            AppUpdateState.Idle -> "Check for updates"
                            AppUpdateState.Checking -> "Checking for updates..."
                            AppUpdateState.Current -> "Andy is up to date"
                            is AppUpdateState.Available -> "Update to v${(updateState as AppUpdateState.Available).update.versionName}"
                            is AppUpdateState.Installing -> (updateState as AppUpdateState.Installing).let {
                                val pct = it.progress?.let { p -> " ${(p * 100).toInt()}%" } ?: ""
                                "${it.message}$pct"
                            }
                            is AppUpdateState.Failed -> (updateState as AppUpdateState.Failed).message
                        }

                        val isActionable = updateState is AppUpdateState.Idle || updateState is AppUpdateState.Available || updateState is AppUpdateState.Failed
                        val updateColor = when (updateState) {
                            is AppUpdateState.Available -> Rust
                            is AppUpdateState.Failed -> Red
                            else -> TextSecondary
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (isActionable) Modifier.clickable {
                                    scope.launch {
                                        if (updateState is AppUpdateState.Available) {
                                            updates.installAvailableUpdate()
                                        } else {
                                            updates.checkForUpdates()
                                        }
                                    }
                                } else Modifier)
                                .padding(vertical = AndySpace.Space1),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = updateText,
                                color = updateColor,
                                fontSize = 11.sp,
                                fontFamily = DisplayFont,
                                fontWeight = if (updateState is AppUpdateState.Available) FontWeight.Medium else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
            if (remoteSession != null) {
                RemoteSessionSidebarControls(
                    remoteSession = remoteSession,
                    session = remoteSessionState,
                    expanded = expanded,
                    panelOpen = hostPanelOpen,
                    onPanelOpenChange = ::setHostPanelOpen,
                )
            }
            if (settingsDestination != null) {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    SidebarNavItem(
                        item = settingsDestination,
                        active = settingsDestination == current,
                        expanded = expanded,
                        labelAlpha = labelAlpha,
                        labelGap = labelGap,
                        disabledForIos = iosSelectionActive && !settingsDestination.availableWithIosTarget(iosCapabilities),
                        iosSelectionActive = iosSelectionActive,
                        deviceCount = deviceCount,
                        logcatLive = logcatLive,
                        hasBlockedAgentTasks = false,
                        hasBlockedProjectAgentTasks = false,
                        hasUnreadAgentTasks = false,
                        hasUnreadProjectAgentTasks = false,
                        hasActiveProjectAgentTasks = false,
                        onSelect = onSelect,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SidebarToggleButton(expanded: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier
            .size(AndyLayout.ToolbarButtonSize)
            .clip(AndyShape.Interactive)
            .background(if (hovered) AndyColors.SurfaceHover else Color.Transparent)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LucideIcon(
            Lucide.PanelLeft,
            if (hovered) TextPrimary else TextSecondary,
            Modifier.size(16.dp),
            contentDescription = if (expanded) "Collapse sidebar" else "Expand sidebar",
        )
    }
}

@Composable
private fun SidebarNavItem(
    item: AndyDestination,
    active: Boolean,
    expanded: Boolean,
    labelAlpha: Float,
    labelGap: Dp,
    disabledForIos: Boolean,
    iosSelectionActive: Boolean,
    deviceCount: Int,
    logcatLive: Boolean,
    hasBlockedAgentTasks: Boolean,
    hasBlockedProjectAgentTasks: Boolean,
    hasUnreadAgentTasks: Boolean,
    hasUnreadProjectAgentTasks: Boolean,
    hasActiveProjectAgentTasks: Boolean,
    onSelect: (AndyDestination) -> Unit,
) {
    val interaction = remember(item) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val contentColor = when {
        disabledForIos -> AndyColors.TextDisabled
        active -> TextPrimary
        hovered -> TextPrimary
        else -> TextSecondary
    }
    val iconColor = when {
        disabledForIos -> AndyColors.TextDisabled
        active -> TextPrimary
        hovered -> TextPrimary
        else -> AndyColors.TextTertiary
    }
    val blocked = (item == AndyDestination.Agents && hasBlockedAgentTasks) ||
        (item == AndyDestination.Actions && hasBlockedProjectAgentTasks)
    val showUnread = (item == AndyDestination.Agents && hasUnreadAgentTasks) ||
        (item == AndyDestination.Actions && hasUnreadProjectAgentTasks)
    val showActivity = item == AndyDestination.Actions && hasActiveProjectAgentTasks
    val showBadge = blocked || showUnread || showActivity
    val label = if (iosSelectionActive && item == AndyDestination.Logcat) "Logs" else item.label

    Box(
        Modifier
            .fillMaxWidth()
            .height(AndyLayout.SidebarRowHeight)
            .clip(AndyShape.Interactive)
            .background(
                when {
                    active -> AndyColors.SurfaceSelected
                    hovered -> AndyColors.SurfaceHover
                    else -> Color.Transparent
                },
                AndyShape.Interactive,
            )
            .hoverable(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !disabledForIos,
            ) {
                if (disabledForIos) onSelect(AndyDestination.Live) else onSelect(item)
            },
    ) {
        if (expanded) {
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(labelGap),
            ) {
                LucideIcon(navIcon(item), iconColor, Modifier.size(16.dp))
                if (labelAlpha > 0.01f) {
                    Text(
                        label,
                        color = contentColor.copy(alpha = if (disabledForIos) labelAlpha * 0.45f else labelAlpha),
                        fontFamily = DisplayFont,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item == AndyDestination.Devices) {
                        Text(
                            "$deviceCount",
                            color = AndyColors.TextTertiary.copy(alpha = labelAlpha),
                            fontFamily = DisplayFont,
                            fontSize = 11.sp,
                        )
                    }
                    if (item == AndyDestination.Logcat) {
                        Text(
                            if (logcatLive) "Live" else "Paused",
                            color = AndyColors.TextTertiary.copy(alpha = labelAlpha),
                            fontFamily = DisplayFont,
                            fontSize = 11.sp,
                        )
                    }
                    if (showBadge) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (blocked) {
                                Box(Modifier.size(6.dp).background(Red, CircleShape))
                            } else if (showUnread) {
                                UnreadDot()
                            }
                            if (showActivity) {
                                ProjectActivityIndicator(14.dp)
                            }
                        }
                    }
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LucideIcon(navIcon(item), iconColor, Modifier.size(16.dp))
                if (showBadge) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 5.dp, end = 5.dp),
                    ) {
                        when {
                            blocked -> Box(Modifier.size(6.dp).background(Red, CircleShape))
                            showActivity -> ProjectActivityIndicator(10.dp)
                            showUnread -> UnreadDot()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndyRobotIcon(modifier: Modifier = Modifier) {
    Box(
        modifier,
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(Res.drawable.andy_robot),
            contentDescription = "Andy",
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private fun navIcon(item: AndyDestination): String = when (item) {
    AndyDestination.Devices -> Lucide.Smartphone
    AndyDestination.Catalog -> Lucide.LayoutGrid
    AndyDestination.Live -> Lucide.Monitor
    AndyDestination.Apps -> Lucide.SquareDashedMousePointer
    AndyDestination.Logcat -> Lucide.AlignJustify
    AndyDestination.Intents -> Lucide.Send
    AndyDestination.Files -> Lucide.Folder
    AndyDestination.ComputerFiles -> Lucide.FolderOpen
    AndyDestination.Network -> Lucide.Globe
    AndyDestination.Actions -> Lucide.Hammer
    AndyDestination.Agents -> Lucide.MessageSquare
    AndyDestination.Snapshots -> Lucide.Camera
    AndyDestination.Controls -> Lucide.SquareDashedMousePointer
    AndyDestination.Performance -> Lucide.Clock
    AndyDestination.Tracing -> Lucide.Target
    AndyDestination.Design -> Lucide.Pencil
    AndyDestination.Inspector -> Lucide.Search
    AndyDestination.Bugs -> Lucide.Bug
    AndyDestination.Recordings -> Lucide.Circle
    AndyDestination.Settings -> Lucide.Settings
}
