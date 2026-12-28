package com.joetr.andy.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.andy.ui.components.Button
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.andyTokens
import com.joetr.andy.mobile.data.attention.AttentionPushService
import com.joetr.andy.mobile.data.networkaccess.AgentDto
import com.joetr.andy.mobile.data.networkaccess.NetworkAccessClient
import com.joetr.andy.mobile.data.networkaccess.ProjectDto
import com.joetr.andy.mobile.data.networkaccess.StartChatRequest
import kotlinx.coroutines.launch

@Composable
fun NewChatScreen(
    client: NetworkAccessClient,
    onBack: () -> Unit,
    onStarted: (String) -> Unit,
    modifier: Modifier = Modifier,
    hostDisplayName: String? = null,
    initialPrompt: String? = null,
    initialAgent: String? = null,
    initialModel: String? = null,
    initialAutonomy: String? = null,
    initialProjectId: String? = null,
    matchProjectFromPrompt: Boolean = false,
) {
    val tokens = andyTokens()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var agents by remember { mutableStateOf<List<AgentDto>>(emptyList()) }
    var projects by remember { mutableStateOf<List<ProjectDto>>(emptyList()) }
    var prompt by remember { mutableStateOf(initialPrompt.orEmpty()) }
    var agentId by remember { mutableStateOf(initialAgent.orEmpty()) }
    var projectId by remember { mutableStateOf(initialProjectId.orEmpty()) }
    var autonomy by remember { mutableStateOf(initialAutonomy ?: "Standard") }
    var model by remember { mutableStateOf(initialModel.orEmpty()) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var requiresModel by remember { mutableStateOf(false) }
    var runtime by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    val slashCommands = rememberSlashCommands(
        client = client,
        agentId = agentId,
        projectId = projectId.takeIf { it.isNotBlank() },
        runtime = runtime,
    )
    val slashToken = remember(prompt) { findActiveSlashToken(prompt) }
    val hostToken = remember(prompt, slashToken) {
        if (slashToken == null) findActiveHostToken(prompt) else null
    }
    val knownHosts = rememberKnownHosts(client = client, active = hostToken != null)

    LaunchedEffect(Unit) {
        runCatching {
            agents = client.listAgents().filter { it.webChat }
            projects = client.listProjects()
            // Stale phone-local defaults the current host doesn't recognize land as unselected.
            if (agentId.isBlank() || agents.none { it.id == agentId }) {
                agentId = agents.firstOrNull()?.id.orEmpty()
            }
            if (projectId.isNotBlank() && projects.none { it.id == projectId }) {
                projectId = ""
            }
            if (matchProjectFromPrompt && prompt.isNotBlank()) {
                val matched = app.andy.model.matchProject(
                    prompt,
                    projects.map { it.id to it.name },
                )
                if (matched != null) projectId = matched
            }
        }.onFailure { error = it.message }
    }

    LaunchedEffect(agentId) {
        if (agentId.isBlank()) return@LaunchedEffect
        runCatching {
            val response = client.listModels(agentId)
            models = response.models.map { it.id }
            if (model.isBlank() || model !in models) {
                model = response.defaultModel.orEmpty()
            }
            requiresModel = response.requiresModel || response.models.isNotEmpty() && response.defaultModel == null
            runtime = response.defaultRuntime
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.palette.windowBg)
            .imePadding(),
    ) {
        MobileTopBar(
            title = "New chat",
            subtitle = hostDisplayName?.takeIf { it.isNotBlank() }?.let { "Host: $it" },
            onBack = onBack,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AndySpace.Space4, vertical = AndySpace.Space3),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
        ) {
            MobileField(
                label = "Prompt",
                value = prompt,
                onValueChange = { prompt = it },
                placeholder = "What should the agent do? Type / for commands, # for hosts",
                singleLine = false,
            )
            if (slashToken != null) {
                SlashCommandSuggestions(
                    query = slashToken.query,
                    commands = slashCommands,
                    onSelect = { command ->
                        prompt = insertSlashCommand(prompt, slashToken, command.name)
                    },
                )
            } else if (hostToken != null) {
                HostMentionSuggestions(
                    query = hostToken.query,
                    hosts = knownHosts,
                    onSelect = { selected ->
                        prompt = insertHostMention(prompt, hostToken, selected.token)
                    },
                )
            }
            SimpleDropdown(
                label = "Agent",
                value = agentId,
                options = agents.map { it.id to it.label.ifBlank { it.id } },
                onSelected = { agentId = it },
            )
            SimpleDropdown(
                label = "Project",
                value = projectId,
                options = listOf("" to "No project") + projects.map { it.id to it.name },
                onSelected = { projectId = it },
            )
            SimpleDropdown(
                label = "Autonomy",
                value = autonomy,
                options = listOf("ReadOnly", "Standard", "Full").map { it to it },
                onSelected = { autonomy = it },
            )
            if (models.isNotEmpty()) {
                SimpleDropdown(
                    label = "Model",
                    value = model,
                    options = models.map { it to it },
                    onSelected = { model = it },
                )
            }
            error?.let { Text(it, color = tokens.error, style = MaterialTheme.typography.bodySmall) }
        }
        Button(
            onClick = {
                if (prompt.isBlank() || agentId.isBlank()) {
                    error = "Prompt and agent are required"
                    return@Button
                }
                if (requiresModel && model.isBlank()) {
                    error = "Choose a model to continue"
                    return@Button
                }
                // Re-arm the listener from the foreground click path. startChat awaits the host,
                // so starting the service only in onStarted can run after the user backgrounds the
                // app, which Android 12+ rejects with ForegroundServiceStartNotAllowedException.
                AttentionPushService.ensureRunning(context)
                scope.launch {
                    starting = true
                    error = null
                    try {
                        val response = client.startChat(
                            StartChatRequest(
                                prompt = prompt.trim(),
                                agent = agentId,
                                autonomy = autonomy,
                                projectId = projectId.takeIf { it.isNotBlank() },
                                model = model.takeIf { it.isNotBlank() },
                                runtime = runtime,
                            ),
                        )
                        val id = response.id
                        if (id.isNullOrBlank()) {
                            error = response.error ?: "Start failed"
                        } else {
                            onStarted(id)
                        }
                    } catch (e: Exception) {
                        error = e.message
                    } finally {
                        starting = false
                    }
                }
            },
            enabled = !starting,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AndySpace.Space4)
                .padding(bottom = AndySpace.Space3),
            shape = AndyShape.Interactive,
        ) {
            Text(if (starting) "Starting…" else "Start chat")
        }
    }
}

@Composable
internal fun SimpleDropdown(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelected: (String) -> Unit,
) {
    val tokens = andyTokens()
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == value }?.second ?: value
    Column(verticalArrangement = Arrangement.spacedBy(AndySpace.Space1)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = DisplayFont,
            color = tokens.palette.textTertiary,
        )
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(AndyShape.Interactive)
                    .background(tokens.palette.surfaceRaised)
                    .border(
                        1.dp,
                        if (expanded) tokens.accent else tokens.palette.borderMedium,
                        AndyShape.Interactive,
                    )
                    .clickable { expanded = true }
                    .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                Text(
                    selectedLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = DisplayFont,
                    color = if (selectedLabel.isBlank()) tokens.palette.textDisabled else tokens.palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                LucideIcon(
                    Lucide.ChevronDown,
                    contentDescription = null,
                    tint = tokens.palette.textTertiary,
                    modifier = Modifier.size(14.dp),
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                shape = AndyShape.Menu,
                containerColor = tokens.palette.surfacePopover,
            ) {
                options.forEach { (id, text) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text,
                                color = if (id == value) tokens.accent else tokens.palette.textPrimary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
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
