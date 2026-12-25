package app.andy.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import app.andy.ui.components.ProgressBar
import app.andy.ui.components.Spinner
import app.andy.ui.components.SpinnerSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.currentTimeMillis
import app.andy.AndyDestination
import app.andy.EditorSyntaxThemePreview
import app.andy.filterSupportedImagePaths
import app.andy.isToggleableInSidebar
import app.andy.loadImageBitmap
import app.andy.pickFiles
import app.andy.model.WorkspaceState
import app.andy.model.AgentAutonomy
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentModelOption
import app.andy.model.AgentModelCatalog
import app.andy.model.AgentMessageDeliveryMode
import app.andy.model.AgentNotificationSound
import app.andy.model.AgentNotificationTiming
import app.andy.model.EditorSyntaxTheme
import app.andy.model.McpHubAuthKind
import app.andy.model.McpHubServerConnectionState
import app.andy.model.OrchestrationPreferences
import app.andy.model.OrchestrationProviderRole
import app.andy.model.SwarmOrchestrationSettings
import app.andy.model.ProxyStartOptions
import app.andy.model.TerminalFontFamily
import app.andy.model.TerminalThemePreset
import app.andy.model.acpSupported
import app.andy.model.agentPickerOptions
import app.andy.model.defaultLane
import app.andy.model.hasVendorCli
import app.andy.model.hooksSupported
import app.andy.model.isModelBackend
import app.andy.rememberCopyText
import app.andy.service.AndroidCliService
import app.andy.service.AndroidCliSnapshot
import app.andy.service.AndroidCliState
import app.andy.service.AndroidSkillCatalogEntry
import app.andy.service.AndyServices
import app.andy.service.AppUpdateService
import app.andy.service.AppUpdateState
import app.andy.service.DeviceService
import app.andy.service.McpServerService
import app.andy.service.NetworkLoginCodeRefreshLeadMillis
import app.andy.service.networkLoginCodeCountdownLabel
import app.andy.service.OrchestrationPreferencesService
import app.andy.service.ProxyService
import app.andy.service.RemoteProjectScanStatus
import app.andy.service.RemoteSessionService
import app.andy.service.RetentionSweepResult
import app.andy.service.RuntimeBundleService
import app.andy.service.RuntimeBundleSnapshot
import app.andy.service.RuntimeBundleState
import app.andy.service.UnavailableAndroidCliService
import app.andy.service.UnavailableAgentRetentionService
import app.andy.service.UnavailableOrchestrationPreferencesService
import app.andy.service.UnavailableRemoteSessionService
import app.andy.service.UnavailableRuntimeBundleService
import app.andy.service.UnavailableUpdateService
import app.andy.service.UnavailableVoiceSetupService
import app.andy.service.VoiceSetupService
import app.andy.service.VoiceSetupState
import app.andy.service.WebServices
import app.andy.updates.AndyBuildInfo
import app.andy.ui.components.AndySwitch
import app.andy.ui.components.Button
import app.andy.ui.components.ChoicePill
import app.andy.ui.components.KeyCombo
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.ComponentGallery
import app.andy.ui.components.PanelCard
import app.andy.ui.components.TextButton
import app.andy.ui.components.TextField
import app.andy.ui.components.accentTextButtonColors
import app.andy.ui.components.fieldColors
import app.andy.ui.components.mutedTextButtonColors
import app.andy.ui.components.primaryButtonColors
import app.andy.ui.network.GlowingDot
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyLayout
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.AndySurfaceMode
import app.andy.ui.theme.AndyTint
import app.andy.ui.theme.PaneDividerTint
import app.andy.ui.theme.Green
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.PanelSoft
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class DesktopSettingsCategory(
    val label: String,
    val subtitle: String,
) {
    Appearance("Appearance", "Tint, background, editor, and terminal"),
    Navigation("Navigation", "Show or hide sidebar pages"),
    Live("Live", "Mirror and rolling bug capture"),
    Agents("Agents", "Sessions, orchestration, and notifications"),
    Proxy("Proxy", "HTTP debug capture proxy"),
    Mcp("MCP", "Server, tools, and client setup"),
    Plugins("Plugins", "Install, enable, and run workflow plugins"),
    Updates("Updates", "Version, desktop app, CLI, andyd, and extras"),
    Onboarding("Onboarding", "Replay guided introductions"),
}

private enum class WebSettingsCategory(
    val label: String,
    val subtitle: String,
) {
    Appearance("Appearance", "Tint, background, editor, and terminal"),
    Navigation("Navigation", "Show or hide sidebar pages"),
    Connection("Connection", "ADB WebSocket and WebUSB"),
    Data("Data", "Browser storage and authorization"),
    About("About", "Origins and platform support"),
}

@Composable
fun SettingsScreen(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    services: AndyServices,
    initialCategory: String? = null,
    onInitialCategoryConsumed: () -> Unit = {},
) {
    services.web?.let { web ->
        WebSettingsScreen(web, workspaceState, onUpdateWorkspace, services.capabilities.destinations)
        return
    }
    var category by remember { mutableStateOf(DesktopSettingsCategory.Appearance) }
    LaunchedEffect(initialCategory) {
        val match = DesktopSettingsCategory.entries.firstOrNull {
            it.label.equals(initialCategory, ignoreCase = true) ||
                it.name.equals(initialCategory, ignoreCase = true)
        }
        if (match != null) {
            category = match
            onInitialCategoryConsumed()
        } else if (initialCategory != null) {
            onInitialCategoryConsumed()
        }
    }
    var portText by remember(workspaceState.mcpServerPort) { mutableStateOf(workspaceState.mcpServerPort.toString()) }
    val toolNames = remember { services.mcp.getToolNames() }
    val providerModels by services.agentRuns.providerModels.collectAsState()

    val mcpStatus by services.mcp.status.collectAsState("stopped")
    val mcpRunning by services.mcp.running.collectAsState(false)
    val proxyStatus by services.proxy.status.collectAsState("Proxy stopped")
    val proxyRunning = proxyStatus.contains("listening on")

    SettingsShell(
        categories = DesktopSettingsCategory.entries.map { it.label to it.subtitle },
        selectedIndex = category.ordinal,
        onSelect = { category = DesktopSettingsCategory.entries[it] },
    ) {
        when (category) {
            DesktopSettingsCategory.Appearance -> AppearancePanel(workspaceState, onUpdateWorkspace)
            DesktopSettingsCategory.Navigation -> {
                NavigationPanel(
                    workspace = workspaceState,
                    update = onUpdateWorkspace,
                    destinations = services.capabilities.destinations,
                )
                if (services.remoteSession !is UnavailableRemoteSessionService) {
                    RemoteProjectsPanel(
                        workspaceState = workspaceState,
                        onUpdateWorkspace = onUpdateWorkspace,
                        remoteSession = services.remoteSession,
                    )
                }
            }
            DesktopSettingsCategory.Live -> LivePanel(workspaceState, onUpdateWorkspace)
            DesktopSettingsCategory.Agents -> {
                if (services.orchestrationPreferences !is UnavailableOrchestrationPreferencesService) {
                    OrchestrationPreferencesPanel(services.orchestrationPreferences, providerModels)
                }
                AgentExecutionPreferencesPanel(services)
                LocalModelsPanel(workspaceState, onUpdateWorkspace, services)
                if (services.androidCli !is UnavailableAndroidCliService) {
                    AndroidCliPanel(services.androidCli)
                }
                AgentSessionsPanel(workspaceState, onUpdateWorkspace)
                AgentChatMessagingPanel(workspaceState, onUpdateWorkspace)
                AgentChatListPanel(workspaceState, onUpdateWorkspace)
                AgentTranscriptPanel(workspaceState, onUpdateWorkspace)
                if (services.agentRetention !is UnavailableAgentRetentionService) {
                    AgentRetentionPanel(workspaceState, onUpdateWorkspace, services)
                }
                AgentNotificationsPanel(workspaceState, onUpdateWorkspace, services)
                if (services.voiceSetup !is UnavailableVoiceSetupService) {
                    VoiceDictationPanel(
                        voiceSetup = services.voiceSetup,
                        workspaceState = workspaceState,
                        onUpdateWorkspace = onUpdateWorkspace,
                        services = services,
                    )
                }
            }
            DesktopSettingsCategory.Proxy -> ProxyPanel(
                workspaceState = workspaceState,
                onUpdateWorkspace = onUpdateWorkspace,
                proxy = services.proxy,
                proxyStatus = proxyStatus,
                proxyRunning = proxyRunning,
            )
            DesktopSettingsCategory.Mcp -> {
                McpServerPanel(
                    workspaceState = workspaceState,
                    onUpdateWorkspace = onUpdateWorkspace,
                    portText = portText,
                    onPortTextChange = { portText = it },
                    mcpStatus = mcpStatus,
                    mcpRunning = mcpRunning,
                )
                McpHubPanel(mcpService = services.mcp)
                NetworkAccessPanel(
                    workspaceState = workspaceState,
                    onUpdateWorkspace = onUpdateWorkspace,
                    mcpService = services.mcp,
                    devices = services.devices,
                )
                HostScreenshotSettingsPanel(
                    workspaceState = workspaceState,
                    onUpdateWorkspace = onUpdateWorkspace,
                )
                ComputerUseSettingsPanel(
                    workspaceState = workspaceState,
                    onUpdateWorkspace = onUpdateWorkspace,
                    services = services,
                )
                McpToolsPanel(toolNames)
                McpClientsPanel(
                    mcpService = services.mcp,
                    mcpServerPort = workspaceState.mcpServerPort,
                )
            }
            DesktopSettingsCategory.Plugins -> PluginsPanel(services = services)
            DesktopSettingsCategory.Updates -> UpdatesPanel(
                updates = services.updates,
                runtimeBundle = services.runtimeBundle,
            )
            DesktopSettingsCategory.Onboarding -> OnboardingPanel(workspaceState, onUpdateWorkspace)
        }
    }
}

private val SettingsClusterMaxWidth = 920.dp
private val SettingsClusterRailWidth = 168.dp

@Composable
private fun SettingsShell(
    categories: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val selected = categories.getOrNull(selectedIndex)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 820.dp
        val clusterWidth = maxWidth.coerceAtMost(if (wide) SettingsClusterMaxWidth else 640.dp)
        Row(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.Center,
        ) {
            if (wide) {
                Row(
                    Modifier
                        .width(clusterWidth)
                        .fillMaxHeight()
                        .padding(horizontal = AndySpace.Space4),
                    horizontalArrangement = Arrangement.spacedBy(AndySpace.Space5),
                ) {
                    SettingsCategoryRail(
                        categories = categories,
                        selectedIndex = selectedIndex,
                        onSelect = onSelect,
                        modifier = Modifier.width(SettingsClusterRailWidth).fillMaxHeight(),
                    )
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        SettingsPageHeader(title = selected?.first.orEmpty(), caption = selected?.second)
                        SettingsCategoryBody(
                            selectedIndex = selectedIndex,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            content = content,
                        )
                    }
                }
            } else {
                Column(
                    Modifier
                        .width(clusterWidth)
                        .fillMaxHeight()
                        .padding(horizontal = AndySpace.Space4),
                    verticalArrangement = Arrangement.spacedBy(AndySpace.Space4),
                ) {
                    SettingsPageHeader(title = selected?.first.orEmpty(), caption = selected?.second)
                    SettingsCategoryPills(
                        categories = categories,
                        selectedIndex = selectedIndex,
                        onSelect = onSelect,
                    )
                    SettingsCategoryBody(
                        selectedIndex = selectedIndex,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        content = content,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsPageHeader(
    title: String,
    caption: String?,
) {
    Column(
        Modifier.padding(top = AndySpace.Space5, bottom = AndySpace.Space4),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            title,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 22.sp,
            letterSpacing = (-0.3).sp,
            modifier = Modifier.semantics { heading() },
        )
        if (!caption.isNullOrBlank()) {
            Text(caption, color = AndyColors.TextTertiary, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun SettingsCategoryRail(
    categories: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.padding(top = AndySpace.Space5),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        categories.forEachIndexed { index, (label, _) ->
            val selected = index == selectedIndex
            val interaction = remember(index) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val shape = RoundedCornerShape(AndyRadius.Row)
            Text(
                label,
                color = if (selected || hovered) TextPrimary else TextSecondary,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(
                        when {
                            selected -> AndyColors.SurfaceSelected
                            hovered -> AndyColors.SurfaceHover
                            else -> Color.Transparent
                        },
                        shape,
                    )
                    .clickable(interactionSource = interaction, indication = null) { onSelect(index) }
                    .semantics { contentDescription = "$label settings" }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsCategoryPills(
    categories: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        categories.forEachIndexed { index, (label, _) ->
            ChoicePill(
                label = label,
                selected = index == selectedIndex,
                contentDescription = "$label settings",
                onClick = { onSelect(index) },
            )
        }
    }
}

@Composable
private fun SettingsCategoryBody(
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    key(selectedIndex) {
        Column(
            modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = AndySpace.Space8),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space6),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    description: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                modifier = Modifier.semantics { heading() },
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                letterSpacing = (-0.2).sp,
            )
            if (!description.isNullOrBlank()) {
                Text(
                    description,
                    color = AndyColors.TextTertiary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(AndyRadius.Menu))
                .background(AndyColors.SurfaceRaised)
                .padding(horizontal = AndySpace.Space4, vertical = AndySpace.Space3),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
            content = content,
        )
    }
}

/**
 * Native settings row: label on the left, compact switch on the right.
 */
@Composable
private fun SettingsToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space4),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                color = if (enabled) TextPrimary else AndyColors.TextDisabled,
                fontSize = 13.sp,
            )
            if (description != null) {
                Text(
                    description,
                    color = AndyColors.TextTertiary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }
        AndySwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearancePanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    val selectedTint = AndyTint.fromId(workspace.tintId)
    val selectedSurface = AndySurfaceMode.fromId(workspace.surfaceModeId)
    SettingsGroup(
        title = "Accent",
        description = "Punctuation for selection, links, and status. Surfaces stay neutral.",
        ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AndyTint.entries.forEach { tint ->
                val selected = tint == selectedTint
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(tint.color, CircleShape)
                        .border(if (selected) 3.dp else 1.dp, if (selected) AndyColors.Neutral100 else PaneDividerTint, CircleShape)
                        .selectable(
                            selected = selected,
                            onClick = { update { it.copy(tintId = tint.id) } },
                            role = Role.RadioButton,
                        )
                        .semantics { contentDescription = "${tint.label} tint" },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Box(Modifier.size(8.dp).background(AndyColors.Neutral900, CircleShape))
                    }
                }
            }
        }
        Text("Selected: ${selectedTint.label}", color = TextSecondary, fontSize = 12.sp, fontFamily = MonoFont)
    }
    SettingsGroup(
        title = "Background",
        description = "Tinted washes chrome with the accent hue. Light and dark use the supplied neutral token family.",
        ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AndySurfaceMode.entries.forEach { mode ->
                ChoicePill(
                    label = mode.label,
                    selected = mode == selectedSurface,
                    contentDescription = "${mode.label} background",
                    onClick = { update { it.copy(surfaceModeId = mode.id) } },
                )
            }
        }
    }
    NewChatBackgroundSettings(workspace, update)
    SettingsGroup(
        title = "Code editor theme",
        description = "Syntax highlighting for Computer Files. Andy is the built-in scheme; the rest are RSyntaxTextArea presets.",
        ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val selectedTheme = EditorSyntaxTheme.fromId(workspace.editorSyntaxThemeId)
            EditorSyntaxTheme.entries.forEach { theme ->
                ChoicePill(
                    label = theme.label,
                    selected = theme == selectedTheme,
                    contentDescription = "${theme.label} editor theme",
                    onClick = { update { it.copy(editorSyntaxThemeId = theme.id) } },
                )
            }
        }
        Text("Selected: ${EditorSyntaxTheme.fromId(workspace.editorSyntaxThemeId).label}", color = TextSecondary, fontSize = 12.sp, fontFamily = MonoFont)
        EditorSyntaxThemePreview(
            syntaxThemeId = workspace.editorSyntaxThemeId,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    TerminalAppearancePanel(workspace, update)
    SettingsGroup(
        title = "Design system",
        description = "Live preview of Airtable-aligned Andy components.",
    ) {
        ComponentGallery()
    }
}

@Composable
private fun NewChatBackgroundSettings(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    val scope = rememberCoroutineScope()
    SettingsGroup(
        title = "New chat background",
        description = "Optional wallpaper for the empty new-chat screen. Soft-fades into the content background at the edges. Accepts a local path or http(s) URL.",
    ) {
        TextField(
            workspace.newChatBackgroundUri,
            { value -> update { it.copy(newChatBackgroundUri = value) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
            colors = fieldColors(),
            placeholder = { Text("/path/to/image.png or https://…", color = TextSecondary) },
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val picked = pickFiles(allowMultiple = false)
                            .filterSupportedImagePaths()
                            .firstOrNull()
                        if (picked != null) {
                            update { it.copy(newChatBackgroundUri = picked) }
                        }
                    }
                },
            ) {
                Text("Browse")
            }
            if (workspace.newChatBackgroundUri.isNotBlank()) {
                OutlinedButton(onClick = { update { it.copy(newChatBackgroundUri = "") } }) {
                    Text("Clear")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TerminalAppearancePanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    val selectedPresetId = TerminalThemePreset.fromId(workspace.terminalThemeId).id
    val selectedFont = TerminalFontFamily.fromId(workspace.terminalFontFamilyId)
    val selectedSize = TerminalThemePreset.coerceFontSize(workspace.terminalFontSize)

    SettingsGroup(
        title = "Terminal",
        description = "Terminal theme and font for agent and project terminals. Changes apply to new and live sessions.",
        ) {

        Text("Theme", color = TextSecondary, fontSize = 12.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TerminalThemePreset.entries.forEach { preset ->
                ChoicePill(
                    label = preset.label,
                    selected = preset.id == selectedPresetId,
                    contentDescription = "${preset.label} terminal theme",
                    onClick = { update { preset.applyTo(it) } },
                )
            }
        }

        Text("Font", color = TextSecondary, fontSize = 12.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TerminalFontFamily.entries.forEach { font ->
                ChoicePill(
                    label = font.label,
                    selected = font == selectedFont,
                    contentDescription = "${font.label} terminal font",
                    onClick = { update { it.copy(terminalFontFamilyId = font.id) } },
                )
            }
        }

        Text("Font size", color = TextSecondary, fontSize = 12.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TerminalThemePreset.FontSizes.forEach { size ->
                ChoicePill(
                    label = size.toInt().toString(),
                    selected = size == selectedSize,
                    contentDescription = "Terminal font size ${size.toInt()}",
                    onClick = { update { it.copy(terminalFontSize = size) } },
                )
            }
        }

        Text("Preview", color = TextSecondary, fontSize = 12.sp)
        TerminalThemePreview(
            terminalThemeId = workspace.terminalThemeId,
            fontFamilyId = workspace.terminalFontFamilyId,
            fontSize = workspace.terminalFontSize,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun NavigationPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
    destinations: List<AndyDestination>,
) {
    SettingsGroup(
        title = "Sidebar pages",
        description = "Choose which pages appear in the sidebar. Settings is always available.",
        ) {
        destinations.filter { it.isToggleableInSidebar() }.forEach { destination ->
            val enabled = destination.name !in workspace.disabledDestinations
            SettingsToggleRow(
                label = destination.label,
                checked = enabled,
                onCheckedChange = { checked ->
                    update { state ->
                        val disabled = if (checked) {
                            state.disabledDestinations - destination.name
                        } else {
                            state.disabledDestinations + destination.name
                        }
                        state.copy(disabledDestinations = disabled)
                    }
                },
            )
        }
    }
}

@Composable
private fun LivePanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    SettingsGroup(
        title = "Bug capture",
        description = "When a Live (or Design/Inspector) mirror is on screen, Andy can keep a rolling " +
            "~30 second window of device video, logcat, foreground screens, crashes, performance " +
            "samples, and view hierarchy. The Live Bug button saves that window as a report. " +
            "Off by default because the background pollers add CPU load on the emulator and host.",
    ) {
        SettingsToggleRow(
            label = "Auto-capture while mirroring",
            checked = workspace.autoBugCaptureEnabled,
            onCheckedChange = { value -> update { it.copy(autoBugCaptureEnabled = value) } },
            description = "Starts the rolling window whenever a mirror is visible. Turn on to use the Bug button in Live.",
        )
    }

    val sizePresets = listOf(540, 720, 1080, 1440, 0)
    val sizeLabels = listOf("540", "720", "1080", "1440", "Native")
    val selectedSize = sizePresets.indexOf(workspace.mirrorMaxSize).takeIf { it >= 0 } ?: 2
    val bitRateMbps = (workspace.mirrorBitRate / 1_000_000f).let { value ->
        if (value == value.toInt().toFloat()) value.toInt().toString() else ((value * 10).toInt() / 10f).toString()
    }
    SettingsGroup(
        title = "Stream quality",
        description = "Defaults for Live / Design / Inspector mirroring. Lower max edge and bitrate " +
            "cut encode and decode cost when the stream feels heavy. Changes apply on the next reconnect.",
    ) {
        Text("Max edge", color = TextSecondary, fontFamily = MonoFont, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            sizeLabels.forEachIndexed { index, label ->
                ChoicePill(
                    label = label,
                    selected = selectedSize == index,
                    contentDescription = "Max edge $label",
                    onClick = {
                        val maxSize = sizePresets[index]
                        val bitRate = when (maxSize) {
                            540 -> 2_000_000
                            720 -> 4_000_000
                            1080 -> 8_000_000
                            1440 -> 12_000_000
                            else -> 16_000_000
                        }
                        applyMirrorSettings(
                            update = update,
                            maxSize = maxSize,
                            bitRate = bitRate,
                            maxFps = workspace.mirrorMaxFps,
                            codec = workspace.mirrorCodec,
                        )
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Bitrate (Mbps)", color = TextSecondary, fontFamily = MonoFont, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(2, 4, 8, 12, 16).forEach { mbps ->
                ChoicePill(
                    label = "$mbps",
                    selected = bitRateMbps == mbps.toString(),
                    contentDescription = "$mbps megabits per second",
                    onClick = {
                        applyMirrorSettings(
                            update = update,
                            maxSize = workspace.mirrorMaxSize,
                            bitRate = mbps * 1_000_000,
                            maxFps = workspace.mirrorMaxFps,
                            codec = workspace.mirrorCodec,
                        )
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Max FPS", color = TextSecondary, fontFamily = MonoFont, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(24, 30, 60, 90).forEach { fps ->
                ChoicePill(
                    label = "$fps",
                    selected = workspace.mirrorMaxFps == fps,
                    contentDescription = "$fps frames per second",
                    onClick = {
                        applyMirrorSettings(
                            update = update,
                            maxSize = workspace.mirrorMaxSize,
                            bitRate = workspace.mirrorBitRate,
                            maxFps = fps,
                            codec = workspace.mirrorCodec,
                        )
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Streams use the H.264 codec; the mirror decoder only supports H.264 today.",
            color = TextSecondary,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private fun applyMirrorSettings(
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
    maxSize: Int,
    bitRate: Int,
    maxFps: Int,
    codec: String,
) {
    update {
        it.copy(
            mirrorMaxSize = maxSize,
            mirrorBitRate = bitRate,
            mirrorMaxFps = maxFps,
            mirrorCodec = codec,
        )
    }
}

@Composable
private fun OnboardingPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    var status by remember { mutableStateOf<String?>(null) }
    val completed = workspace.projectsIntroductionCompleted
    SettingsGroup(
        title = "Projects",
        description = "The Projects intro walks through specs, builds, verification, and runbooks. Reset it to show the guided tour again the next time you open Projects.",
        ) {
        Text(
            if (completed) "Status: completed" else "Status: not completed",
            color = TextSecondary,
            fontFamily = MonoFont,
            fontSize = 12.sp,
        )
        Button(
            onClick = {
                update { it.copy(projectsIntroductionCompleted = false) }
                status = "Project onboarding reset. Open Projects to view the intro again."
            },
            enabled = completed,
            colors = primaryButtonColors(),
        ) {
            Text("Reset project onboarding")
        }
        status?.let {
            Text(it, color = Rust, fontFamily = MonoFont, fontSize = 12.sp)
        }
    }
}


@Composable
private fun AgentTranscriptPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    SettingsGroup(
        title = "Transcript",
        description = "How thinking steps and tool calls appear in agent chats.",
        ) {
        SettingsToggleRow(
            label = "Show thinking on timeline",
            checked = workspace.agentTranscriptAutoExpandThinking,
            onCheckedChange = { value -> update { it.copy(agentTranscriptAutoExpandThinking = value) } },
            description = "Keeps each thinking step as its own expanded row. Thoughts are not folded into the collapsed tool activity summary.",
        )
        SettingsToggleRow(
            label = "Auto-expand tool sections",
            checked = workspace.agentTranscriptAutoExpandTools,
            onCheckedChange = { value -> update { it.copy(agentTranscriptAutoExpandTools = value) } },
            description = "Opens each tool call and file edit when it appears. You can still collapse sections manually.",
        )
        SettingsToggleRow(
            label = "Collapse activity between messages",
            checked = workspace.agentTranscriptCollapseActivityBlocks,
            onCheckedChange = { value -> update { it.copy(agentTranscriptCollapseActivityBlocks = value) } },
            description = "Groups consecutive tool steps into one block between user and assistant messages. Thinking stays separate when shown on the timeline.",
        )
    }
}

@Composable
private fun OrchestrationPreferencesPanel(
    service: OrchestrationPreferencesService,
    providerModels: Map<AgentKind, List<AgentModelOption>>,
) {
    var prefs by remember { mutableStateOf(service.load()) }
    // Keep notes draft independent of normalized prefs so trailing newlines/spaces aren't wiped mid-edit.
    var notesText by remember { mutableStateOf(prefs.preferences.joinToString("\n")) }
    var expandedMenu by remember { mutableStateOf<Pair<OrchestrationProviderRole, OrchestrationMenu>?>(null) }
    var workersText by remember(prefs.swarm.workers) { mutableStateOf(prefs.swarm.workers.toString()) }

    fun persist(next: OrchestrationPreferences) {
        val normalized = next.normalized()
        prefs = normalized
        service.save(normalized)
    }

    SettingsGroup(
        title = "Orchestration",
        description = "Default providers for /andy-loop, handoff, advisor, committee, and swarm. " +
                "Choose a model, reasoning level (when the model supports it), and permission dial for each role; " +
                "unset values inherit the provider default or the parent task. Loop uses Implementation as the " +
                "worker and Audit as the verifier. Swarm keeps this chat as lead and defaults workers to " +
                "Implementation (UI/research by role). Saved to ~/.andy/orchestration-preferences.json.",
        ) {
        OrchestrationProviderRole.entries.forEach { role ->
            val roleSettings = prefs.settingsFor(role)
            val agent = prefs.agentFor(role)
            val modelOptions = AgentModelCatalog.options(agent, providerModels)
            val selectedModel = roleSettings.model?.let { model ->
                AgentModelCatalog.option(agent, model, providerModels)
            }
            val modelLabel = selectedModel?.label
                ?: roleSettings.model
                ?: if (agent.isModelBackend) "choose a model" else "provider default"
            val effortOptions = selectedModel?.efforts.orEmpty()
            val runtime = prefs.runtimeFor(role)
            val pickerLabel = if (agent.isModelBackend) {
                "${agent.label} · ${(runtime ?: app.andy.model.LocalAgentRuntime.OpenCode).label}"
            } else {
                agent.label
            }
            fun persistModel(modelId: String?) {
                val nextModel = modelId?.let { AgentModelCatalog.option(agent, it, providerModels) }
                val currentEffort = prefs.reasoningEffortFor(role)
                var next = prefs.withModel(role, modelId)
                if (currentEffort != null && (nextModel == null || currentEffort !in nextModel.efforts)) {
                    next = next.withReasoningEffort(role, null)
                }
                persist(next)
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    role.label,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(148.dp),
                )
                Box(Modifier.weight(1f)) {
                    ChoicePill(
                        label = pickerLabel,
                        selected = true,
                        contentDescription = "${role.label} provider",
                        onClick = { expandedMenu = role to OrchestrationMenu.Provider },
                        menu = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(
                        expanded = expandedMenu == (role to OrchestrationMenu.Provider),
                        onDismissRequest = { expandedMenu = null },
                        containerColor = AndyColors.Neutral750,
                    ) {
                        agentPickerOptions().forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label, color = TextPrimary) },
                                onClick = {
                                    val next = prefs.withAgent(role, option.agent).withRuntime(role, option.localRuntime)
                                    val selectedModelId = next.settingsFor(role).model
                                    val modelStillValid = selectedModelId != null &&
                                        AgentModelCatalog.option(option.agent, selectedModelId, providerModels) != null
                                    val withModel = when {
                                        option.agent.isModelBackend && !modelStillValid -> next.withModel(role, null)
                                        !option.agent.isModelBackend && selectedModelId != null && !modelStillValid ->
                                            next.withModel(role, null)
                                        else -> next
                                    }
                                    val keptModel = withModel.settingsFor(role).model?.let { id ->
                                        AgentModelCatalog.option(option.agent, id, providerModels)
                                    }
                                    val currentEffort = withModel.reasoningEffortFor(role)
                                    persist(
                                        if (currentEffort != null &&
                                            (keptModel == null || currentEffort !in keptModel.efforts)
                                        ) {
                                            withModel.withReasoningEffort(role, null)
                                        } else {
                                            withModel
                                        },
                                    )
                                    expandedMenu = null
                                },
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    ChoicePill(
                        label = modelLabel,
                        selected = true,
                        contentDescription = "${role.label} model",
                        onClick = { expandedMenu = role to OrchestrationMenu.Model },
                        menu = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(
                        expanded = expandedMenu == (role to OrchestrationMenu.Model),
                        onDismissRequest = { expandedMenu = null },
                        containerColor = AndyColors.Neutral750,
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (agent.isModelBackend) "choose a model" else "provider default", color = TextPrimary) },
                            onClick = {
                                persistModel(null)
                                expandedMenu = null
                            },
                            enabled = !agent.isModelBackend,
                        )
                        modelOptions.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label, color = TextPrimary) },
                                onClick = {
                                    persistModel(option.id)
                                    expandedMenu = null
                                },
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    if (effortOptions.isNotEmpty()) {
                        ChoicePill(
                            label = prefs.reasoningEffortFor(role)?.label ?: "provider default",
                            selected = true,
                            contentDescription = "${role.label} reasoning",
                            onClick = { expandedMenu = role to OrchestrationMenu.Reasoning },
                            menu = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DropdownMenu(
                            expanded = expandedMenu == (role to OrchestrationMenu.Reasoning),
                            onDismissRequest = { expandedMenu = null },
                            containerColor = AndyColors.Neutral750,
                        ) {
                            DropdownMenuItem(
                                text = { Text("provider default", color = TextPrimary) },
                                onClick = {
                                    persist(prefs.withReasoningEffort(role, null))
                                    expandedMenu = null
                                },
                            )
                            effortOptions.forEach { effort ->
                                DropdownMenuItem(
                                    text = { Text(effort.label, color = TextPrimary) },
                                    onClick = {
                                        persist(prefs.withReasoningEffort(role, effort))
                                        expandedMenu = null
                                    },
                                )
                            }
                        }
                    } else {
                        // Keep the column so provider / model / reasoning / permissions stay aligned
                        // when this model (or provider default) has no effort dial.
                        ChoicePill(
                            label = "—",
                            selected = true,
                            contentDescription = "${role.label} reasoning unavailable",
                            onClick = {},
                            menu = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Box(Modifier.weight(1f)) {
                    ChoicePill(
                        label = prefs.autonomyFor(role)?.label ?: "inherit parent",
                        selected = true,
                        contentDescription = "${role.label} permissions",
                        onClick = { expandedMenu = role to OrchestrationMenu.Autonomy },
                        menu = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(
                        expanded = expandedMenu == (role to OrchestrationMenu.Autonomy),
                        onDismissRequest = { expandedMenu = null },
                        containerColor = AndyColors.Neutral750,
                    ) {
                        DropdownMenuItem(
                            text = { Text("inherit parent", color = TextPrimary) },
                            onClick = {
                                persist(prefs.withAutonomy(role, null))
                                expandedMenu = null
                            },
                        )
                        AgentAutonomy.entries.forEach { autonomy ->
                            DropdownMenuItem(
                                text = { Text(autonomy.label, color = TextPrimary) },
                                onClick = {
                                    persist(prefs.withAutonomy(role, autonomy))
                                    expandedMenu = null
                                },
                            )
                        }
                    }
                }
            }
        }
        Text(
            "Preference notes (one per line; woven into spawned agent prompts)",
            color = TextSecondary,
            fontSize = 12.sp,
        )
        TextField(
            value = notesText,
            onValueChange = { value ->
                notesText = value
                persist(prefs.withPreferenceNotes(value.lines()))
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 96.dp),
            singleLine = false,
            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontSize = 13.sp),
            colors = fieldColors(),
        )
    }

    val swarm = prefs.swarm
    SettingsGroup(
        title = "Swarm",
        description = "Defaults for /andy-swarm. Per-invocation flags (--workers, --yes, --cleanup) " +
            "override these. Workers still use one git worktree each; that is not configurable.",
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Concurrent workers", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextField(
                value = workersText,
                onValueChange = { value ->
                    val filtered = value.filter(Char::isDigit).take(2)
                    workersText = filtered
                    filtered.toIntOrNull()
                        ?.takeIf { it in SwarmOrchestrationSettings.MinWorkers..SwarmOrchestrationSettings.MaxWorkers }
                        ?.let { persist(prefs.withSwarmWorkers(it)) }
                },
                modifier = Modifier.width(64.dp).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(
                    color = TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                ),
                colors = fieldColors(),
            )
            Text(
                "(${SwarmOrchestrationSettings.MinWorkers}–${SwarmOrchestrationSettings.MaxWorkers})",
                color = AndyColors.TextTertiary,
                fontSize = 12.sp,
            )
        }
        SettingsToggleRow(
            label = "Skip plan approval",
            checked = swarm.skipApproval,
            onCheckedChange = { value -> persist(prefs.withSwarmSkipApproval(value)) },
            description = "Spawn workers as soon as kanban cards are written (same as --yes).",
        )
        SettingsToggleRow(
            label = "Clean up worker chats & worktrees",
            checked = swarm.cleanup,
            onCheckedChange = { value -> persist(prefs.withSwarmCleanup(value)) },
            description = "After the final report, delete chats and worktrees this swarm created (same as --cleanup).",
        )
    }
}

private enum class OrchestrationMenu {
    Provider,
    Model,
    Reasoning,
    Autonomy,
}

@Composable
private fun AgentExecutionPreferencesPanel(services: AndyServices) {
    val providerDefaults by services.agentRuns.providerDefaults.collectAsState()
    val cliStatuses by services.agentRuns.cliStatuses.collectAsState()
    val statusByAgent = remember(cliStatuses) { cliStatuses.associateBy { it.kind } }
    val scope = rememberCoroutineScope()
    var refreshingProviders by remember { mutableStateOf(false) }

    SettingsGroup(
        title = "Chat interface",
        description = "Choose how new chats start for each provider. ACP is the default wherever the provider supports it. Lifecycle hooks are used for status tracking when supported; other providers rely on prompt detection.",
        ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Rediscover installed provider CLIs without quitting Andy.",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    scope.launch {
                        refreshingProviders = true
                        try {
                            services.agentRuns.refreshCliStatuses()
                        } finally {
                            refreshingProviders = false
                        }
                    }
                },
                enabled = !refreshingProviders,
            ) {
                Text(if (refreshingProviders) "refreshing…" else "refresh providers", fontSize = 11.sp)
            }
        }
        AgentKind.entries.filter { it.hasVendorCli }.forEach { agent ->
            val selectedLane = providerDefaults[agent]?.lane ?: agent.defaultLane()
            val acpSupported = statusByAgent[agent]?.acpSupported ?: agent.acpSupported
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    agent.label,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(128.dp),
                )
                Box(Modifier.width(128.dp), contentAlignment = Alignment.CenterStart) {
                    if (acpSupported) {
                        ChoicePill(
                            label = "ACP",
                            selected = selectedLane == AgentLaneKind.Acp,
                            contentDescription = "Use ACP for ${agent.label}",
                            onClick = { services.agentRuns.setProviderLane(agent, AgentLaneKind.Acp) },
                        )
                    } else {
                        Text("ACP unavailable", color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                    }
                }
                ChoicePill(
                    label = "Terminal",
                    selected = selectedLane == AgentLaneKind.Terminal,
                    contentDescription = "Use terminal for ${agent.label}",
                    onClick = { services.agentRuns.setProviderLane(agent, AgentLaneKind.Terminal) },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (agent.hooksSupported) "Hooks supported" else "Hooks unsupported",
                    color = if (agent.hooksSupported) TextSecondary else TextSecondary.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    fontFamily = MonoFont,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LocalModelsPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
    services: AndyServices,
) {
    val scope = rememberCoroutineScope()
    val quotas by services.agentRuns.providerQuotas.collectAsState()
    val openRouterQuota = quotas[app.andy.model.AgentKind.OpenRouter]
    var openRouterKeyDraft by remember { mutableStateOf("") }
    // Populated from the observed flow below; never read the OS keychain during composition.
    var openRouterKeyPresent by remember { mutableStateOf(false) }
    var openRouterKeyMessage by remember { mutableStateOf<String?>(null) }
    val observedKeyPresent by services.agentRuns.openRouterKeyPresent.collectAsState()
    LaunchedEffect(observedKeyPresent) {
        openRouterKeyPresent = observedKeyPresent
    }
    SettingsGroup(
        title = "Model backends",
        description = "Ollama, LM Studio, and OpenRouter are OpenAI-compatible backends. Andy launches OpenCode, Pi, or Goose against these URLs — it does not start the servers. The OpenRouter API key is stored in the OS keychain on the host where andyd runs.",
        ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Ollama", color = TextPrimary, fontSize = 13.sp)
            Text("Base URL", color = TextSecondary, fontSize = 12.sp)
            TextField(
                workspace.ollamaBaseUrl,
                { value -> update { it.copy(ollamaBaseUrl = value) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
                placeholder = { Text(app.andy.model.DefaultOllamaBaseUrl, color = TextSecondary) },
            )
            Text("Bearer token (optional)", color = TextSecondary, fontSize = 12.sp)
            TextField(
                workspace.ollamaBearerToken,
                { value -> update { it.copy(ollamaBearerToken = value) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
            )
            Text("LM Studio", color = TextPrimary, fontSize = 13.sp)
            Text("Base URL", color = TextSecondary, fontSize = 12.sp)
            TextField(
                workspace.lmStudioBaseUrl,
                { value -> update { it.copy(lmStudioBaseUrl = value) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
                placeholder = { Text(app.andy.model.DefaultLmStudioBaseUrl, color = TextSecondary) },
            )
            Text("Bearer token (optional)", color = TextSecondary, fontSize = 12.sp)
            TextField(
                workspace.lmStudioBearerToken,
                { value -> update { it.copy(lmStudioBearerToken = value) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
            )
            Text("OpenRouter", color = TextPrimary, fontSize = 13.sp)
            Text("Base URL", color = TextSecondary, fontSize = 12.sp)
            TextField(
                workspace.openRouterBaseUrl,
                { value -> update { it.copy(openRouterBaseUrl = value) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
                placeholder = { Text(app.andy.model.DefaultOpenRouterBaseUrl, color = TextSecondary) },
            )
            Text(
                if (openRouterKeyPresent) "API key (saved on this host)" else "API key",
                color = TextSecondary,
                fontSize = 12.sp,
            )
            TextField(
                openRouterKeyDraft,
                { value -> openRouterKeyDraft = value },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                placeholder = {
                    Text(
                        if (openRouterKeyPresent) "••••••••  (enter a new key to replace)" else "sk-or-…",
                        color = TextSecondary,
                    )
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        scope.launch {
                            val result = services.agentRuns.setOpenRouterApiKey(openRouterKeyDraft)
                            openRouterKeyMessage = if (result.isSuccess) result.stdout else result.stderr
                            if (result.isSuccess) {
                                openRouterKeyDraft = ""
                                openRouterKeyPresent = true
                                services.agentRuns.refreshProviderQuotas()
                            }
                        }
                    },
                    enabled = openRouterKeyDraft.isNotBlank(),
                ) {
                    Text(if (openRouterKeyPresent) "Update key" else "Save key")
                }
                if (openRouterKeyPresent) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                val result = services.agentRuns.clearOpenRouterApiKey()
                                openRouterKeyMessage = if (result.isSuccess) result.stdout else result.stderr
                                if (result.isSuccess) openRouterKeyPresent = false
                            }
                        },
                    ) {
                        Text("Clear key")
                    }
                }
                TextButton(
                    onClick = {
                        scope.launch {
                            services.agentRuns.refreshCliStatuses()
                            services.agentRuns.refreshProviderQuotas()
                            openRouterKeyPresent = services.agentRuns.openRouterApiKeyPresent()
                            openRouterKeyMessage = "Refreshed models and usage"
                        }
                    },
                ) {
                    Text("Refresh usage")
                }
            }
            openRouterKeyMessage?.let { msg ->
                Text(msg, color = TextSecondary, fontSize = 12.sp)
            }
            if (openRouterQuota != null && openRouterQuota.windows.isNotEmpty()) {
                Text("Usage", color = TextSecondary, fontSize = 12.sp)
                openRouterQuota.windows.forEach { window ->
                    val detail = listOfNotNull(
                        window.label,
                        window.detail,
                        window.remainingFraction?.let { pct -> "${(pct * 100).toInt()}% left" },
                    ).joinToString(" · ")
                    Text(detail, color = TextPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            } else if (openRouterKeyPresent) {
                Text("Usage appears after a successful key probe.", color = TextSecondary, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun AgentChatListPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    SettingsGroup(
        title = "Chat list",
        description = "How the Agents inbox and Projects sidebar organize chats.",
        ) {
        SettingsToggleRow(
            label = "Pin priority chats at the top",
            checked = workspace.agentPinPriorityChats,
            onCheckedChange = { value -> update { it.copy(agentPinPriorityChats = value) } },
            description = "Working, blocked, unread, and launching chats sit in a separate section above the rest. Failed chats stay there for a day, or until you read them.",
        )
        SettingsToggleRow(
            label = "Use provider-generated chat titles",
            checked = workspace.agentAdoptProviderSessionTitles,
            onCheckedChange = { value -> update { it.copy(agentAdoptProviderSessionTitles = value) } },
            description = "When an ACP provider sends a session title summarizing the prompt, replace Andy's truncated-prompt title in the chat list. Explicit titles stay put.",
        )
    }
}

@Composable
private fun AgentChatMessagingPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    SettingsGroup(
        title = "Messaging",
        description = "How follow-up messages are delivered while an agent is working.",
        ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AgentMessageDeliveryMode.entries.forEach { mode ->
                ChoicePill(
                    label = mode.label,
                    selected = mode == workspace.agentMessageDeliveryMode,
                    contentDescription = mode.label,
                    onClick = { update { it.copy(agentMessageDeliveryMode = mode) } },
                )
            }
        }
        Text(
            when (workspace.agentMessageDeliveryMode) {
                AgentMessageDeliveryMode.Immediate ->
                    "Send immediately delivers follow-ups to the live agent session as soon as you press send."
                AgentMessageDeliveryMode.Queue ->
                    "Queue messages holds follow-ups while a run is in progress, or when you are stacking multiple messages on an idle chat."
            },
            color = TextSecondary,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun AgentSessionsPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    SettingsGroup(
        title = "Sessions",
        description = "What happens to running agent CLIs when you quit Andy or stop andyd.",
        ) {
        SettingsToggleRow(
            label = "Keep agent sessions alive after quit",
            checked = workspace.keepAgentSessionsOnShutdown,
            onCheckedChange = { value -> update { it.copy(keepAgentSessionsOnShutdown = value) } },
            description = "When off, Andy stops all tmux agent sessions on quit so claude, codex, and agy processes do not linger.",
        )
    }
}

@Composable
private fun AgentRetentionPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
    services: AndyServices,
) {
    val scope = rememberCoroutineScope()
    var archiveDaysText by remember(workspace.retentionCompressArchiveAfterDays) {
        mutableStateOf(workspace.retentionCompressArchiveAfterDays.toString())
    }
    var deleteDaysText by remember(workspace.retentionPermanentDeleteAfterDays) {
        mutableStateOf(workspace.retentionPermanentDeleteAfterDays.toString())
    }
    var sweepInProgress by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf<RetentionSweepResult?>(null) }

    SettingsGroup(
        title = "Cleanup",
        description = "Automatically compress and remove old chats.",
        ) {
        SettingsToggleRow(
            label = "Automatically clean up old chats",
            checked = workspace.retentionCleanupEnabled,
            onCheckedChange = { value -> update { it.copy(retentionCleanupEnabled = value) } },
            description = "Unread or active chats, and chats archived manually, are always kept.",
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Compress & archive chats after", color = TextSecondary, fontSize = 13.sp)
            TextField(
                value = archiveDaysText,
                onValueChange = { value ->
                    val filtered = value.filter(Char::isDigit).take(4)
                    archiveDaysText = filtered
                    filtered.toIntOrNull()?.takeIf { it in 1..3650 }?.let { newArchiveDays ->
                        update { state ->
                            val newDeleteDays = if (state.retentionPermanentDeleteAfterDays <= newArchiveDays) {
                                newArchiveDays + 1
                            } else {
                                state.retentionPermanentDeleteAfterDays
                            }
                            state.copy(
                                retentionCompressArchiveAfterDays = newArchiveDays,
                                retentionPermanentDeleteAfterDays = newDeleteDays,
                            )
                        }
                    }
                },
                enabled = workspace.retentionCleanupEnabled,
                modifier = Modifier.width(64.dp).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
            )
            Text("days", color = TextSecondary, fontSize = 13.sp)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Permanently delete archived chats after", color = TextSecondary, fontSize = 13.sp)
            TextField(
                value = deleteDaysText,
                onValueChange = { value ->
                    val filtered = value.filter(Char::isDigit).take(4)
                    deleteDaysText = filtered
                    filtered.toIntOrNull()
                        ?.takeIf { it in (workspace.retentionCompressArchiveAfterDays + 1)..3650 }
                        ?.let { newDeleteDays ->
                            update { state -> state.copy(retentionPermanentDeleteAfterDays = newDeleteDays) }
                        }
                },
                enabled = workspace.retentionCleanupEnabled,
                modifier = Modifier.width(64.dp).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
            )
            Text("days", color = TextSecondary, fontSize = 13.sp)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    scope.launch {
                        sweepInProgress = true
                        lastResult = null
                        try {
                            lastResult = services.agentRetention.runSweepNow()
                        } finally {
                            sweepInProgress = false
                        }
                    }
                },
                enabled = !sweepInProgress,
                colors = primaryButtonColors(),
            ) {
                if (sweepInProgress) {
                    Spinner(spinnerSize = SpinnerSize.Md)
                    Spacer(Modifier.width(8.dp))
                    Text("Cleaning up…")
                } else {
                    Text("Clean up now")
                }
            }
        }
        lastResult?.let { result ->
            Text(
                "Archived ${result.chatsCompressedArchived} · Deleted ${result.chatsPermanentlyDeleted} · " +
                    "Project folders ${result.projectLocalFoldersDeleted} · Reclaimed ${formatRetentionBytes(result.bytesReclaimed)}",
                color = TextSecondary,
                fontSize = 12.sp,
            )
        }
    }
}

private fun formatRetentionBytes(bytes: Long): String {
    val value = bytes.toDouble()
    val (amount, suffix) = when {
        bytes >= 1024L * 1024L * 1024L -> value / (1024.0 * 1024.0 * 1024.0) to "GB"
        bytes >= 1024L * 1024L -> value / (1024.0 * 1024.0) to "MB"
        bytes >= 1024L -> value / 1024.0 to "KB"
        else -> value to "B"
    }
    val rounded = (amount * 10).toInt() / 10.0
    return "$rounded $suffix"
}

@Composable
private fun AgentNotificationsPanel(
    workspace: WorkspaceState,
    update: ((WorkspaceState) -> WorkspaceState) -> Unit,
    services: AndyServices,
) {
    var timingExpanded by remember { mutableStateOf(false) }
    var soundExpanded by remember { mutableStateOf(false) }
    val sound = AgentNotificationSound.entries.firstOrNull { it.id == workspace.agentNotificationSoundId } ?: AgentNotificationSound.Chime
    SettingsGroup(
        title = "Notifications",
        description = "How Andy calls attention to completed work and input requests.",
        ) {
        SettingsToggleRow(
            label = "OS notifications",
            checked = workspace.agentOsNotificationsEnabled,
            onCheckedChange = { value -> update { it.copy(agentOsNotificationsEnabled = value) } },
        )
        SettingsToggleRow(
            label = "Notification sound",
            checked = workspace.agentNotificationSoundEnabled,
            onCheckedChange = { value -> update { it.copy(agentNotificationSoundEnabled = value) } },
        )
        SettingsToggleRow(
            label = "Dock icon badge",
            checked = workspace.agentIconBadgeEnabled,
            onCheckedChange = { value -> update { it.copy(agentIconBadgeEnabled = value) } },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("When to notify", color = TextSecondary, fontSize = 13.sp)
            Box {
                ChoicePill(
                    label = if (workspace.agentNotificationTiming == AgentNotificationTiming.Always) "Always" else "Background only",
                    selected = true,
                    contentDescription = "When to notify",
                    onClick = { timingExpanded = true },
                    menu = true,
                )
                DropdownMenu(
                    expanded = timingExpanded,
                    onDismissRequest = { timingExpanded = false },
                    containerColor = AndyColors.Neutral750,
                ) {
                    AgentNotificationTiming.entries.forEach { timing -> DropdownMenuItem({ Text(if (timing == AgentNotificationTiming.Always) "Always" else "Background only") }, { update { it.copy(agentNotificationTiming = timing) }; timingExpanded = false }) }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sound", color = if (workspace.agentNotificationSoundEnabled) TextSecondary else TextSecondary.copy(alpha = .5f), fontSize = 13.sp)
            Box {
                ChoicePill(
                    label = sound.label,
                    selected = workspace.agentNotificationSoundEnabled,
                    contentDescription = "Notification sound",
                    onClick = { if (workspace.agentNotificationSoundEnabled) soundExpanded = true },
                    menu = true,
                )
                DropdownMenu(
                    expanded = soundExpanded,
                    onDismissRequest = { soundExpanded = false },
                    containerColor = AndyColors.Neutral750,
                ) {
                    AgentNotificationSound.entries.forEach { option -> DropdownMenuItem({ Text(option.label) }, { update { it.copy(agentNotificationSoundId = option.id) }; soundExpanded = false }) }
                }
            }
            ChoicePill(
                label = "Preview",
                selected = false,
                contentDescription = "Preview notification sound",
                onClick = { services.notificationSounds.play(sound.id) },
            )
        }
    }
}

@Composable
private fun VoiceDictationPanel(
    voiceSetup: VoiceSetupService,
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    services: AndyServices,
) {
    val scope = rememberCoroutineScope()
    val state by voiceSetup.state.collectAsState()
    val enabled = state !is VoiceSetupState.NotEnabled
    val shortcut = remember(workspaceState.voiceDictationShortcut) { KeyCombo.decode(workspaceState.voiceDictationShortcut) }
    val newThreadShortcut = remember(workspaceState.voiceNewThreadShortcut) {
        KeyCombo.decode(workspaceState.voiceNewThreadShortcut)
    }
    var confirmReset by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    // Bump after delete so enablement refreshes even when state stays NotEnabled.
    var downloadsEpoch by remember { mutableStateOf(0) }
    val hasDownloads = remember(state, downloadsEpoch) { voiceSetup.hasDownloads() }
    val canResetVoice = hasDownloads || shortcut != null || newThreadShortcut != null || enabled
    val cliStatuses by services.agentRuns.cliStatuses.collectAsState()
    val providerModels by services.agentRuns.providerModels.collectAsState()
    var actionsConfig by remember { mutableStateOf(app.andy.model.ActionsConfig()) }
    LaunchedEffect(Unit) {
        runCatching { actionsConfig = services.actionConfig.load() }
    }
    val availableAgents = remember(cliStatuses) {
        cliStatuses.filter { it.available }.map { it.kind }.ifEmpty { AgentKind.entries }
    }
    SettingsGroup(
        title = "Voice dictation",
        description = "Click-to-toggle mic in the new-task and follow-up composers. Downloads a local whisper.cpp binary and English model on first enable (~150 MB).",
        ) {
        SettingsToggleRow(
            label = "Voice dictation",
            checked = enabled,
            onCheckedChange = { checked ->
                if (checked) scope.launch { voiceSetup.enable() }
                else voiceSetup.disable()
            },
        )
        when (val s = state) {
            is VoiceSetupState.Downloading -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Downloading ${s.what}…", color = TextSecondary, fontSize = 12.sp, fontFamily = MonoFont)
                    ProgressBar(
                        modifier = Modifier.fillMaxWidth(),
                        value = s.progress.coerceIn(0f, 1f) * 100f,
                    )
                }
            }
            is VoiceSetupState.Failed -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${s.what}: ${s.message}", color = Rust, fontSize = 12.sp, fontFamily = MonoFont)
                    TextButton(onClick = { scope.launch { voiceSetup.enable() } }) {
                        Text("Retry")
                    }
                }
            }
            VoiceSetupState.Ready -> {
                Text("Ready", color = Green, fontSize = 12.sp)
            }
            VoiceSetupState.NotEnabled -> Unit
        }
        VoiceDictationShortcutRow(
            shortcut = shortcut,
            label = "Toggle mic shortcut",
            contentDescription = "Voice dictation shortcut",
            onChange = { combo -> onUpdateWorkspace { it.copy(voiceDictationShortcut = combo?.encode()) } },
        )
        // New-thread subsection — global hotkey is macOS-only (Carbon); hide the binding
        // elsewhere so Settings never records a combo that cannot fire.
        Text(
            "New thread from voice",
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            "Press a global hotkey (even while Andy is in the background) to dictate a new agent thread. Confirm before it starts.",
            color = TextSecondary,
            fontSize = 11.sp,
        )
        if (services.supportsGlobalVoiceHotKey) {
            VoiceDictationShortcutRow(
                shortcut = newThreadShortcut,
                label = "New-thread hotkey",
                contentDescription = "New thread from voice shortcut",
                onChange = { combo -> onUpdateWorkspace { it.copy(voiceNewThreadShortcut = combo?.encode()) } },
            )
            val hotKeyError by services.globalVoiceHotKeyError.collectAsState()
            hotKeyError?.let {
                Text(it, color = Rust, fontSize = 11.sp)
            }
        } else {
            Text(
                "Global hotkey is available on macOS only.",
                color = TextSecondary,
                fontSize = 11.sp,
            )
        }
        VoiceDefaultPickerRow(
            label = "Default agent",
            valueLabel = workspaceState.voiceDefaultAgent
                ?.let { id -> AgentKind.entries.firstOrNull { it.name == id }?.label ?: id }
                ?: "not set",
            options = listOf(null to "not set") + availableAgents.map { it.name to it.label },
            onSelected = { id -> onUpdateWorkspace { it.copy(voiceDefaultAgent = id) } },
        )
        val selectedAgent = AgentKind.entries.firstOrNull { it.name == workspaceState.voiceDefaultAgent }
        val modelOptions = remember(selectedAgent, providerModels) {
            if (selectedAgent == null) emptyList()
            else (providerModels[selectedAgent] ?: AgentModelCatalog.options(selectedAgent))
                .map { it.id to (it.label.ifBlank { it.id }) }
        }
        if (modelOptions.isNotEmpty()) {
            VoiceDefaultPickerRow(
                label = "Default model",
                valueLabel = workspaceState.voiceDefaultModel ?: "not set",
                options = listOf(null to "not set") + modelOptions,
                onSelected = { id -> onUpdateWorkspace { it.copy(voiceDefaultModel = id) } },
            )
        }
        VoiceDefaultPickerRow(
            label = "Default autonomy",
            valueLabel = workspaceState.voiceDefaultAutonomy,
            options = AgentAutonomy.entries.map { it.name to it.name },
            onSelected = { id ->
                onUpdateWorkspace { it.copy(voiceDefaultAutonomy = id ?: "Standard") }
            },
        )
        VoiceDefaultPickerRow(
            label = "Default project",
            valueLabel = actionsConfig.projects
                .firstOrNull { it.id == workspaceState.voiceDefaultProjectId }
                ?.name
                ?: workspaceState.voiceDefaultProjectId
                ?: "not set",
            options = listOf(null to "not set") +
                actionsConfig.projects.map { it.id to it.name },
            onSelected = { id -> onUpdateWorkspace { it.copy(voiceDefaultProjectId = id) } },
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = { confirmReset = true },
                enabled = canResetVoice && !deleting,
            ) {
                if (deleting) {
                    Spinner(spinnerSize = SpinnerSize.Md)
                    Spacer(Modifier.width(8.dp))
                    Text("Resetting…")
                } else {
                    Text("Delete downloads & reset")
                }
            }
            Text(
                "Removes the downloaded whisper binary and model (~150 MB). Keeps packaged Andy natives. Clears the mic shortcut and turns dictation off.",
                color = TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirmReset = false },
            title = { Text("Delete voice downloads and reset?") },
            text = {
                Text(
                    "This deletes on-demand voice files under ~/.andy/voice (binary, libraries, model, and setup state). " +
                        "Packaged native bridges that ship with Andy are kept. Voice dictation turns off and the mic shortcut is cleared.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            deleting = true
                            try {
                                voiceSetup.deleteDownloads()
                                downloadsEpoch += 1
                                // Only clear the shortcut after a full wipe; partial deletes leave
                                // VoiceSetupState.Failed and keep the existing binding.
                                if (voiceSetup.state.value is VoiceSetupState.NotEnabled) {
                                    onUpdateWorkspace {
                                        it.copy(
                                            voiceDictationShortcut = null,
                                            voiceNewThreadShortcut = null,
                                        )
                                    }
                                }
                            } finally {
                                deleting = false
                                confirmReset = false
                            }
                        }
                    },
                    enabled = !deleting,
                ) { Text("Delete & reset", color = Rust) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmReset = false },
                    enabled = !deleting,
                ) { Text("Cancel", color = TextSecondary) }
            },
            containerColor = PanelSoft,
        )
    }
}

@Composable
private fun VoiceDefaultPickerRow(
    label: String,
    valueLabel: String,
    options: List<Pair<String?, String>>,
    onSelected: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Box {
            ChoicePill(
                label = valueLabel,
                selected = valueLabel != "not set",
                contentDescription = label,
                onClick = { expanded = true },
            )
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = AndyColors.Neutral750,
            ) {
                options.forEach { (id, text) ->
                    DropdownMenuItem(
                        text = { Text(text, color = TextPrimary) },
                        onClick = {
                            onSelected(id)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun VoiceDictationShortcutRow(
    shortcut: KeyCombo?,
    onChange: (KeyCombo?) -> Unit,
    label: String = "Toggle mic shortcut",
    contentDescription: String = "Voice dictation shortcut",
) {
    var capturing by remember { mutableStateOf(false) }
    var heldModifiers by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(capturing) {
        if (capturing) focusRequester.requestFocus() else heldModifiers = ""
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                ChoicePill(
            label = when {
                capturing && heldModifiers.isNotEmpty() -> "$heldModifiers…"
                capturing -> "press keys…"
                shortcut != null -> shortcut.label()
                else -> "not set"
            },
            selected = shortcut != null || capturing,
            contentDescription = contentDescription,
            onClick = { capturing = true },
            modifier = Modifier
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (!capturing) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyUp) {
                        heldModifiers = modifierPrefix(event)
                        return@onPreviewKeyEvent true
                    }
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (event.key == Key.Escape) {
                        capturing = false
                        return@onPreviewKeyEvent true
                    }
                    val combo = KeyCombo.fromKeyDown(event)
                    if (combo == null) {
                        heldModifiers = modifierPrefix(event)
                        return@onPreviewKeyEvent true
                    }
                    onChange(combo)
                    capturing = false
                    true
                },
        )
        if (shortcut != null) {
            TextButton(onClick = { onChange(null) }) { Text("clear") }
        }
    }
}

private fun modifierPrefix(event: androidx.compose.ui.input.key.KeyEvent): String = buildString {
    if (event.isCtrlPressed) append("Ctrl+")
    if (event.isAltPressed) append("Alt+")
    if (event.isShiftPressed) append("Shift+")
    if (event.isMetaPressed) append("Cmd+")
}

@Composable
private fun UpdatesPanel(
    updates: AppUpdateService,
    runtimeBundle: RuntimeBundleService,
) {
    val scope = rememberCoroutineScope()
    val updateState by updates.state.collectAsState()
    val bundleState by runtimeBundle.state.collectAsState()

    LaunchedEffect(runtimeBundle) {
        if (runtimeBundle !is UnavailableRuntimeBundleService) {
            runtimeBundle.refresh(checkLatest = true)
        }
    }

    SettingsGroup(
        title = "About",
        description = "This Andy build and where updates come from.",
        ) {
        Text(
            "Andy ${AndyBuildInfo.versionName}",
            color = TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
        )
        Text(
            "github.com/${AndyBuildInfo.githubOwner}/${AndyBuildInfo.githubRepo}",
            color = TextSecondary,
            fontSize = 12.sp,
            fontFamily = MonoFont,
        )
    }

    if (updates !is UnavailableUpdateService) {
        SettingsGroup(
            title = "Desktop app",
            description = "Check GitHub for a newer Andy.app / installer for this platform.",
            ) {
            val statusText = when (val s = updateState) {
                AppUpdateState.Idle -> "Not checked yet"
                AppUpdateState.Checking -> "Checking for updates…"
                AppUpdateState.Current -> "You're on the latest desktop release"
                is AppUpdateState.Available -> "Update available: v${s.update.versionName}"
                is AppUpdateState.Installing -> {
                    val pct = s.progress?.let { " ${(it * 100).toInt()}%" } ?: ""
                    "${s.message}$pct"
                }
                is AppUpdateState.Failed -> s.message
            }
            val statusColor = when (updateState) {
                is AppUpdateState.Available -> Rust
                is AppUpdateState.Failed -> Rust
                AppUpdateState.Current -> Green
                else -> TextSecondary
            }
            Text(statusText, color = statusColor, fontSize = 12.sp, fontFamily = MonoFont)
            if (updateState is AppUpdateState.Available) {
                val notes = (updateState as AppUpdateState.Available).update.releaseNotes
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                if (notes != null) {
                    SelectionContainer {
                        Text(
                            notes.take(600) + if (notes.length > 600) "…" else "",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val checking = updateState is AppUpdateState.Checking
                val installing = updateState is AppUpdateState.Installing
                OutlinedButton(
                    onClick = { scope.launch { updates.checkForUpdates() } },
                    enabled = !checking && !installing,
                ) {
                    Text(if (checking) "Checking…" else "Check for updates")
                }
                val canInstall = updateState is AppUpdateState.Available ||
                    (updateState is AppUpdateState.Failed &&
                        (updateState as AppUpdateState.Failed).lastKnownUpdate != null)
                if (canInstall) {
                    Button(
                        onClick = { scope.launch { updates.installAvailableUpdate() } },
                        enabled = !installing,
                        colors = primaryButtonColors(),
                    ) {
                        Text(if (installing) "Installing…" else "Install update")
                    }
                }
            }
            if (updateState is AppUpdateState.Installing) {
                val progress = (updateState as AppUpdateState.Installing).progress
                if (progress != null) {
                    ProgressBar(
                        modifier = Modifier.fillMaxWidth(),
                        value = progress.coerceIn(0f, 1f) * 100f,
                    )
                }
            }
        }
    }

    if (runtimeBundle !is UnavailableRuntimeBundleService) {
        RuntimeBundlePanel(
            state = bundleState,
            onRefresh = { scope.launch { runtimeBundle.refresh(checkLatest = true) } },
            onInstall = { scope.launch { runtimeBundle.installOrUpdateFromLatest() } },
        )
    }
}

@Composable
private fun RuntimeBundlePanel(
    state: RuntimeBundleState,
    onRefresh: () -> Unit,
    onInstall: () -> Unit,
) {
    val snapshot: RuntimeBundleSnapshot? = when (state) {
        is RuntimeBundleState.Ready -> state.snapshot
        is RuntimeBundleState.Installing -> state.snapshot
        is RuntimeBundleState.Failed -> state.snapshot
        else -> null
    }
    val installing = state is RuntimeBundleState.Installing
    val checking = state is RuntimeBundleState.Checking

    SettingsGroup(
        title = "CLI, andyd, and extras",
        description = "Install or update ~/.andy from the latest GitHub release " +
                "(andy, andyd, tmux, status hook). Pi extension and orchestration skills " +
                "refresh from this Andy build.",
        ) {

        when (state) {
            RuntimeBundleState.Idle, RuntimeBundleState.Checking -> {
                Text(
                    if (checking) "Checking installs…" else "Loading…",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = MonoFont,
                )
            }
            is RuntimeBundleState.Failed -> {
                Text(state.message, color = Rust, fontSize = 12.sp, fontFamily = MonoFont)
            }
            is RuntimeBundleState.Installing -> {
                Text(state.message, color = TextSecondary, fontSize = 12.sp, fontFamily = MonoFont)
                state.progress?.let { progress ->
                    ProgressBar(
                        modifier = Modifier.fillMaxWidth(),
                        value = progress.coerceIn(0f, 1f) * 100f,
                    )
                }
            }
            is RuntimeBundleState.Ready -> Unit
        }

        snapshot?.let { snap ->
            if (!snap.platformSupported) {
                Text(
                    "The andy CLI and andyd are only supported on macOS (arm64) and Linux (x86_64).",
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
            } else {
                val versionLine = buildString {
                    append("Installed: ")
                    append(snap.installedReleaseVersion?.let { "v$it" } ?: "unknown")
                    snap.latestReleaseVersion?.let { latest ->
                        append(" · Latest: v$latest")
                    }
                    if (snap.andydRunning) append(" · andyd running")
                }
                Text(
                    versionLine,
                    color = if (snap.updateAvailable) Rust else TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = MonoFont,
                )
                if (snap.updateAvailable) {
                    Text(
                        "Update available for CLI / andyd.",
                        color = Rust,
                        fontSize = 12.sp,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    snap.components.forEach { component ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (component.installed) "●" else "○",
                                color = if (component.installed) Green else TextSecondary,
                                fontSize = 11.sp,
                            )
                            Text(
                                component.label,
                                color = TextPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier.width(140.dp),
                            )
                            Text(
                                listOfNotNull(
                                    if (component.installed) "installed" else "missing",
                                    component.detail,
                                ).joinToString(" · "),
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = MonoFont,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                        }
                    }
                }
                snap.pathHint?.let { hint ->
                    Text(hint, color = TextSecondary, fontSize = 11.sp)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onRefresh,
                enabled = !checking && !installing,
            ) {
                Text(if (checking) "Checking…" else "Check versions")
            }
            val canInstall = snapshot?.platformSupported == true
            Button(
                onClick = onInstall,
                enabled = canInstall && !checking && !installing,
                colors = primaryButtonColors(),
            ) {
                val cliInstalled = snapshot?.components?.any { it.id == "cli" && it.installed } == true
                val label = when {
                    installing -> "Installing…"
                    !cliInstalled -> "Install from latest"
                    snapshot.updateAvailable == true -> "Update from latest"
                    else -> "Reinstall from latest"
                }
                Text(label)
            }
        }
    }
}

@Composable
private fun AndroidCliPanel(service: AndroidCliService) {
    val scope = rememberCoroutineScope()
    val state by service.state.collectAsState()
    LaunchedEffect(service) { service.refresh() }

    val snapshot = state.snapshotOrNull()
    val busy = state is AndroidCliState.Busy

    SettingsGroup(
        title = "Android CLI",
        description = "Google's official command line for Android development. Installing it lets " +
            "your agents scaffold projects, manage the SDK and devices, and pull in Android skills.",
    ) {
        AndroidCliStatus(state)
        snapshot?.let { snap ->
            if (!snap.platformSupported) {
                Text(
                    "Android CLI doesn't ship a binary for this platform.",
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
            } else {
                val line = buildString {
                    append(if (snap.cliInstalled) "Installed" else "Not installed")
                    snap.cliPath?.let { append(" · $it") }
                }
                Text(
                    line,
                    color = if (snap.cliInstalled) Green else TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = MonoFont,
                    modifier = Modifier.fillMaxWidth(),
                )
                snap.pathHint?.let { hint ->
                    Text(hint, color = Rust, fontSize = 11.sp)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { scope.launch { service.refresh() } },
                enabled = !busy,
            ) {
                Text(if (state is AndroidCliState.Checking) "Checking…" else "Check")
            }
            Button(
                onClick = { scope.launch { service.installCli() } },
                enabled = !busy && snapshot?.platformSupported == true,
                colors = primaryButtonColors(),
            ) {
                Text(
                    when {
                        busy -> "Installing…"
                        snapshot?.cliInstalled == true -> "Reinstall / update CLI"
                        else -> "Install Android CLI"
                    },
                )
            }
        }
    }

    if (snapshot?.platformSupported == true) {
        AndroidSkillsGroup(state = state, snapshot = snapshot, service = service)
    }
}

@Composable
private fun AndroidCliStatus(state: AndroidCliState) {
    when (state) {
        AndroidCliState.Idle, AndroidCliState.Checking -> Text(
            if (state is AndroidCliState.Checking) "Checking installs…" else "Loading…",
            color = TextSecondary,
            fontSize = 12.sp,
            fontFamily = MonoFont,
        )
        is AndroidCliState.Failed -> Text(
            state.message,
            color = Rust,
            fontSize = 12.sp,
            fontFamily = MonoFont,
        )
        is AndroidCliState.Busy -> {
            Text(state.message, color = TextSecondary, fontSize = 12.sp, fontFamily = MonoFont)
            state.progress?.let { progress ->
                ProgressBar(
                    modifier = Modifier.fillMaxWidth(),
                    value = progress.coerceIn(0f, 1f) * 100f,
                )
            }
        }
        is AndroidCliState.Ready -> Unit
    }
}

@Composable
private fun AndroidSkillsGroup(
    state: AndroidCliState,
    snapshot: AndroidCliSnapshot,
    service: AndroidCliService,
) {
    val scope = rememberCoroutineScope()
    val busy = state is AndroidCliState.Busy
    val catalog = snapshot.availableSkills
    val installed = snapshot.installedSkills
    val console = state.consoleState()

    SettingsGroup(
        title = "Android skills",
        description = "Official agent skills from android/skills. Each one grounds your agents in a " +
            "current Android workflow (Navigation 3, edge-to-edge, R8 analysis, and more).",
    ) {
        if (catalog.isNotEmpty()) {
            Text(
                "${installed.size} of ${catalog.size} installed",
                color = TextSecondary,
                fontSize = 12.sp,
                fontFamily = MonoFont,
            )
        }
        snapshot.catalogError?.let { message ->
            Text(message, color = Rust, fontSize = 11.sp)
        }
        if (!snapshot.cliInstalled) {
            Text(
                "Install the Android CLI first — skills are added through `android skills add`.",
                color = TextSecondary,
                fontSize = 12.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { scope.launch { service.installAllSkills() } },
                enabled = !busy && snapshot.cliInstalled,
                colors = primaryButtonColors(),
            ) {
                Text("Install all skills")
            }
        }
        if (console != null && console.activeSkill == null) {
            AndroidCliConsole(console)
        }
        if (catalog.isEmpty()) {
            val emptyMessage = when {
                snapshot.catalogError != null -> "Skill catalog unavailable."
                state is AndroidCliState.Idle || state is AndroidCliState.Checking -> "Loading available skills…"
                else -> "No available skills found."
            }
            Text(
                emptyMessage,
                color = TextSecondary,
                fontSize = 12.sp,
            )
        } else {
            catalog
                .groupBy { it.category ?: "other" }
                .entries
                .sortedBy { it.key }
                .forEach { (category, skills) ->
                    Text(
                        category.replace('-', ' ').replaceFirstChar { it.uppercase() },
                        color = AndyColors.TextTertiary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    skills.sortedBy { it.name }.forEach { skill ->
                        AndroidSkillRow(
                            skill = skill,
                            installed = skill.name in installed,
                            enabled = !busy && snapshot.cliInstalled,
                            active = console?.activeSkill == skill.name,
                            console = console?.takeIf { it.activeSkill == skill.name },
                            onInstall = { scope.launch { service.installSkill(skill.name) } },
                        )
                    }
                }
        }
    }
}

@Composable
private fun AndroidSkillRow(
    skill: AndroidSkillCatalogEntry,
    installed: Boolean,
    enabled: Boolean,
    active: Boolean,
    console: AndroidCliConsoleState?,
    onInstall: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AndySpace.Space2)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(skill.name, color = TextPrimary, fontSize = 13.sp, fontFamily = MonoFont)
                skill.description?.let { description ->
                    Text(
                        description,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when {
                active -> Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spinner(spinnerSize = SpinnerSize.Sm)
                    Text("Installing…", color = TextSecondary, fontSize = 11.sp)
                }
                installed -> Text("Installed", color = Green, fontSize = 11.sp)
                else -> OutlinedButton(onClick = onInstall, enabled = enabled) {
                    Text("Install", fontSize = 12.sp)
                }
            }
        }
        if (active) {
            AndroidCliConsole(console)
        }
    }
}

private data class AndroidCliConsoleState(
    val command: String?,
    val log: List<String>,
    val activeSkill: String?,
)

private fun AndroidCliState.consoleState(): AndroidCliConsoleState? {
    val console = when (this) {
        is AndroidCliState.Busy -> AndroidCliConsoleState(command, log, activeSkill)
        is AndroidCliState.Failed -> AndroidCliConsoleState(command, log, null)
        else -> null
    } ?: return null
    return console.takeIf { it.command != null || it.log.isNotEmpty() }
}

@Composable
private fun AndroidCliConsole(console: AndroidCliConsoleState?) {
    if (console == null) return
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AndyRadius.Row))
            .background(AndyColors.Neutral850)
            .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Row))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        console.command?.let { command ->
            Text(
                "$ $command",
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
        val lines = console.log.takeLast(MaxConsoleLines)
        lines.forEach { line ->
            Text(line, color = TextPrimary, fontFamily = MonoFont, fontSize = 11.sp, lineHeight = 15.sp)
        }
        if (lines.isEmpty()) {
            Text("Running…", color = AndyColors.TextTertiary, fontFamily = MonoFont, fontSize = 11.sp)
        }
    }
}

private const val MaxConsoleLines = 12

private fun AndroidCliState.snapshotOrNull(): AndroidCliSnapshot? = when (this) {
    is AndroidCliState.Ready -> snapshot
    is AndroidCliState.Busy -> snapshot
    is AndroidCliState.Failed -> snapshot
    else -> null
}

@Composable
private fun ProxyPanel(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    proxy: ProxyService,
    proxyStatus: String,
    proxyRunning: Boolean,
) {
    val scope = rememberCoroutineScope()
    SettingsGroup(
        title = "HTTP debug proxy",
        description = "Start Andy's mitmdump capture proxy automatically when the app opens.",
        ) {
        SettingsToggleRow(
            label = "Start proxy on app launch",
            checked = workspaceState.proxyStartOnLaunch,
            onCheckedChange = { checked ->
                onUpdateWorkspace { it.copy(proxyStartOnLaunch = checked) }
            },
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Status", color = TextSecondary, fontSize = 13.sp)
            GlowingDot(proxyRunning)
            Text(
                proxyStatus,
                color = if (proxyRunning) Green else TextSecondary,
                fontSize = 12.sp,
                fontFamily = MonoFont,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                softWrap = false,
            )
            if (proxyRunning) {
                OutlinedButton(
                    onClick = { scope.launch { proxy.stop() } },
                ) {
                    Text("Stop")
                }
            } else {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            proxy.ensureCertificateAuthority()
                            proxy.start(
                                workspaceState.proxyPort,
                                workspaceState.proxyRules,
                                ProxyStartOptions(
                                    sslInsecure = workspaceState.proxySslInsecure,
                                    upstreamTrustedCaPath = workspaceState.proxyUpstreamTrustedCaPath,
                                ),
                            )
                        }
                    },
                ) {
                    Text("Start")
                }
            }
        }
    }
    SettingsGroup(
        title = "Corporate TLS",
        description = "If your Mac routes through a security proxy that re-signs HTTPS, point Andy at the corporate root CA or enable insecure upstream.",
        ) {
        SettingsToggleRow(
            label = "Insecure upstream (--ssl-insecure)",
            checked = workspaceState.proxySslInsecure,
            onCheckedChange = { checked ->
                onUpdateWorkspace { it.copy(proxySslInsecure = checked) }
            },
        )
        TextField(
            value = workspaceState.proxyUpstreamTrustedCaPath.orEmpty(),
            onValueChange = { value ->
                onUpdateWorkspace {
                    it.copy(proxyUpstreamTrustedCaPath = value.trim().takeIf { path -> path.isNotBlank() })
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
            colors = fieldColors(),
            placeholder = {
                Text("Corporate root CA path (optional)", color = TextSecondary, fontSize = 13.sp)
            },
        )
    }
}

@Composable
private fun McpServerPanel(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    portText: String,
    onPortTextChange: (String) -> Unit,
    mcpStatus: String,
    mcpRunning: Boolean,
) {
    SettingsGroup(
        title = "Server",
        description = "Expose Andy's Android and iOS device automation as an MCP server for Claude Code, Codex, Cursor, and similar tools.",
        ) {
        SettingsToggleRow(
            label = "Enable MCP server",
            checked = workspaceState.mcpServerEnabled,
            onCheckedChange = { checked ->
                // Network Access reuses the MCP listener; clearing it with MCP
                // prevents a later standalone andyd from binding 0.0.0.0 from stale state.
                onUpdateWorkspace {
                    it.copy(
                        mcpServerEnabled = checked,
                        networkAccessEnabled = if (checked) it.networkAccessEnabled else false,
                    )
                }
            },
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Port", color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextField(
                portText,
                {
                    val filtered = it.filter(Char::isDigit).take(5)
                    onPortTextChange(filtered)
                    filtered.toIntOrNull()?.takeIf { value -> value in 1..65535 }?.let { newPort ->
                        onUpdateWorkspace { state -> state.copy(mcpServerPort = newPort) }
                    }
                },
                singleLine = true,
                modifier = Modifier.width(80.dp).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                colors = fieldColors(),
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Status", color = TextSecondary, fontSize = 13.sp)
            GlowingDot(mcpRunning)
            Text(mcpStatus, color = if (mcpRunning) Green else TextSecondary, fontSize = 12.sp, fontFamily = MonoFont)
        }
    }
}

@Composable
private fun NetworkAccessMasterPasswordSection(
    passwordHash: String,
    accessToken: String,
    mcpService: McpServerService,
    onPasswordHashChange: (String) -> Unit,
) {
    var mode by remember { mutableStateOf("idle") } // idle | set | change | clear | recover
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var recoveryToken by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val hasPassword = passwordHash.isNotBlank()

    fun resetFields() {
        currentPassword = ""
        newPassword = ""
        confirmPassword = ""
        recoveryToken = ""
        error = null
    }

    Text("Master password", color = TextSecondary, fontSize = 12.sp)
    Text(
        if (hasPassword) {
            "Set — type this on Android/web instead of fetching the access token. Optional; token and QR still work."
        } else {
            "Optional memorable password for remote login without copying the access token."
        },
        color = TextSecondary,
        fontSize = 12.sp,
    )
    if (newPassword.isNotBlank() && newPassword.length < 12) {
        Text(
            "Short passwords are easier to guess — 12+ characters recommended.",
            color = Rust,
            fontSize = 12.sp,
        )
    }
    error?.let {
        Text(it, color = Rust, fontSize = 12.sp)
    }
    Spacer(Modifier.height(6.dp))
    when (mode) {
        "idle" -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasPassword) {
                    OutlinedButton(onClick = { resetFields(); mode = "set" }) {
                        Text("Set password")
                    }
                } else {
                    OutlinedButton(onClick = { resetFields(); mode = "change" }) {
                        Text("Change")
                    }
                    OutlinedButton(onClick = { resetFields(); mode = "clear" }) {
                        Text("Clear")
                    }
                    OutlinedButton(onClick = { resetFields(); mode = "recover" }) {
                        Text("Forgot password…")
                    }
                }
            }
        }
        "set" -> {
            PasswordField("New password", newPassword) { newPassword = it }
            Spacer(Modifier.height(6.dp))
            PasswordField("Confirm", confirmPassword) { confirmPassword = it }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        when {
                            newPassword.isEmpty() -> error = "Enter a password"
                            newPassword != confirmPassword -> error = "Passwords do not match"
                            else -> {
                                onPasswordHashChange(mcpService.hashNetworkAccessPassword(newPassword))
                                resetFields()
                                mode = "idle"
                            }
                        }
                    },
                ) { Text("Save") }
                OutlinedButton(onClick = { resetFields(); mode = "idle" }) { Text("Cancel") }
            }
        }
        "change" -> {
            PasswordField("Current password", currentPassword) { currentPassword = it }
            Spacer(Modifier.height(6.dp))
            PasswordField("New password", newPassword) { newPassword = it }
            Spacer(Modifier.height(6.dp))
            PasswordField("Confirm", confirmPassword) { confirmPassword = it }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        when {
                            !mcpService.verifyNetworkAccessPassword(currentPassword, passwordHash) ->
                                error = "Current password is incorrect"
                            newPassword.isEmpty() -> error = "Enter a new password"
                            newPassword != confirmPassword -> error = "Passwords do not match"
                            else -> {
                                onPasswordHashChange(mcpService.hashNetworkAccessPassword(newPassword))
                                resetFields()
                                mode = "idle"
                            }
                        }
                    },
                ) { Text("Save") }
                OutlinedButton(onClick = { resetFields(); mode = "idle" }) { Text("Cancel") }
            }
        }
        "clear" -> {
            PasswordField("Current password", currentPassword) { currentPassword = it }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (!mcpService.verifyNetworkAccessPassword(currentPassword, passwordHash)) {
                            error = "Current password is incorrect"
                        } else {
                            onPasswordHashChange("")
                            resetFields()
                            mode = "idle"
                        }
                    },
                ) { Text("Clear password") }
                OutlinedButton(onClick = { resetFields(); mode = "idle" }) { Text("Cancel") }
            }
        }
        "recover" -> {
            Text(
                "Paste the access token from above to clear or replace a forgotten password.",
                color = TextSecondary,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(6.dp))
            PasswordField("Access token", recoveryToken) { recoveryToken = it }
            Spacer(Modifier.height(6.dp))
            PasswordField("New password (optional)", newPassword) { newPassword = it }
            Spacer(Modifier.height(6.dp))
            PasswordField("Confirm new password", confirmPassword) { confirmPassword = it }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val tokenOk = accessToken.isNotBlank() &&
                            recoveryToken.trim() == accessToken.trim()
                        when {
                            !tokenOk -> error = "Access token does not match"
                            newPassword.isNotEmpty() && newPassword != confirmPassword ->
                                error = "Passwords do not match"
                            newPassword.isNotEmpty() -> {
                                onPasswordHashChange(mcpService.hashNetworkAccessPassword(newPassword))
                                resetFields()
                                mode = "idle"
                            }
                            else -> {
                                onPasswordHashChange("")
                                resetFields()
                                mode = "idle"
                            }
                        }
                    },
                ) { Text(if (newPassword.isNotEmpty()) "Set new password" else "Clear password") }
                OutlinedButton(onClick = { resetFields(); mode = "idle" }) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun PasswordField(label: String, value: String, onValueChange: (String) -> Unit) {
    Text(label, color = TextSecondary, fontSize = 12.sp)
    TextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
        textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontSize = 13.sp),
        colors = fieldColors(),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

@Composable
private fun NetworkAccessPanel(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    mcpService: McpServerService,
    devices: DeviceService,
) {
    val copyText = rememberCopyText()
    val hosts = remember(
        workspaceState.networkAccessEnabled,
        workspaceState.networkAccessTailscaleOnly,
        workspaceState.mcpServerPort,
    ) {
        mcpService.suggestNetworkAccessHosts().ifEmpty { listOf(mcpService.suggestNetworkAccessHost()) }
    }
    val accessUrls = hosts.map { host -> "http://$host:${workspaceState.mcpServerPort}/" }
    val primaryAccessUrl = accessUrls.firstOrNull() ?: "http://127.0.0.1:${workspaceState.mcpServerPort}/"
    var currentLoginCode by remember { mutableStateOf("") }
    var loginCodeExpiresAtMillis by remember { mutableStateOf(0L) }
    val loginCodeTtlMillis = mcpService.networkLoginCodeTtlMillis
    val loginCodeRefreshMillis = remember(loginCodeTtlMillis) {
        (loginCodeTtlMillis - NetworkLoginCodeRefreshLeadMillis).coerceAtLeast(5_000L)
    }
    var nowMillis by remember { mutableStateOf(currentTimeMillis()) }
    val loginCodeRemainingMillis = remember(loginCodeExpiresAtMillis, nowMillis) {
        (loginCodeExpiresAtMillis - nowMillis).coerceAtLeast(0L)
    }
    val loginCodeCountdownLabel = remember(loginCodeRemainingMillis) {
        networkLoginCodeCountdownLabel(loginCodeRemainingMillis)
    }
    val qrEligibleUrls = remember(accessUrls, workspaceState.networkAccessTailscaleOnly) {
        if (workspaceState.networkAccessTailscaleOnly) {
            accessUrls.filterNot { it.contains("127.0.0.1") || it.contains("[::1]") }
        } else {
            accessUrls
        }
    }
    var loginCodesByUrl by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val qrUrls = remember(qrEligibleUrls, loginCodesByUrl) {
        qrEligibleUrls.map { url ->
            val code = loginCodesByUrl[url]
            if (!code.isNullOrBlank()) "$url?code=$code" else url
        }
    }
    var qrBitmaps by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }

    LaunchedEffect(
        workspaceState.networkAccessEnabled,
        qrEligibleUrls,
        workspaceState.mcpServerPort,
    ) {
        if (!workspaceState.networkAccessEnabled) {
            loginCodesByUrl = emptyMap()
            currentLoginCode = ""
            loginCodeExpiresAtMillis = 0L
            qrBitmaps = emptyMap()
            return@LaunchedEffect
        }
        while (true) {
            val issuedAt = currentTimeMillis()
            val code = mcpService.createNetworkLoginCode()
            currentLoginCode = code
            loginCodeExpiresAtMillis = if (code.isNotBlank()) issuedAt + loginCodeTtlMillis else 0L
            loginCodesByUrl = qrEligibleUrls.mapNotNull { url ->
                code.takeIf { it.isNotBlank() }?.let { url to it }
            }.toMap()
            delay(loginCodeRefreshMillis)
        }
    }

    LaunchedEffect(workspaceState.networkAccessEnabled, loginCodeExpiresAtMillis) {
        if (!workspaceState.networkAccessEnabled || loginCodeExpiresAtMillis <= 0L) return@LaunchedEffect
        while (true) {
            nowMillis = currentTimeMillis()
            delay(1_000)
        }
    }

    LaunchedEffect(qrUrls, workspaceState.networkAccessEnabled) {
        qrBitmaps = if (workspaceState.networkAccessEnabled && qrUrls.any { it.contains("code=") }) {
            withContext(Dispatchers.Default) {
                qrUrls.mapNotNull { url ->
                    devices.generatePairingQr(url)?.let { bytes ->
                        loadImageBitmap(bytes)?.let { url to it }
                    }
                }.toMap()
            }
        } else {
            emptyMap()
        }
    }

    SettingsGroup(
        title = "Network Access",
        description = "Remote chat from a phone or tablet. Tailscale-only binds localhost and requires an access token on every request.",
        ) {
        if (!workspaceState.mcpServerEnabled) {
            Text(
                "Requires the MCP server to be running. Enable it above first.",
                color = TextSecondary,
                fontSize = 13.sp,
            )
        }
        SettingsToggleRow(
            label = "Allow access from other devices on my network",
            checked = workspaceState.networkAccessEnabled,
            enabled = workspaceState.mcpServerEnabled,
            onCheckedChange = { checked ->
                if (!checked) {
                    onUpdateWorkspace { it.copy(networkAccessEnabled = false) }
                    return@SettingsToggleRow
                }
                val token = workspaceState.networkAccessToken.ifBlank {
                    mcpService.generateNetworkAccessToken()
                }
                onUpdateWorkspace {
                    it.copy(
                        mcpServerEnabled = true,
                        networkAccessEnabled = true,
                        networkAccessToken = token,
                    )
                }
            },
        )
        if (workspaceState.networkAccessEnabled) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Anyone who has the access token or master password can control Andy via MCP (device, shell, files). " +
                    "QR codes and login codes mint full-scope sessions (expires in $loginCodeCountdownLabel while shown).",
                color = Rust,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(8.dp))
            SettingsToggleRow(
                label = "Tailscale only (bind to localhost, no LAN exposure)",
                checked = workspaceState.networkAccessTailscaleOnly,
                onCheckedChange = { checked ->
                    onUpdateWorkspace { it.copy(networkAccessTailscaleOnly = checked) }
                },
            )
            Text(
                if (workspaceState.networkAccessTailscaleOnly) {
                    "Andy only binds to localhost — nothing is reachable on your LAN or Tailscale IP directly. " +
                        "Run the command below once per boot so `tailscale serve` forwards your tailnet to it " +
                        "(also gets you HTTPS for free, needed for Web Push / iOS install). " +
                        "Turn off if you need plain LAN access or a non-Tailscale VPN instead."
                } else {
                    "Any device that can reach this Mac’s IP may attempt access over http:// (still needs the token). " +
                        "Use Tailscale Serve or a reverse proxy for HTTPS / Web Push on untrusted networks."
                },
                color = TextSecondary,
                fontSize = 12.sp,
            )
            if (workspaceState.networkAccessTailscaleOnly) {
                Spacer(Modifier.height(8.dp))
                Text("Run once (per boot)", color = TextSecondary, fontSize = 12.sp)
                SelectionContainer {
                    Text(
                        "tailscale serve --bg ${workspaceState.mcpServerPort}",
                        color = TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    )
                }
                OutlinedButton(
                    onClick = { copyText("tailscale serve --bg ${workspaceState.mcpServerPort}") },
                ) {
                    Text("Copy command")
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Access token", color = TextSecondary, fontSize = 12.sp)
            SelectionContainer {
                Text(
                    workspaceState.networkAccessToken.ifBlank { "(generating…)" },
                    color = TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { copyText(workspaceState.networkAccessToken) },
                    enabled = workspaceState.networkAccessToken.isNotBlank(),
                ) {
                    Text("Copy token")
                }
                OutlinedButton(
                    onClick = {
                        val next = mcpService.generateNetworkAccessToken()
                        mcpService.invalidateNetworkAccessSessions()
                        onUpdateWorkspace { it.copy(networkAccessToken = next) }
                    },
                ) {
                    Text("Regenerate")
                }
            }
            Spacer(Modifier.height(12.dp))
            NetworkAccessMasterPasswordSection(
                passwordHash = workspaceState.networkAccessPasswordHash,
                accessToken = workspaceState.networkAccessToken,
                mcpService = mcpService,
                onPasswordHashChange = { hash ->
                    mcpService.invalidateNetworkAccessSessions()
                    onUpdateWorkspace { it.copy(networkAccessPasswordHash = hash) }
                },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (workspaceState.networkAccessTailscaleOnly) "Open on this Mac" else "Open on another device",
                color = TextSecondary,
                fontSize = 12.sp,
            )
            if (workspaceState.networkAccessToken.isNotBlank()) {
                Text(
                    if (workspaceState.networkAccessTailscaleOnly && qrEligibleUrls.isEmpty()) {
                        "From another device: run `tailscale serve`, open the https://…ts.net URL it prints, " +
                            "then paste the login code below (expires in $loginCodeCountdownLabel)."
                    } else {
                        "Scan to sign in (expires in $loginCodeCountdownLabel)"
                    },
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
            }
            accessUrls.forEachIndexed { index, url ->
                val qrUrl = qrUrls.getOrNull(qrEligibleUrls.indexOf(url)).takeIf { qrEligibleUrls.contains(url) }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    SelectionContainer(Modifier.weight(1f)) {
                        Text(url, color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    qrUrl?.let { qr ->
                        qrBitmaps[qr]?.let { bitmap ->
                            Image(
                                bitmap = bitmap,
                                contentDescription = "QR code for $url",
                                modifier = Modifier
                                    .size(120.dp)
                                    .background(Color.White, AndyShape.Interactive)
                                    .padding(6.dp),
                                contentScale = ContentScale.Fit,
                            )
                        }
                    }
                }
                if (index < accessUrls.lastIndex) Spacer(Modifier.height(8.dp))
            }
            Text(
                if (workspaceState.networkAccessTailscaleOnly) {
                    "This localhost URL only works on this Mac. From another Tailscale device, run " +
                        "`tailscale serve` above, open the https://…ts.net URL, then paste the login code " +
                        "(or scan a LAN QR when Tailscale-only is off)."
                } else {
                    "LAN addresses are listed first when available; Tailscale/WireGuard addresses appear when " +
                        "present. These stay http://. For HTTPS / Web Push, run " +
                        "`tailscale serve --bg ${workspaceState.mcpServerPort}` (token still required)."
                },
                color = TextSecondary,
                fontSize = 12.sp,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = { copyText(primaryAccessUrl) }) {
                    Text("Copy URL")
                }
                OutlinedButton(
                    onClick = { copyText(currentLoginCode) },
                    enabled = currentLoginCode.isNotBlank(),
                ) {
                    Text("Copy login code")
                }
                OutlinedButton(
                    onClick = {
                        val url = qrUrls.firstOrNull()?.takeIf { it.contains("code=") } ?: primaryAccessUrl
                        copyText(url)
                    },
                    enabled = qrUrls.any { it.contains("code=") },
                ) {
                    Text("Copy URL + login code")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpToolsPanel(toolNames: List<String>) {
    SettingsGroup(
        title = "Available tools",
        description = "${toolNames.size} MCP tool calls exposed by Andy",
        ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            toolNames.sorted().forEach { tool ->
                Box(
                    Modifier
                        .background(AndyColors.Neutral850, AndyShape.Interactive)
                        .border(1.dp, PaneDividerTint, AndyShape.Interactive)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(tool, color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginsPanel(services: AndyServices) {
    val scope = rememberCoroutineScope()
    val plugins by services.plugins.plugins.collectAsState()
    val logs by services.plugins.commandLogs.collectAsState()
    var linkPath by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun reload(message: String? = null) {
        busy = true
        scope.launch {
            status = runCatching {
                services.plugins.refresh()
                message ?: "Loaded ${services.plugins.plugins.value.size} plugin(s)"
            }.getOrElse { "Error: ${it.message}" }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        runCatching { services.plugins.refresh() }
    }

    SettingsGroup(
        title = "Plugins",
        description = "Out-of-process workflow packages with andy-plugin.toml. " +
            "Linked plugins are stored in ~/.andy/plugins.json and show up here after Link or Refresh. " +
            "Use an absolute path (relative paths resolve inside Andy.app).",
    ) {
        TextField(
            linkPath,
            { linkPath = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = AndyLayout.FieldHeight),
            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
            colors = fieldColors(),
            placeholder = {
                Text(
                    "/absolute/path/to/plugin (or samples/plugins/… via CLI)",
                    color = TextSecondary,
                )
            },
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                enabled = !busy && linkPath.isNotBlank(),
                onClick = {
                    busy = true
                    scope.launch {
                        status = runCatching {
                            val info = services.plugins.link(linkPath.trim())
                            "Linked ${info.pluginId}" +
                                if (info.warnings.isEmpty()) "" else " (${info.warnings.joinToString()})"
                        }.getOrElse { "Error: ${it.message}" }
                        busy = false
                    }
                },
            ) { Text("Link") }
            OutlinedButton(
                enabled = !busy,
                onClick = { reload() },
            ) { Text("Refresh") }
        }
        status?.let { Text(it, color = TextSecondary, fontSize = 12.sp, fontFamily = MonoFont) }

        if (plugins.isEmpty()) {
            Text(
                "No plugins installed yet. Link a folder with andy-plugin.toml, e.g.\n" +
                    "andy plugin link samples/plugins/webhook-notify",
                color = TextSecondary,
                fontSize = 12.sp,
            )
        } else {
            plugins.forEach { plugin ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = AndySpace.Space2),
                    verticalArrangement = Arrangement.spacedBy(AndySpace.Space1),
                ) {
                    Text("${plugin.name} (${plugin.pluginId})", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text(
                        "v${plugin.version} · ${if (plugin.enabled) "enabled" else "disabled"} · ${plugin.source.kind.name.lowercase()}",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = MonoFont,
                    )
                    Text(plugin.pluginRoot, color = TextSecondary, fontSize = 11.sp, fontFamily = MonoFont)
                    plugin.description?.let {
                        Text(it, color = TextSecondary, fontSize = 12.sp)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    services.plugins.setEnabled(plugin.pluginId, !plugin.enabled)
                                }
                            },
                        ) { Text(if (plugin.enabled) "Disable" else "Enable") }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val dir = services.plugins.configDir(plugin.pluginId)
                                        status = "Config: $dir"
                                    }
                                }
                            },
                        ) { Text("Config dir") }
                        plugin.actions.firstOrNull()?.let { action ->
                            OutlinedButton(
                                enabled = plugin.enabled && !busy,
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        status = runCatching {
                                            val log = services.plugins.invokeAction(action.id, plugin.pluginId)
                                            "Action ${action.id} exit=${log.exitCode}"
                                        }.getOrElse { "Error: ${it.message}" }
                                        busy = false
                                    }
                                },
                            ) { Text("Run ${action.title}") }
                        }
                        plugin.panes.firstOrNull()?.let { pane ->
                            OutlinedButton(
                                enabled = plugin.enabled && !busy,
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        status = runCatching {
                                            val session = services.plugins.openPane(plugin.pluginId, pane.id)
                                            "Opened pane ${session.paneId}"
                                        }.getOrElse { "Error: ${it.message}" }
                                        busy = false
                                    }
                                },
                            ) { Text("Open ${pane.title}") }
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    status = runCatching {
                                        if (plugin.source.kind == app.andy.model.PluginSourceKind.Local) {
                                            services.plugins.unlink(plugin.pluginId)
                                            "Unlinked ${plugin.pluginId}"
                                        } else {
                                            services.plugins.uninstall(plugin.pluginId)
                                            "Uninstalled ${plugin.pluginId}"
                                        }
                                    }.getOrElse { "Error: ${it.message}" }
                                }
                            },
                        ) {
                            Text(
                                if (plugin.source.kind == app.andy.model.PluginSourceKind.Local) {
                                    "Unlink"
                                } else {
                                    "Uninstall"
                                },
                            )
                        }
                    }
                }
            }
        }

        if (logs.isNotEmpty()) {
            Text("Recent command logs", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            logs.take(8).forEach { log ->
                Text(
                    "${log.pluginId} ${log.kind} exit=${log.exitCode ?: "?"}",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = MonoFont,
                )
            }
        }
    }
}

@Composable
private fun RemoteProjectsPanel(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    remoteSession: RemoteSessionService,
) {
    val scope = rememberCoroutineScope()
    val session by remoteSession.state.collectAsState()
    val scanned by remoteSession.savedTargetProjects.collectAsState()
    val enabled = workspaceState.mergeRemoteProjects
    val scanning = scanned.values.any { it.status == RemoteProjectScanStatus.Scanning }
    val projectCount = scanned.values.sumOf { it.projects.size }
    val unavailable = scanned.values.filter { it.status == RemoteProjectScanStatus.Unavailable }

    SettingsGroup(
        title = "Projects from other hosts",
        description = "Show every host's projects in one list, badged with where they live. " +
            "Opening one switches Andy to that host first — including back to this computer " +
            "while you are connected to a remote.",
    ) {
        SettingsToggleRow(
            label = "Show projects from saved SSH hosts",
            checked = enabled,
            description = "Reads each saved host's ~/.andy/actions.toml in the background, reusing a live " +
                "connection or the password saved in your keychain. Scans never open a prompt — a host " +
                "Andy has no credentials for is listed as unavailable until you connect to it once.",
            onCheckedChange = { checked ->
                onUpdateWorkspace { it.copy(mergeRemoteProjects = checked) }
            },
        )
        if (enabled) {
            Text(
                when {
                    session.savedTargets.isEmpty() ->
                        "No saved SSH hosts yet — add one from the Local/Remote switcher at the bottom of the sidebar."
                    scanning -> "Scanning ${session.savedTargets.size} host(s)…"
                    else -> "$projectCount project(s) from ${scanned.size} host(s)."
                },
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 12.sp,
            )
            unavailable.forEach { host ->
                Text(
                    "${session.displayNameFor(host.target)}: ${host.error ?: "unavailable"}",
                    color = Rust,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
            Button(
                onClick = { scope.launch { remoteSession.refreshSavedTargetProjects(force = true) } },
                enabled = !scanning && session.savedTargets.isNotEmpty(),
                colors = primaryButtonColors(),
            ) {
                Text(if (scanning) "Scanning…" else "Rescan hosts")
            }
        }
    }
}

@Composable
private fun HostScreenshotSettingsPanel(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
) {
    SettingsGroup(
        title = "Host screenshots",
        description = "The screenshot_host MCP tool captures this machine's whole desktop " +
            "(not an emulator). Off by default because attached agents can send the image " +
            "to their model provider.",
    ) {
        SettingsToggleRow(
            label = "Allow host screenshots",
            checked = workspaceState.hostScreenshotEnabled,
            description = "When enabled, agents may call screenshot_host. Device screenshots " +
                "are unaffected.",
            onCheckedChange = { checked ->
                onUpdateWorkspace { it.copy(hostScreenshotEnabled = checked) }
            },
        )
    }
}

@Composable
private fun ComputerUseSettingsPanel(
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    services: AndyServices,
) {
    val refreshScope = rememberCoroutineScope()
    var capsText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val panicShortcut = remember(workspaceState.computerUsePanicShortcut) {
        KeyCombo.decode(workspaceState.computerUsePanicShortcut)
    }
    val profileCount = remember(workspaceState.computerUseProfilesJson) {
        // Count objects without pulling serialization into feature/settings.
        workspaceState.computerUseProfilesJson.count { it == '{' }
    }

    suspend fun refreshCaps() {
        busy = true
        capsText = runCatching {
            val c = services.computerUse.capabilities()
            buildString {
                append(c.platform.name)
                append(" · available=").append(c.available)
                append(" · Accessibility=").append(c.accessibility.name)
                append(" · Screen Recording=").append(c.screenRecording.name)
                if (c.processOutsideAppChain) append(" · process outside Andy.app chain")
                c.unavailableReason?.let { append("\n").append(it) }
            }
        }.getOrElse { it.message }
        busy = false
    }

    LaunchedEffect(workspaceState.computerUseEnabled) { refreshCaps() }

    SettingsGroup(
        title = "Computer Use",
        description = "Let agents navigate the host desktop via accessibility and input injection. " +
            "Off by default. Each run must arm a session; a HUD and panic hotkey stay visible while armed.",
    ) {
        SettingsToggleRow(
            label = "Enable computer use",
            checked = workspaceState.computerUseEnabled,
            description = "Master switch. Agents still need computer_request_control before acting.",
            onCheckedChange = { checked ->
                onUpdateWorkspace { it.copy(computerUseEnabled = checked) }
            },
        )
        Text(
            if (busy) "Checking permissions…" else (capsText ?: "—"),
            color = TextSecondary,
            fontSize = 11.sp,
            fontFamily = MonoFont,
            lineHeight = 15.sp,
        )
        OutlinedButton(
            onClick = { refreshScope.launch { refreshCaps() } },
        ) { Text("Refresh status") }
        VoiceDictationShortcutRow(
            shortcut = panicShortcut,
            label = "Panic hotkey (instant disarm)",
            contentDescription = "Computer use panic hotkey",
            onChange = { combo ->
                onUpdateWorkspace { it.copy(computerUsePanicShortcut = combo?.encode()) }
            },
        )
        SettingsToggleRow(
            label = "Persist attended screenshots to disk",
            checked = workspaceState.computerUsePersistScreenshots,
            description = "Off by default. When on, captures are written under " +
                "~/.andy/computer-use/screenshots (capped at 200 files). " +
                "Screenshots still reach the model provider in context.",
            onCheckedChange = { checked ->
                onUpdateWorkspace { it.copy(computerUsePersistScreenshots = checked) }
            },
        )
        Text(
            "Grant profiles ($profileCount)",
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            "Named reusable scopes for unattended runs (Phase 4). Stored in workspace.properties.",
            color = TextSecondary,
            fontSize = 11.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    val id = "profile-${profileCount + 1}"
                    val json =
                        """[{"id":"$id","name":"Chrome attended","scope":{"appNames":["Google Chrome"],"wholeDesktop":false},"attended":true,"wallClockCapSeconds":${workspaceState.computerUseDefaultWallClockSeconds},"highConsequenceLabels":[]}]"""
                    onUpdateWorkspace { it.copy(computerUseProfilesJson = json) }
                },
            ) { Text("Add Chrome profile") }
            if (profileCount > 0) {
                TextButton(
                    onClick = { onUpdateWorkspace { it.copy(computerUseProfilesJson = "[]") } },
                ) { Text("Clear profiles") }
            }
        }
    }
}

@Composable
private fun McpHubPanel(mcpService: McpServerService) {
    val scope = rememberCoroutineScope()
    var hubStatus by remember { mutableStateOf(mcpService.hubStatus()) }
    var operationStatus by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var addId by remember { mutableStateOf("") }
    var addUrl by remember { mutableStateOf("") }
    var addAuth by remember { mutableStateOf(McpHubAuthKind.Oauth) }
    var addBearer by remember { mutableStateOf("") }
    var authMenuExpanded by remember { mutableStateOf(false) }
    val importSources = remember { mcpService.hubImportSources().ifEmpty { listOf("Cursor") } }
    var selectedImport by remember { mutableStateOf(importSources.firstOrNull() ?: "Cursor") }
    var importMenuExpanded by remember { mutableStateOf(false) }

    fun refresh() {
        hubStatus = mcpService.hubStatus()
    }

    SettingsGroup(
        title = "MCP Hub",
        description = "Connect upstream MCP servers once in Andy. Enabled hub servers are auto-synced into Cursor, Codex, Claude, and Antigravity (Andy becomes their gateway; duplicates like sentry are stripped). Andy chats auto-attach MCP while the hub has upstreams.",
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                OutlinedButton(
                    onClick = { importMenuExpanded = true },
                    enabled = !busy,
                ) { Text("Import from $selectedImport ▾") }
                DropdownMenu(
                    expanded = importMenuExpanded,
                    onDismissRequest = { importMenuExpanded = false },
                    containerColor = AndyColors.Neutral750,
                ) {
                    importSources.forEach { source ->
                        DropdownMenuItem(
                            text = { Text(source, color = TextPrimary) },
                            onClick = {
                                selectedImport = source
                                importMenuExpanded = false
                                scope.launch {
                                    busy = true
                                    operationStatus = null
                                    val result = mcpService.hubImportFrom(source)
                                    operationStatus =
                                        if (result.isSuccess) result.stdout else result.stderr
                                    refresh()
                                    busy = false
                                }
                            },
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        busy = true
                        operationStatus = null
                        val result = mcpService.hubReconnect()
                        operationStatus = if (result.isSuccess) result.stdout else result.stderr
                        refresh()
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text("Reconnect all") }
            if (busy) {
                Spinner(spinnerSize = SpinnerSize.Sm)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (hubStatus.servers.isEmpty()) {
            Text(
                "No upstream servers yet. Import from a provider above or add an HTTP server below.",
                color = TextSecondary,
                fontSize = 12.sp,
            )
        } else {
            hubStatus.servers.forEach { server ->
                PanelCard(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    background = AndyColors.Neutral850,
                    borderColor = AndyColors.OrangeBorder.copy(alpha = 0.35f),
                    contentPadding = PaddingValues(AndySpace.Space3),
                    verticalArrangement = Arrangement.Top,
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(server.id, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                buildString {
                                    append(server.state.name.lowercase())
                                    if (server.toolCount > 0) append(" · ${server.toolCount} tools")
                                    server.url?.let { append(" · $it") }
                                    server.message?.let { append(" — $it") }
                                },
                                color = when (server.state) {
                                    McpHubServerConnectionState.Connected -> Green
                                    McpHubServerConnectionState.NeedsAuth -> Rust
                                    McpHubServerConnectionState.Error -> Rust
                                    else -> TextSecondary
                                },
                                fontSize = 11.sp,
                                fontFamily = MonoFont,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (server.auth == McpHubAuthKind.Oauth &&
                                server.state != McpHubServerConnectionState.Connected
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            operationStatus = "Opening browser for sign-in…"
                                            val result = mcpService.hubSignIn(server.id)
                                            operationStatus =
                                                if (result.isSuccess) result.stdout else result.stderr
                                            refresh()
                                            busy = false
                                        }
                                    },
                                    enabled = !busy,
                                ) { Text("Sign in") }
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        val result = mcpService.hubSetServerEnabled(server.id, !server.enabled)
                                        operationStatus =
                                            if (result.isSuccess) result.stdout else result.stderr
                                        refresh()
                                        busy = false
                                    }
                                },
                                enabled = !busy,
                            ) { Text(if (server.enabled) "Disable" else "Enable") }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        val result = mcpService.hubReconnect(server.id)
                                        operationStatus =
                                            if (result.isSuccess) result.stdout else result.stderr
                                        refresh()
                                        busy = false
                                    }
                                },
                                enabled = !busy && server.enabled,
                            ) { Text("Reconnect") }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Add HTTP upstream", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                addId,
                { addId = it.filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' }.take(32) },
                singleLine = true,
                modifier = Modifier.width(120.dp).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                colors = fieldColors(),
                placeholder = { Text("server-id", color = TextSecondary) },
            )
            TextField(
                addUrl,
                { addUrl = it },
                singleLine = true,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                colors = fieldColors(),
                placeholder = { Text("https://mcp.example.com/mcp", color = TextSecondary) },
            )
            if (addAuth == McpHubAuthKind.Bearer) {
                TextField(
                    addBearer,
                    { addBearer = it },
                    singleLine = true,
                    modifier = Modifier.width(140.dp).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                    textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    colors = fieldColors(),
                    placeholder = { Text("Bearer token", color = TextSecondary) },
                )
            }
            Box {
                OutlinedButton(
                    onClick = { authMenuExpanded = true },
                    enabled = !busy,
                ) { Text("Auth: ${addAuth.name.lowercase()} ▾") }
                DropdownMenu(
                    expanded = authMenuExpanded,
                    onDismissRequest = { authMenuExpanded = false },
                    containerColor = AndyColors.Neutral750,
                ) {
                    listOf(McpHubAuthKind.None, McpHubAuthKind.Oauth, McpHubAuthKind.Bearer).forEach { kind ->
                        DropdownMenuItem(
                            text = { Text(kind.name.lowercase(), color = TextPrimary) },
                            onClick = {
                                addAuth = kind
                                authMenuExpanded = false
                            },
                        )
                    }
                }
            }
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        operationStatus = null
                        val result = mcpService.hubUpsertHttpServer(
                            serverId = addId,
                            url = addUrl,
                            auth = addAuth,
                            enabled = true,
                            bearerToken = addBearer,
                        )
                        operationStatus = if (result.isSuccess) result.stdout else result.stderr
                        if (result.isSuccess) {
                            addId = ""
                            addUrl = ""
                            addBearer = ""
                        }
                        refresh()
                        busy = false
                    }
                },
                enabled = !busy && addId.isNotBlank() && addUrl.isNotBlank() &&
                    (addAuth != McpHubAuthKind.Bearer || addBearer.isNotBlank()),
            ) { Text("Add") }
        }
        operationStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = if (it.contains("fail", ignoreCase = true) || it.contains("error", ignoreCase = true)) Rust else TextSecondary, fontSize = 12.sp)
        }
        if (hubStatus.federatedToolNames.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Federated: ${hubStatus.federatedToolNames.take(8).joinToString(", ")}" +
                    if (hubStatus.federatedToolNames.size > 8) "…" else "",
                color = TextSecondary,
                fontSize = 11.sp,
                fontFamily = MonoFont,
            )
        }
    }
}

@Composable
private fun McpClientsPanel(
    mcpService: McpServerService,
    mcpServerPort: Int,
) {
    val clientOptions = remember { mcpService.getClients() }
    var selectedClientLabel by remember { mutableStateOf(clientOptions.firstOrNull() ?: "Claude Code") }
    var dropdownExpanded by remember { mutableStateOf(false) }
    var operationStatus by remember { mutableStateOf<String?>(null) }
    val copyText = rememberCopyText()
    SettingsGroup(
        title = "Client configurations",
        description = "Configure your local AI coding tool to connect to Andy's MCP endpoint.",
        ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Client:", color = TextSecondary, fontSize = 13.sp)
            Box {
                ChoicePill(
                    label = selectedClientLabel,
                    selected = true,
                    contentDescription = "MCP client",
                    onClick = { dropdownExpanded = true },
                    menu = true,
                )
                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                    containerColor = AndyColors.Neutral750,
                ) {
                    clientOptions.forEach { client ->
                        DropdownMenuItem(
                            text = { Text(client, color = TextPrimary) },
                            onClick = {
                                selectedClientLabel = client
                                dropdownExpanded = false
                            },
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val success = mcpService.writeConfig(selectedClientLabel, mcpServerPort)
                    operationStatus = if (success) {
                        "Successfully updated configuration for $selectedClientLabel (backed up original)."
                    } else {
                        "Failed to write configuration file."
                    }
                },
                enabled = mcpService.isAutoWriteSupported(selectedClientLabel),
            ) {
                Text("Add to config")
            }
            OutlinedButton(
                onClick = {
                    val success = mcpService.writeConfigAsSoleMcp(selectedClientLabel, mcpServerPort)
                    operationStatus = if (success) {
                        "Wrote Andy and stripped hub upstream duplicates for $selectedClientLabel."
                    } else {
                        "Failed to update configuration for $selectedClientLabel."
                    }
                },
                enabled = mcpService.isAutoWriteSupported(selectedClientLabel),
            ) {
                Text("Make Andy the only MCP")
            }
            OutlinedButton(
                onClick = {
                    copyText(mcpService.getSnippet(selectedClientLabel, mcpServerPort))
                    operationStatus = "Snippet copied to clipboard"
                },
            ) {
                Text("Copy snippet")
            }
        }
        operationStatus?.let { status ->
            Text(status, color = Rust, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
        }
        PanelCard(
            modifier = Modifier.fillMaxWidth(),
            background = AndyColors.Neutral850,
            borderColor = AndyColors.OrangeBorder.copy(alpha = 0.45f),
            contentPadding = PaddingValues(AndySpace.Space4),
            verticalArrangement = Arrangement.Top,
        ) {
            Text("Configuration snippet ($selectedClientLabel)", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            val snippet = mcpService.getSnippet(selectedClientLabel, mcpServerPort)
            SelectionContainer {
                Text(
                    snippet,
                    color = TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
    }
}

@Composable
private fun WebSettingsScreen(
    web: WebServices,
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    destinations: List<AndyDestination>,
) {
    val scope = rememberCoroutineScope()
    val connection by web.connection.state.collectAsState()
    val storage by web.storage.state.collectAsState()
    var category by remember { mutableStateOf(WebSettingsCategory.Appearance) }
    var operationStatus by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmForgetUsb by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { web.storage.refresh() }

    SettingsShell(
        categories = WebSettingsCategory.entries.map { it.label to it.subtitle },
        selectedIndex = category.ordinal,
        onSelect = { category = WebSettingsCategory.entries[it] },
    ) {
        when (category) {
            WebSettingsCategory.Appearance -> AppearancePanel(workspaceState, onUpdateWorkspace)
            WebSettingsCategory.Navigation -> NavigationPanel(
                workspace = workspaceState,
                update = onUpdateWorkspace,
                destinations = destinations,
            )
            WebSettingsCategory.Connection -> {
                SettingsGroup(
                    title = "Connection",
                    description = "Connect through Andy tracebox on this computer, or directly to one USB device. The browser never starts either tool for you.",
                    ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { scope.launch { operationStatus = web.connection.connectWebSocket().webMessage() } },
                            enabled = !connection.connecting,
                        ) { Text("Use ADB + WebSocket") }
                        Button(
                            onClick = { scope.launch { operationStatus = web.connection.requestWebUsb().webMessage() } },
                            enabled = !connection.connecting,
                        ) { Text("Use WebUSB") }
                        OutlinedButton(
                            onClick = { scope.launch { operationStatus = web.connection.retry().webMessage() } },
                            enabled = !connection.connecting,
                        ) { Text("Retry now") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        GlowingDot(connection.connected)
                        Text(connection.status, color = if (connection.connected) Green else Rust, fontSize = 12.sp, fontFamily = MonoFont)
                    }
                    connection.error?.let { error ->
                        PanelCard(
                            modifier = Modifier.fillMaxWidth(),
                            background = AndyColors.Neutral850,
                            contentPadding = PaddingValues(AndySpace.Space4),
                            verticalArrangement = Arrangement.Top,
                        ) {
                            SelectionContainer {
                                Text(
                                    error,
                                    color = TextSecondary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                    }
                }
                operationStatus?.let { Text(it, color = Rust, fontFamily = MonoFont, fontSize = 12.sp) }
            }
            WebSettingsCategory.Data -> {
                SettingsGroup(
                    title = "Storage",
                    description = "Settings and authorization keys use IndexedDB. Bug recordings and large captures use origin-private storage (OPFS).",
                    ) {
                    Text(
                        "${webFormatBytes(storage.usageBytes)} used of ${webFormatBytes(storage.quotaBytes)} · ${if (storage.persisted) "persistent" else "best effort"}",
                        color = TextPrimary,
                        fontFamily = MonoFont,
                        fontSize = 12.sp,
                    )
                    Text(
                        "Loaded origins: ${storage.resourceOrigins.ifEmpty { listOf("http://localhost:10000") }.joinToString()}",
                        color = TextSecondary,
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { scope.launch { operationStatus = if (web.storage.requestPersistence()) "Persistent storage granted" else "Persistent storage was not granted" } },
                        ) { Text("Keep data") }
                        OutlinedButton(
                            onClick = { confirmClear = true },
                        ) { Text("Clear site data") }
                    }
                    Text("Clearing site data permanently removes settings, captures, bug reports, and the saved WebUSB ADB key.", color = Rust, fontSize = 11.sp)
                }
                SettingsGroup(
                    title = "Authorization",
                    description = "The WebUSB ADB private key is non-exportable and stored only for this browser origin.",
                    ) {
                    OutlinedButton(
                        onClick = { confirmForgetUsb = true },
                    ) { Text("Forget WebUSB authorization") }
                }
                operationStatus?.let { Text(it, color = Rust, fontFamily = MonoFont, fontSize = 12.sp) }
            }
            WebSettingsCategory.About -> {
                SettingsGroup(
                    title = "About Andy for web",
                    description = "Supported origins and runtime requirements.",
                    ) {
                    Text("Supported origins: http://localhost:10000 · https://andy.joetr.com", color = TextPrimary, fontFamily = MonoFont, fontSize = 12.sp)
                    Text("Desktop Chrome or Edge · Android 11 / API 30 or newer", color = TextSecondary, fontSize = 12.sp)
                    Text("Device traffic stays on this computer. No telemetry or hosted device API.", color = TextSecondary, fontSize = 12.sp)
                }
            }
        }
    }

    if (confirmClear) {
        WebDestructiveConfirmation(
            title = "Clear all Andy browser data?",
            message = "This permanently deletes settings, authorization, captures, and bug reports for http://localhost:10000.",
            confirmLabel = "Clear all data",
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                scope.launch { operationStatus = web.storage.clearAll().webMessage() }
            },
        )
    }
    if (confirmForgetUsb) {
        WebDestructiveConfirmation(
            title = "Forget WebUSB authorization?",
            message = "The next direct USB connection will require browser and Android authorization again.",
            confirmLabel = "Forget authorization",
            onDismiss = { confirmForgetUsb = false },
            onConfirm = {
                confirmForgetUsb = false
                scope.launch { operationStatus = web.connection.forgetWebUsbAuthorization().webMessage() }
            },
        )
    }
}

@Composable
private fun WebDestructiveConfirmation(
    title: String,
    message: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm, colors = accentTextButtonColors()) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, colors = mutedTextButtonColors()) {
                Text("Cancel")
            }
        },
        containerColor = PanelSoft,
    )
}

private fun webFormatBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> "${bytes / (1024L * 1024L)} MB"
}

private fun app.andy.service.CommandResult.webMessage(): String =
    if (isSuccess) stdout.ifBlank { "Done" } else stderr.ifBlank { stdout.ifBlank { "Operation failed" } }
